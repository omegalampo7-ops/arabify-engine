package com.omega.arabify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UnityTmpAtlasPackerTest {
    private fun r(x: Int, y: Int, w: Int, h: Int) = UnityTmpStaticFontTables.Rect(x, y, w, h)

    @Test
    fun placesInsideFreeSpaceWithoutOverlapAndKeepsPoolsConsistent() {
        val used = listOf(r(0, 0, 100, 100))
        val free = listOf(r(100, 0, 156, 256), r(0, 100, 100, 156))
        val requests = (1..40).map { UnityTmpAtlasPacker.Request(it, 20 + it % 7, 25 + it % 5) }
        val out = UnityTmpAtlasPacker.pack(256, 256, used, free, requests)!!
        assertEquals(40, out.placements.size + out.unplaced.size)
        out.placements.forEach { p ->
            val pr = r(p.x, p.y, p.width, p.height)
            assertTrue(p.x >= 0 && p.y >= 0 && p.x + p.width <= 256 && p.y + p.height <= 256)
            assertTrue("hits original used", !UnityTmpAtlasPacker.overlaps(pr, used[0]))
        }
        val ps = out.placements.map { r(it.x, it.y, it.width, it.height) }
        for (i in ps.indices) for (j in i + 1 until ps.size) {
            assertTrue("placements $i and $j overlap", !UnityTmpAtlasPacker.overlaps(ps[i], ps[j]))
        }
        out.freeRects.forEach { f ->
            out.usedRects.forEach { u -> assertTrue(!UnityTmpAtlasPacker.overlaps(f, u)) }
        }
        // every free pixel stays free: nothing was lost beyond what was placed
        fun freePixels(l: List<UnityTmpStaticFontTables.Rect>): Set<Int> =
            l.flatMap { f -> (f.y until f.y + f.height).flatMap { y -> (f.x until f.x + f.width).map { x -> y * 256 + x } } }.toSet()
        val before = freePixels(free)
        val after = freePixels(out.freeRects)
        val placedPixels = freePixels(ps)
        assertEquals(before - placedPixels, after)
        assertTrue(out.unplaced.isEmpty())
    }

    @Test
    fun reportsWhatDoesNotFitInsteadOfShrinkingIt() {
        val out = UnityTmpAtlasPacker.pack(
            64, 64, emptyList(), listOf(r(0, 0, 30, 30)),
            listOf(
                UnityTmpAtlasPacker.Request(1, 31, 10),
                UnityTmpAtlasPacker.Request(2, 30, 30),
            ),
        )!!
        assertEquals(listOf(2), out.placements.map { it.key })
        assertEquals(listOf(1), out.unplaced.map { it.key })
    }

    @Test
    fun rejectsInconsistentPools() {
        assertNull(UnityTmpAtlasPacker.pack(64, 64, listOf(r(0, 0, 10, 10)), listOf(r(5, 5, 10, 10)), emptyList()))
        assertNull(UnityTmpAtlasPacker.pack(64, 64, emptyList(), listOf(r(60, 0, 10, 10)), emptyList()))
                assertNotNull(UnityTmpAtlasPacker.pack(64, 64, emptyList(), emptyList(), emptyList()))
    }
}
