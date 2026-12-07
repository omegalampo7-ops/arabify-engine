package com.omega.arabify

import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.Deflater
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FontAnalyzerTest {
    private val dir = File("src/main/assets/fonts/catalog")
    private fun profile(name: String) = FontAnalyzer.analyze(File(dir, name).readBytes())

    @Test
    fun everyCatalogCandidateCoversArabicCoreAndPresentationForms() {
        val names = dir.listFiles { f -> f.name.endsWith(".ttf") }!!.map { it.name }.sorted()
        assertTrue("no catalog fonts found in " + dir.absolutePath, names.size >= 7)
        for (name in names) {
            val p = profile(name)
            assertTrue(name + " lacks Arabic core: " + p.arabicGlyphs, p.hasArabicCore)
        }
    }

    @Test
    fun amiriHasFullPresentationFormsB() {
        val p = profile("amiri-regular.ttf")
        assertTrue(p.presentationFormsB > 100)
        assertTrue(p.supports(0xFEED))
        assertTrue(p.familyName == "Amiri")
    }

    @Test
    fun boldVariantsReportHeavierWeight() {
        assertTrue(profile("tajawal-bold.ttf").weightClass > profile("tajawal-regular.ttf").weightClass)
    }

    @Test
    fun proportionalCatalogFontsAreNotMonospace() {
        assertTrue(!profile("amiri-regular.ttf").monospace)
        assertTrue(!profile("tajawal-regular.ttf").monospace)
    }

    @Test
    fun format4DoesNotTreatNotdefAsArabicGlyphCoverage() {
        val delta = (0x10000 - 0x0627) and 0xFFFF // U+0627 maps to glyph zero
        val profile = FontAnalyzer.analyze(fontWithCmap(format4Cmap(Cmap4Segment(0x0627, 0x0627, delta))))
        assertFalse(profile.supports(0x0627))
        assertEquals(0, profile.arabicGlyphs)
    }

    @Test
    fun format4GlyphArrayResolvesNonzeroAndNotdefMappingsIndividually() {
        val profile = FontAnalyzer.analyze(
            fontWithCmap(format4Cmap(Cmap4Segment(0x0627, 0x0628, glyphIds = listOf(1, 0))))
        )
        assertTrue(profile.supports(0x0627))
        assertFalse(profile.supports(0x0628))
        assertEquals(1, profile.arabicGlyphs)
    }

    @Test
    fun format12SkipsNotdefStartGlyphButKeepsFollowingMappings() {
        val profile = FontAnalyzer.analyze(fontWithCmap(format12Cmap(0x0627, 0x0628, 0)))
        assertFalse(profile.supports(0x0627))
        assertTrue(profile.supports(0x0628))
        assertEquals(1, profile.arabicGlyphs)
    }

    @Test(expected = FontAnalyzer.FontParseException::class)
    fun rejectsFormat4GlyphIdsOutsideMaxpGlyphCount() {
        val delta = (99 - 0x0627) and 0xFFFF
        FontAnalyzer.analyze(fontWithCmap(format4Cmap(Cmap4Segment(0x0627, 0x0627, delta))))
    }

    @Test(expected = FontAnalyzer.FontParseException::class)
    fun rejectsFormat12GlyphIdsOutsideMaxpGlyphCount() {
        FontAnalyzer.analyze(fontWithCmap(format12Cmap(0x0627, 0x0627, 4)))
    }

    @Test(expected = FontAnalyzer.FontParseException::class)
    fun rejectsGarbage() {
        FontAnalyzer.analyze(ByteArray(64) { 7 })
    }

    @Test(expected = FontAnalyzer.FontParseException::class)
    fun rejectsTruncatedWoffTableDirectory() {
        val bytes = ByteArray(44)
        put32(bytes, 0, 0x774F4646L)
        put32(bytes, 4, 0x00010000L)
        put32(bytes, 8, bytes.size.toLong())
        put16(bytes, 12, 1)
        FontAnalyzer.analyze(bytes)
    }

    @Test(expected = FontAnalyzer.FontParseException::class)
    fun rejectsOversizedWoffTableBeforeAllocation() {
        FontAnalyzer.analyze(woff(0x7FFFFFFFL))
    }

    @Test(expected = FontAnalyzer.FontParseException::class)
    fun rejectsOutOfRangeSfntTableOffset() {
        val bytes = ByteArray(28)
        put32(bytes, 0, 0x00010000L)
        put16(bytes, 4, 1)
        System.arraycopy("head".toByteArray(Charsets.US_ASCII), 0, bytes, 12, 4)
        put32(bytes, 20, 0xFFFFFFF0L)
        put32(bytes, 24, 64L)
        FontAnalyzer.analyze(bytes)
    }

    @Test(expected = FontAnalyzer.FontParseException::class)
    fun rejectsWoffDecompressionLengthMismatch() {
        val deflater = Deflater()
        val original = ByteArray(100) { 65 }
        deflater.setInput(original)
        deflater.finish()
        val buffer = ByteArray(1024)
        val count = deflater.deflate(buffer)
        deflater.end()
        val compressed = buffer.copyOf(count)
        assertTrue(compressed.size < 99)
        FontAnalyzer.analyze(woff(99L, compressed))
    }

    private data class Cmap4Segment(
        val start: Int,
        val end: Int,
        val delta: Int = 0,
        val glyphIds: List<Int>? = null,
    )

    private fun fontWithCmap(cmap: ByteArray): ByteArray {
        val tables = FontAnalyzer.decodeTables(TinyFont.build("Cmap regression")).second.toMutableMap()
        tables["cmap"] = cmap
        return FontMergerSfntTools.toSfnt(tables)
    }

    private fun format4Cmap(vararg input: Cmap4Segment): ByteArray {
        val segments = input.sortedBy { it.start } + Cmap4Segment(0xFFFF, 0xFFFF, delta = 1)
        val count = segments.size
        val rangeBase = 16 + count * 6
        val glyphArrayStart = 16 + count * 8
        val glyphArray = ByteArrayOutputStream()
        val rangeOffsets = IntArray(count)

        segments.forEachIndexed { index, segment ->
            val glyphs = segment.glyphIds ?: return@forEachIndexed
            require(glyphs.size == segment.end - segment.start + 1)
            rangeOffsets[index] = glyphArrayStart + glyphArray.size() - (rangeBase + index * 2)
            glyphs.forEach { writeU16(glyphArray, it) }
        }

        val length = glyphArrayStart + glyphArray.size()
        val out = ByteArrayOutputStream()
        writeU16(out, 4)
        writeU16(out, length)
        writeU16(out, 0) // language
        writeU16(out, count * 2)
        var power = 1
        var selector = 0
        while (power * 2 <= count) {
            power *= 2
            selector++
        }
        val searchRange = power * 2
        writeU16(out, searchRange)
        writeU16(out, selector)
        writeU16(out, count * 2 - searchRange)
        segments.forEach { writeU16(out, it.end) }
        writeU16(out, 0) // reservedPad
        segments.forEach { writeU16(out, it.start) }
        segments.forEach { writeU16(out, it.delta) }
        rangeOffsets.forEach { writeU16(out, it) }
        out.write(glyphArray.toByteArray())
        return wrapCmap(out.toByteArray(), encoding = 1)
    }

    private fun format12Cmap(first: Int, last: Int, firstGlyph: Int): ByteArray {
        val subtable = ByteArrayOutputStream()
        writeU16(subtable, 12)
        writeU16(subtable, 0)
        writeU32(subtable, 28)
        writeU32(subtable, 0) // language
        writeU32(subtable, 1) // one group
        writeU32(subtable, first.toLong())
        writeU32(subtable, last.toLong())
        writeU32(subtable, firstGlyph.toLong())
        return wrapCmap(subtable.toByteArray(), encoding = 10)
    }

    private fun wrapCmap(subtable: ByteArray, encoding: Int): ByteArray {
        val out = ByteArrayOutputStream()
        writeU16(out, 0) // version
        writeU16(out, 1) // encoding record count
        writeU16(out, 3) // Windows platform
        writeU16(out, encoding)
        writeU32(out, 12)
        out.write(subtable)
        return out.toByteArray()
    }

    private fun writeU16(out: ByteArrayOutputStream, value: Int) {
        out.write((value ushr 8) and 0xFF)
        out.write(value and 0xFF)
    }

    private fun writeU32(out: ByteArrayOutputStream, value: Long) {
        out.write(((value ushr 24) and 0xFF).toInt())
        out.write(((value ushr 16) and 0xFF).toInt())
        out.write(((value ushr 8) and 0xFF).toInt())
        out.write((value and 0xFF).toInt())
    }

    private fun woff(originalLength: Long, payload: ByteArray = byteArrayOf(1, 2, 3, 4)): ByteArray {
        val bytes = ByteArray(64 + payload.size)
        put32(bytes, 0, 0x774F4646L)
        put32(bytes, 4, 0x00010000L)
        put32(bytes, 8, bytes.size.toLong())
        put16(bytes, 12, 1)
        put16(bytes, 14, 0)
        put32(bytes, 16, 32L * 1024L * 1024L)
        System.arraycopy("head".toByteArray(Charsets.US_ASCII), 0, bytes, 44, 4)
        put32(bytes, 48, 64L)
        put32(bytes, 52, payload.size.toLong())
        put32(bytes, 56, originalLength)
        System.arraycopy(payload, 0, bytes, 64, payload.size)
        return bytes
    }

    private fun put16(bytes: ByteArray, offset: Int, value: Int) {
        bytes[offset] = (value ushr 8).toByte()
        bytes[offset + 1] = value.toByte()
    }

    private fun put32(bytes: ByteArray, offset: Int, value: Long) {
        bytes[offset] = (value ushr 24).toByte()
        bytes[offset + 1] = (value ushr 16).toByte()
        bytes[offset + 2] = (value ushr 8).toByte()
        bytes[offset + 3] = value.toByte()
    }
}
