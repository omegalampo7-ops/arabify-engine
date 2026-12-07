package com.omega.arabify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ArabicRuntimeSafetyTest {

    @Test
    fun diacriticsInARuntimeStringAreReported() {
        val codes = ArabicRuntimeSafety.check("مرحباً {0}").map { it.code }

        assertEquals(listOf("runtime_diacritics_before_substitution"), codes)
    }

    @Test
    fun plainArabicWithARuntimeSlotIsClean() {
        assertTrue(ArabicRuntimeSafety.check("مرحبا {0}").isEmpty())
    }

    @Test
    fun twoUnnumberedSpecifiersCannotBeReordered() {
        val codes = ArabicRuntimeSafety.check("%s أعطى %s وسام").map { it.code }

        assertEquals(listOf("unnumbered_multiple_placeholders"), codes)
    }

    @Test
    fun numberedSpecifiersAreFineInAnyNumber() {
        assertTrue(ArabicRuntimeSafety.check("%1\$s أعطى %2\$s وسام").isEmpty())
    }

    @Test
    fun oneUnnumberedSpecifierIsFine() {
        assertTrue(ArabicRuntimeSafety.check("لديك %s رسائل").isEmpty())
    }

    @Test
    fun addedDiacriticsAreReported() {
        val codes = ArabicRuntimeSafety.checkTashkeel("مرحبا بك", "مَرْحَبًا بِك").map { it.code }

        assertEquals(listOf("automatic_tashkeel"), codes)
    }

    @Test
    fun tashkeelThatTheSourceCarriesPasses() {
        assertTrue(ArabicRuntimeSafety.checkTashkeel("مَرْحَبًا", "مَرْحَبًا بك").isEmpty())
    }
}
