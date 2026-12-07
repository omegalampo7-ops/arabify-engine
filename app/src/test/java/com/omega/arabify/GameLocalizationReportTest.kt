package com.omega.arabify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class GameLocalizationReportTest {

    @Test
    fun theBlockCarriesTheKeysTheWorkflowScriptsParse() {
        val text = GameLocalizationReport.standard(
            GameLocalizationReport.Counts(
                gamePackage = "com.unciv.app",
                translationMode = "real",
                slotEntry = "assets/jsons/translations/العربية.properties",
                translatedStrings = 2849,
                skippedStrings = 102,
                skipReasons = mapOf("translator_error" to 100, "blank_source" to 2),
                repairedStrings = 573,
                repairReasons = mapOf("marker_recovered" to 573),
                fontReplaced = "true",
                fontReason = "merged",
                qualitySummary = "flagged=26",
                signatureVerified = true,
            )
        )

        println("REPORT-LINE ${text.replace("\n", " ")}")
        File("build/licence-lines.txt").appendText("REPORT-LINE ${text.replace("\n", " ")}\n", Charsets.UTF_8)
        assertTrue(text.contains("translatedStrings=2849\n"))
        assertTrue(text.contains("skippedStrings=102\n"))
        assertTrue(text.contains("skipReasons=translator_error:100, blank_source:2\n"))
        assertTrue(text.contains("repairedStrings=573\n"))
        assertTrue(text.contains("repairReasons=marker_recovered:573\n"))
        assertTrue(text.contains("qualitySummary=flagged=26\n"))
        assertTrue(text.contains("signatureVerified=true\n"))
    }

    @Test
    fun anUnknownFieldIsOmittedRatherThanPrintedBlank() {
        val text = GameLocalizationReport.standard(
            GameLocalizationReport.Counts(gamePackage = "com.example", translatedStrings = 1, skippedStrings = 0)
        )

        assertEquals("gamePackage=com.example\ntranslatedStrings=1\nskippedStrings=0\nskipReasons=\nrepairReasons=\n", text)
    }

    @Test
    fun aSectionKeepsItsHeaderWhenItHasNoLines() {
        assertEquals("flagSamplesLeftover:\n\n", GameLocalizationReport.section("flagSamplesLeftover", emptyList()))
        assertEquals("x:\na\nb\n", GameLocalizationReport.section("x", listOf("a", "b")))
    }
}
