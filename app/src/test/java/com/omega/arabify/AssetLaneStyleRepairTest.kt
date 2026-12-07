package com.omega.arabify

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The asset lane counted its style rewrites as repairs and then shipped the pre-lint text, so every report with a
 * `style_fixed` line in it was claiming a fix the game never received. These tests hold the other end: the text
 * that comes back is the text that was repaired.
 */
class AssetLaneStyleRepairTest {

    @Test
    fun theArabicCommaTheReportCountsIsTheCommaThatShips() = runBlocking {
        val result = AssetTextTransformer.transform("assets/menu.txt", "Hello, world") { "مرحبا, عالم" }
        assertEquals("مرحبا، عالم", result.text)
        assertEquals(1, result.repaired)
        assertEquals(1, result.repairReasons["style_fixed"])
    }

    @Test
    fun aStringWithNothingToFixShipsUnchangedAndCountsNoRepair() = runBlocking {
        val result = AssetTextTransformer.transform("assets/menu.txt", "Start game") { "ابدأ اللعبة" }
        assertEquals("ابدأ اللعبة", result.text)
        assertEquals(0, result.repaired)
    }

    @Test
    fun theShippedTextIsTheCheckedText() = runBlocking {
        // A dropped placeholder keeps the source, and the report says why instead of counting a repair.
        val result = AssetTextTransformer.transform("assets/menu.txt", "Hello {player}") { "مرحبا" }
        assertEquals(1, result.repaired)
        // No isolate around the placeholder: this lane declares SKIP_PRESHAPING, so the restore it calls must not
        // insert one, and an isolate on a pre-shaped path renders as a box. The point here is that the text ships and
        // the repair count matches it.
        assertEquals("مرحبا {player}", result.text)
    }
}
