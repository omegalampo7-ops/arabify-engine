package com.omega.arabify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.Test

class ArabicIntegrityGateTest {

    // These tests assert the exact text a pipeline produces, so the default FSI/PDI isolation is off for
    // them; PlaceholderIsolationTest covers the default itself.
    @Before
    fun isolationOffForExactTextAssertions() { PlaceholderIsolation.enabled = false }

    @After
    fun isolationBackOn() { PlaceholderIsolation.enabled = true }
    private val fsi = "\u2068"
    private val pdi = "\u2069"

    @Test
    fun `plain arabic text has nothing to report`() {
        assertTrue(ArabicIntegrityGate.findings("ابدأ اللعبة الآن").isEmpty())
    }

    @Test
    fun `an isolate that never closes is rejected`() {
        val findings = ArabicIntegrityGate.bidiFindings("لديك $fsi 3 عملات")

        assertEquals(listOf("bidi_unbalanced_isolate"), findings.map { it.check })
        assertEquals(ArabicIntegrityGate.Severity.REJECT, findings.single().severity)
    }

    @Test
    fun `an orphan close is rejected`() {
        val findings = ArabicIntegrityGate.bidiFindings("لديك 3 عملات$pdi")

        assertEquals(listOf("bidi_orphan_close"), findings.map { it.check })
    }

    @Test
    fun `a balanced pair passes`() {
        assertTrue(ArabicIntegrityGate.bidiFindings("لديك ${fsi}3$pdi عملات").isEmpty())
    }

    @Test
    fun `the deprecated embeddings are rejected because they leak`() {
        val findings = ArabicIntegrityGate.bidiFindings("لديك \u202B3 عملات\u202C")

        assertEquals(listOf("bidi_embedding_used"), findings.map { it.check })
    }

    @Test
    fun `text stored in presentation forms was shaped by hand`() {
        // U+FEFB is the isolated form of lam-alef: a renderer that shapes properly never needs it stored.
        val findings = ArabicIntegrityGate.reversalFindings("لا \uFEFB")

        assertEquals(listOf("pre_shaped_forms"), findings.map { it.check })
        assertEquals(ArabicIntegrityGate.Severity.REJECT, findings.single().severity)
    }

    @Test
    fun `sentence-final punctuation at the start is flagged as a suspected reversal`() {
        val findings = ArabicIntegrityGate.reversalFindings("؟هل تريد الخروج")

        assertEquals(listOf("suspected_reversal"), findings.map { it.check })
        assertEquals(ArabicIntegrityGate.Severity.FLAG, findings.single().severity)
    }

    @Test
    fun `a value inside arabic text is wrapped once and only once`() {
        val once = ArabicIntegrityGate.isolateEmbeddedRuns("لديك 3 عملات من John")

        assertEquals("لديك ${fsi}3$pdi عملات من ${fsi}John$pdi", once)
        assertEquals(once, ArabicIntegrityGate.isolateEmbeddedRuns(once))
    }

    @Test
    fun `latin text on its own is not touched`() {
        assertEquals("You have 3 coins", ArabicIntegrityGate.isolateEmbeddedRuns("You have 3 coins"))
    }

    @Test
    fun `restoring a placeholder into arabic wraps the value`() {
        val protected = PlaceholderProtector.protect("You have %d coins")
        val translated = protected.text.replace("You have", "لديك").replace("coins", "عملات")

        val restored = PlaceholderProtector.restore(translated, protected, isolateInArabic = true)

        assertTrue(restored, restored.contains("${fsi}%d$pdi"))
    }

    @Test
    fun `restoring without isolation keeps the plain text`() {
        val protected = PlaceholderProtector.protect("You have %d coins")
        val translated = protected.text.replace("You have", "لديك").replace("coins", "عملات")

        val restored = PlaceholderProtector.restore(translated, protected)

        assertTrue(restored, restored.contains("%d") && !restored.contains(fsi))
    }

    @Test
    fun `a character the font cannot draw is rejected with its codepoint`() {
        val covered = setOf(0x0627, 0x0621)   // alef and hamza only

        val findings = ArabicIntegrityGate.glyphFindings("ماء", covered)

        assertEquals(listOf("glyph_missing"), findings.map { it.check })
        assertEquals("U+0645", findings.single().detail)
    }

    @Test
    fun `formatting characters are not glyphs`() {
        val covered = setOf(0x0627)

        assertTrue(ArabicIntegrityGate.glyphFindings("ا${fsi} $pdi", covered).isEmpty())
    }

    @Test
    fun `a string the font covers passes`() {
        assertTrue(ArabicIntegrityGate.glyphFindings("اب", setOf(0x0627, 0x0628)).isEmpty())
    }
}
