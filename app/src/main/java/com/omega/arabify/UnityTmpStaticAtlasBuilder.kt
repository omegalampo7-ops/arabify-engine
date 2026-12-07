package com.omega.arabify

/**
 * Builds the Arabic additions to a static TMP SDF asset: grows the atlas,
 * rasterizes glyph SDFs from a TrueType font, packs them, appends glyph and
 * character records and updates the rect pools. Pure bytes in, bytes out.
 *
 * Conventions measured on the real NeonDrop atlas: a glyph occupies a
 * bitmap window of (inner + 2 * padding) with one extra pixel of spacing on
 * the left and bottom; the used rect is that whole cell, the glyph rect
 * is the inner box at cell + padding + 1.
 */
internal object UnityTmpStaticAtlasBuilder {
    data class Result(
        val tmpPayload: ByteArray,
        val atlas: ByteArray,
        val atlasWidth: Int,
        val atlasHeight: Int,
        val addedUnicodes: List<Int>,
        /** Codepoints the font has no glyph for, or that did not fit. */
        val skipped: List<Int>,
    )

    fun build(
        tmpPayload: ByteArray,
        longIds: Boolean,
        atlas: ByteArray,
        fontBytes: ByteArray,
        codepoints: Collection<Int>,
        newHeight: Int,
    ): Result? {
        val modeOffset = (0..600).firstOrNull { UnityTmpStaticFontTables.parse(tmpPayload, it, longIds) != null }
            ?: return null
        val tables = UnityTmpStaticFontTables.parse(tmpPayload, modeOffset, longIds) ?: return null
        if (tables.atlasRenderMode != 4169 || tables.atlasWidth * tables.atlasHeight != atlas.size) return null
        val font = TrueTypeOutlines.parse(fontBytes) ?: return null
        val pad = tables.atlasPadding
        val pointSize = tables.legacyPointSize.toDouble()
        if (pointSize < 8.0) return null

        val have = tables.characters.mapTo(HashSet()) { it.unicode }
        val wanted = codepoints.distinct().sorted().filter { it !in have }
        val skipped = ArrayList<Int>()
        class Item(val cp: Int, val sdf: SdfRasterizer.Sdf, val minX: Double, val bottom: Double, val advance: Int)
        val items = ArrayList<Item>()
        wanted.forEach { cp ->
            val gid = font.glyphId(cp)
            val outline = if (gid != 0) font.outline(gid) else null
            val segments = outline?.let { TrueTypeOutlines.flatten(it) }
            if (segments == null || segments.isEmpty()) { skipped += cp; return@forEach }
            val scale = pointSize / font.unitsPerEm
            val sdf = SdfRasterizer.render(
                segments, font.unitsPerEm, pointSize, pad, pad + 1.0, font.advance(gid)
            )
            if (sdf == null) { skipped += cp; return@forEach }
            val minX = Math.floor(segments.minOf { minOf(it.x0, it.x1) } * scale)
            val bottom = Math.floor(segments.minOf { minOf(it.y0, it.y1) } * scale)
            items += Item(cp, sdf, minX, bottom, Math.round(font.advance(gid) * scale).toInt())
        }
        if (items.isEmpty()) return null

        val grown = UnityTmpAtlasGrowth.growHeight(tmpPayload, tables, longIds, newHeight) ?: return null
        val gt = UnityTmpStaticFontTables.parse(grown, modeOffset, longIds) ?: return null
        val newAtlas = UnityTmpAtlasGrowth.growAlpha8(atlas, tables.atlasWidth, tables.atlasHeight, newHeight)
            ?: return null

        val packed = UnityTmpAtlasPacker.pack(
            gt.atlasWidth, gt.atlasHeight, gt.usedGlyphRects, gt.freeGlyphRects,
            items.mapIndexed { i, it -> UnityTmpAtlasPacker.Request(i, it.sdf.width + 1, it.sdf.height + 1) },
        ) ?: return null
        packed.unplaced.forEach { skipped += items[it.key].cp }

        var nextIndex = (tables.glyphs.maxOfOrNull { it.index } ?: -1L) + 1
        val newGlyphs = ArrayList<UnityTmpStaticFontTables.Glyph>()
        val newChars = ArrayList<UnityTmpStaticFontTables.Character>()
        val added = ArrayList<Int>()
        packed.placements.sortedBy { items[it.key].cp }.forEach { pl ->
            val item = items[pl.key]
            val sdf = item.sdf
            // bitmap window sits one pixel inside the cell (spacing on left/bottom)
            val bx = pl.x + 1
            val by = pl.y + 1
            for (row in 0 until sdf.height) {
                System.arraycopy(sdf.alpha, row * sdf.width, newAtlas, (by + row) * gt.atlasWidth + bx, sdf.width)
            }
            val innerW = sdf.width - 2 * pad
            val innerH = sdf.height - 2 * pad
            newGlyphs += UnityTmpStaticFontTables.Glyph(
                index = nextIndex,
                width = innerW.toFloat(), height = innerH.toFloat(),
                bearingX = item.minX.toFloat(), bearingY = (item.bottom + innerH).toFloat(),
                advance = item.advance.toFloat(),
                rectX = bx + pad, rectY = by + pad, rectWidth = innerW, rectHeight = innerH,
                scale = 1f, atlasIndex = 0, classDefinitionType = 0,
            )
            newChars += UnityTmpStaticFontTables.Character(1, item.cp, nextIndex, 1f)
            added += item.cp
            nextIndex++
        }
        if (newGlyphs.isEmpty()) return null

        val withPools = UnityTmpStaticFontTableWriter.replaceRectPools(
            grown, gt, longIds, packed.usedRects, packed.freeRects
        ) ?: return null
        val pt = UnityTmpStaticFontTables.parse(withPools, modeOffset, longIds) ?: return null
        val finalPayload = UnityTmpStaticFontTableWriter.appendGlyphsAndCharacters(
            withPools, pt, longIds, newGlyphs, newChars
        ) ?: return null
        return Result(finalPayload, newAtlas, gt.atlasWidth, gt.atlasHeight, added, skipped)
    }
}
