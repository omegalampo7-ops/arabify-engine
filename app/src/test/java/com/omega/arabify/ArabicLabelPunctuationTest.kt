package com.omega.arabify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ArabicLabelPunctuationTest {

    @Test
    fun aMenuLabelLosesItsFullStop() {
        val result = ArabicLabelPunctuation.stripTerminalStop("إعدادات.")

        assertEquals("إعدادات", result.text)
        assertTrue(result.removed)
    }

    @Test
    fun aHeadingWithATrailingCommaLosesIt() {
        assertEquals("المستويات", ArabicLabelPunctuation.stripTerminalStop("المستويات،").text)
    }

    @Test
    fun aSentenceKeepsItsStopWhenItIsNotALabel() {
        val text = "الباب مغلق"
        assertFalse(ArabicLabelPunctuation.stripTerminalStop(text).removed)
    }

    @Test
    fun anEllipsisIsContentNotAStop() {
        assertFalse(ArabicLabelPunctuation.stripTerminalStop("جار التحميل...").removed)
        assertFalse(ArabicLabelPunctuation.stripTerminalStop("جار التحميل…").removed)
    }
}
