package com.omega.arabify

import com.reandroid.apk.ApkModule
import com.reandroid.arsc.value.ResConfig
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * A10's pipeline half, on the fixture app: an input binding goes through the real resource importer, the real
 * `AndroidResourceLocalizer` rewrite and the real ARSCLib write, and comes out still English. The fixture is a
 * fixture - `fixtures/binding-button` - and it is never presented as a game.
 *
 * The device half (the button still fires) is the instrumentation test that installs the Arabic build of this same
 * fixture.
 */
class BindingFixturePipelineTest {

    @Before
    fun isolationOffForExactTextAssertions() { PlaceholderIsolation.enabled = false }

    @org.junit.After
    fun isolationBackOn() { PlaceholderIsolation.enabled = true }

    private fun fixtureApk(): File {
        val built = File("../fixtures/binding-button/build/outputs/apk/debug/binding-button-debug.apk")
        val candidates = listOf(built, File("fixtures/binding-button/build/outputs/apk/debug/binding-button-debug.apk"))
        return candidates.firstOrNull { it.isFile }
            ?: error("build the fixture first: gradle :fixtures:binding-button:assembleDebug")
    }

    private fun arabicStrings(apk: File): Map<String, String> = ApkModule.loadApkFile(apk).use { module ->
        module.setLoadDefaultFramework(false)
        val pkg = module.getTableBlock().first()
        val config = ResConfig.parse("-ar")
        val names = listOf("binding_button_label", "interact_binding", "binding_result_idle", "binding_result_fired")
        names.mapNotNull { name ->
            val entry = pkg.getEntry(config, "string", name) ?: return@mapNotNull null
            if (entry.isNull) return@mapNotNull null
            name to entry.getValueAsString()
        }.toMap()
    }

    @Test
    fun theBindingSurvivesTheRealPipelineInEnglish() = runBlocking {
        val input = fixtureApk()
        val output = File.createTempFile("binding-ar", ".apk")
        val translate: suspend (String) -> String = { text ->
            when {
                text.contains("Open the door") -> text.replace("Open the door", "افتح الباب")
                text == "Nothing pressed yet." -> "لم يتم الضغط بعد."
                text == "The interact action fired." -> "تم تنفيذ أمر التفاعل."
                text == "Binding fixture" -> "تطبيق تجريبي"
                else -> error("unexpected text reaching the translator: $text")
            }
        }
        val report = AndroidResourceLocalizer.transformEnglishStringsToUnsigned(input, output, translate)
        assertTrue(report.translatedStrings > 0)

        val arabic = arabicStrings(output)
        assertNotNull(arabic["binding_button_label"])
        val label = arabic.getValue("binding_button_label")
        assertTrue("binding was translated: $label", label.contains("[interact]"))
        assertTrue("the words around the binding were not translated: $label", label.contains("افتح الباب"))
        // The token-only string is not sent to the engine at all, so it has no -ar entry; what matters is that no
        // Arabic version of it exists.
        assertTrue("a token-only string got an Arabic value: ${arabic["interact_binding"]}",
            arabic["interact_binding"] == null || arabic.getValue("interact_binding") == "[interact]")
        assertEquals(0, report.skipReasons.filterKeys { it.startsWith("token:") }.size)
    }

    /**
     * The binding is protected before the engine sees it, so the engine never receives `[interact]` itself; the
     * failure A10 exists for is an engine that eats or rewrites the marker. That is what this proves: the string is
     * rejected, the source is kept, and the reason names a token or placeholder failure rather than a quiet pass.
     */
    @Test
    fun aTranslatorThatEatsTheBindingMarkerIsRejectedAndTheSourceIsKept() = runBlocking {
        val input = fixtureApk()
        val output = File.createTempFile("binding-ar-broken", ".apk")
        val translate: suspend (String) -> String = { text ->
            when {
                // The engine returns the sentence with the marker dropped: the binding would be lost.
                text.contains("Open the door") -> "افتح الباب"
                text == "Nothing pressed yet." -> "لم يتم الضغط بعد."
                text == "The interact action fired." -> "تم تنفيذ أمر التفاعل."
                text == "Binding fixture" -> "تطبيق تجريبي"
                else -> "نص"
            }
        }
        val report = AndroidResourceLocalizer.transformEnglishStringsToUnsigned(input, output, translate)
        val arabic = arabicStrings(output)
        // The broken line keeps its English source rather than shipping a translated binding.
        assertTrue(
            "a translated binding shipped: ${arabic["binding_button_label"]}",
            arabic["binding_button_label"] == null || arabic.getValue("binding_button_label").contains("[interact]"),
        )
        assertTrue(
            "no token or placeholder rejection was recorded: ${report.skipReasons}",
            report.skipReasons.keys.any { it.startsWith("token:") || it.startsWith("placeholder") },
        )
    }
}
