package com.omega.arabify

import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * One reviewed entry answers to its singular and its plural. The plural English is derived from the spelling and
 * the plural Arabic is the entry's own, so a reviewer signs off one line instead of two, and a plural the game
 * writes that nobody listed still hits the term.
 */
class GameGlossaryPluralTest {

    private fun reviewed(
        en: String,
        ar: String,
        arDef: String,
        arPlural: String? = null,
        arPluralDef: String? = null,
        plural: String? = null,
        pos: PartOfSpeech = PartOfSpeech.NOUN,
    ) = GlossaryTerm(
        en = en, ar = ar, arDef = arDef, pos = pos, plural = plural,
        arPlural = arPlural, arPluralDef = arPluralDef,
        reviewed = true,
        definition = "test entry",
        context = "written by this test to exercise the plural derivation",
        source = "GameGlossaryPluralTest",
    )

    private val core = reviewed("core", "نواة", "النواة", arPlural = "نوى", arPluralDef = "النوى")

    private fun glossary(vararg terms: GlossaryTerm, nativeReviewed: Boolean = true) =
        GameGlossary("test", nativeReviewed, terms.toList(), emptyMap())

    private fun restoreAfterProtection(g: GameGlossary, english: String): String {
        val p = g.protectTerms(english) ?: return english
        // Stand in for the engine: hand back its own text untouched, so what comes out is the glossary Arabic.
        return g.restoreTerms(p.text, p).first
    }

    @Test
    fun aReviewedEntrySubstitutesThePluralArabicInsideASentence() {
        val out = restoreAfterProtection(glossary(core), "Collect 5 cores from the field")
        assertTrue("expected the plural Arabic, got: $out", out.contains("نوى"))
        assertTrue("the singular must not stand in for the plural: $out", !out.contains("نواة"))
    }

    @Test
    fun thePluralAfterTheTakesTheDefiniteForm() {
        val out = restoreAfterProtection(glossary(core), "The cores are full")
        assertTrue("expected the definite plural, got: $out", out.contains("النوى"))
    }

    @Test
    fun theSingularStillTakesTheSingular() {
        val out = restoreAfterProtection(glossary(core), "The core is full")
        assertTrue("expected the definite singular, got: $out", out.contains("النواة"))
        assertTrue("the plural must not appear for a singular: $out", !out.contains("النوى"))
    }

    @Test
    fun anEntryWrittenForThePluralOwnsThatForm() {
        val explicit = reviewed("cores", "كتل", "الكتل")
        val g = glossary(core, explicit)
        val out = restoreAfterProtection(g, "5 cores")
        assertTrue("the explicit entry must win: $out", out.contains("كتل"))
        assertTrue("the derived plural must not win: $out", !out.contains("نوى"))
    }

    @Test
    fun aVerbDoesNotDeriveAPlural() {
        val verb = reviewed("power", "يشغّل", "يشغّل", arPlural = "قوى", pos = PartOfSpeech.VERB)
        assertNull("a verb must not answer to a derived plural", glossary(verb).protectTerms("It powers the grid"))
    }

    @Test
    fun aDraftEntrySubstitutesNothing() {
        val draft = core.copy(reviewed = false)
        assertNull("a draft may not rewrite translation", glossary(draft).protectTerms("Collect 5 cores"))
    }

    @Test
    fun anIrregularPluralIsDeclaredNotGuessed() {
        val mouse = reviewed("mouse", "فأرة", "الفأرة", arPlural = "فئران", arPluralDef = "الفئران", plural = "mice")
        val out = restoreAfterProtection(glossary(mouse), "3 mice")
        assertTrue("expected the irregular plural to match: $out", out.contains("فئران"))
    }

    @Test
    fun theMindustryListAnswersTheSameFormsAfterTheConversion() {
        // The pairs ("core"/"cores", "enemy"/"enemies") are now one entry each; the same English must resolve to the
        // same Arabic, so the conversion changed the review list and nothing else.
        val g = MindustryGlossary.instance.reviewedCopy()
        val plural = restoreAfterProtection(g, "The cores are full")
        assertTrue("cores must still read النوى: $plural", plural.contains("النوى"))
        val enemies = restoreAfterProtection(g, "10 enemies")
        assertTrue("enemies must still read أعداء: $enemies", enemies.contains("أعداء"))
        val singular = restoreAfterProtection(g, "The core is full")
        assertTrue("core must still read النواة: $singular", singular.contains("النواة"))
    }

    @Test
    fun aTermInsideASentenceIsProtectedBeforeTheEngineSeesIt() {
        val p = glossary(core).protectTerms("Collect 5 cores")
        assertTrue("the term must leave as a marker: ${p?.text}", p?.text?.contains("__ARABIFY_TERM_0__") == true)
    }
}
