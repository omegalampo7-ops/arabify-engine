package com.omega.arabify

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.After
import org.junit.Before
import org.junit.Test

class GameQualityTest {

    // These tests assert the exact text a pipeline produces, so the default FSI/PDI isolation is off for
    // them; PlaceholderIsolationTest covers the default itself.
    @Before
    fun isolationOffForExactTextAssertions() { PlaceholderIsolation.enabled = false }

    @After
    fun isolationBackOn() { PlaceholderIsolation.enabled = true }
    // The shipped Mindustry glossary is a draft: its entries are candidates, not reviewed terms. These tests are
    // about the substitution mechanism, so they run against an explicitly reviewed copy.
    private val g = MindustryGlossary.instance.reviewedCopy()

    @Test fun contextTagsSeparateVerbLabelSentenceAndLore() {
        assertEquals(StringContext.BUTTON_VERB, StringContextTagger.classify("launch", "Launch"))
        assertEquals(StringContext.BUTTON_VERB, StringContextTagger.classify("back", "Back"))
        assertEquals(StringContext.UI_LABEL, StringContextTagger.classify("block.copper-wall.name", "Copper Wall"))
        assertEquals(StringContext.SENTENCE, StringContextTagger.classify("block.x.description", "Blocks enemy units from reaching the core."))
        assertEquals(StringContext.LORE, StringContextTagger.classify("sector.x.lore", "They came at night."))
    }

    @Test fun termsAreProtectedInsideSentencesAndRestoredWithDefiniteForm() {
        val p = g.protectTerms("Defend the core from the next wave of enemies.")!!
        assertFalse(p.text.contains("core"))
        assertFalse(p.text.contains("wave"))
        val (out, restored) = g.restoreTerms("دافع عن ${p.marker(0)} من ${p.marker(1)} التالية ${p.marker(2)}", p)
        assertEquals(3, restored)
        assertTrue(out.contains("النواة"))
        assertTrue("indefinite after \"the next\" (known limit)", out.contains("موجة"))
        assertTrue(out.contains("الأعداء") || out.contains("أعداء"))
    }

    @Test fun termMatchingIsWholeWordAndLongestFirst() {
        assertNull(g.protectTerms("Powerful engines"))
        val p = g.protectTerms("Place a launch pad.")!!
        assertEquals(1, p.replacements.size)
        assertEquals("launch pad", p.replacements[0].second.en)
    }

    @Test fun reviewCatchesRepeatedAdjacentToken() {
        val flags = TranslationReview.review("More content.", "المزيد من المحتوى.\nالمحتوى", null)
        assertTrue(flags.contains("repeated_adjacent_token"))
    }

    @Test fun reviewCatchesGlossaryViolationLeftoverEnglishAndMixedDirection() {
        assertTrue(TranslationReview.review("Protect the core.", "احمِ المركز.", g).contains("glossary_violation"))
        assertFalse(TranslationReview.review("Protect the core.", "احمِ النواة.", g).contains("glossary_violation"))
        assertTrue(TranslationReview.review("Open the menu.", "افتح menu الآن", g).contains("leftover_english"))
        assertTrue(TranslationReview.review("Open the menu.", "افتح menu الآن", g).contains("mixed_direction"))
        assertTrue(TranslationReview.review("Hello there.", "Hello مرحبا بكم جميعا", g).contains("mixed_direction"))
    }

    @Test fun cleanArabicAndProtectedSyntaxAreNotFlagged() {
        assertTrue(TranslationReview.review("Deals %s damage.", "يسبب %s ضررا.", g).isEmpty())
        assertTrue(TranslationReview.review("[accent]Serpulo[]", "[accent]Serpulo[] قطاع", g).isEmpty())
    }

    @Test fun transformerUsesGlossaryVerbsExactAndTermsInSentencesAndCountsProvenance() = runBlocking {
        val q = GameQuality(g)
        val source = listOf(
            "launch=Launch",
            "back=Back",
            "block.wall.name=Wall",
            "block.wall.description=Blocks enemy units from reaching the core.",
            "ui.other=Mission accomplished"
        ).joinToString("\n")
        val seen = mutableListOf<String>()
        val result = AssetTextTransformer.transform("bundle_ar.properties", source, Int.MAX_VALUE, q) { text ->
            seen += text
            if (text.contains("__ARABIFY_TERM_")) text.replace(Regex("^.*$"), "تمنع __ARABIFY_TERM_0__ __ARABIFY_TERM_1__ من الوصول إلى __ARABIFY_TERM_2__") else "تمت المهمة"
        }
        assertTrue(result.text.contains("launch= إطلاق") || result.text.contains("launch=إطلاق"))
        assertTrue("sentence reached MT with terms protected", seen.any { it.contains("__ARABIFY_TERM_0__") && !it.contains("core") })
        assertTrue(result.text.contains("النواة"))
        assertTrue(q.provenance["game_glossary_exact"]!! >= 2)
        assertTrue(q.provenance["mt_with_glossary_terms"]!! >= 1)
        assertEquals(0, q.flaggedStrings)
        assertTrue(q.summary().contains("glossaryOnly="))
    }

    @Test fun lostTermMarkerFromMtIsFlaggedNotHidden() = runBlocking {
        val q = GameQuality(g)
        AssetTextTransformer.transform("bundle_ar.properties", "d=Protect the core now.", Int.MAX_VALUE, q) { "احمِ المركز الآن" }
        assertEquals(1, q.flagCounts["glossary_violation"])
        assertEquals(1, q.provenance["mt"])
    }

    @Test fun mangledTermMarkerNeverLeaksIntoOutput() = runBlocking {
        val q = GameQuality(g)
        var calls = 0
        val r = AssetTextTransformer.transform("bundle_ar.properties", "d=Protect the core now.", Int.MAX_VALUE, q) { text ->
            calls++
            if (text.contains("__ARABIFY_TERM_")) "احمِ arabify term الآن" else "احمِ المركز الآن"
        }
        assertFalse(r.text.lowercase().contains("arabify"))
        assertEquals(2, calls)
        assertEquals(1, q.provenance["mt"])
        assertEquals(1, q.flagCounts["glossary_violation"])
    }

    @Test fun lowercasedSpacedMarkerIsRestoredAndCountsAsMtWithTerms() = runBlocking {
        val q = GameQuality(g)
        var calls = 0
        val r = AssetTextTransformer.transform("bundle_ar.properties", "d=Protect the core now.", Int.MAX_VALUE, q) { text ->
            calls++
            "احمِ __arabify_ term_0__ الآن"
        }
        assertEquals(1, calls)
        assertTrue(r.text.contains("النواة"))
        assertFalse(r.text.lowercase().contains("arabify"))
        assertEquals(1, q.provenance["mt_with_glossary_terms"])
    }

    @Test fun restoreSurvivesLowercasedAndSpacedMarkersLikeRealMt() {
        val p = g.protectTerms("Defend the core from the next wave of enemies.")!!
        val mangled = "دافع عن __arabify_term_0__ من __ ARABIFY _ TERM_1 __ التالية __arabify_term_2__"
        val (out, restored) = g.restoreTerms(mangled, p)
        assertEquals(3, restored)
        assertFalse(g.hasMarkerResidue(mangled, p))
        assertTrue(out.contains("النواة"))
        assertTrue(g.hasMarkerResidue("دافع __arabify term x", p))
    }

    @Test fun repeatedWordDetectorIgnoresMarkers() {
        assertTrue(AssetTextTransformer.hasRepeatedWord("تم المستوردة المستوردة."))
        assertFalse(AssetTextTransformer.hasRepeatedWord("__ARABIFY_TOKEN_0____ARABIFY_TOKEN_1__ المستوردة"))
    }

    @Test fun glossaryIsMarkedUnreviewed() {
        // The shipped instance, not the reviewed test copy: this is the review state the pipeline sees.
        assertFalse(MindustryGlossary.instance.nativeReviewed)
        assertTrue(GameQuality(MindustryGlossary.instance).summary().contains("glossaryNativeReviewed=false"))
    }

    @Test fun leadingTagStringsAreTranslatedAsAPhraseNotGluedToTheMarker() = runBlocking {
        assertTrue(AssetTextTransformer.startsWithTagsOnly(PlaceholderProtector.protect("[accent]Closing server...")))
        assertFalse(AssetTextTransformer.startsWithTagsOnly(PlaceholderProtector.protect("The [accent]host[] button")))
        assertFalse(AssetTextTransformer.startsWithTagsOnly(PlaceholderProtector.protect("Plain text")))
        val q = GameQuality(g)
        val seen = mutableListOf<String>()
        val r = AssetTextTransformer.transform("bundle_ar.properties", "k=[accent]Closing server...", Int.MAX_VALUE, q) { text ->
            seen += text
            // Like the real engine: a word glued to a marker stays English, a clean phrase is translated.
            if (text.contains("__ARABIFY_TOKEN_0__C")) text.lowercase() else "إغلاق الخادم..."
        }
        assertTrue(r.text, r.text.contains("[accent]إغلاق الخادم"))
        assertTrue(seen.none { it.contains("__ARABIFY_TOKEN_0__C") })
    }

    @Test fun modIsInTheGlossaryNotMinistryOfDefense() {
        assertEquals("إضافة", g.exact("Mod", StringContext.UI_LABEL))
    }

    @Test fun lostTermMarkerFallsBackToPostEditWithTheEnginesOwnTermForm() = runBlocking {
        val q = GameQuality(g)
        val r = AssetTextTransformer.transform("bundle_ar.properties", "k=This mod is incompatible with the game.", Int.MAX_VALUE, q) { text ->
            when {
                text.trim() == "mod" -> "وزارة الدفاع"
                text.contains("__ARABIFY_TERM_") -> "هذا الدش غير متوافق مع اللعبة."          // marker destroyed
                else -> "هذه وزارة الدفاع غير متوافقة مع اللعبة."                               // marker-free sentence
            }
        }
        assertTrue(r.text, r.text.contains("إضافة"))
        assertFalse(r.text, r.text.contains("وزارة الدفاع"))
        assertEquals(1, q.provenance["mt_with_glossary_terms"])
    }

    @Test fun postEditLeavesTextAloneWhenTheEngineFormIsNotInTheSentence() {
        val occ = g.termOccurrences("Protect the core.")
        val (out, done) = g.postEdit("احمِ المركز.", occ) { "قلب" }
        assertEquals("احمِ المركز.", out)
        assertEquals(0, done)
    }

    @Test fun postEditUsesDefiniteFormAfterTheAndNeverMatchesInsideAnotherWord() {
        val occ = g.termOccurrences("Protect the core.")
        val (out, done) = g.postEdit("احمِ قلب الأساس.", occ) { "قلب" }
        assertEquals("احمِ النواة الأساس.", out)
        assertEquals(1, done)
        val (out2, done2) = g.postEdit("احمِ قلبية الأساس.", occ) { "قلب" }
        assertEquals(0, done2)
    }

    @Test fun surrogateWordReplacesModBeforeMtAndTheGlossaryFormComesBack() = runBlocking {
        val q = GameQuality(g)
        val seen = mutableListOf<String>()
        val r = AssetTextTransformer.transform("bundle_ar.properties", "k=This mod is incompatible with the game.", Int.MAX_VALUE, q) { text ->
            seen += text
            when {
                text.trim() == "addon" -> "الملحق"
                text.contains("addon") -> "هذا الملحق غير متوافق مع اللعبة."
                else -> "هذا الدش غير متوافق مع اللعبة."   // what the real engine did with "mod"
            }
        }
        assertTrue(seen.any { it.contains("addon") && !it.contains("mod") })
        assertTrue(r.text, r.text.contains("إضافة"))
        assertFalse(r.text, r.text.contains("الدش"))
        assertEquals(1, q.provenance["mt_with_glossary_terms"])
    }

    @Test fun surrogateKeepsCapitalAndThe() {
        val p = g.protectTerms("Mods can run code. Disable the mods.")!!
        assertTrue(p.text, p.text.startsWith("Plugins can run code"))
        assertTrue(p.text, p.text.contains("Disable the plugins"))
        assertEquals(2, p.surrogateUses.size)
        assertEquals(0, p.replacements.size)
    }

    @Test fun gameOverrideAppliesByKeyOnlyWhileTheEnglishStillMatches() = runBlocking {
        val q = GameQuality(g)
        val r = AssetTextTransformer.transform("bundle_ar.properties", "mods.none=[lightgray]No mods found!\nmods.name=Mod:\nmods.update.all=Update Everything", Int.MAX_VALUE, q) { "ترجمة آلية" }
        assertTrue(r.text, r.text.contains("mods.none=[lightgray]لم يتم العثور على إضافات!"))
        assertTrue(r.text, r.text.contains("mods.name=الإضافة:"))
        assertTrue("changed English must not take the override", r.text.contains("mods.update.all=ترجمة آلية"))
        assertEquals(2, q.provenance["game_override"])
    }

    @Test
    fun theDraftGlossaryDoesNotRewriteAnythingAndReportsCandidates() {
        val draft = MindustryGlossary.instance

        assertNull("a draft term rewrote text", draft.protectTerms("Defend the core from the next wave of enemies."))
        assertNull(draft.exact("Mod", StringContext.UI_LABEL))
        assertEquals(
            // "enemies" is the plural the "enemy" entry derives, so the candidate is the entry, not the word.
            listOf("core", "wave", "enemy"),
            draft.unreviewedCandidatesIn("Defend the core from the next wave of enemies.").map { it.en },
        )
        assertEquals(emptyList<String>(), g.unreviewedCandidatesIn("Defend the core.").map { it.en })
    }

    @Test
    fun theSummarySaysTheUiGlossaryHasNoRecordedReview() {
        val summary = GameQuality(g).summary()

        assertTrue(summary, summary.contains("uiGlossaryEntries="))
        assertTrue(summary, summary.contains("uiGlossaryReviewed=${ArabicUiGlossary.reviewedEntries}"))
        assertTrue("a glossary with no reviewed entry would say nothing useful here", ArabicUiGlossary.reviewedEntries > 0)
    }

    @Test
    fun aTermCannotBeReviewedWithoutProvenance() {
        val term = GlossaryTerm("core", "نواة", "النواة", reviewed = true)
        val documented = term.copy(definition = "the central base a player defends", context = "menu and tutorial both say core", source = "https://example.invalid/core")
        val bare = GameGlossary("t", nativeReviewed = true, terms = listOf(term), verbs = emptyMap())
        val full = GameGlossary("t", nativeReviewed = true, terms = listOf(documented), verbs = emptyMap())

        assertEquals(listOf("core: reviewed without definition, context, source"), bare.reviewProblems())
        assertEquals(emptyList<String>(), full.reviewProblems())
    }
}
