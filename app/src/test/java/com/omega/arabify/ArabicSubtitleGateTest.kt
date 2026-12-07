package com.omega.arabify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ArabicSubtitleGateTest {

    @Test
    fun aCleanCuePasses() {
        assertTrue(ArabicSubtitleGate.checkCue("اللاعب جاهز للبدء\nاضغط للاستمرار").isEmpty())
    }

    @Test
    fun aLongLineReportsItsMeasuredLength() {
        val line = "ا".repeat(43)
        val problems = ArabicSubtitleGate.checkLine(line)

        assertEquals(listOf("C13_line_too_long"), problems.map { it.code })
        assertTrue(problems.first().detail.contains("43"))
    }

    @Test
    fun threeLinesIsOneTooMany() {
        val cue = "سطر\nسطر\nسطر"

        assertEquals(listOf("C13_too_many_lines"), ArabicSubtitleGate.checkCue(cue).map { it.code })
    }

    @Test
    fun threeDotsBecomeTheEllipsisCharacter() {
        assertEquals(listOf("C13_three_dots"), ArabicSubtitleGate.checkLine("انتظر...").map { it.code })
        assertTrue(ArabicSubtitleGate.checkLine("انتظر…").isEmpty())
    }

    @Test
    fun aDashAtTheEndOfACueIsReported() {
        val problems = ArabicSubtitleGate.checkSequence(listOf("قلت لك إن-", "لا شيء"))

        assertTrue(problems.any { it.code == "C13_dash_across_cues" })
    }

    @Test
    fun anEllipsisBetweenCuesIsReported() {
        val problems = ArabicSubtitleGate.checkSequence(listOf("ثم ذهب…", "إلى البيت"))

        assertTrue(problems.any { it.code == "C13_ellipsis_across_cues" })
    }

    @Test
    fun aFinalCueMayEndWithAnEllipsis() {
        val problems = ArabicSubtitleGate.checkSequence(listOf("ثم ذهب…"))

        assertTrue(problems.none { it.code == "C13_ellipsis_across_cues" })
    }
}
