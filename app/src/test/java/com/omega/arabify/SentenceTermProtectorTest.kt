package com.omega.arabify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The game's own name survives the engine inside a sentence. The 2026-12-06 tap-through run read
 * «مزيد من المعلومات حول دعم كسات الألغام» off the device: the reviewed entry answers a whole value, so a name
 * inside a sentence was still the engine's to mangle.
 */
class SentenceTermProtectorTest {

    private val names = mapOf("minesweeper" to "كانسة الألغام")

    @Test
    fun theNameIsSwappedForAMarkerAndPutBack() {
        val p = SentenceTermProtector.protect("More information about supporting Minesweeper.", names)!!
        assertFalse("the engine must not see the name: ${p.text}", p.text.contains("Minesweeper"))
        assertEquals(1, p.terms.size)
        assertEquals(
            "More information about supporting كانسة الألغام.",
            SentenceTermProtector.restore(p.text, p.terms),
        )
    }

    @Test
    fun aSentenceWithoutTheNameIsLeftAlone() {
        assertNull(SentenceTermProtector.protect("Start a new game.", names))
    }

    @Test
    fun aLongerWordIsNotTheName() {
        assertNull(SentenceTermProtector.protect("Two minesweepers on the board.", names))
    }

    @Test
    fun aMarkerTheEngineLowercasedOrPaddedStillComesBack() {
        val p = SentenceTermProtector.protect("Supporting Minesweeper", names)!!
        // What engines actually do: lowercase it, drop the underscores and pad it with spaces.
        val mangled = p.text.lowercase().replace("_", "").trim().let { " $it " }
        assertEquals(
            " supporting كانسة الألغام ",
            SentenceTermProtector.restore(mangled, p.terms),
        )
    }

    @Test
    fun aDestroyedMarkerIsReportedAsResidue() {
        val p = SentenceTermProtector.protect("Supporting Minesweeper", names)!!
        val destroyed = "دعم كانسا"
        assertTrue(SentenceTermProtector.hasResidue(p.text))
        assertFalse(SentenceTermProtector.hasResidue(destroyed))
        assertEquals(destroyed, SentenceTermProtector.restore(destroyed, p.terms))
    }

    @Test
    fun theGlossaryExposesTheGameNameForSentences() {
        assertEquals("كانسة الألغام", ArabicUiGlossary.sentenceTerms["minesweeper"])
        assertTrue(
            "a sentence term must also be a reviewed entry",
            ArabicUiGlossary.reviewedTerms.keys.containsAll(ArabicUiGlossary.sentenceTerms.keys),
        )
    }
}
