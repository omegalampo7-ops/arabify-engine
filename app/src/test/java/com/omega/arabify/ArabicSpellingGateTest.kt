package com.omega.arabify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ArabicSpellingGateTest {

    @Test
    fun aWrongHamzaIsReportedWithTheRightForm() {
        val finding = ArabicSpellingGate.check("تم إستخدام الحساب").first()

        assertEquals("spelling_hamza", finding.code)
        assertEquals("إستخدام", finding.wrong)
        assertEquals("استخدام", finding.right)
    }

    @Test
    fun aFinalYaWhereAlefMaqsuraBelongsIsReported() {
        assertTrue(ArabicSpellingGate.check("اذهب الي البيت").any { it.code == "spelling_alef_maqsura" })
    }

    @Test
    fun aHaWhereTaMarbutaBelongsIsReported() {
        assertTrue(ArabicSpellingGate.check("افتح الصفحه").any { it.code == "spelling_ta_marbuta" })
    }

    @Test
    fun correctSpellingIsSilent() {
        assertTrue(ArabicSpellingGate.check("تم استخدام الحساب واذهب إلى البيت وافتح الصفحة").isEmpty())
    }

    @Test
    fun aWordInsideAnotherWordIsNotMatched() {
        assertTrue(ArabicSpellingGate.check("المعنيون بالامر").isEmpty())
    }
}
