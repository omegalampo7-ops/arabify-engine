package com.omega.arabify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ArabicRegisterConsistencyTest {

    @Test
    fun anAllMsaFilePasses() {
        val entries = listOf(
            ArabicRegisterConsistency.Entry("ui.a", "ابدأ اللعبة"),
            ArabicRegisterConsistency.Entry("ui.b", "اختر المستوى"),
        )

        assertTrue(ArabicRegisterConsistency.checkFile(entries).isEmpty())
    }

    @Test
    fun anAllDialectFileIsConsistentAndPasses() {
        val entries = listOf(
            ArabicRegisterConsistency.Entry("ui.a", "يلا ابدأ"),
            ArabicRegisterConsistency.Entry("ui.b", "اختار المستوى كده"),
        )

        assertTrue(ArabicRegisterConsistency.checkFile(entries).isEmpty())
    }

    @Test
    fun mixingRegistersInOneFileIsReported() {
        val entries = listOf(
            ArabicRegisterConsistency.Entry("ui.a", "ابدأ اللعبة"),
            ArabicRegisterConsistency.Entry("ui.b", "يلا ابدأ بقى"),
        )

        assertEquals(listOf("B14_mixed_register_in_file"), ArabicRegisterConsistency.checkFile(entries).map { it.code })
    }

    @Test
    fun oneSpeakerSwitchingRegisterIsReported() {
        val entries = listOf(
            ArabicRegisterConsistency.Entry("dlg.a", "مرحباً بك", "guard"),
            ArabicRegisterConsistency.Entry("dlg.b", "إيه اللي عايزه", "guard"),
        )

        val findings = ArabicRegisterConsistency.checkFile(entries)

        assertTrue(findings.any { it.code == "B14_mixed_register_for_speaker" && it.detail.contains("guard") })
    }
}
