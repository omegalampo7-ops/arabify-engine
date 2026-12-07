package com.omega.arabify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ArabicPresentationFormNormalizerTest {

    @Test
    fun aShapedLigatureBecomesItsBaseLetters() {
        val result = ArabicPresentationFormNormalizer.normalize("\uFEFB")

        assertEquals("\u0644\u0627", result.text)
        assertTrue(result.changed)
        assertEquals(1, result.runsRewritten)
    }

    @Test
    fun charactersOutsideThePresentationRangeAreNeverRewritten() {
        // NFKC alone would turn these into "1", "fi" and "2"; the range restriction is what keeps them.
        for (text in listOf("\u2460", "\uFB01", "\u00B2", "10:30", "\u0660\u0661")) {
            val result = ArabicPresentationFormNormalizer.normalize(text)
            assertEquals(text, result.text)
            assertFalse(text, result.changed)
        }
    }

    @Test
    fun onlyThePresentationRunsAreNormalisedInAMixedString() {
        val result = ArabicPresentationFormNormalizer.normalize("\u2460 \uFEFB \uFB01")

        assertEquals("\u2460 \u0644\u0627 \uFB01", result.text)
        assertEquals(1, result.runsRewritten)
    }

    @Test
    fun normalisingTwiceChangesNothing() {
        val once = ArabicPresentationFormNormalizer.normalize("\uFEFB\uFE8D").text
        val twice = ArabicPresentationFormNormalizer.normalize(once)

        assertEquals(once, twice.text)
        assertFalse(twice.changed)
    }

    @Test
    fun theGateFlagsTheSourceAndThenTheShapingPolicyHasNothingToReport() {
        val raw = "\uFEFB"
        assertEquals(listOf("source_presentation_forms_normalized"), ArabicPresentationFormNormalizer.findings(raw).map { it.check })
        assertTrue(ArabicPresentationFormNormalizer.findings("\u0644\u0627").isEmpty())

        // The same input the shaper gate would reject, after normalisation, is clean: no double report.
        assertEquals(
            listOf("presentation_forms_wrong_for_engine"),
            ArabicShapingPolicy.check(raw, engineShapesArabic = true).map { it.code },
        )
        assertTrue(
            ArabicShapingPolicy.check(
                ArabicPresentationFormNormalizer.normalize(raw).text,
                engineShapesArabic = true,
            ).isEmpty(),
        )
    }
}
