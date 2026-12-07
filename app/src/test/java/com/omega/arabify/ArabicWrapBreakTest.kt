package com.omega.arabify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ArabicWrapBreakTest {

    @Test
    fun aBreakInsideAWordIsReportedWithTheWord() {
        val splits = ArabicWrapBreak.splits(listOf("ذهبت إلى المكت", "بة"))

        assertEquals(1, splits.size)
        assertEquals("المكتبة", splits.single().word)
        assertEquals(0, splits.single().lineIndex)
    }

    @Test
    fun aBreakAtASpaceIsNotAWordBreak() {
        assertTrue(ArabicWrapBreak.splits(listOf("ذهبت إلى ", "المكتبة")).isEmpty())
        assertTrue(ArabicWrapBreak.splits(listOf("ذهبت إلى", "المكتبة")).isNotEmpty())
    }

    @Test
    fun latinLinesAndEmptyLinesAreIgnored() {
        assertTrue(ArabicWrapBreak.splits(listOf("hello", "world")).isEmpty())
        assertTrue(ArabicWrapBreak.splits(listOf("", "")).isEmpty())
        assertTrue(ArabicWrapBreak.splits(listOf("مرحبا", "world")).isEmpty())
    }

    @Test
    fun theFindingNamesTheFailureThePlayerSees() {
        val findings = ArabicWrapBreak.findings(listOf("ذهبت إلى المكت", "بة"))

        assertEquals(listOf("word_split_at_wrap"), findings.map { it.check })
        assertTrue(findings.single().detail.contains("المكتبة"))
        assertTrue(findings.single().severity == ArabicIntegrityGate.Severity.REJECT)
    }
}
