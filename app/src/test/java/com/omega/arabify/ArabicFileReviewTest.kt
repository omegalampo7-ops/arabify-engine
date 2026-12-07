package com.omega.arabify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ArabicFileReviewTest {

    private fun log(line: String) {
        println(line)
        File("build/licence-lines.txt").appendText("$line\n", Charsets.UTF_8)
    }

    @Test
    fun aTermRenderedTwoWaysInOneFileIsReported() {
        val entries = listOf(
            ArabicFileReview.Entry("ui.a", "Take the shield", "خذ الدرع"),
            ArabicFileReview.Entry("ui.b", "Your shield broke", "انكسر الترس"),
        )
        val findings = ArabicFileReview.findings(entries, listOf(ArabicGlossaryConsistency.Term("shield", "درع")))

        log("FILE-REVIEW-LINE ${findings.joinToString(" | ")}")
        assertTrue(findings.any { it.startsWith("A19") || it.contains("shield") })
    }

    @Test
    fun aFileThatMixesMsaAndDialectIsReported() {
        val entries = listOf(
            ArabicFileReview.Entry("ui.a", "Start", "ابدأ"),
            ArabicFileReview.Entry("ui.b", "Start now", "يلا ابدأ"),
        )
        val findings = ArabicFileReview.findings(entries)

        log("FILE-REVIEW-LINE register=${findings.joinToString(" | ")}")
        assertTrue(findings.any { it.startsWith("B14") })
    }

    @Test
    fun aCleanFileProducesNoFindingsAndAnEmptyFileProducesNothing() {
        val clean = listOf(
            ArabicFileReview.Entry("ui.a", "Take the shield", "خذ الدرع"),
            ArabicFileReview.Entry("ui.b", "Your shield broke", "انكسر درعك"),
        )

        assertEquals(emptyList<String>(), ArabicFileReview.findings(clean, listOf(ArabicGlossaryConsistency.Term("shield", "درع"))))
        assertEquals(emptyList<String>(), ArabicFileReview.findings(emptyList()))
    }

    @Test
    fun onlyReviewedGlossaryTermsBecomeChecks() {
        val draft = MindustryGlossary.instance
        val reviewed = draft.reviewedCopy()

        assertEquals(emptyList<ArabicGlossaryConsistency.Term>(), ArabicFileReview.reviewedTerms(draft))
        assertTrue(ArabicFileReview.reviewedTerms(reviewed).isNotEmpty())
    }
}
