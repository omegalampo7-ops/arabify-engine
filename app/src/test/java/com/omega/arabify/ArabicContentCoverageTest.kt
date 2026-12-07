package com.omega.arabify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ArabicContentCoverageTest {

    @Test
    fun aDroppedNumberIsAnOmission() {
        val codes = ArabicContentCoverage.check("You have 3 lives", "لديك أرواح").map { it.code }

        assertEquals(listOf("A17_number_missing"), codes)
    }

    @Test
    fun anInventedNumberIsAHallucination() {
        val codes = ArabicContentCoverage.check("You have 3 lives", "لديك 4 أرواح").map { it.code }

        assertTrue(codes.contains("A17_number_missing"))
        assertTrue(codes.contains("A17_number_added"))
    }

    @Test
    fun matchingNumbersPass() {
        assertTrue(ArabicContentCoverage.check("You have 3 lives", "لديك 3 أرواح").isEmpty())
    }

    @Test
    fun aPlaceholderNumberIsNotCompared() {
        assertTrue(ArabicContentCoverage.check("You have %1\$d lives", "لديك %1\$d أرواح").isEmpty())
    }

    @Test
    fun aKeptLatinNameHasToSurvive() {
        val codes = ArabicContentCoverage.check("Open Arabify now", "افتح التطبيق الآن", keepLatin = setOf("Arabify")).map { it.code }

        assertEquals(listOf("A17_name_missing"), codes)
    }

    @Test
    fun anInventedLatinNameIsReported() {
        val codes = ArabicContentCoverage.check("Open the menu", "افتح قائمة Steam").map { it.code }

        assertEquals(listOf("A17_name_added"), codes)
    }
}
