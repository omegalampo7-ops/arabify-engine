package com.omega.arabify

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Line height from the font itself, not from a ratio someone picked.
 *
 * The governing sample is أ (alef with hamza), never ا: in Zain, أ reaches 1.024 em above the baseline where
 * plain alef reaches 0.716, so a line measured on ا clips the marks above it.
 *
 * A font carries two answers and they are not the same question:
 *  - [Basis.CLIP] is `usWinAscent + usWinDescent` from OS/2, the bound the font declares to keep every glyph
 *    and its stacked marks inside the line box. Nothing clips at this height.
 *  - [Basis.TYPOGRAPHIC] is `ascender - descender` from hhea, the spacing the designer meant between lines.
 *
 * Measured on the fonts this repo ships: Amiri is 2.76 em by the clipping bound and 1.758 em by the typographic
 * one, because its win metrics reserve room for fully vocalized naskh; Vazirmatn is 1.4258 em by the clipping
 * bound and 1.5625 em by the typographic one. So the two bases disagree in both directions, and the caller has to
 * say which question it is asking.
 *
 * The fixed numbers in [ArabicTypographyLimits] stay as the floor: a font's own metrics can require more than
 * 1.75, and when the font is unavailable the floor is all we have, which the caller can see from a null.
 */
object ArabicFontMetrics {

    /** The sample that governs the measurement: alef with hamza, not bare alef. */
    const val GOVERNING_SAMPLE = "\u0623"

    /** Which of the font's two answers a line height is measured from. */
    enum class Basis { CLIP, TYPOGRAPHIC }

    data class Metrics(
        val unitsPerEm: Int,
        val winAscent: Int,
        val winDescent: Int,
        val hheaAscender: Int,
        val hheaDescender: Int,
    ) {
        /** What this font needs to keep marks inside the line box, before the fixed floor is applied. */
        val clippingLineHeight: Double get() = (winAscent + winDescent).toDouble() / unitsPerEm

        /** What this font asks for between baselines, before the fixed floor is applied. */
        val typographicLineHeight: Double get() = (hheaAscender - hheaDescender).toDouble() / unitsPerEm

        fun fontLineHeight(basis: Basis): Double = when (basis) {
            Basis.CLIP -> clippingLineHeight
            Basis.TYPOGRAPHIC -> typographicLineHeight
        }
    }

    fun read(bytes: ByteArray): Metrics? {
        val head = findTable(bytes, "head") ?: return null
        val os2 = findTable(bytes, "OS/2") ?: return null
        val hhea = findTable(bytes, "hhea") ?: return null
        val data = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
        val upem = u16(data, head + 18, bytes.size)
        val winAscent = u16(data, os2 + 74, bytes.size)
        val winDescent = u16(data, os2 + 76, bytes.size)
        val hheaAscender = s16(data, hhea + 4, bytes.size)
        val hheaDescender = s16(data, hhea + 6, bytes.size)
        if (upem <= 0) return null
        if (winAscent + winDescent <= 0 && hheaAscender - hheaDescender <= 0) return null
        return Metrics(upem, winAscent, winDescent, hheaAscender, hheaDescender)
    }

    /** The line height to use: the font's requirement when it is larger than the Arabic floor. */
    fun requiredLineHeight(
        bytes: ByteArray,
        heavyTashkeel: Boolean = false,
        basis: Basis = Basis.CLIP,
    ): Double? {
        val metrics = read(bytes) ?: return null
        val floor = ArabicTypographyLimits.requiredLineHeight(heavyTashkeel)
        return maxOf(floor, metrics.fontLineHeight(basis))
    }

    private fun findTable(bytes: ByteArray, wantedTag: String): Int? {
        if (bytes.size < 12) return null
        val data = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
        val tableCount = u16(data, 4, bytes.size)
        if (tableCount !in 1..256 || 12L + tableCount * 16L > bytes.size) return null
        for (i in 0 until tableCount) {
            val record = 12 + i * 16
            if (record + 16 > bytes.size) return null
            if (String(bytes, record, 4, Charsets.US_ASCII) != wantedTag) continue
            val offset = data.getInt(record + 8)
            val length = data.getInt(record + 12)
            if (offset < 0 || length < 10 || offset.toLong() + length > bytes.size) return null
            return offset
        }
        return null
    }

    private fun u16(data: ByteBuffer, offset: Int, size: Int): Int {
        if (offset < 0 || offset + 2 > size) return 0
        return data.getShort(offset).toInt() and 0xFFFF
    }

    private fun s16(data: ByteBuffer, offset: Int, size: Int): Int {
        if (offset < 0 || offset + 2 > size) return 0
        return data.getShort(offset).toInt()
    }
}
