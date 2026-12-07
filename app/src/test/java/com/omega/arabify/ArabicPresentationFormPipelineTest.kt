package com.omega.arabify

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The normaliser has to fire from the pipeline entry points, not only when a test calls it directly.
 */
class ArabicPresentationFormPipelineTest {

    @Test
    fun theAssetPipelineNormalisesBeforeItReadsTheText() = runBlocking {
        val source = "title=\uFEFB\nbody=\uFE8D\uFE92\uFEDF\n"

        val result = AssetTextTransformer.transform("strings.properties", source, Int.MAX_VALUE) { it }

        assertTrue("value was not normalised: ${result.text}", result.text.contains("\u0644\u0627"))
        assertTrue("presentation forms survived: ${result.text}", !result.text.contains('\uFEFB'))
        assertEquals(1, result.flagReasons["presentation_forms_normalized"])
    }

    @Test
    fun thePerValuePathUsedByTheLocaleSlotWritersNormalisesBeforeItDecides() = runBlocking {
        // Arabic source is not fed to the EN->AR engine, so this value comes back untranslated; what the test
        // pins is that the per-value entry point normalised it before anything looked at it.
        val result = AssetTextTransformer.transformValue("\uFEFB") { "كلمة" }

        assertEquals("\u0644\u0627", result.text)
    }

    @Test
    fun aStringWithoutPresentationFormsIsUntouchedAndUnflagged() = runBlocking {
        val result = AssetTextTransformer.transform("strings.properties", "title=\u0644\u0627\n", Int.MAX_VALUE) { it }

        assertEquals(null, result.flagReasons["presentation_forms_normalized"])
    }
}
