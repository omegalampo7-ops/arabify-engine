package com.omega.arabify

import kotlin.math.abs

/**
 * Minimal TrueType (glyf) outline reader for SDF rasterization.
 *
 * Reads cmap (format 4 and 12), loca, glyf (simple and composite glyphs with
 * XY offsets and scales) and hmtx advances. Anything it does not understand
 * (CFF outlines, composite point matching, malformed offsets) returns null
 * instead of a guessed outline.
 */
internal class TrueTypeOutlines private constructor(
    private val tables: Map<String, ByteArray>,
    val unitsPerEm: Int,
    val numGlyphs: Int,
    private val cmap: Map<Int, Int>,
    private val loca: LongArray,
    private val numHMetrics: Int,
) {
    /** One closed contour; points alternate on/off curve per [onCurve]. */
    class Contour(val x: DoubleArray, val y: DoubleArray, val onCurve: BooleanArray)

    class Outline(val contours: List<Contour>)

    /** Straight segment in font units. */
    class Segment(val x0: Double, val y0: Double, val x1: Double, val y1: Double)

    fun glyphId(codepoint: Int): Int = cmap[codepoint] ?: 0

    fun advance(gid: Int): Int {
        val hmtx = tables["hmtx"] ?: return 0
        val index = if (gid < numHMetrics) gid else numHMetrics - 1
        val at = index * 4
        return if (at + 2 <= hmtx.size) u16(hmtx, at) else 0
    }

    /** Outline of [gid], or null when the glyph cannot be read exactly. */
    fun outline(gid: Int): Outline? = outline(gid, 0)

    private fun outline(gid: Int, depth: Int): Outline? {
        if (gid !in 0 until numGlyphs || depth > 6) return null
        val glyf = tables.getValue("glyf")
        val start = loca[gid]
        val end = loca[gid + 1]
        if (end < start || end > glyf.size) return null
        if (end == start) return Outline(emptyList())
        val raw = glyf.copyOfRange(start.toInt(), end.toInt())
        if (raw.size < 10) return null
        val count = i16(raw, 0)
        return if (count >= 0) simple(raw, count) else composite(raw, depth)
    }

    private fun simple(raw: ByteArray, contours: Int): Outline? {
        if (contours == 0) return Outline(emptyList())
        if (10 + contours * 2 + 2 > raw.size) return null
        val ends = IntArray(contours) { u16(raw, 10 + it * 2) }
        for (i in 1 until contours) if (ends[i] <= ends[i - 1]) return null
        val points = ends.last() + 1
        var p = 10 + contours * 2
        p += 2 + u16(raw, p)
        val flags = IntArray(points)
        var i = 0
        while (i < points) {
            if (p >= raw.size) return null
            val f = raw[p++].toInt() and 0xFF
            var repeat = 1
            if (f and 0x08 != 0) {
                if (p >= raw.size) return null
                repeat += raw[p++].toInt() and 0xFF
            }
            for (k in 0 until repeat) {
                if (i + k >= points) return null
                flags[i + k] = f
            }
            i += repeat
        }
        val xs = DoubleArray(points)
        val ys = DoubleArray(points)
        var v = 0
        for (j in 0 until points) {
            val f = flags[j]
            val d = when {
                f and 0x02 != 0 -> {
                    if (p >= raw.size) return null
                    val b = raw[p++].toInt() and 0xFF
                    if (f and 0x10 != 0) b else -b
                }
                f and 0x10 != 0 -> 0
                else -> {
                    if (p + 2 > raw.size) return null
                    val s = i16(raw, p); p += 2; s
                }
            }
            v += d; xs[j] = v.toDouble()
        }
        v = 0
        for (j in 0 until points) {
            val f = flags[j]
            val d = when {
                f and 0x04 != 0 -> {
                    if (p >= raw.size) return null
                    val b = raw[p++].toInt() and 0xFF
                    if (f and 0x20 != 0) b else -b
                }
                f and 0x20 != 0 -> 0
                else -> {
                    if (p + 2 > raw.size) return null
                    val s = i16(raw, p); p += 2; s
                }
            }
            v += d; ys[j] = v.toDouble()
        }
        val out = ArrayList<Contour>(contours)
        var from = 0
        for (e in ends) {
            val n = e - from + 1
            out += Contour(
                xs.copyOfRange(from, e + 1), ys.copyOfRange(from, e + 1),
                BooleanArray(n) { flags[from + it] and 0x01 != 0 },
            )
            from = e + 1
        }
        return Outline(out)
    }

    private fun composite(raw: ByteArray, depth: Int): Outline? {
        var p = 10
        val all = ArrayList<Contour>()
        while (true) {
            if (p + 4 > raw.size) return null
            val flags = u16(raw, p)
            val component = u16(raw, p + 2)
            p += 4
            val words = flags and 0x0001 != 0
            if (flags and 0x0002 == 0) return null // point matching unsupported
            val dx: Int
            val dy: Int
            if (words) {
                if (p + 4 > raw.size) return null
                dx = i16(raw, p); dy = i16(raw, p + 2); p += 4
            } else {
                if (p + 2 > raw.size) return null
                dx = raw[p].toInt(); dy = raw[p + 1].toInt(); p += 2
            }
            var a = 1.0; var b = 0.0; var c = 0.0; var d = 1.0
            fun f2dot14(at: Int) = i16(raw, at) / 16384.0
            when {
                flags and 0x0008 != 0 -> {
                    if (p + 2 > raw.size) return null
                    a = f2dot14(p); d = a; p += 2
                }
                flags and 0x0040 != 0 -> {
                    if (p + 4 > raw.size) return null
                    a = f2dot14(p); d = f2dot14(p + 2); p += 4
                }
                flags and 0x0080 != 0 -> {
                    if (p + 8 > raw.size) return null
                    a = f2dot14(p); b = f2dot14(p + 2); c = f2dot14(p + 4); d = f2dot14(p + 6)
                    p += 8
                }
            }
            val child = outline(component, depth + 1) ?: return null
            child.contours.forEach { k ->
                val nx = DoubleArray(k.x.size) { a * k.x[it] + c * k.y[it] + dx }
                val ny = DoubleArray(k.x.size) { b * k.x[it] + d * k.y[it] + dy }
                all += Contour(nx, ny, k.onCurve)
            }
            if (flags and 0x0020 == 0) break
        }
        return Outline(all)
    }

    companion object {
        private const val CURVE_STEPS = 8

        fun parse(font: ByteArray): TrueTypeOutlines? = try {
            parseUnchecked(font)
        } catch (failure: RuntimeException) {
            null
        }

        private fun parseUnchecked(font: ByteArray): TrueTypeOutlines? {
            if (font.size < 12) return null
            val tag = be32(font, 0)
            if (tag != 0x00010000L && tag != 0x74727565L) return null // glyf outlines only
            val numTables = u16(font, 4)
            val tables = HashMap<String, ByteArray>()
            for (t in 0 until numTables) {
                val rec = 12 + t * 16
                if (rec + 16 > font.size) return null
                val name = String(font, rec, 4, Charsets.ISO_8859_1)
                val offset = be32(font, rec + 8)
                val length = be32(font, rec + 12)
                if (offset < 0 || length < 0 || offset + length > font.size) return null
                tables[name] = font.copyOfRange(offset.toInt(), (offset + length).toInt())
            }
            for (need in listOf("head", "maxp", "cmap", "loca", "glyf", "hhea", "hmtx")) {
                if (need !in tables) return null
            }
            val head = tables.getValue("head")
            val maxp = tables.getValue("maxp")
            if (head.size < 54 || maxp.size < 6) return null
            val upem = u16(head, 18)
            if (upem !in 16..16384) return null
            val numGlyphs = u16(maxp, 4)
            val locaTable = tables.getValue("loca")
            val loca = LongArray(numGlyphs + 1)
            when (i16(head, 50)) {
                0 -> {
                    if (locaTable.size < (numGlyphs + 1) * 2) return null
                    for (i in 0..numGlyphs) loca[i] = u16(locaTable, i * 2) * 2L
                }
                1 -> {
                    if (locaTable.size < (numGlyphs + 1) * 4) return null
                    for (i in 0..numGlyphs) loca[i] = be32(locaTable, i * 4)
                }
                else -> return null
            }
            val hhea = tables.getValue("hhea")
            if (hhea.size < 36) return null
            val numH = u16(hhea, 34)
            if (numH == 0) return null
            val cmap = parseCmap(tables.getValue("cmap")) ?: return null
            return TrueTypeOutlines(tables, upem, numGlyphs, cmap, loca, numH)
        }

        private fun parseCmap(cmap: ByteArray): Map<Int, Int>? {
            if (cmap.size < 4) return null
            val n = u16(cmap, 2)
            var best: Int? = null
            var bestRank = -1
            for (i in 0 until n) {
                val rec = 4 + i * 8
                if (rec + 8 > cmap.size) return null
                val platform = u16(cmap, rec)
                val encoding = u16(cmap, rec + 2)
                val offset = be32(cmap, rec + 4).toInt()
                if (offset < 0 || offset + 4 > cmap.size) continue
                val format = u16(cmap, offset)
                val rank = when {
                    platform == 3 && encoding == 10 && format == 12 -> 3
                    platform == 0 && format == 12 -> 3
                    platform == 3 && encoding == 1 && format == 4 -> 2
                    platform == 0 && format == 4 -> 1
                    else -> -1
                }
                if (rank > bestRank) { bestRank = rank; best = offset }
            }
            val at = best ?: return null
            val out = HashMap<Int, Int>()
            if (u16(cmap, at) == 12) {
                val groups = be32(cmap, at + 12).toInt()
                if (groups < 0 || at + 16 + groups.toLong() * 12 > cmap.size) return null
                for (g in 0 until groups) {
                    val r = at + 16 + g * 12
                    val s = be32(cmap, r).toInt()
                    val e = be32(cmap, r + 4).toInt()
                    val gid = be32(cmap, r + 8).toInt()
                    if (e < s || e - s > 0x10FFFF) return null
                    for (c in s..e) out[c] = gid + (c - s)
                }
            } else {
                val segX2 = u16(cmap, at + 6)
                val seg = segX2 / 2
                val endBase = at + 14
                val startBase = endBase + segX2 + 2
                val deltaBase = startBase + segX2
                val rangeBase = deltaBase + segX2
                if (rangeBase + segX2 > cmap.size) return null
                for (s in 0 until seg) {
                    val end = u16(cmap, endBase + s * 2)
                    val start = u16(cmap, startBase + s * 2)
                    val delta = i16(cmap, deltaBase + s * 2)
                    val rangeOffset = u16(cmap, rangeBase + s * 2)
                    for (c in start..end) {
                        if (c == 0xFFFF) continue
                        val gid = if (rangeOffset == 0) {
                            (c + delta) and 0xFFFF
                        } else {
                            val gi = rangeBase + s * 2 + rangeOffset + (c - start) * 2
                            if (gi + 2 > cmap.size) continue
                            val raw = u16(cmap, gi)
                            if (raw == 0) 0 else (raw + delta) and 0xFFFF
                        }
                        if (gid != 0) out[c] = gid
                    }
                }
            }
            return out
        }

        /**
         * Flattens [outline] into straight segments in font units. Quadratic
         * curves are split into [CURVE_STEPS] pieces; implied on-curve points
         * between two off-curve points follow the TrueType rule.
         */
        fun flatten(outline: Outline): List<Segment> {
            val out = ArrayList<Segment>()
            outline.contours.forEach { c ->
                val n = c.x.size
                if (n < 2) return@forEach
                // Start on an on-curve point; synthesize one when none exists.
                val px = ArrayList<Double>(); val py = ArrayList<Double>(); val pon = ArrayList<Boolean>()
                val firstOn = c.onCurve.indexOfFirst { it }
                if (firstOn >= 0) {
                    for (k in 0 until n) {
                        val j = (firstOn + k) % n
                        px += c.x[j]; py += c.y[j]; pon += c.onCurve[j]
                    }
                } else {
                    px += (c.x[0] + c.x[n - 1]) / 2; py += (c.y[0] + c.y[n - 1]) / 2; pon += true
                    for (j in 0 until n) { px += c.x[j]; py += c.y[j]; pon += false }
                }
                val m = px.size
                var cx = px[0]; var cy = py[0]
                var k = 1
                while (k <= m) {
                    val i = k % m
                    if (pon[i]) {
                        out += Segment(cx, cy, px[i], py[i]); cx = px[i]; cy = py[i]; k++
                    } else {
                        val nextI = (k + 1) % m
                        val ex: Double; val ey: Double
                        if (pon[nextI]) { ex = px[nextI]; ey = py[nextI]; k += 2 }
                        else { ex = (px[i] + px[nextI]) / 2; ey = (py[i] + py[nextI]) / 2; k += 1 }
                        var lx = cx; var ly = cy
                        for (s in 1..CURVE_STEPS) {
                            val t = s.toDouble() / CURVE_STEPS
                            val u = 1 - t
                            val qx = u * u * cx + 2 * u * t * px[i] + t * t * ex
                            val qy = u * u * cy + 2 * u * t * py[i] + t * t * ey
                            out += Segment(lx, ly, qx, qy); lx = qx; ly = qy
                        }
                        cx = ex; cy = ey
                    }
                }
            }
            return out
        }

        private fun u16(b: ByteArray, o: Int) =
            ((b[o].toInt() and 0xFF) shl 8) or (b[o + 1].toInt() and 0xFF)
        private fun i16(b: ByteArray, o: Int) = u16(b, o).toShort().toInt()
        private fun be32(b: ByteArray, o: Int): Long =
            ((b[o].toLong() and 0xFF) shl 24) or ((b[o + 1].toLong() and 0xFF) shl 16) or
                ((b[o + 2].toLong() and 0xFF) shl 8) or (b[o + 3].toLong() and 0xFF)
    }
}

/** Signed distance field of one glyph, 0..255 with 128 near the edge, rows bottom-up like a Unity texture. */
internal object SdfRasterizer {
    class Sdf(
        val width: Int,
        val height: Int,
        val alpha: ByteArray,
        /** Distance from the pen origin to the bitmap left edge (px, includes padding). */
        val originX: Double,
        /** Distance from the baseline up to the bitmap top edge (px, includes padding). */
        val originY: Double,
        val advance: Double,
    )

    /**
     * Rasterizes [segments] (font units) at [pointSize]. [margin] pixels of
     * padding surround the glyph bounding box; [distanceRange] is the
     * distance in pixels that maps from 0.5 to 0 or 1, and measured against
     * the real Unity TMP atlas it equals padding + 1 (padding 9 gives 10).
     * Value 255 is deep inside, 0 is [distanceRange] or more outside, about
     * 128 sits on the outline. The window starts [margin] pixels before
     * the bounding box minimum rounded down to a whole pixel, which is how
     * the real atlas places glyphs. The inner
     * size defaults to the bounding box rounded up; pass [innerWidth] and
     * [innerHeight] to match an existing atlas rect. Returns null
     * for an empty outline.
     */
    fun render(
        segments: List<TrueTypeOutlines.Segment>,
        unitsPerEm: Int,
        pointSize: Double,
        margin: Int,
        distanceRange: Double,
        advanceUnits: Int,
        innerWidth: Int? = null,
        innerHeight: Int? = null,
    ): Sdf? {
        if (segments.isEmpty() || margin < 0 || distanceRange <= 0.0) return null
        val scale = pointSize / unitsPerEm
        var minX = Double.MAX_VALUE; var minY = Double.MAX_VALUE
        var maxX = -Double.MAX_VALUE; var maxY = -Double.MAX_VALUE
        segments.forEach {
            minX = minOf(minX, it.x0, it.x1); maxX = maxOf(maxX, it.x0, it.x1)
            minY = minOf(minY, it.y0, it.y1); maxY = maxOf(maxY, it.y0, it.y1)
        }
        val left = Math.floor(minX * scale) - margin
        val bottom = Math.floor(minY * scale) - margin
        val innerW = innerWidth ?: (Math.ceil(maxX * scale) - Math.floor(minX * scale)).toInt()
        val innerH = innerHeight ?: (Math.ceil(maxY * scale) - Math.floor(minY * scale)).toInt()
        val width = innerW + 2 * margin
        val height = innerH + 2 * margin
        val top = bottom + height
        if (width <= 0 || height <= 0 || width > 4096 || height > 4096) return null
        val sx0 = DoubleArray(segments.size) { segments[it].x0 * scale }
        val sy0 = DoubleArray(segments.size) { segments[it].y0 * scale }
        val sx1 = DoubleArray(segments.size) { segments[it].x1 * scale }
        val sy1 = DoubleArray(segments.size) { segments[it].y1 * scale }
        val alpha = ByteArray(width * height)
        for (row in 0 until height) {
            val py = bottom + row + 0.5 // row 0 is the bottom, as in a Unity Alpha8 texture
            for (col in 0 until width) {
                val px = left + col + 0.5
                var best = Double.MAX_VALUE
                var winding = 0
                for (s in sx0.indices) {
                    val dx = sx1[s] - sx0[s]; val dy = sy1[s] - sy0[s]
                    val len2 = dx * dx + dy * dy
                    var t = if (len2 == 0.0) 0.0 else ((px - sx0[s]) * dx + (py - sy0[s]) * dy) / len2
                    t = t.coerceIn(0.0, 1.0)
                    val qx = sx0[s] + t * dx - px; val qy = sy0[s] + t * dy - py
                    val d2 = qx * qx + qy * qy
                    if (d2 < best) best = d2
                    // nonzero winding via ray to +x
                    if (sy0[s] <= py) {
                        if (sy1[s] > py && (dx * (py - sy0[s]) - dy * (px - sx0[s])) > 0) winding++
                    } else if (sy1[s] <= py && (dx * (py - sy0[s]) - dy * (px - sx0[s])) < 0) winding--
                }
                val dist = Math.sqrt(best)
                val signed = if (winding != 0) dist else -dist
                val v = 0.5 + signed / (2.0 * distanceRange)
                alpha[row * width + col] = (v.coerceIn(0.0, 1.0) * 255.0 + 0.5).toInt().toByte()
            }
        }
        return Sdf(width, height, alpha, -left, top, advanceUnits * scale)
    }

    @Suppress("unused")
    private fun near(a: Double, b: Double) = abs(a - b) < 1e-9
}
