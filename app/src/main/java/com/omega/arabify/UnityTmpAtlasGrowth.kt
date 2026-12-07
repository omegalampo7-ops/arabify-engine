package com.omega.arabify

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Grows the atlas of a static TMP font asset upward. Texture rows are
 * bottom-up, so extra rows appended at the top leave every existing pixel and
 * every existing glyph rect untouched. Only m_AtlasHeight changes and one new
 * free rect covering the new rows is appended to the free list.
 */
internal object UnityTmpAtlasGrowth {
    fun growHeight(
        payload: ByteArray,
        tables: UnityTmpStaticFontTables.Tables,
        longIds: Boolean,
        newHeight: Int,
    ): ByteArray? {
        if (tables.endOffset != payload.size) return null
        if (newHeight <= tables.atlasHeight || newHeight > 16384) return null
        val order = ByteOrder.LITTLE_ENDIAN
        // Layout before the used list: width, height, padding, renderMode, usedCount.
        val heightOffset = tables.usedRectsOffset - 4 * 4
        if (heightOffset < 4) return null
        val buf = ByteBuffer.wrap(payload).order(order)
        if (buf.getInt(heightOffset) != tables.atlasHeight ||
            buf.getInt(heightOffset - 4) != tables.atlasWidth
        ) return null
        val freeCountOffset = tables.freeRectsOffset - 4
        if (buf.getInt(freeCountOffset) != tables.freeGlyphRects.size) return null
        val freeEnd = tables.freeRectsOffset +
            tables.freeGlyphRects.size * UnityTmpStaticFontTables.GLYPH_RECT_BYTES
        if (freeEnd > payload.size) return null

        val rect = ByteBuffer.allocate(UnityTmpStaticFontTables.GLYPH_RECT_BYTES).order(order)
            .putInt(0).putInt(tables.atlasHeight).putInt(tables.atlasWidth)
            .putInt(newHeight - tables.atlasHeight).array()
        val out = java.io.ByteArrayOutputStream(payload.size + rect.size)
        out.write(payload, 0, freeEnd)
        out.write(rect)
        out.write(payload, freeEnd, payload.size - freeEnd)
        val result = out.toByteArray()
        val rb = ByteBuffer.wrap(result).order(order)
        rb.putInt(heightOffset, newHeight)
        rb.putInt(freeCountOffset, tables.freeGlyphRects.size + 1)

        val back = UnityTmpStaticFontTables.parse(result, tables.modeOffset, longIds) ?: return null
        if (back.atlasHeight != newHeight || back.atlasWidth != tables.atlasWidth ||
            back.atlasPadding != tables.atlasPadding ||
            back.atlasRenderMode != tables.atlasRenderMode ||
            back.glyphs != tables.glyphs || back.characters != tables.characters ||
            back.usedGlyphRects != tables.usedGlyphRects ||
            back.freeGlyphRects != tables.freeGlyphRects +
            UnityTmpStaticFontTables.Rect(0, tables.atlasHeight, tables.atlasWidth, newHeight - tables.atlasHeight)
        ) return null
        return result
    }

    /** Appends zero rows (empty SDF) on top of an Alpha8 atlas, keeping every old byte in place. */
    fun growAlpha8(atlas: ByteArray, width: Int, oldHeight: Int, newHeight: Int): ByteArray? {
        if (atlas.size != width * oldHeight || newHeight <= oldHeight) return null
        val out = ByteArray(width * newHeight)
        System.arraycopy(atlas, 0, out, 0, atlas.size)
        return out
    }
}
