package com.omega.arabify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ArabicCoverageGateTest {

    @Test
    fun aLatinSentenceIsUntranslated() {
        assertTrue(ArabicCoverageGate.untranslated("The player has joined the match"))
    }

    @Test
    fun arabicTextIsNotUntranslated() {
        assertFalse(ArabicCoverageGate.untranslated("اللاعب انضم للمباراة"))
    }

    @Test
    fun aKeptBrandIsADecisionNotAMiss() {
        assertFalse(ArabicCoverageGate.untranslated("ARABIFY", keepLatin = setOf("ARABIFY")))
    }

    @Test
    fun flagsALatinRunInsideArabic() {
        assertEquals(listOf("level"), ArabicCoverageGate.latinRuns("افتح level الجديد"))
    }

    @Test
    fun whitelistedBrandsAndPlaceholdersPass() {
        assertTrue(ArabicCoverageGate.latinRuns("الفريق FIFA جاهز", keepLatin = setOf("FIFA")).isEmpty())
        assertTrue(ArabicCoverageGate.latinRuns("الاسم %1\$s جاهز").isEmpty())
        assertTrue(ArabicCoverageGate.latinRuns("الملف /sdcard/game.json جاهز").isEmpty())
    }

    @Test
    fun reportsMixedCoverage() {
        val coverage = ArabicCoverageGate.coverage("افتح level الجديد")

        assertEquals(ArabicCoverageGate.Verdict.MIXED, coverage.verdict)
        assertTrue(coverage.arabicLetters > coverage.latinLetters)
    }

    @Test
    fun cleanArabicIsArabic() {
        assertEquals(ArabicCoverageGate.Verdict.ARABIC, ArabicCoverageGate.coverage("اللاعب جاهز، ابدأ اللعبة").verdict)
    }
}
