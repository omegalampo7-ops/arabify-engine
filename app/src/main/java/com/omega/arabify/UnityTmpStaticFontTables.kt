package com.omega.arabify

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Byte-exact reader for the static/dynamic TMP_FontAsset tables that follow
 * m_AtlasPopulationMode in the ugui 2.0 (Unity 6) player layout.
 *
 * This is the foundation of static SDF atlas regeneration: before any glyph
 * can be added, the glyph table, character table, atlas texture list, atlas
 * geometry and rect pools have to be read back exactly as the runtime will.
 * Every field below was measured on the real pinned payloads (NeonDrop and
 * Flappy Bappy ship 6 static and 2 dynamic assets); the reader refuses
 * (returns null) on any structural doubt instead of guessing, and it requires
 * the walk to land exactly on the end of the payload.
 *
 * Measured record geometry (all little-endian, ids 8 bytes on v39 files):
 * - Glyph: 52 bytes - index u32, 5 metric floats, 4 rect ints, scale float,
 *   atlasIndex int, class-definition int.
 * - TMP_Character: 16 bytes - elementType u32, unicode u32, glyphIndex u32,
 *   scale float.
 * - Texture2D[]: count, then PPtr (fileId int + pathId).
 * - GlyphRect: 4 ints.
 * - GlyphPairAdjustmentRecord: 44 bytes; mark records: 32 bytes; multiple
 *   substitution: target u32 + glyph list; ligature: glyph list + ligature u32.
 *
 * Two consecutive 10x24 PPtr arrays sit between the fallback list and the
 * style block (m_FontWeightTable is one of them; the second is unresolved but
 * always present, count-prefixed and empty in every pinned asset). They are
 * read generically as count-prefixed arrays and preserved verbatim by any
 * writer.
 */
internal object UnityTmpStaticFontTables {

    const val GLYPH_RECORD_BYTES = 52
    const val CHARACTER_RECORD_BYTES = 16
    const val GLYPH_RECT_BYTES = 16
    const val PAIR_ADJUSTMENT_RECORD_BYTES = 44
    const val MARK_RECORD_BYTES = 32
    const val FONT_WEIGHT_PAIR_BYTES = 24

    data class Glyph(
        val index: Long,
        val width: Float,
        val height: Float,
        val bearingX: Float,
        val bearingY: Float,
        val advance: Float,
        val rectX: Int,
        val rectY: Int,
        val rectWidth: Int,
        val rectHeight: Int,
        val scale: Float,
        val atlasIndex: Int,
        val classDefinitionType: Int,
    )

    data class Character(
        val elementType: Int,
        val unicode: Int,
        val glyphIndex: Long,
        val scale: Float,
    )

    data class TextureReference(val fileId: Int, val pathId: Long)

    data class Rect(val x: Int, val y: Int, val width: Int, val height: Int)

    data class Tables(
        /** Payload offset of the m_AtlasPopulationMode int this parse started from. */
        val modeOffset: Int,
        val internalDynamicOs: Boolean,
        val glyphs: List<Glyph>,
        val characters: List<Character>,
        val atlasTextures: List<TextureReference>,
        val atlasTextureIndex: Int,
        val isMultiAtlasTexturesEnabled: Boolean,
        val getFontFeatures: Boolean,
        val clearDynamicDataOnBuild: Boolean,
        val atlasWidth: Int,
        val atlasHeight: Int,
        val atlasPadding: Int,
        val atlasRenderMode: Int,
        val usedGlyphRects: List<Rect>,
        val freeGlyphRects: List<Rect>,
        val multipleSubstitutionRecords: Int,
        val ligatureRecords: Int,
        val glyphPairAdjustmentRecords: Int,
        val markToBaseRecords: Int,
        val markToMarkRecords: Int,
        val fallbackFontAssets: List<TextureReference>,
        val fontWeightTableCount: Int,
        val secondWeightArrayCount: Int,
        val normalStyle: Float,
        val normalSpacingOffset: Float,
        val boldStyle: Float,
        val boldSpacing: Float,
        val italicStyle: Int,
        val tabSize: Int,
        val legacyFaceInfoName: String,
        val legacyPointSize: Float,
        val legacyCharacterCount: Int,
        val legacyGlyphInfoCount: Int,
        val legacyKerningPairCount: Int,
        val legacyFallbackAssetCount: Int,
        val legacyAtlasReference: TextureReference,
        /** Offset where the glyph table starts (the mode int precedes it). */
        val glyphTableOffset: Int,
        /** Offset where the character table starts. */
        val characterTableOffset: Int,
        /** Offset where the used-rect list starts. */
        val usedRectsOffset: Int,
        /** Offset where the free-rect list starts. */
        val freeRectsOffset: Int,
        /** Offset one past the last byte this reader consumed; must equal payload size. */
        val endOffset: Int,
    )

    private const val MAX_TABLE_COUNT = 65_535
    private const val MAX_GLYPH_LIST_LENGTH = 65_535
    private const val MAX_STRING_LENGTH = 8_192
    private const val MAX_ATLAS_DIMENSION = 65_536
    private const val MIN_ATLAS_DIMENSION = 8
    private const val MAX_GLYPH_SCALE = 8f
    private const val LEGACY_FACE_INFO_NUMERIC_BYTES = 20 * 4

    /**
     * Parses the tables of a Unity 6 TMP_FontAsset payload starting at its
     * m_AtlasPopulationMode int. Returns null when any structural doubt
     * remains, when a legacy list this reader has not measured is non-empty,
     * or when the walk does not land exactly on the payload end.
     */
    fun parse(payload: ByteArray, modeOffset: Int, longIds: Boolean): Tables? {
        if (modeOffset < 0 || modeOffset + 4 > payload.size) return null
        val order = ByteOrder.LITTLE_ENDIAN
        val buffer = ByteBuffer.wrap(payload).order(order)
        var offset = modeOffset + 4

        fun int(): Int? {
            if (offset + 4 > payload.size) return null
            val value = buffer.getInt(offset)
            offset += 4
            return value
        }

        fun float(): Float? {
            if (offset + 4 > payload.size) return null
            val value = buffer.getFloat(offset)
            offset += 4
            if (!value.isFinite()) return null
            return value
        }

        fun skip(bytes: Int): Boolean {
            if (bytes < 0 || offset + bytes > payload.size) return false
            offset += bytes
            return true
        }

        fun pointer(): TextureReference? {
            if (offset + 4 + (if (longIds) 8 else 4) > payload.size) return null
            val fileId = buffer.getInt(offset)
            offset += 4
            val pathId = if (longIds) {
                val value = buffer.getLong(offset)
                offset += 8
                value
            } else {
                val value = buffer.getInt(offset).toLong()
                offset += 4
                value
            }
            return TextureReference(fileId, pathId)
        }

        fun string(): String? {
            val length = int() ?: return null
            if (length < 0 || length > MAX_STRING_LENGTH || offset + length > payload.size) {
                return null
            }
            val value = String(payload, offset, length, Charsets.UTF_8)
            offset += length
            val padding = (4 - (offset % 4)) % 4
            return if (skip(padding)) value else null
        }

        fun rects(count: Int): List<Rect>? {
            if (count < 0 || count > MAX_TABLE_COUNT) return null
            if (offset + count * GLYPH_RECT_BYTES > payload.size) return null
            val out = ArrayList<Rect>(count)
            repeat(count) {
                out += Rect(
                    buffer.getInt(offset),
                    buffer.getInt(offset + 4),
                    buffer.getInt(offset + 8),
                    buffer.getInt(offset + 12),
                )
                offset += GLYPH_RECT_BYTES
            }
            return out
        }

        fun glyphList(): Boolean {
            // Variable-length glyph-id list used inside substitution records.
            val count = int() ?: return false
            if (count < 0 || count > MAX_GLYPH_LIST_LENGTH) return false
            return skip(count * 4)
        }

        val internalDynamicOs = when (int() ?: return null) {
            0 -> false
            1 -> true
            else -> return null
        }

        val glyphCount = int() ?: return null
        if (glyphCount < 0 || glyphCount > MAX_TABLE_COUNT) return null
        val glyphTableOffset = offset
        if (offset + glyphCount * GLYPH_RECORD_BYTES > payload.size) return null
        val glyphs = ArrayList<Glyph>(glyphCount)
        repeat(glyphCount) {
            glyphs += Glyph(
                index = buffer.getInt(offset).toLong() and 0xFFFFFFFFL,
                width = buffer.getFloat(offset + 4),
                height = buffer.getFloat(offset + 8),
                bearingX = buffer.getFloat(offset + 12),
                bearingY = buffer.getFloat(offset + 16),
                advance = buffer.getFloat(offset + 20),
                rectX = buffer.getInt(offset + 24),
                rectY = buffer.getInt(offset + 28),
                rectWidth = buffer.getInt(offset + 32),
                rectHeight = buffer.getInt(offset + 36),
                scale = buffer.getFloat(offset + 40),
                atlasIndex = buffer.getInt(offset + 44),
                classDefinitionType = buffer.getInt(offset + 48),
            )
            offset += GLYPH_RECORD_BYTES
        }

        val characterCount = int() ?: return null
        if (characterCount < 0 || characterCount > MAX_TABLE_COUNT) return null
        val characterTableOffset = offset
        if (offset + characterCount * CHARACTER_RECORD_BYTES > payload.size) return null
        val characters = ArrayList<Character>(characterCount)
        repeat(characterCount) {
            characters += Character(
                elementType = buffer.getInt(offset),
                unicode = buffer.getInt(offset + 4),
                glyphIndex = buffer.getInt(offset + 8).toLong() and 0xFFFFFFFFL,
                scale = buffer.getFloat(offset + 12),
            )
            offset += CHARACTER_RECORD_BYTES
        }

        val textureCount = int() ?: return null
        if (textureCount < 0 || textureCount > MAX_TABLE_COUNT) return null
        val atlasTextures = ArrayList<TextureReference>(textureCount)
        repeat(textureCount) {
            atlasTextures += pointer() ?: return null
        }

        val atlasTextureIndex = int() ?: return null
        val multiAtlas = when (val flag = int()) {
            0 -> false
            1 -> true
            else -> return null
        }
        val getFontFeatures = when (val flag = int()) {
            0 -> false
            1 -> true
            else -> return null
        }
        val clearDynamicData = when (val flag = int()) {
            0 -> false
            1 -> true
            else -> return null
        }
        val atlasWidth = int() ?: return null
        val atlasHeight = int() ?: return null
        val atlasPadding = int() ?: return null
        val atlasRenderMode = int() ?: return null
        if (atlasWidth !in MIN_ATLAS_DIMENSION..MAX_ATLAS_DIMENSION ||
            atlasHeight !in MIN_ATLAS_DIMENSION..MAX_ATLAS_DIMENSION ||
            atlasPadding < 0 || atlasPadding > 256 ||
            atlasTextureIndex < -1 || atlasTextureIndex > textureCount ||
            atlasRenderMode < 0
        ) {
            return null
        }

        val usedCount = int() ?: return null
        val usedRectsOffset = offset
        val usedRects = rects(usedCount) ?: return null
        val freeCount = int() ?: return null
        val freeRectsOffset = offset
        val freeRects = rects(freeCount) ?: return null
        if (usedRects.any { !it.inAtlas(atlasWidth, atlasHeight) } ||
            freeRects.any { !it.inAtlas(atlasWidth, atlasHeight) }
        ) {
            return null
        }

        // FontFeatureTable: five serialized lists in declaration order.
        val multipleSubstitutionRecords = int() ?: return null
        if (multipleSubstitutionRecords !in 0..MAX_TABLE_COUNT) return null
        repeat(multipleSubstitutionRecords) {
            skip(4) // targetGlyphIndex
            if (!glyphList()) return null
        }
        val ligatureRecords = int() ?: return null
        if (ligatureRecords !in 0..MAX_TABLE_COUNT) return null
        repeat(ligatureRecords) {
            if (!glyphList()) return null
            skip(4) // ligatureGlyphID
        }
        val pairAdjustmentRecords = int() ?: return null
        if (pairAdjustmentRecords !in 0..MAX_TABLE_COUNT ||
            !skip(pairAdjustmentRecords * PAIR_ADJUSTMENT_RECORD_BYTES)
        ) {
            return null
        }
        val markToBaseRecords = int() ?: return null
        if (markToBaseRecords !in 0..MAX_TABLE_COUNT ||
            !skip(markToBaseRecords * MARK_RECORD_BYTES)
        ) {
            return null
        }
        val markToMarkRecords = int() ?: return null
        if (markToMarkRecords !in 0..MAX_TABLE_COUNT ||
            !skip(markToMarkRecords * MARK_RECORD_BYTES)
        ) {
            return null
        }

        val shouldReimportFontFeatures = int() ?: return null
        if (shouldReimportFontFeatures !in 0..1) return null

        val fallbackCount = int() ?: return null
        if (fallbackCount !in 0..MAX_TABLE_COUNT) return null
        val fallbackFontAssets = ArrayList<TextureReference>(fallbackCount)
        repeat(fallbackCount) {
            fallbackFontAssets += pointer() ?: return null
        }

        val fontWeightTableCount = int() ?: return null
        if (fontWeightTableCount !in 0..MAX_TABLE_COUNT ||
            !skip(fontWeightTableCount * FONT_WEIGHT_PAIR_BYTES)
        ) {
            return null
        }
        val secondWeightArrayCount = int() ?: return null
        if (secondWeightArrayCount !in 0..MAX_TABLE_COUNT ||
            !skip(secondWeightArrayCount * FONT_WEIGHT_PAIR_BYTES)
        ) {
            return null
        }

        val normalStyle = float() ?: return null
        val normalSpacingOffset = float() ?: return null
        val boldStyle = float() ?: return null
        val boldSpacing = float() ?: return null
        val italicStyle = int() ?: return null
        val tabSize = int() ?: return null
        if (italicStyle !in 0..255 || tabSize !in 0..255) return null

        // Legacy FaceInfo_Legacy: name string, then 20 int/float slots.
        val legacyFaceInfoName = string() ?: return null
        if (offset + LEGACY_FACE_INFO_NUMERIC_BYTES > payload.size) return null
        val legacyPointSize = buffer.getFloat(offset)
        val legacyCharacterCount = buffer.getInt(offset + 8)
        if (!legacyPointSize.isFinite()) return null
        skip(LEGACY_FACE_INFO_NUMERIC_BYTES)

        // Legacy lists: TMP_Glyph records and KerningPair records were never
        // seen non-empty on real assets, and their record sizes are unmeasured.
        // Refusing keeps the reader honest instead of inventing geometry.
        val legacyGlyphInfoCount = int() ?: return null
        if (legacyGlyphInfoCount != 0) return null
        val legacyKerningPairCount = int() ?: return null
        if (legacyKerningPairCount != 0) return null
        val legacyFallbackAssetCount = int() ?: return null
        if (legacyFallbackAssetCount != 0) return null
        val legacyAtlasReference = pointer() ?: return null

        if (offset != payload.size) return null

        return Tables(
            modeOffset = modeOffset,
            internalDynamicOs = internalDynamicOs,
            glyphs = glyphs,
            characters = characters,
            atlasTextures = atlasTextures,
            atlasTextureIndex = atlasTextureIndex,
            isMultiAtlasTexturesEnabled = multiAtlas,
            getFontFeatures = getFontFeatures,
            clearDynamicDataOnBuild = clearDynamicData,
            atlasWidth = atlasWidth,
            atlasHeight = atlasHeight,
            atlasPadding = atlasPadding,
            atlasRenderMode = atlasRenderMode,
            usedGlyphRects = usedRects,
            freeGlyphRects = freeRects,
            multipleSubstitutionRecords = multipleSubstitutionRecords,
            ligatureRecords = ligatureRecords,
            glyphPairAdjustmentRecords = pairAdjustmentRecords,
            markToBaseRecords = markToBaseRecords,
            markToMarkRecords = markToMarkRecords,
            fallbackFontAssets = fallbackFontAssets,
            fontWeightTableCount = fontWeightTableCount,
            secondWeightArrayCount = secondWeightArrayCount,
            normalStyle = normalStyle,
            normalSpacingOffset = normalSpacingOffset,
            boldStyle = boldStyle,
            boldSpacing = boldSpacing,
            italicStyle = italicStyle,
            tabSize = tabSize,
            legacyFaceInfoName = legacyFaceInfoName,
            legacyPointSize = legacyPointSize,
            legacyCharacterCount = legacyCharacterCount,
            legacyGlyphInfoCount = legacyGlyphInfoCount,
            legacyKerningPairCount = legacyKerningPairCount,
            legacyFallbackAssetCount = legacyFallbackAssetCount,
            legacyAtlasReference = legacyAtlasReference,
            glyphTableOffset = glyphTableOffset,
            characterTableOffset = characterTableOffset,
            usedRectsOffset = usedRectsOffset,
            freeRectsOffset = freeRectsOffset,
            endOffset = offset,
        )
    }

    private fun Rect.inAtlas(atlasWidth: Int, atlasHeight: Int): Boolean =
        x >= 0 && y >= 0 && width >= 0 && height >= 0 &&
            x.toLong() + width <= atlasWidth && y.toLong() + height <= atlasHeight
}
