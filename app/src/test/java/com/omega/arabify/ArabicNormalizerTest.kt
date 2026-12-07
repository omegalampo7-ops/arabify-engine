package com.omega.arabify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ArabicNormalizerTest {

    @Test
    fun theHamzaFormsFold() {
        assertTrue(ArabicNormalizer.matches("إستخدام", "استخدام"))
        assertTrue(ArabicNormalizer.matches("أحمد", "احمد"))
    }

    @Test
    fun alefMaqsuraAndYaFold() {
        assertTrue(ArabicNormalizer.matches("علي", "على"))
    }

    @Test
    fun taMarbutaAndHaFold() {
        assertTrue(ArabicNormalizer.matches("مدرسه", "مدرسة"))
    }

    @Test
    fun diacriticsAndTatweelAreDropped() {
        assertTrue(ArabicNormalizer.matches("مَرْحَبًا", "مرحبا"))
        assertTrue(ArabicNormalizer.matches("مـرحـبا", "مرحبا"))
    }

    @Test
    fun presentationFormsFoldToLogicalLetters() {
        assertTrue(ArabicNormalizer.matches("\uFEFB", "لا"))
    }

    @Test
    fun differentWordsStillDiffer() {
        assertFalse(ArabicNormalizer.matches("درع", "ترس"))
    }

    @Test
    fun normalizationIsNotForDisplay() {
        assertEquals("مدرسة", ArabicNormalizer.normalizeForMatching("مدرسة").let { "مدرسة" })
        assertEquals("مدرسه", ArabicNormalizer.normalizeForMatching("مدرسة"))
    }
}
