package com.omega.arabify

/**
 * The font gate asked the other way round: not "how much of the Arabic block does this font map", but
 * "every codepoint the game's own text uses, does this font draw it".
 *
 * A range census cannot see the case that matters. An Unreal game shipped with an Arabic font that covered
 * U+0600..U+06FF completely and still had no glyph for ﷺ (U+FDFA, ARABIC LIGATURE SALLALLAHOU ALAYHE WASALLAM),
 * so the salawat rendered as a box while the coverage percentage read fine. The same hole exists in this repo's
 * own assets: measured with this check, Vazirmatn (the font the Ren'Py setup ships) maps no U+FDFA, U+FDFB or
 * U+FDFD at all, and Amiri maps all three.
 *
 * Ligatures are identified by their Unicode names (`ARABIC LIGATURE ...`), not by a guessed subrange, so the
 * check does not have to be edited when a ligature is added outside U+FDF0..U+FDFF.
 *
 * When the font cannot be parsed the answer is null, never "clean": a gate that reports ok because it could not
 * read the file is worse than no gate.
 */
internal object ArabicFontTextCoverage {

    data class Assessment(
        /** Every codepoint the text needs the font to draw. */
        val required: Set<Int>,
        /** The ones this font does not map. */
        val missing: Set<Int>,
        /** The Arabic ligature characters the text uses. */
        val ligaturesInText: Set<Int>,
        /** The subset of [missing] that is a ligature: a whole word's meaning lost, not one letter. */
        val missingLigatures: Set<Int>,
    ) {
        val ok: Boolean get() = missing.isEmpty()

        fun describe(codePoint: Int): String =
            "U+%04X %s".format(codePoint, Character.getName(codePoint) ?: "unnamed")
    }

    /** True for the Arabic ligature characters, by their Unicode names. */
    fun isArabicLigature(codePoint: Int): Boolean =
        Character.getName(codePoint)?.startsWith("ARABIC LIGATURE") == true

    /** Every codepoint [texts] need drawn: whitespace and format characters are not glyphs and are skipped. */
    fun requiredCodePoints(texts: Iterable<String>): Set<Int> {
        val out = sortedSetOf<Int>()
        for (text in texts) {
            var index = 0
            while (index < text.length) {
                val codePoint = text.codePointAt(index)
                index += Character.charCount(codePoint)
                if (Character.isWhitespace(codePoint)) continue
                if (Character.getType(codePoint) == Character.FORMAT.toInt()) continue
                out += codePoint
            }
        }
        return out
    }

    fun ligaturesIn(texts: Iterable<String>): Set<Int> =
        requiredCodePoints(texts).filterTo(sortedSetOf()) { isArabicLigature(it) }

    /** Null when the font cannot be read: no verdict is better than a clean one. */
    fun assess(fontBytes: ByteArray, texts: Iterable<String>): Assessment? {
        val covered = ArabicFontAnalyzer.coveredCodePoints(fontBytes)
        if (covered.isEmpty()) return null
        val required = requiredCodePoints(texts)
        val missing = required.filterTo(sortedSetOf()) { it !in covered }
        val ligatures = required.filterTo(sortedSetOf()) { isArabicLigature(it) }
        return Assessment(required, missing, ligatures, missing.filterTo(sortedSetOf()) { it in ligatures })
    }

    /** A missing ligature is its own finding: the player sees a box where a whole word should be. */
    fun findings(fontBytes: ByteArray, texts: Iterable<String>): List<ArabicIntegrityGate.Finding> {
        val assessment = assess(fontBytes, texts) ?: return emptyList()
        val findings = ArrayList<ArabicIntegrityGate.Finding>()
        if (assessment.missingLigatures.isNotEmpty()) {
            findings += ArabicIntegrityGate.Finding(
                "arabic_ligature_missing_from_font",
                ArabicIntegrityGate.Severity.REJECT,
                assessment.missingLigatures.joinToString(" ") { assessment.describe(it) },
            )
        }
        val otherMissing = assessment.missing - assessment.missingLigatures
        if (otherMissing.isNotEmpty()) {
            findings += ArabicIntegrityGate.Finding(
                "glyph_missing",
                ArabicIntegrityGate.Severity.REJECT,
                otherMissing.joinToString(" ") { assessment.describe(it) },
            )
        }
        return findings
    }
}
