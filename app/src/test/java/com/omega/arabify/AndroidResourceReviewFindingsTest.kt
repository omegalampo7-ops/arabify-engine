package com.omega.arabify

import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/**
 * Drives the ARSC path end to end and checks the file-level review findings reach the report.
 *
 * The point of this fixture: `ArabicFileReview` had unit tests and a compile-checked caller, which proves the check
 * works on a list it is handed, not that the path a real game takes ever hands it one. This builds the same
 * aapt2 fixture the plurals test uses, localizes it, and reads the findings off the returned report.
 */
class AndroidResourceReviewFindingsTest {

    @Before fun isolationOff() { PlaceholderIsolation.enabled = false }

    @After fun isolationOn() { PlaceholderIsolation.enabled = true }

    @Test
    fun aMixedRegisterFileReachesTheReportAsAFinding() {
        runBlocking {
            val fixture = ArscFixtureBuilder.build()
            val output = File.createTempFile("arabify-arsc-review", ".apk")

            // One line in dialect, the rest in MSA: exactly the mix B14 exists to catch.
            val mixed: suspend (String) -> String = { text ->
                when {
                    text == "Start Game" -> "يلا ابدأ اللعبة"
                    text.contains("coin") -> "عملات"
                    text == "Zorblax" -> "زوربلاكس"
                    text.endsWith("coins") -> text.removeSuffix("coins") + "عملات"
                    text.endsWith("coin") -> text.removeSuffix("coin") + "عملة"
                    else -> error("unexpected text: $text")
                }
            }

            val report = AndroidResourceLocalizer.transformEnglishStringsToUnsigned(fixture, output, mixed)

            println("ARSC-REVIEW-LINE ${report.reviewFindings}")
            File("build/licence-lines.txt").appendText("ARSC-REVIEW-LINE ${report.reviewFindings}\n", Charsets.UTF_8)
            assertTrue(
                "no register finding reached the report: ${report.reviewFindings}",
                report.reviewFindings.any { it.startsWith("B14_mixed_register_in_file") },
            )
        }
    }

    @Test
    fun aConsistentFileReachesTheReportWithNoFindings() {
        runBlocking {
            val fixture = ArscFixtureBuilder.build()
            val output = File.createTempFile("arabify-arsc-review-clean", ".apk")

            val consistent: suspend (String) -> String = { text ->
                when {
                    text == "Start Game" -> "ابدأ اللعبة"
                    text == "Zorblax" -> "زوربلاكس"
                    text.endsWith("coins") -> text.removeSuffix("coins") + "عملات"
                    text.endsWith("coin") -> text.removeSuffix("coin") + "عملة"
                    else -> error("unexpected text: $text")
                }
            }

            val report = AndroidResourceLocalizer.transformEnglishStringsToUnsigned(fixture, output, consistent)

            println("ARSC-REVIEW-LINE clean=${report.reviewFindings}")
            File("build/licence-lines.txt").appendText("ARSC-REVIEW-LINE clean=${report.reviewFindings}\n", Charsets.UTF_8)
            assertTrue("an MSA file was reported: ${report.reviewFindings}", report.reviewFindings.isEmpty())
        }
    }
}
