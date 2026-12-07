package com.omega.arabify

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * A15: the font's OpenType feature tables have to carry the Arabic shaping features the shaper asks
 * for. HarfBuzz activates init, medi, fina, isol, rlig, calt, ccmp and locl from GSUB and mark, mkmk,
 * curs and kern from GPOS by default; a font that lacks them produces disconnected or badly placed
 * Arabic no matter how correct the text is, and no amount of string work fixes it.
 *
 * The check reads the `arab` script's LangSys feature indices, so a feature that exists only for
 * Latin does not count as Arabic coverage.
 */
object ArabicFontFeatures {

    /**
     * Features the shaper needs and a real Arabic font always registers. Measured on Amiri and
     * Vazirmatn: both carry these.
     */
    val REQUIRED_GSUB = listOf("init", "medi", "fina", "rlig", "ccmp")
    val REQUIRED_GPOS = listOf("mark", "mkmk")

    /**
     * Features the standard also names, which real fonts often leave out because the default glyph is
     * already the isolated form (`isol`), because contextual alternates are optional (`calt`), because
     * the font is single-locale (`locl`), or because it is a Naskh font whose joining lives in GSUB
     * rather than in cursive attachment (`curs`). Measured on Amiri and Vazirmatn. Reported, not rejected.
     */
    val EXPECTED_GSUB = listOf("isol", "calt", "locl")
    val EXPECTED_GPOS = listOf("curs", "kern")

    data class Assessment(
        val hasArabicScript: Boolean,
        val gsub: Set<String>,
        val gpos: Set<String>,
    ) {
        val missingGsub: List<String> get() = REQUIRED_GSUB.filter { it !in gsub }
        val missingGpos: List<String> get() = REQUIRED_GPOS.filter { it !in gpos }
        val absentExpectedGsub: List<String> get() = EXPECTED_GSUB.filter { it !in gsub }
        val absentExpectedGpos: List<String> get() = EXPECTED_GPOS.filter { it !in gpos }
        val ok: Boolean get() = hasArabicScript && missingGsub.isEmpty() && missingGpos.isEmpty()
    }

    fun assess(bytes: ByteArray): Assessment {
        val gsub = arabFeatureTags(bytes, "GSUB")
        val gpos = arabFeatureTags(bytes, "GPOS")
        val hasArabic = gsub != null || gpos != null
        return Assessment(hasArabic, gsub.orEmpty(), gpos.orEmpty())
    }

    /** The feature tags the `arab` script's language systems reference, or null when there is none. */
    private fun arabFeatureTags(bytes: ByteArray, tableTag: String): Set<String>? {
        val table = findTable(bytes, tableTag) ?: return null
        val data = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
        val offset = table.first
        val limit = offset + table.second
        if (offset < 0 || table.second < 10 || limit > bytes.size) return null
        val scriptListOffset = u16(data, offset + 4)
        val featureListOffset = u16(data, offset + 6)
        if (scriptListOffset == 0 || featureListOffset == 0) return null

        val featureList = offset + featureListOffset
        if (featureList + 2 > limit) return null
        val featureCount = u16(data, featureList)
        if (featureCount !in 1..4096 || featureList.toLong() + 2L + featureCount * 6L > limit) return null
        val tagsByIndex = (0 until featureCount).map { i ->
            String(bytes, featureList + 2 + i * 6, 4, Charsets.US_ASCII)
        }

        val scriptList = offset + scriptListOffset
        if (scriptList + 2 > limit) return null
        val scriptCount = u16(data, scriptList)
        if (scriptCount !in 1..1024 || scriptList.toLong() + 2L + scriptCount * 6L > limit) return null

        for (i in 0 until scriptCount) {
            val record = scriptList + 2 + i * 6
            if (String(bytes, record, 4, Charsets.US_ASCII) != "arab") continue
            val relative = u16(data, record + 4)
            if (relative == 0) continue
            val script = scriptList + relative
            if (script < scriptList || script + 4 > limit) continue
            val langSysOffsets = mutableListOf<Int>()
            val defaultLangSys = u16(data, script)
            if (defaultLangSys > 0) langSysOffsets += script + defaultLangSys
            val langSysCount = u16(data, script + 2)
            for (j in 0 until langSysCount.coerceAtMost(64)) {
                val langRecord = script + 4 + j * 6
                if (langRecord + 6 > limit) break
                val langOffset = u16(data, langRecord + 4)
                if (langOffset > 0) langSysOffsets += script + langOffset
            }

            val tags = mutableSetOf<String>()
            for (langSys in langSysOffsets) {
                if (langSys + 6 > limit) continue
                val requiredFeatureIndex = u16(data, langSys + 2)
                if (requiredFeatureIndex != 0xFFFF) tagsByIndex.getOrNull(requiredFeatureIndex)?.let { tags += it }
                val indexCount = u16(data, langSys + 4)
                for (k in 0 until indexCount.coerceAtMost(512)) {
                    val at = langSys + 6 + k * 2
                    if (at + 2 > limit) break
                    val featureIndex = u16(data, at)
                    tagsByIndex.getOrNull(featureIndex)?.let { tags += it }
                }
            }
            return tags
        }
        return null
    }

    private fun findTable(bytes: ByteArray, wantedTag: String): Pair<Int, Int>? {
        if (bytes.size < 12) return null
        val data = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
        val tableCount = u16(data, 4)
        if (tableCount !in 1..256 || 12L + tableCount * 16L > bytes.size) return null
        for (i in 0 until tableCount) {
            val record = 12 + i * 16
            if (String(bytes, record, 4, Charsets.US_ASCII) != wantedTag) continue
            val offset = data.getInt(record + 8)
            val length = data.getInt(record + 12)
            if (offset < 0 || length < 10 || offset.toLong() + length > bytes.size) return null
            return offset to length
        }
        return null
    }

    private fun u16(data: ByteBuffer, offset: Int): Int = data.getShort(offset).toInt() and 0xFFFF
}
