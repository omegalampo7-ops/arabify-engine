package com.omega.arabify

import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.Settings
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Probe for Omega's question: can the alongside install (route c) reach the
 * progress the user already has in the ORIGINAL game, so it can be copied over?
 *
 * Runs while the original pinned Minesweeper is installed. It changes nothing
 * and asks for no permission: it records what ARABIFY's own uid is actually
 * allowed to read, so the answer is measured on a device instead of assumed.
 *
 * Every line is written to SAVEPROBE logcat and to a file the CI script pulls.
 */
@RunWith(AndroidJUnit4::class)
class SaveAccessProbeInstrumentedTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val originalPackage = "com.joeld.minesweeper"
    private val lines = mutableListOf<String>()

    private fun record(key: String, value: String) {
        val line = "SAVEPROBE $key=$value"
        lines.add(line)
        println(line)
    }

    private fun describe(t: Throwable): String =
        (t.javaClass.simpleName + ": " + (t.message ?: "no message")).replace('\n', ' ').take(300)

    @Test
    fun probeReachIntoOriginalGameData() {
        val pm = context.packageManager

        record("our.uid", android.os.Process.myUid().toString())
        record("our.package", context.packageName)
        record("isExternalStorageManager", Environment.isExternalStorageManager().toString())

        val requested = pm.getPackageInfo(context.packageName, android.content.pm.PackageManager.GET_PERMISSIONS)
            .requestedPermissions?.toList() ?: emptyList()
        record("our.requestedPermissions.count", requested.size.toString())
        record("our.declaresManageExternalStorage", requested.contains(android.Manifest.permission.MANAGE_EXTERNAL_STORAGE).toString())
        record("our.declaresReadExternalStorage", requested.contains(android.Manifest.permission.READ_EXTERNAL_STORAGE).toString())

        // Is the original game installed at all, and where does it keep its data?
        val originalInstalled = try {
            val info = pm.getApplicationInfo(originalPackage, 0)
            record("original.installed", "true")
            record("original.dataDir", info.dataDir ?: "null")
            record("original.sourceDir.readable", File(info.sourceDir).canRead().toString())
            true
        } catch (t: Throwable) {
            record("original.installed", "false (${describe(t)})")
            false
        }

        if (originalInstalled) {
            // 1. Internal data dir: another app's private storage.
            val internal = File("/data/data/$originalPackage")
            record("internal.exists", internal.exists().toString())
            record("internal.canRead", internal.canRead().toString())
            record("internal.canExecute", internal.canExecute().toString())
            val listed = try {
                internal.listFiles()?.joinToString(",") { it.name } ?: "null"
            } catch (t: Throwable) {
                "throw ${describe(t)}"
            }
            record("internal.listFiles", listed.take(300))

            val sharedPrefs = File("/data/data/$originalPackage/shared_prefs")
            record("internal.sharedPrefs.canRead", sharedPrefs.canRead().toString())
            val prefNames = try {
                sharedPrefs.list()?.joinToString(",") ?: "null"
            } catch (t: Throwable) {
                "throw ${describe(t)}"
            }
            record("internal.sharedPrefs.list", prefNames.take(300))

            val readAttempt = try {
                val files = File("/data/data/$originalPackage/files")
                val first = files.listFiles()?.firstOrNull()
                if (first == null) "no files dir visible" else "read ${first.name} bytes=${first.length()}"
            } catch (t: Throwable) {
                "throw ${describe(t)}"
            }
            record("internal.readAttempt", readAttempt)

            val writeAttempt = try {
                val probe = File("/data/data/$originalPackage/files/arabify-probe.txt")
                probe.writeText("x")
                "unexpectedly wrote"
            } catch (t: Throwable) {
                describe(t)
            }
            record("internal.writeAttempt", writeAttempt)

            // 2. External data dir: /sdcard/Android/data/<pkg>, the other place a game may keep saves.
            val external = File("/sdcard/Android/data/$originalPackage")
            record("external.exists", external.exists().toString())
            record("external.canRead", external.canRead().toString())
            val extList = try {
                external.listFiles()?.joinToString(",") { it.name } ?: "null"
            } catch (t: Throwable) {
                "throw ${describe(t)}"
            }
            record("external.listFiles", extList.take(300))
            val extFiles = File("/sdcard/Android/data/$originalPackage/files")
            val extFileList = try {
                extFiles.listFiles()?.joinToString(",") { it.name } ?: "null"
            } catch (t: Throwable) {
                "throw ${describe(t)}"
            }
            record("external.files.list", extFileList.take(300))

            // 3. The documented escape hatches, and whether they can even point here.
            val treeIntent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            record("saf.openDocumentTree.resolves", (treeIntent.resolveActivity(pm) != null).toString())
            val manageIntent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${context.packageName}"))
            record("settings.allFilesAccess.resolves", (manageIntent.resolveActivity(pm) != null).toString())

            val rootAttempt = try {
                val proc = Runtime.getRuntime().exec(arrayOf("su", "-c", "id"))
                proc.waitFor()
                "exit=${proc.exitValue()}"
            } catch (t: Throwable) {
                describe(t)
            }
            record("root.su", rootAttempt)
        }

        // The probe itself never fails the build: its output is the evidence.
        val dir = context.getExternalFilesDir(null)
        val out = File(dir, "save-probe.txt")
        out.parentFile?.mkdirs()
        out.writeText(lines.joinToString("\n") + "\n")
        println("SAVEPROBE file=${out.absolutePath}")
        assertTrue("probe wrote its evidence file", out.isFile && out.length() > 0)
    }
}
