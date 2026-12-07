package com.omega.arabify

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A13: one digit family per stored string. The policy decides which family; a mix means two strings written under
 * different policies were joined, and the number it shows is ambiguous. The count names the origin - translator or
 * converter - because only the second one is our bug.
 */
class DigitStorageTest {

    @Test
    fun aMixedStringIsDetectedAndASingleFamilyIsNot() {
        assertTrue(ArabicStyleLint.hasMixedDigitFamilies("٣ من 5"))
        assertFalse(ArabicStyleLint.hasMixedDigitFamilies("٣ من ٥"))
        assertFalse(ArabicStyleLint.hasMixedDigitFamilies("3 of 5"))
        assertFalse(ArabicStyleLint.hasMixedDigitFamilies("لا أرقام هنا"))
    }

    @Test
    fun theLintNamesAMixedStringAsAnError() {
        val findings = ArabicStyleLint.lint("٣ من 5", ArabicStyleLint.NumeralPolicy.REPORT_ONLY).findings
        assertTrue(findings.any { it.code == "B2_mixed_digits" })
    }

    @Test
    fun thePolicyDecidesTheStoredFamilyAndTheResultIsUniform() {
        val western = ArabicStyleLint.lint("٣ من 5", ArabicStyleLint.NumeralPolicy.WESTERN).text
        assertEquals("3 من 5", western)
        assertFalse(ArabicStyleLint.hasMixedDigitFamilies(western))
        val indic = ArabicStyleLint.lint("٣ من 5", ArabicStyleLint.NumeralPolicy.ARABIC_INDIC).text
        assertEquals("٣ من ٥", indic)
        assertFalse(ArabicStyleLint.hasMixedDigitFamilies(indic))
    }

    @Test
    fun theAssetLaneCountsAMixedInputAndShipsAUniformValue() = runBlocking {
        val wrap = AssetTextTransformer.numerals
        try {
            AssetTextTransformer.numerals = ArabicStyleLint.NumeralPolicy.ARABIC_INDIC
            // The run-level report is where the count has to appear, so the assertion reads it there.
            val result = AssetTextTransformer.transform("assets/menu.txt", "Level 3 of 5") { "المستوى ٣ من 5" }
            assertEquals(1, result.translated)
            assertEquals("المستوى ٣ من ٥", result.text)
            assertFalse(ArabicStyleLint.hasMixedDigitFamilies(result.text))
            assertEquals("the mixed input must be counted: ${result.flagReasons}", 1, result.flagReasons["B2_mixed_digits_from_translator"])
        } finally {
            AssetTextTransformer.numerals = wrap
        }
    }
}
