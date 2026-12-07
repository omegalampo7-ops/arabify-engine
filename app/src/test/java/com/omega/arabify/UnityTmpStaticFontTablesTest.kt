package com.omega.arabify

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotNull
import org.junit.Test

/**
 * Refusal paths for the static TMP table reader. The positive, byte-exact
 * coverage lives in the real-game lane test; these cases pin the honest
 * failure behavior so a structural doubt can never turn into a guess.
 */
class UnityTmpStaticFontTablesTest {

    @Test
    fun rejectsPayloadsShorterThanTheModeField() {
        assertNull(UnityTmpStaticFontTables.parse(ByteArray(0), 0, true))
        assertNull(UnityTmpStaticFontTables.parse(ByteArray(64), 0, true))
        assertNull(UnityTmpStaticFontTables.parse(ByteArray(64), -1, true))
        assertNull(UnityTmpStaticFontTables.parse(ByteArray(64), 62, true))
    }

    @Test
    fun rejectsImplausibleGlyphCount() {
        val payload = minimalHeader(glyphCount = 100_000)
        assertNull(UnityTmpStaticFontTables.parse(payload, 0, true))
    }

    @Test
    fun rejectsTrailingBytesAfterTheLastField() {
        // A payload whose walk lands one byte short of its end is refused:
        // an unexplained trailing byte means the layout assumption is wrong.
        val payload = emptyAssetPayload() + ByteArray(1)
        assertNull(UnityTmpStaticFontTables.parse(payload, 0, true))
    }

    @Test
    fun acceptsTheMinimalEmptyAssetShape() {
        val payload = emptyAssetPayload()
        val tables = UnityTmpStaticFontTables.parse(payload, 0, true)
        assertNotNull(tables)
        tables!!
        assertEquals(0, tables.glyphs.size)
        assertEquals(0, tables.characters.size)
        assertEquals(payload.size, tables.endOffset)
    }

    private fun minimalHeader(glyphCount: Int): ByteArray {
        val buffer = ByteBuffer.allocate(64).order(ByteOrder.LITTLE_ENDIAN)
        buffer.putInt(0, 0) // mode
        buffer.putInt(4, 0) // InternalDynamicOS
        buffer.putInt(8, glyphCount)
        return buffer.array()
    }

    /** One atlas texture, empty tables, empty legacy lists, null legacy atlas. */
    private fun emptyAssetPayload(): ByteArray {
        val buffer = ByteBuffer.allocate(1024).order(ByteOrder.LITTLE_ENDIAN)
        var offset = 0
        fun int(value: Int) {
            buffer.putInt(offset, value)
            offset += 4
        }
        int(0) // m_AtlasPopulationMode
        int(0) // InternalDynamicOS
        int(0) // glyph table
        int(0) // character table
        int(1) // atlas textures
        int(0) // texture fileId
        buffer.putLong(offset, 9L)
        offset += 8
        int(0) // atlasTextureIndex
        int(0) // isMultiAtlasTexturesEnabled
        int(1) // getFontFeatures
        int(0) // clearDynamicDataOnBuild
        int(512) // atlasWidth
        int(512) // atlasHeight
        int(9) // atlasPadding
        int(4169) // atlasRenderMode
        int(0) // used rects
        int(1) // free rects
        int(0); int(0); int(511); int(511)
        int(0) // multiple substitution
        int(0) // ligatures
        int(0) // pair adjustments
        int(0) // mark to base
        int(0) // mark to mark
        int(0) // shouldReimportFontFeatures
        int(0) // fallback font assets
        int(10) // font weight table
        offset += 10 * 24
        int(10) // second weight array
        offset += 10 * 24
        buffer.putFloat(offset, 0f); offset += 4 // normalStyle
        buffer.putFloat(offset, 0f); offset += 4 // normalSpacingOffset
        buffer.putFloat(offset, 0.75f); offset += 4 // boldStyle
        buffer.putFloat(offset, 7f); offset += 4 // boldSpacing
        int(35) // italicStyle
        int(10) // tabSize
        int(0) // legacy face info name (empty)
        offset += 20 * 4 // legacy numerics
        int(0) // legacy glyph info list
        int(0) // legacy kerning table
        int(0) // legacy fallback assets
        int(0) // legacy atlas fileId
        buffer.putLong(offset, 0L)
        offset += 8
        return buffer.array().copyOf(offset)
    }

    private fun assertEquals(expected: Int, actual: Int) {
        org.junit.Assert.assertEquals(expected.toLong(), actual.toLong())
    }
}
