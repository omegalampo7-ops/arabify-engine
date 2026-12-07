package com.omega.arabify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ArabicReviewGatesTest {

    private val ui = ArabicReviewGates.Context(textType = ArabicReviewGates.TextType.UI)

    private fun codes(source: String, translated: String, context: ArabicReviewGates.Context = ui) =
        ArabicReviewGates.review(source, translated, context).map { it.code }

    @Test
    fun dialogueAlwaysGetsAReviewFlag() {
        val context = ArabicReviewGates.Context(textType = ArabicReviewGates.TextType.DIALOGUE)

        assertTrue(codes("Hello there.", "أهلاً بك.", context).contains("C1_narrative_review"))
        assertTrue(codes("Continue", "متابعة").isEmpty())
    }

    @Test
    fun aMissingGlossaryTermIsReported() {
        val context = ui.copy(glossaryTerms = mapOf("shield" to "درع"))

        assertTrue(codes("Take the shield", "خذ الترس", context).contains("C2_glossary_term_missing"))
        assertTrue(codes("Take the shield", "خذ الدرع", context).isEmpty())
    }

    @Test
    fun masculineAddressIsFlagged() {
        assertTrue(codes("Press start", "اضغط ابدأ").contains("C4_gendered_address"))
        assertTrue(codes("Start", "البدء").isEmpty())
    }

    @Test
    fun aKeptLatinNameMustStayLatin() {
        val context = ui.copy(keepLatin = setOf("Arabify"))

        assertTrue(codes("Open Arabify", "افتح عربيفاي", context).contains("C5_named_entity_inconsistent"))
        assertTrue(codes("Open Arabify", "افتح Arabify", context).isEmpty())
    }

    @Test
    fun culturalRiskIsFlaggedNotRewritten() {
        assertTrue(codes("Buy a beer", "اشترِ جعة").contains("C6_cultural_risk"))
        assertTrue(codes("Buy bread", "اشترِ خبزاً").isEmpty())
    }

    @Test
    fun lengthOutliersUseTheStandardThresholds() {
        assertTrue(codes("OK", "حسناً جداً جداً جداً").contains("C7_length_outlier"))
        assertTrue(codes("Start the game now please", "ابدأ اللعبة الآن").none { it == "C7_length_outlier" })
    }

    @Test
    fun aWatchlistedTermNeedsAGlossaryEntry() {
        val context = ui.copy(polysemyWatchlist = setOf("class"))

        assertTrue(codes("Pick a class", "اختر فصلاً", context).contains("C8_polysemy_uncovered"))
        val covered = context.copy(glossaryTerms = mapOf("class" to "فئة"))
        assertTrue(codes("Pick a class", "اختر فئة", covered).none { it == "C8_polysemy_uncovered" })
    }

    @Test
    fun backTranslationOnlyRunsWhenAnEngineIsSupplied() {
        assertTrue(codes("The door is locked.", "الباب مغلق.").none { it.startsWith("C3") })

        val diverging = ArabicReviewGates.review("The door is locked.", "الباب مغلق.", ui) { "banana boat" }
        assertTrue(diverging.any { it.code == "C3_back_translation_diverges" })

        val faithful = ArabicReviewGates.review("The door is locked.", "الباب مغلق.", ui) { "the door is locked" }
        assertTrue(faithful.none { it.code == "C3_back_translation_diverges" })
    }
}
