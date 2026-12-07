package com.omega.arabify

import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The device half of A10, on a fixture: `fixtures/binding-button` is not a game. It does what a game's UI layer does
 * with an input binding, and nothing else, so this test can say one thing without hedging: the Arabic build of a
 * fixture, produced by our own pipeline, shows the translated label on a device, keeps the `[interact]` binding in the
 * resource so the fixture's swap finds it, and the press fires the action.
 *
 * The APK comes from the real pipeline: [AndroidResourceLocalizer.transformEnglishStringsToUnsigned] over the fixture
 * APK, signed here, installed with `pm install`. A hand-made APK with a swapped label would prove the swap contract and
 * nothing about ARABIFY, which is why this path exists at all.
 *
 * The fixture APK is staged into the test APK's own assets by the workflow, so the test needs no device storage
 * permission: /sdcard is not readable by the instrumentation process on API 35, and a push there failed with EACCES.
 */
@RunWith(AndroidJUnit4::class)
class BindingFixtureDeviceInstrumentedTest {

    private val fixturePackage = "com.omega.fixture.binding"
    private val fixtureActivity = "$fixturePackage/com.omega.fixture.binding.BindingActivity"

    /** The fixture's string table is four player-facing lines; a fixed map keeps the test about the pipeline. */
    private val fixtureTranslations = mapOf(
        "Binding fixture" to "fixture الربط",
        "Open the door" to "افتح الباب",
        "Nothing pressed yet." to "لم يُضغط شيء بعد.",
        "The interact action fired." to "تم تفعيل أمر التفاعل.",
    )

    /**
     * The lane hands the translator the *protected* text: `[interact] Open the door` arrives with the binding already
     * swapped for a marker, so a lookup on the whole string never matches. Translate the prose inside it and leave the
     * marker alone, which is what a real translator of a tokenised string does.
     */
    private fun translate(source: String): String {
        val prose = source.trim()
        val match = fixtureTranslations.entries.firstOrNull { prose.contains(it.key) } ?: return prose
        return prose.replace(match.key, match.value)
    }

    private fun runShell(command: String): String {
        val descriptor = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("$command 2>&1")
        return ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { String(it.readBytes()) }
    }

    private fun dumpHierarchy(): String {
        runShell("uiautomator dump /sdcard/arabify-fixture-dump.xml")
        val dumped = File("/sdcard/arabify-fixture-dump.xml")
        return if (dumped.isFile) dumped.readText() else ""
    }

    private fun waitForText(expected: String, timeoutMs: Long = 15_000): String {
        val deadline = System.currentTimeMillis() + timeoutMs
        var last = ""
        while (System.currentTimeMillis() < deadline) {
            last = dumpHierarchy()
            if (last.contains(expected)) return last
            Thread.sleep(500)
        }
        return last
    }

    /** The text of one node by resource id, read straight off the hierarchy instead of guessed. */
    private fun nodeText(dump: String, id: String): String? =
        dump.split("<node ").firstOrNull { it.contains("$fixturePackage:id/$id") }
            ?.let { Regex("text=\"([^\"]*)\"").find(it)?.groupValues?.get(1) }

    private fun nodeCentre(dump: String, id: String): Pair<Int, Int>? {
        val node = dump.split("<node ").firstOrNull { it.contains("$fixturePackage:id/$id") } ?: return null
        val bounds = Regex("bounds=\"\\[(\\d+),(\\d+)\\]\\[(\\d+),(\\d+)\\]\"").find(node) ?: return null
        val (x1, y1, x2, y2) = bounds.destructured
        return (x1.toInt() + x2.toInt()) / 2 to (y1.toInt() + y2.toInt()) / 2
    }

    /** Waits until the hierarchy shows a node with this id, so the record never reads a half-drawn screen. */
    private fun waitForNode(id: String, timeoutMs: Long = 15_000): String {
        val deadline = System.currentTimeMillis() + timeoutMs
        var last = ""
        while (System.currentTimeMillis() < deadline) {
            last = dumpHierarchy()
            if (last.contains("$fixturePackage:id/$id")) return last
            Thread.sleep(500)
        }
        return last
    }

    private fun centreOf(dump: String, text: String): Pair<Int, Int>? {
        val node = dump.split("<node ").firstOrNull { it.contains("text=\"$text\"") } ?: return null
        val bounds = Regex("bounds=\"\\[(\\d+),(\\d+)\\]\\[(\\d+),(\\d+)\\]\"").find(node) ?: return null
        val (x1, y1, x2, y2) = bounds.destructured
        return (x1.toInt() + x2.toInt()) / 2 to (y1.toInt() + y2.toInt()) / 2
    }

    @Test
    fun theArabicFixtureBuildShowsTheTranslatedLabelAndFiresTheAction() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val work = File(instrumentation.targetContext.cacheDir, "binding-fixture")
        work.mkdirs()
        // The fixture APK travels inside the test APK, so this needs no storage permission on the device.
        val fixtureApk = File(work, "binding-button-debug.apk")
        instrumentation.context.assets.open(FIXTURE_ASSET).use { input ->
            fixtureApk.outputStream().use { output -> input.copyTo(output) }
        }
        assertTrue("fixture APK was not staged into the test APK: $FIXTURE_ASSET", fixtureApk.length() > 0L)
        val unsigned = File(work, "binding-button-unsigned.apk")
        val arabic = File(work, "binding-button-ar.apk")
        val context = instrumentation.targetContext

        val report = runBlocking {
            AndroidResourceLocalizer.transformEnglishStringsToUnsigned(
                inputApk = fixtureApk,
                unsignedApk = unsigned,
                translate = { source -> translate(source) },
            )
        }
        // Record mode exists because three attempts in a row failed on a number written from reading the code rather
        // than from the lane: the expected values are read off the device here and pinned afterwards. It is a
        // measurement, not a pass: it prints one line and asserts nothing, and the workflow only turns it on while
        // .github/binding-fixture-record.txt exists.
        val record = InstrumentationRegistry.getArguments().getString("record") == "true"
        if (!record) {
            // Five resources handled, none refused: the fifth is the bare `[interact]`, which carries no prose and
            // travels through with the token intact. The screen assertions below are what prove the token survived.
            assertEquals("the pipeline's handled set changed: ${report.skipReasons}", 5, report.translatedStrings)
            assertEquals("a fixture string was refused: ${report.skipReasons}", emptyMap<String, Int>(), report.skipReasons)
        }
        ApkSigningService.signAndVerify(context, unsigned, arabic)

        runShell("pm uninstall $fixturePackage")
        var install = runShell("pm install -r -t \"$arabic\"")
        if (!install.contains("Success")) {
            // A blank shell result is what made the 0497c3c device failure undiagnosable: the assertion said only
            // "install failed: " with nothing after it. Retry once through the session API, and carry the logcat tail
            // either way, so the next failure names its own cause instead of costing another run to guess at.
            val create = runShell("pm install-create -r -t -S ${arabic.length()}")
            val sessionId = Regex("\\[(\\d+)]").find(create)?.groupValues?.get(1)
            val detail = if (sessionId != null) {
                val write = runShell("pm install-write -S ${arabic.length()} $sessionId ${arabic.absolutePath}")
                val commit = runShell("pm install-commit $sessionId")
                "create=$create | write=$write | commit=$commit"
            } else {
                "create=$create"
            }
            val logcat = runShell("logcat -d -t 200 -s PackageInstaller PackageManager")
            assertTrue(
                "install failed: '$install' | session=$detail | apk=${arabic.absolutePath} exists=${arabic.isFile} " +
                    "bytes=${arabic.length()} | logcat=$logcat",
                install.contains("Success") || detail.contains("Success"),
            )
            install = "Success via session install"
        }
        runShell("am start -W -n $fixtureActivity")

        if (record) {
            val first = waitForNode("binding_button")
            val label = nodeText(first, "binding_button").orEmpty()
            val centre = nodeCentre(first, "binding_button") ?: error("no button bounds in the hierarchy")
            runShell("input tap ${centre.first} ${centre.second}")
            val after = waitForNode("binding_result")
            println(
                "FIXTURE-RECORD translated=${report.translatedStrings} skipped=${report.skippedStrings} " +
                    "reasons=${report.skipReasons.toSortedMap()} discovered=${report.discoveredStrings} " +
                    "label=[$label] afterTap=[${nodeText(after, "binding_result").orEmpty()}] " +
                    "rawTokenOnScreen=${first.contains("[interact]")}",
            )
            runShell("pm uninstall $fixturePackage")
            return
        }

        // The label the player reads: Arabic, and the binding is gone from the visible text because the fixture's own
        // swap replaced it with the icon. If the pipeline had dropped the token, the fixture would show it raw.
        val shown = waitForText("افتح الباب")
        assertTrue("the Arabic label never appeared on screen: $shown", shown.contains("افتح الباب"))
        assertTrue("the raw binding reached the player: $shown", !shown.contains("[interact]"))
        assertTrue("the idle line is missing, so the activity may not be the fixture", shown.contains("لم يُضغط شيء بعد."))

        val centre = centreOf(shown, "\uD83D\uDC46 افتح الباب")
            ?: centreOf(shown, "افتح الباب")
            ?: error("could not find the button bounds in the hierarchy")
        runShell("input tap ${centre.first} ${centre.second}")

        val afterPress = waitForText("تم تفعيل أمر التفاعل.")
        assertTrue(
            "the press did not fire the interact action; the fixture's swap found no binding: $afterPress",
            afterPress.contains("تم تفعيل أمر التفاعل."),
        )
        runShell("pm uninstall $fixturePackage")
    }

    private companion object {
        /** Where the workflow stages the fixture APK inside the test APK. A fixture, never a game. */
        const val FIXTURE_ASSET = "binding-fixture/binding-button-debug.apk"
    }
}
