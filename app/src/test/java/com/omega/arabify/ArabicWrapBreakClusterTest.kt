package com.omega.arabify

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

class ArabicWrapBreakClusterTest {

    private fun log(line: String) {
        println(line)
        File("build/licence-lines.txt").appendText("$line\n", Charsets.UTF_8)
    }

    @Test
    fun aCutBeforeAMarkMovesBackToTheLetter() {
        // "بَ" is a base plus a fatha. Cutting between them leaves the fatha to attach to whatever follows.
        val text = "ب\u064Eت"
        val at = ArabicWrapBreak.safeBreak(text, 1)

        log("CLUSTER-LINE mark_cut=$at")
        assertEquals(0, at)
    }

    @Test
    fun aCutInsideAZwjSequenceMovesBack() {
        val text = "ب\u200Dب"
        val at = ArabicWrapBreak.safeBreak(text, 2)

        log("CLUSTER-LINE zwj_cut=$at")
        assertEquals(0, at)
    }

    @Test
    fun aCutBetweenASurrogatePairMovesBack() {
        val emoji = String(Character.toChars(0x1F600))
        val text = "ا$emoji"
        val at = ArabicWrapBreak.safeBreak(text, 2)

        log("CLUSTER-LINE surrogate_cut=$at")
        assertEquals(1, at)
    }

    @Test
    fun aPlainBoundaryIsLeftAlone() {
        val text = "بيت"
        assertEquals(2, ArabicWrapBreak.safeBreak(text, 2))
    }
}
