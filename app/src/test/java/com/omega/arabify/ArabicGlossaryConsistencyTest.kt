package com.omega.arabify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ArabicGlossaryConsistencyTest {

    private val shield = ArabicGlossaryConsistency.Term("shield", "درع", setOf("ترس"))

    @Test
    fun oneFormEverywherePasses() {
        val entries = listOf(
            ArabicGlossaryConsistency.Entry("ui.a", "Take the shield", "خذ الدرع"),
            ArabicGlossaryConsistency.Entry("ui.b", "Your shield broke", "انكسر درعك"),
        )

        assertTrue(ArabicGlossaryConsistency.checkFile(entries, listOf(shield)).isEmpty())
    }

    @Test
    fun anAllowedFormIsNotAnError() {
        val entries = listOf(
            ArabicGlossaryConsistency.Entry("ui.a", "Take the shield", "خذ الترس"),
        )

        assertTrue(ArabicGlossaryConsistency.checkFile(entries, listOf(shield)).isEmpty())
    }

    @Test
    fun aFormTheGlossaryDoesNotListIsReported() {
        val entries = listOf(
            ArabicGlossaryConsistency.Entry("ui.a", "Take the shield", "خذ الحماية"),
        )

        assertEquals(
            listOf("A19_term_form_not_allowed"),
            ArabicGlossaryConsistency.checkFile(entries, listOf(shield)).map { it.code },
        )
    }

    @Test
    fun mixingTwoAllowedFormsInOneFileIsReportedOnTheFile() {
        val entries = listOf(
            ArabicGlossaryConsistency.Entry("ui.a", "Take the shield", "خذ الدرع"),
            ArabicGlossaryConsistency.Entry("ui.b", "Your shield broke", "انكسر الترس"),
        )

        val findings = ArabicGlossaryConsistency.checkFile(entries, listOf(shield))

        assertEquals(listOf("A20_term_inconsistent"), findings.map { it.code })
        assertTrue(findings.first().detail.contains("ui.a"))
        assertTrue(findings.first().detail.contains("ui.b"))
    }
}
