package com.omega.arabify

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ArabicFontTextCoverageTest {

    private fun amiri() = File("src/main/assets/fonts/Amiri-Regular.ttf").readBytes()
    private fun vazirmatn() = File("../renpy/fonts/Vazirmatn-RD-UI-Light.ttf").readBytes()

    private val salawat = "محمد \uFDFA"

    @Test
    fun theLigatureInTheTextIsTheThingThatIsChecked() {
        val assessment = ArabicFontTextCoverage.assess(vazirmatn(), listOf(salawat))!!

        assertTrue("FDFA is a ligature by name", ArabicFontTextCoverage.isArabicLigature(0xFDFA))
        assertEquals(setOf(0xFDFA), assessment.ligaturesInText)
        assertEquals(setOf(0xFDFA), assessment.missingLigatures)
        assertEquals(false, assessment.ok)
    }

    @Test
    fun theSameTextIsCleanInAFontThatMapsIt() {
        val assessment = ArabicFontTextCoverage.assess(amiri(), listOf(salawat))!!

        assertEquals(setOf(0xFDFA), assessment.ligaturesInText)
        assertTrue(assessment.missingLigatures.isEmpty())
        assertTrue(assessment.ok)
    }

    @Test
    fun aMissingLigatureIsItsOwnFindingAndTheRestAreGlyphFindings() {
        val findings = ArabicFontTextCoverage.findings(vazirmatn(), listOf(salawat, "\uFDFD"))

        assertEquals(listOf("arabic_ligature_missing_from_font"), findings.map { it.check })
        assertTrue(findings.single().detail.contains("U+FDFA"))
        assertTrue(findings.single().detail.contains("U+FDFD"))
        assertTrue(findings.single().severity == ArabicIntegrityGate.Severity.REJECT)
    }

    @Test
    fun lettersAndFormattingAreTreatedDifferently() {
        val required = ArabicFontTextCoverage.requiredCodePoints(listOf("ا\u200F ب"))

        assertEquals(setOf(0x0627, 0x0628), required)
    }

    @Test
    fun theCoverageSetIsTheWholeCmapNotJustTheArabicCensus() {
        val covered = ArabicFontAnalyzer.coveredCodePoints(amiri())

        assertTrue("Latin A", covered.contains(0x41))
        assertTrue("space", covered.contains(0x20))
        assertTrue("FDFA", covered.contains(0xFDFA))
    }

    @Test
    fun aFontThatCannotBeReadGetsNoVerdict() {
        assertNull(ArabicFontTextCoverage.assess(byteArrayOf(1, 2, 3, 4), listOf(salawat)))
        assertTrue(ArabicFontTextCoverage.findings(byteArrayOf(1, 2, 3, 4), listOf(salawat)).isEmpty())
    }
}
