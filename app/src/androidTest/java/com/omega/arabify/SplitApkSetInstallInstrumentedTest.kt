package com.omega.arabify

import android.content.Context
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.RandomAccessFile
import java.util.zip.ZipFile
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * End-to-end split-set proof on an emulator: rebuild the synthetic base +
 * config_mdpi set, sign every member with one key, stage the set through the
 * production ApkRestoreInstaller PackageInstaller.Session path, commit it,
 * confirm the platform install prompt when PENDING_USER_ACTION requires it,
 * and verify PackageManager reports both members under one installed package.
 *
 * This deliberately avoids the test-only shell/FUSE hand-off that previously
 * failed with empty executeShellCommand output. Production restore streams
 * private files directly into PackageInstaller.Session.openWrite().
 */
@RunWith(AndroidJUnit4::class)
class SplitApkSetInstallInstrumentedTest {

    private val fixturePackage = "com.omega.arabify.splitfixture"

    private val fakeArabic: suspend (String) -> String = { text ->
        when (text) {
            "Start Game" -> "ابدأ اللعبة"
            "Options" -> "الخيارات"
            else -> text
        }
    }

    private fun runShell(command: String): String {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val descriptor = instrumentation.uiAutomation.executeShellCommand(command + " 2>&1")
        return ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { String(it.readBytes()) }
    }

    // Raw stdout bytes; no stderr merge, which would corrupt a binary stream.
    private fun runShellBytes(command: String): ByteArray {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val descriptor = instrumentation.uiAutomation.executeShellCommand(command)
        return ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { it.readBytes() }
    }

    private fun assertRejected(message: String, action: () -> Unit) {
        val error = runCatching(action).exceptionOrNull()
        assertNotNull(message, error)
    }

    /**
     * A slow software-rendered emulator can briefly surface Android's system
     * "app isn't responding" dialog over PackageInstaller. Treat its explicit
     * Wait action as a recoverable device condition; never close the app or
     * skip the install confirmation.
     */
    private fun waitForSystemAnrRecovery(root: android.view.accessibility.AccessibilityNodeInfo): Boolean {
        if (root.packageName?.toString() != "android") return false
        val anrNodes = root.findAccessibilityNodeInfosByText("isn't responding").orEmpty()
            .ifEmpty { root.findAccessibilityNodeInfosByText("is not responding").orEmpty() }
        if (anrNodes.isEmpty()) return false
        val waitNodes = root.findAccessibilityNodeInfosByText("Wait").orEmpty()
        try {
            val waitButton = waitNodes.firstOrNull {
                it.className?.toString()?.endsWith("Button") == true && it.isClickable && it.isEnabled
            } ?: return false
            Log.w("SplitSetInstall", "stage=emulator-anr-recovery dialog=system-anr action=wait")
            return waitButton.performAction(
                android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK
            )
        } finally {
            (anrNodes + waitNodes).forEach { runCatching { it.recycle() } }
        }
    }

    private fun clickSystemInstallConfirmation() {
        // FLAG_RETRIEVE_INTERACTIVE_WINDOWS (= 1) is not in the public SDK
        // stub, but rootInActiveWindow returns null without it.
        val automation = InstrumentationRegistry.getInstrumentation().getUiAutomation(1)
        var deadline = android.os.SystemClock.uptimeMillis() + 60_000L
        // Text-only diagnostics for the failure message: no screenshots.
        var nullRoots = 0
        var rootsSeen = 0
        var anrWaitClicks = 0
        var lastSummary = "no window seen"
        fun summarize(node: android.view.accessibility.AccessibilityNodeInfo, out: MutableList<String>, depth: Int = 0) {
            if (out.size >= 14 || depth > 12) return
            val t = node.text?.toString()?.take(24)
            if (!t.isNullOrBlank() || node.isClickable) {
                val r = android.graphics.Rect(); node.getBoundsInScreen(r)
                out += "${node.className?.toString()?.substringAfterLast('.')}:'${t ?: ""}'" +
                    "${if (node.isClickable) "/c" else ""}${if (node.isEnabled) "" else "/off"}@${r.left},${r.top}"
            }
            for (i in 0 until node.childCount) node.getChild(i)?.let { summarize(it, out, depth + 1) }
        }
        while (android.os.SystemClock.uptimeMillis() < deadline) {
            val root = runCatching { automation.rootInActiveWindow }.getOrNull()
            if (root == null) nullRoots++ else {
                rootsSeen++
                if (anrWaitClicks < 2 && waitForSystemAnrRecovery(root)) {
                    anrWaitClicks++
                    root.recycle()
                    // Give the launcher a bounded recovery window, but do not
                    // allow repeated ANRs to turn this into an unbounded wait.
                    deadline = maxOf(deadline, android.os.SystemClock.uptimeMillis() + 30_000L)
                    Thread.sleep(1_000)
                    continue
                }
                val parts = ArrayList<String>()
                runCatching { summarize(root, parts) }
                lastSummary = "pkg=${root.packageName} " + parts.joinToString(" | ")
            }
            if (root != null) {
                val matches = root
                    .findAccessibilityNodeInfosByText("Install")
                    .orEmpty()
                    .filter { it.isClickable && it.isEnabled }
                val target = matches.firstOrNull { it.text?.toString() == "Install" }
                    ?: matches.firstOrNull()
                if (target != null) {
                    Log.i(
                        "SplitSetInstall",
                        "stage=install-confirm button=${target.text} class=${target.className}"
                    )
                    target.performAction(
                        android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK
                    )
                    root.recycle()
                    return
                }
                root.recycle()
            }
            Thread.sleep(500)
        }
        throw AssertionError(
            "system install confirmation never showed a clickable Install button " +
                "(null-root polls=$nullRoots, window polls=$rootsSeen, ANR Wait recoveries=$anrWaitClicks, " +
                "last window: ${lastSummary.take(420)})"
        )
    }

    // Read the installed member paths through the shell: the app cannot see
    // the freshly installed fixture through getPackageInfo because Android 11+
    // package visibility hides packages it has no <queries> entry for, even
    // from the installer of record. pm path is PackageManager's own record.
    private fun awaitInstalledPaths(finishText: String, finalText: String): List<String> {
        val deadline = SystemClock.uptimeMillis() + 15_000L
        while (SystemClock.uptimeMillis() < deadline) {
            val paths = runShell("pm path com.omega.arabify.splitfixture")
                .lines()
                .filter { it.startsWith("package:") }
            if (paths.size >= 2) return paths
            Thread.sleep(500)
        }
        val probe = runShell("pm list packages splitfixture").trim()
        throw AssertionError(
            "PackageInstaller did not install the complete split set; " +
                "session committed+confirmed but pm path shows nothing; " +
                "$finishText $finalText probe=${probe.ifEmpty { "empty" }}"
        )
    }

    @Test
    fun rebuiltAndSignedSplitSetInstallsThroughProductionSession() {
        runBlocking {
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            val context = instrumentation.targetContext
            val fixtureDir = "/data/local/tmp/arabify-splitfixture"
            runShell("pm uninstall $fixturePackage")

            val workDir = File(context.cacheDir, "splitset-work")
            workDir.deleteRecursively()
            workDir.mkdirs()
            try {
                // Read the host-staged fixture through shell stdout. The app
                // writes it into private cache; no external-storage FUSE path
                // is involved in the production install session below.
                var baseBytes = ByteArray(0)
                var splitBytes = ByteArray(0)
                var attempt = 0
                while (attempt < 3 && (baseBytes.isEmpty() || splitBytes.isEmpty())) {
                    if (attempt > 0) Thread.sleep(2000)
                    baseBytes = runShellBytes("cat $fixtureDir/base.apk")
                    splitBytes = runShellBytes("cat $fixtureDir/split_config_mdpi.apk")
                    attempt++
                }
                val fixtureListing = runShell("ls -la $fixtureDir").replace('\n', '|')
                Log.i(
                    "SplitSetInstall",
                    "stage=fixture-copy attempts=$attempt base=${baseBytes.size} split=${splitBytes.size} src=$fixtureListing"
                )
                assertTrue(
                    "fixture base APK unreadable via shell after $attempt attempts: src=$fixtureListing",
                    baseBytes.isNotEmpty()
                )
                assertTrue(
                    "fixture split APK unreadable via shell after $attempt attempts: src=$fixtureListing",
                    splitBytes.isNotEmpty()
                )

                val baseSrc = File(workDir, "base-src.apk").apply { writeBytes(baseBytes) }
                val splitSrc = File(workDir, "split-src.apk").apply { writeBytes(splitBytes) }
                ZipFile(baseSrc).use { zip ->
                    assertTrue("streamed base is not a valid zip", zip.entries().hasMoreElements())
                }
                ZipFile(splitSrc).use { zip ->
                    assertTrue("streamed split is not a valid zip", zip.entries().hasMoreElements())
                }
                Log.i(
                    "SplitSetInstall",
                    "stage=fixture-staged baseBytes=${baseSrc.length()} splitBytes=${splitSrc.length()}"
                )

                val setReport = SplitApkSetLocalizer.localizeSet(
                    listOf(baseSrc, splitSrc), File(workDir, "unsigned"), tx = fakeArabic
                )
                assertEquals(2, setReport.members.size)
                assertTrue(setReport.anyTransformed)
                // The set total alone said "expected 3 but was 2" and left no way to tell which
                // member lost its string. Name each member's counts in the assertion message.
                val perMember = setReport.members.joinToString(" | ") {
                    "${it.sourceName}: translated=${it.report.stringsTranslated} " +
                        "skipped=${it.report.stringsSkipped} reasons=${it.report.skipReasons}"
                }
                Log.i("SplitSetInstall", "stage=members $perMember")
                assertEquals(
                    "translated strings across the set: $perMember",
                    3L,
                    setReport.stringsTranslated.toLong(),
                )
                Log.i(
                    "SplitSetInstall",
                    "stage=localized members=${setReport.members.size} translated=${setReport.stringsTranslated}"
                )

                val signed = SplitApkSetLocalizer.signSet(context, setReport, File(workDir, "signed"))
                assertEquals(2, signed.size)
                val signedBase = signed.first { it.name == "base.apk" }
                val signedSplit = signed.first { it.name != "base.apk" }
                Log.i("SplitSetInstall", "stage=signed")

                ZipFile(signedBase).use { zip ->
                    val entry = zip.getEntry("assets/strings.json")
                    assertNotNull("rebuilt base lost strings.json", entry)
                    val json = zip.getInputStream(entry).use { String(it.readBytes()) }
                    assertTrue("base member not translated", json.contains("ابدأ اللعبة"))
                }
                ZipFile(signedSplit).use { zip ->
                    val entry = zip.getEntry("assets/strings.json")
                    assertNotNull("rebuilt split lost strings.json", entry)
                    val json = zip.getInputStream(entry).use { String(it.readBytes()) }
                    assertTrue("split member kept source text", !json.contains("Options"))
                    assertTrue("split member not translated", json.contains("خيارات"))
                }
                Log.i("SplitSetInstall", "stage=zip-verified")

                val baseInfo = context.packageManager.getPackageArchiveInfo(
                    signedBase.absolutePath,
                    android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES
                )
                assertNotNull("base archive info is missing", baseInfo)
                assertEquals("base package does not match fixture", fixturePackage, baseInfo!!.packageName)

                val baseIdentity = ApkSplitSetMetadata.read(signedBase)
                val splitIdentity = ApkSplitSetMetadata.read(signedSplit)
                assertNull("base APK must not declare a split name", baseIdentity.splitName)
                assertEquals("config_mdpi", splitIdentity.splitName)
                assertEquals(baseIdentity.longVersionCode, splitIdentity.longVersionCode)
                assertTrue("legacy isSplitRequired was not parsed", baseIdentity.isSplitRequired)
                assertEquals(setOf("density"), baseIdentity.requiredSplitTypes)
                assertEquals(setOf("density"), splitIdentity.splitTypes)
                ApkSplitSetMetadata.validate(listOf(baseIdentity, splitIdentity), fixturePackage)

                val backup = VerifiedApkBackup(
                    packageName = fixturePackage,
                    appLabel = "Split fixture",
                    versionName = baseInfo.versionName,
                    apks = listOf(
                        BackupApk("base.apk", signedBase, ApkBackupManager.sha256(signedBase), signedBase.length()),
                        BackupApk(
                            "splits/split-01.apk",
                            signedSplit,
                            ApkBackupManager.sha256(signedSplit),
                            signedSplit.length()
                        )
                    )
                )
                ApkRestoreInstaller.validateBackup(context, backup)
                Log.i("SplitSetInstall", "stage=backup-validation-passed")

                assertRejected("restore accepted a backup whose package name differs from base.apk") {
                    ApkRestoreInstaller.validateBackup(context, backup.copy(packageName = "com.example.wrong"))
                }

                val tamperedSplit = File(workDir, "tampered-split.apk")
                signedSplit.copyTo(tamperedSplit, overwrite = true)
                RandomAccessFile(tamperedSplit, "rw").use { file ->
                    val position = file.length() - 1L
                    file.seek(position)
                    val original = file.read()
                    file.seek(position)
                    file.write(original xor 0x01)
                }
                val tamperedBackup = backup.copy(
                    apks = listOf(
                        backup.apks.first(),
                        BackupApk(
                            "splits/split-01.apk",
                            tamperedSplit,
                            ApkBackupManager.sha256(tamperedSplit),
                            tamperedSplit.length()
                        )
                    )
                )
                assertRejected("restore accepted a split whose APK signature was modified") {
                    ApkRestoreInstaller.validateBackup(context, tamperedBackup)
                }
                Log.i("SplitSetInstall", "stage=wrong-package-and-tampered-signature-rejected")

                val installer = context.packageManager.packageInstaller
                val sessionId = ApkRestoreInstaller.stageSession(context, backup)
                try {
                    val stagedNames = installer.openSession(sessionId).use { it.names.toSet() }
                    assertEquals(setOf("base.apk", "split-01.apk"), stagedNames)
                    Log.i(
                        "SplitSetInstall",
                        "stage=package-installer-staged session=$sessionId names=${stagedNames.sorted().joinToString(",")}"
                    )

                    // Commit through the same private Activity callback used by production restore.
                    // Instrumentation executes in the target app process even though the test APK
                    // has a distinct package name. A dynamically registered receiver attributed to
                    // com.omega.arabify.test is rejected by ActivityManager as "not running in process".
                    // The explicit target-app Activity keeps the callback package aligned with the
                    // PackageInstaller session owner and exercises the real production callback path.
                    // PMS sends the status PendingIntent with
                    // background-activity-launch disallowed
                    // (PackageInstallerSession.sendOnPackageInstalled), so an
                    // activity callback never launches while the app sits in
                    // the background. Bring MainActivity to the front first;
                    // the shell start works even though this emulator's
                    // shell stdout capture is unreliable.
                    runShell("am start -n com.omega.arabify/.MainActivity")
                    Thread.sleep(2_000)
                    val callbackMonitor = instrumentation.addMonitor(
                        ApkRestoreStatusActivity::class.java.name,
                        null,
                        false
                    )
                    // Binder-level finish signal: unlike the activity callback
                    // this cannot be blocked by background-activity-launch.
                    val sessionFinished = java.util.concurrent.CountDownLatch(1)
                    val sessionSuccess = java.util.concurrent.atomic.AtomicReference<Boolean>()
                    val sessionCallback = object : android.content.pm.PackageInstaller.SessionCallback() {
                        override fun onCreated(sessionId: Int) {}
                        override fun onBadgingChanged(sessionId: Int) {}
                        override fun onActiveChanged(sessionId: Int, active: Boolean) {}
                        override fun onProgressChanged(sessionId: Int, progress: Float) {}
                        override fun onFinished(finishedId: Int, success: Boolean) {
                            if (finishedId == sessionId) {
                                sessionSuccess.set(success)
                                sessionFinished.countDown()
                            }
                        }
                    }
                    installer.registerSessionCallback(
                        sessionCallback,
                        android.os.Handler(android.os.Looper.getMainLooper())
                    )
                    var finalStatus: Int? = null
                    var finalMessage: String? = null
                    try {
                        val statusIntent = android.app.PendingIntent.getActivity(
                            context,
                            sessionId,
                            android.content.Intent(context, ApkRestoreStatusActivity::class.java)
                                .setAction(ApkRestoreInstaller.ACTION_INSTALL_STATUS),
                            android.app.PendingIntent.FLAG_UPDATE_CURRENT or
                                android.app.PendingIntent.FLAG_MUTABLE
                        )
                        installer.openSession(sessionId).use { it.commit(statusIntent.intentSender) }
                        val callback = callbackMonitor.waitForActivityWithTimeout(120_000L)?.intent
                        assertNotNull(
                            "PackageInstaller never delivered an install status " +
                                "(no ApkRestoreStatusActivity callback within 120s)",
                            callback
                        )
                        val status = callback!!.getIntExtra(
                            android.content.pm.PackageInstaller.EXTRA_STATUS,
                            android.content.pm.PackageInstaller.STATUS_FAILURE
                        )
                        val message = callback.getStringExtra(
                            android.content.pm.PackageInstaller.EXTRA_STATUS_MESSAGE
                        )
                        Log.i(
                            "SplitSetInstall",
                            "stage=install-callback status=$status message=$message"
                        )
                        when {
                            status == android.content.pm.PackageInstaller.STATUS_SUCCESS -> Unit
                            status == android.content.pm.PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                                // A normal app cannot skip the per-install
                                // confirmation: PackageInstallerSession.
                                // computeUserActionRequirement waives it only
                                // for root/system/device-owner installers and
                                // INSTALL_PACKAGES holders. ApkRestoreStatusActivity
                                // launches the system confirmation; tap Install
                                // exactly like a user would.
                                clickSystemInstallConfirmation()
                            }
                            else -> throw AssertionError(
                                "PackageInstaller session did not report success; " +
                                    "status=$status message=$message"
                            )
                        }
                        // The final status PendingIntent is sent with
                        // background-activity-launch disallowed, so it only
                        // launches while the app is foreground. The system
                        // confirmation owns the foreground right after the
                        // tap, so bring MainActivity back to the front before
                        // waiting for the final status.
                        if (status == android.content.pm.PackageInstaller.STATUS_PENDING_USER_ACTION) {
                            runShell("am start -n com.omega.arabify/.MainActivity")
                            Thread.sleep(1_000)
                        }
                        val finalActivity = callbackMonitor.waitForActivityWithTimeout(60_000L)
                        if (finalActivity != null) {
                            finalStatus = finalActivity.intent.getIntExtra(
                                android.content.pm.PackageInstaller.EXTRA_STATUS,
                                android.content.pm.PackageInstaller.STATUS_FAILURE
                            )
                            finalMessage = finalActivity.intent.getStringExtra(
                                android.content.pm.PackageInstaller.EXTRA_STATUS_MESSAGE
                            )
                        }
                        Log.i(
                            "SplitSetInstall",
                            "stage=install-final status=$finalStatus message=$finalMessage"
                        )
                    } finally {
                        instrumentation.removeMonitor(callbackMonitor)
                        installer.unregisterSessionCallback(sessionCallback)
                    }
                    val finished = sessionFinished.await(60, java.util.concurrent.TimeUnit.SECONDS)
                    val finishText = if (finished) "finished=${sessionSuccess.get()}" else "finished=absent"
                    val finalText = "final=${finalStatus ?: "absent"} msg=${finalMessage ?: "none"}"
                    Log.i("SplitSetInstall", "stage=session-finish $finishText $finalText")
                    val installPaths = awaitInstalledPaths(finishText, finalText)
                    assertEquals(
                        "expected exactly base + one split in pm path: $installPaths",
                        2,
                        installPaths.size
                    )
                    assertTrue(
                        "base.apk missing from pm path: $installPaths",
                        installPaths.any { it.endsWith("/base.apk") }
                    )
                    assertTrue(
                        "split_config_mdpi.apk missing from pm path: $installPaths",
                        installPaths.any { it.contains("/split_config_mdpi.apk") }
                    )
                    Log.i(
                        "SplitSetInstall",
                        "split-set-installed=true members=2 splitNames=config_mdpi"
                    )
                } finally {
                    runCatching { installer.abandonSession(sessionId) }
                }
            } finally {
                workDir.deleteRecursively()
            }
        }
    }
}
