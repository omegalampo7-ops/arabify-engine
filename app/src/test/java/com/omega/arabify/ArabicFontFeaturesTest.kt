package com.omega.arabify

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

class ArabicFontFeaturesTest {

    private fun font(path: String) = File(path).readBytes()

    @Test
    fun amiriCarriesTheArabicShapingFeatures() {
        val assessment = ArabicFontFeatures.assess(font("src/main/assets/fonts/Amiri-Regular.ttf"))

        assertTrue("no arab script in GSUB/GPOS", assessment.hasArabicScript)
        assertTrue("missing GSUB: ${assessment.missingGsub}", assessment.missingGsub.isEmpty())
        assertTrue("missing GPOS: ${assessment.missingGpos}", assessment.missingGpos.isEmpty())
        // Measured, not assumed: Amiri registers no isol and no calt for arab, because its default
        // glyph is the isolated form and contextual alternates are optional.
        assertTrue(assessment.absentExpectedGsub.contains("isol"))
    }

    @Test
    fun vazirmatnCarriesTheArabicShapingFeatures() {
        val assessment = ArabicFontFeatures.assess(font("../renpy/fonts/Vazirmatn-RD-UI-Light.ttf"))

        assertTrue("no arab script in GSUB/GPOS", assessment.hasArabicScript)
        assertTrue("missing GSUB: ${assessment.missingGsub}", assessment.missingGsub.isEmpty())
        assertTrue("missing GPOS: ${assessment.missingGpos}", assessment.missingGpos.isEmpty())
    }
}
