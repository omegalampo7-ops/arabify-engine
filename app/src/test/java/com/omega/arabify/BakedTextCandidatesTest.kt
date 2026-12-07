package com.omega.arabify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BakedTextCandidatesTest {

    @Test
    fun imagesAreCandidatesAndTextIsNot() {
        assertTrue(BakedTextCandidates.isImageAsset("res/drawable/logo.png"))
        assertTrue(BakedTextCandidates.isImageAsset("assets/ui/banner.webp"))
        assertFalse(BakedTextCandidates.isImageAsset("assets/ui/strings.json"))
        assertFalse(BakedTextCandidates.isImageAsset("classes.dex"))
    }

    @Test
    fun theReportCountsAndSamplesInsteadOfStayingSilent() {
        val report = BakedTextCandidates.report(
            listOf("res/drawable/logo.png", "res/drawable/menu.jpg", "assets/strings.txt"),
            sampleLimit = 1,
        )

        assertEquals(2, report.candidateCount)
        assertEquals(listOf("res/drawable/logo.png"), report.samples)
        assertTrue(report.summary.contains("human look"))
    }

    @Test
    fun anEmptyPackageSaysSo() {
        assertEquals("no image assets in this package", BakedTextCandidates.report(emptyList()).summary)
    }
}
