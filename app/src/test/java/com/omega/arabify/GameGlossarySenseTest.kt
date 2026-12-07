package com.omega.arabify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * One English spelling can carry more than one sense: the game's "power" is the electricity a label shows and the
 * force a line of lore talks about, and one Arabic word cannot be both. A sense names the kinds of string it was
 * written for, the context tagger says which kind this string is, and a sense that matches nothing substitutes
 * nothing rather than shipping the wrong one.
 */
class GameGlossarySenseTest {

    private fun reviewed(
        en: String,
        ar: String,
        arDef: String,
        vararg contexts: StringContext,
        arPlural: String? = null,
        arPluralDef: String? = null,
        plural: String? = null,
        pos: PartOfSpeech = PartOfSpeech.NOUN,
    ) = GlossaryTerm(
        en = en, ar = ar, arDef = arDef, pos = pos, plural = plural,
        arPlural = arPlural, arPluralDef = arPluralDef,
        reviewed = true,
        definition = "test entry",
        context = "written by this test to exercise sense selection",
        source = "GameGlossarySenseTest",
        contexts = contexts.toSet(),
    )

    private val powerLabel = reviewed("power", "طاقة", "الطاقة", StringContext.UI_LABEL)
    private val powerLore = reviewed("power", "قوة", "القوة", StringContext.LORE)
    private val powerGeneral = reviewed("power", "استطاعة", "الاستطاعة")

    private fun glossary(vararg terms: GlossaryTerm, nativeReviewed: Boolean = true) =
        GameGlossary("test", nativeReviewed, terms.toList(), emptyMap())

    private fun restoreAfterProtection(g: GameGlossary, english: String, context: StringContext?): String? {
        val p = g.protectTerms(english, context = context) ?: return null
        // Stand in for the engine: hand back its own text untouched, so what comes out is the glossary Arabic.
        return g.restoreTerms(p.text, p).first
    }

    @Test
    fun theContextPicksWhichSenseAnswersAWholeString() {
        val g = glossary(powerLabel, powerLore)
        assertEquals("طاقة", g.exact("power", StringContext.UI_LABEL))
        assertEquals("قوة", g.exact("power", StringContext.LORE))
    }

    @Test
    fun theContextPicksTheSenseInsideASentenceToo() {
        val g = glossary(powerLabel, powerLore)
        val label = restoreAfterProtection(g, "Check the power here", StringContext.UI_LABEL)
        val lore = restoreAfterProtection(g, "Check the power here", StringContext.LORE)
        assertTrue("expected the label sense, got: $label", label!!.contains("طاقة"))
        assertTrue("expected the lore sense, got: $lore", lore!!.contains("قوة"))
    }

    @Test
    fun aGeneralEntryAnswersWhenNoSenseWasWrittenForThisContext() {
        val g = glossary(powerLabel, powerGeneral)
        assertEquals("استطاعة", g.exact("power", StringContext.SENTENCE))
        val out = restoreAfterProtection(g, "Check the power here", StringContext.SENTENCE)
        assertTrue("expected the general sense, got: $out", out!!.contains("استطاعة"))
    }

    @Test
    fun aSenseOnlySpellingSubstitutesNothingInAContextNobodyWroteFor() {
        val g = glossary(powerLabel, powerLore)
        assertNull("a sentence must not borrow the label's sense", g.exact("power", StringContext.SENTENCE))
        assertNull("a sentence must not borrow a sense at all", g.protectTerms("Check the power here", context = StringContext.SENTENCE))
    }

    @Test
    fun thePluralOfOneSenseDoesNotLeakIntoAnother() {
        val unitLabel = reviewed("unit", "وحدة", "الوحدة", StringContext.UI_LABEL, arPlural = "وحدات", arPluralDef = "الوحدات")
        val unitGeneral = reviewed("unit", "عنصر", "العنصر", arPlural = "عناصر", arPluralDef = "العناصر")
        val g = glossary(unitLabel, unitGeneral)
        val inLabel = restoreAfterProtection(g, "The units are ready", StringContext.UI_LABEL)
        val elsewhere = restoreAfterProtection(g, "The units are ready", StringContext.SENTENCE)
        assertTrue("expected the label plural, got: $inLabel", inLabel!!.contains("الوحدات"))
        assertTrue("expected the general plural to stand, got: $elsewhere", elsewhere!!.contains("العناصر"))
        assertTrue("the label plural must not leak: $elsewhere", !elsewhere.contains("الوحدات"))
    }

    @Test
    fun aDraftSenseStillMayNotRewriteTranslation() {
        val draft = powerLabel.copy(reviewed = false)
        assertNull(glossary(draft).exact("power", StringContext.UI_LABEL))
        assertNull(glossary(draft).protectTerms("Check the power here", context = StringContext.UI_LABEL))
    }

    @Test
    fun oneGeneralEntryBehavesExactlyAsBefore() {
        val g = glossary(powerGeneral)
        for (c in StringContext.values()) assertEquals("استطاعة", g.exact("power", c))
        for (c in StringContext.values()) {
            val out = restoreAfterProtection(g, "Check the power here", c)
            assertTrue("expected the only entry in $c, got: $out", out!!.contains("استطاعة"))
        }
    }
}
