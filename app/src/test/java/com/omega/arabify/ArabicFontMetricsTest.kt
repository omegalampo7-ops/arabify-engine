package com.omega.arabify

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ArabicFontMetricsTest {

    private fun font(path: String) = File(path).readBytes()

    private fun amiri() = ArabicFontMetrics.read(font("src/main/assets/fonts/Amiri-Regular.ttf"))!!
    private fun vazirmatn() = ArabicFontMetrics.read(font("../renpy/fonts/Vazirmatn-RD-UI-Light.ttf"))!!

    @Test
    fun amiriMetricsAreReadFromTheFont() {
        val metrics = amiri()

        assertEquals("unitsPerEm", 1000, metrics.unitsPerEm)
        assertEquals("winAscent", 1850, metrics.winAscent)
        assertEquals("winDescent", 910, metrics.winDescent)
    }

    @Test
    fun theTwoBasesAreTheFontsTwoDifferentAnswers() {
        val amiri = amiri()
        assertEquals(2.76, amiri.clippingLineHeight, 0.0001)
        assertEquals(1.758, amiri.typographicLineHeight, 0.0001)

        val vazirmatn = vazirmatn()
        assertEquals(1.4258, vazirmatn.clippingLineHeight, 0.0001)
        assertEquals(1.5625, vazirmatn.typographicLineHeight, 0.0001)

        // They disagree in both directions, which is why the basis is an argument and not a constant.
        assertTrue(amiri.clippingLineHeight > amiri.typographicLineHeight)
        assertTrue(vazirmatn.typographicLineHeight > vazirmatn.clippingLineHeight)
    }

    @Test
    fun theRequiredLineHeightNeverDropsBelowTheArabicFloor() {
        val floor = ArabicTypographyLimits.requiredLineHeight(heavyTashkeel = false)

        for (bytes in listOf(font("src/main/assets/fonts/Amiri-Regular.ttf"), font("../renpy/fonts/Vazirmatn-RD-UI-Light.ttf"))) {
            for (basis in ArabicFontMetrics.Basis.values()) {
                val required = ArabicFontMetrics.requiredLineHeight(bytes, basis = basis)
                assertNotNull(required)
                assertTrue("$basis", required!! >= floor)
            }
        }
    }

    @Test
    fun heavyTashkeelFloorStillAppliesUnderAFontsMetrics() {
        val heavy = ArabicTypographyLimits.requiredLineHeight(heavyTashkeel = true)
        val required = ArabicFontMetrics.requiredLineHeight(
            font("../renpy/fonts/Vazirmatn-RD-UI-Light.ttf"),
            heavyTashkeel = true,
            basis = ArabicFontMetrics.Basis.TYPOGRAPHIC,
        )!!

        assertTrue(required >= heavy)
    }

    @Test
    fun theGoverningSampleIsAlefWithHamza() {
        assertEquals("\u0623", ArabicFontMetrics.GOVERNING_SAMPLE)
        assertTrue(ArabicFontMetrics.GOVERNING_SAMPLE != "\u0627")
    }

    @Test
    fun aFileThatIsNotAFontReturnsNull() {
        assertEquals(null, ArabicFontMetrics.requiredLineHeight(byteArrayOf(1, 2, 3, 4)))
        assertEquals(null, ArabicFontMetrics.read(byteArrayOf(1, 2, 3, 4)))
    }
}
