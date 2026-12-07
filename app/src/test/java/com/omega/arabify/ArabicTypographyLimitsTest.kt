package com.omega.arabify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ArabicTypographyLimitsTest {

    @Test
    fun arabicNeedsMoreLineHeightThanLatin() {
        assertEquals(1.75, ArabicTypographyLimits.requiredLineHeight(false), 0.0)
        assertEquals(1.9, ArabicTypographyLimits.requiredLineHeight(true), 0.0)
    }

    @Test
    fun fourteenIsBelowTheFloorAndClipsMarks() {
        assertEquals("line_height_clips_marks", ArabicTypographyLimits.lineHeightVerdict(1.4, false))
        assertEquals("line_height_below_arabic_requirement", ArabicTypographyLimits.lineHeightVerdict(1.6, false))
        assertNull(ArabicTypographyLimits.lineHeightVerdict(1.8, false))
    }

    @Test
    fun subtitlesUseTheStricterPublishedNumberInOnePlace() {
        assertEquals(40, ArabicTypographyLimits.SUBTITLE_CHARS_PER_LINE)
        assertEquals(ArabicTypographyLimits.SUBTITLE_CHARS_PER_LINE, ArabicSubtitleGate.MAX_CHARS_PER_LINE)
        assertEquals(2, ArabicSubtitleGate.MAX_LINES_PER_CUE)
    }
}
