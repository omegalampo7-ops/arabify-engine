package com.omega.arabify

/**
 * Places glyph bitmaps into the free rectangles of a static TMP atlas.
 *
 * Pure geometry: MaxRects best-short-side-fit. TMP's free rectangles are
 * maximal and overlap each other (measured on the real NeonDrop assets),
 * so placing a glyph splits every free rect it touches and prunes any rect
 * contained in another. Rectangles are atlas pixels, origin at the
 * bottom-left like the Unity texture. Each request is the full bitmap size
 * including padding; the returned placement is the bitmap rectangle. The
 * glyph rect TMP stores is that rectangle shrunk by [padding] on each side.
 */
internal object UnityTmpAtlasPacker {
    data class Request(val key: Int, val width: Int, val height: Int)
    data class Placement(val key: Int, val x: Int, val y: Int, val width: Int, val height: Int)
    data class Result(
        val placements: List<Placement>,
        val usedRects: List<UnityTmpStaticFontTables.Rect>,
        val freeRects: List<UnityTmpStaticFontTables.Rect>,
        val unplaced: List<Request>,
    )

    /**
     * Returns null when the input is inconsistent: a rect outside the
     * atlas or a free rect overlapping a used one.
     * Requests that do not fit come back in [Result.unplaced]; nothing is
     * shrunk or dropped silently.
     */
    fun pack(
        atlasWidth: Int,
        atlasHeight: Int,
        usedRects: List<UnityTmpStaticFontTables.Rect>,
        freeRects: List<UnityTmpStaticFontTables.Rect>,
        requests: List<Request>,
    ): Result? {
        val all = usedRects + freeRects
        if (all.any { it.width < 0 || it.height < 0 || it.x < 0 || it.y < 0 ||
                it.x + it.width > atlasWidth || it.y + it.height > atlasHeight }) return null
        for (f in freeRects) for (u in usedRects) if (overlaps(f, u)) return null
        if (requests.any { it.width <= 0 || it.height <= 0 }) return null
        val free = freeRects.filter { it.width > 0 && it.height > 0 }.toMutableList()
        val used = usedRects.toMutableList()
        val placed = ArrayList<Placement>()
        val unplaced = ArrayList<Request>()
        // Tallest first, then widest: the usual order for shelf-like fits.
        requests.sortedWith(compareByDescending<Request> { it.height }.thenByDescending { it.width }
            .thenBy { it.key }).forEach { r ->
            var best = -1
            var bestShort = Int.MAX_VALUE
            var bestLong = Int.MAX_VALUE
            free.forEachIndexed { i, f ->
                if (r.width <= f.width && r.height <= f.height) {
                    val short = minOf(f.width - r.width, f.height - r.height)
                    val long = maxOf(f.width - r.width, f.height - r.height)
                    if (short < bestShort || (short == bestShort && long < bestLong)) {
                        best = i; bestShort = short; bestLong = long
                    }
                }
            }
            if (best < 0) { unplaced += r; return@forEach }
            val f = free[best]
            val placement = UnityTmpStaticFontTables.Rect(f.x, f.y, r.width, r.height)
            placed += Placement(r.key, f.x, f.y, r.width, r.height)
            used += placement
            val next = ArrayList<UnityTmpStaticFontTables.Rect>()
            free.forEach { fr ->
                if (!overlaps(fr, placement)) { next += fr; return@forEach }
                if (placement.x > fr.x) next += rect(fr.x, fr.y, placement.x - fr.x, fr.height)
                if (placement.x + placement.width < fr.x + fr.width) {
                    next += rect(placement.x + placement.width, fr.y,
                        fr.x + fr.width - placement.x - placement.width, fr.height)
                }
                if (placement.y > fr.y) next += rect(fr.x, fr.y, fr.width, placement.y - fr.y)
                if (placement.y + placement.height < fr.y + fr.height) {
                    next += rect(fr.x, placement.y + placement.height, fr.width,
                        fr.y + fr.height - placement.y - placement.height)
                }
            }
            free.clear()
            // prune rects contained in another (keep the first of equal rects)
            next.forEachIndexed { i, a ->
                val dominated = next.indices.any { j ->
                    j != i && contains(next[j], a) && (!contains(a, next[j]) || j < i)
                }
                if (!dominated) free += a
            }
        }
        return Result(placed, used, free, unplaced)
    }

    private fun rect(x: Int, y: Int, w: Int, h: Int) = UnityTmpStaticFontTables.Rect(x, y, w, h)

    private fun contains(o: UnityTmpStaticFontTables.Rect, i: UnityTmpStaticFontTables.Rect) =
        i.x >= o.x && i.y >= o.y && i.x + i.width <= o.x + o.width && i.y + i.height <= o.y + o.height

    fun overlaps(a: UnityTmpStaticFontTables.Rect, b: UnityTmpStaticFontTables.Rect): Boolean =
        a.width > 0 && a.height > 0 && b.width > 0 && b.height > 0 &&
            a.x < b.x + b.width && b.x < a.x + a.width &&
            a.y < b.y + b.height && b.y < a.y + a.height
}
