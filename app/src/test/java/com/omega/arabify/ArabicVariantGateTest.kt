package com.omega.arabify

import kotlinx.coroutines.runBlocking
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Every case goes through `AssetTextTransformer.transform`, the entry point the asset localizers use, so the
 * assertion is about the pipeline's report and not about the gate's own return value.
 */
class ArabicVariantGateTest {

    private fun run(source: String, variants: Boolean = false): AssetTextTransformer.Result = runBlocking {
        AssetTextTransformer.transform(
            "assets/bundles/bundle.properties",
            source,
            Int.MAX_VALUE,
            null,
            variants,
        ) { "عربي" }
    }

    @Test
    fun aLineThatNeedsNoOtherFormIsNotFlagged() {
        val result = run("menu.quit = Quit the game\n")

        assertEquals(0, result.flagReasons.keys.count { it.startsWith("plural_") || it == "gender_unresolved" })
        assertNull(result.flagReasons["plural_categories_uncovered"])
        assertNull(result.flagReasons["gender_unresolved"])
    }

    @Test
    fun aNumericLineIsFlaggedBecauseOneFormCannotCoverTheCategories() {
        val result = run("shop.coins = You have {n} coins\n")

        assertEquals(1, result.flagReasons["plural_categories_uncovered"])
        // The same line also addresses the player, so it is flagged for both reasons.
        assertEquals(1, result.flagReasons["gender_unresolved"])
    }

    @Test
    fun aSecondPersonLineIsFlaggedBecauseTheAddresseeGenderIsUnknown() {
        val result = run("party.ready = Your party is ready\n")

        assertEquals(1, result.flagReasons["gender_unresolved"])
        assertNull(result.flagReasons["plural_categories_uncovered"])
    }

    @Test
    fun aLineWhoseGameSuppliesTheFormsIsNotFlagged() {
        val result = run("shop.coins = You have {n} coins\n", variants = true)

        assertNull(result.flagReasons["plural_categories_uncovered"])
        assertNull(result.flagReasons["gender_unresolved"])
    }

    @Test
    fun aShortStringWithNoContextInItsKeyIsFlaggedForContextualReview() {
        val result = run("ready = Ready\n")

        println("CONTEXT-FLAGS ${result.flagReasons}")
        File("build/licence-lines.txt").appendText("CONTEXT-FLAGS ${result.flagReasons}\n", Charsets.UTF_8)
        assertEquals(1, result.flagReasons["ambiguous_short_string"])
    }

    @Test
    fun aShortStringWhoseKeyCarriesContextIsNotFlagged() {
        val result = run("menu.button.ready = Ready\n")

        assertNull(result.flagReasons["ambiguous_short_string"])
        assertNull(result.flagReasons["context_unknown"])
    }

    @Test
    fun aLongSentenceIsNotFlaggedForContext() {
        val result = run("intro = The gate is closed and the old key is lost\n")

        assertNull(result.flagReasons["ambiguous_short_string"])
        assertNull(result.flagReasons["context_unknown"])
    }

    @Test
    fun theRenderedFormUsesArabicIndicDigitsAndLeavesPlaceholdersAlone() = runBlocking {
        // Omega's decision on 2026-12-05: the Arabic UI shows ١، ٢، ٣. The engine's Western digits are converted
        // on the way out, and a digit inside a placeholder is not prose and must survive untouched.
        val marker = Regex("__ARABIFY_TOKEN_[A-Za-z0-9]+_\\d+__")
        val prose = AssetTextTransformer.transformValue("Level 3 of 5") { "المستوى 3 من 5" }
        val placeholder = AssetTextTransformer.transformValue("Wave {0} of 3") { protected ->
            "الموجة ${marker.find(protected)?.value ?: ""} من 3"
        }

        println("NUMERALS-LINE prose=${prose.text} placeholder=${placeholder.text}")
        File("build/licence-lines.txt").appendText("NUMERALS-LINE prose=${prose.text} placeholder=${placeholder.text}\n", Charsets.UTF_8)
        assertEquals("المستوى ٣ من ٥", prose.text)
        // No FSI..PDI: this lane writes for engines that pre-shape through ArabicShaper and declares SKIP_PRESHAPING,
        // so restore must not isolate. An isolating mark on that path reaches the player as a box, and the gate
        // rejects an isolate it never declared. The digits still convert, which is what this test is about.
        assertEquals("الموجة {0} من ٣", placeholder.text)
    }
}
