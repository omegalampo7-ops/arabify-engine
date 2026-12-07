package com.omega.arabify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ArabicTypographyJoinsTest {

    @Test
    fun letterSpacingOnArabicIsAVerdict() {
        assertEquals(
            "letter_spacing_breaks_arabic_joins",
            ArabicTypographyLimits.letterSpacingVerdict("مرحبا", 0.5),
        )
        assertNull(ArabicTypographyLimits.letterSpacingVerdict("مرحبا", 0.0))
        // The app's own UI labels are Latin and keep their tracking.
        assertNull(ArabicTypographyLimits.letterSpacingVerdict("ARABIFY", 3.0))
    }

    @Test
    fun automaticHyphenationOnArabicIsAVerdict() {
        assertEquals(
            "hyphenation_breaks_arabic_joins",
            ArabicTypographyLimits.hyphenationVerdict("المكتبة", hyphensAuto = true),
        )
        assertNull(ArabicTypographyLimits.hyphenationVerdict("المكتبة", hyphensAuto = false))
    }
}
