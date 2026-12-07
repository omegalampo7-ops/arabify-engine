package com.omega.arabify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ArabicPercentFormatTest {

    @Test
    fun aDetachedSignIsReported() {
        assertEquals(listOf("percent_sign_detached"), ArabicPercentFormat.check("الخصم 50 %").map { it.code })
    }

    @Test
    fun aLeadingSignIsAWarningNotAVerdict() {
        val findings = ArabicPercentFormat.check("%73.625 من اللاعبين")

        assertEquals(listOf("percent_sign_leading"), findings.map { it.code })
        assertTrue(findings.first().detail.contains("Chromium"))
    }

    @Test
    fun aFormattedUnitPasses() {
        assertTrue(ArabicPercentFormat.check("الخصم 50%").isEmpty())
        assertTrue(ArabicPercentFormat.isUnit("الخصم 50%"))
    }

    @Test
    fun aRatioFormatsAsOneIsolatedUnit() {
        assertEquals("\u206873.625%\u2069", ArabicPercentFormat.formatRatio(0.73625))
    }
}
