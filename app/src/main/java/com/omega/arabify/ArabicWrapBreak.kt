package com.omega.arabify

/**
 * A word broken in the middle by the line wrapper.
 *
 * Arabic joins its letters, so a break inside a word does not look like a hyphenated word: the two halves are
 * drawn as separate words in their joined forms, and the reader sees "المكت ب" instead of "المكتب". Some engines
 * do this by default because their line breaker is space-based and knows nothing about Arabic joining (Cocos is
 * the reported one), and no string-level check catches it afterwards, because every character is still correct.
 *
 * So this check runs on the wrapped output, after layout: a line that ends in an Arabic letter while the next
 * one begins with an Arabic letter was split mid-word, unless a space sits at the boundary.
 *
 * Nothing in this pipeline wraps text yet, so nothing calls this from the asset path. It is here for the engines
 * whose wrapper output the pipeline does see, and for tests that prove a wrapper does not do this.
 */
internal object ArabicWrapBreak {

    data class Split(val lineIndex: Int, val left: String, val right: String) {
        val word: String get() = left + right
    }

    fun isArabicLetter(codePoint: Int): Boolean = when (codePoint) {
        in 0x0620..0x064A, in 0x066E..0x06D3, in 0x06D5..0x06FF,
        in 0x0750..0x077F, in 0x08A0..0x08FF,
        in 0xFB50..0xFDFF, in 0xFE70..0xFEFF,
        -> true
        else -> false
    }

    /** The breaks that fell inside a word, one per pair of adjacent lines. */
    fun splits(lines: List<String>): List<Split> {
        val out = ArrayList<Split>()
        for (index in 0 until lines.size - 1) {
            val line = lines[index]
            val next = lines[index + 1]
            val last = line.lastOrNull()?.code
            val first = next.firstOrNull()?.code
            if (last == null || first == null) continue
            if (!isArabicLetter(last) || !isArabicLetter(first)) continue
            out += Split(index, trailingArabic(line), leadingArabic(next))
        }
        return out
    }

    fun findings(lines: List<String>): List<ArabicIntegrityGate.Finding> =
        splits(lines).map {
            ArabicIntegrityGate.Finding(
                "word_split_at_wrap",
                ArabicIntegrityGate.Severity.REJECT,
                "line ${it.lineIndex + 1} ends inside ${it.word}",
            )
        }

    private fun trailingArabic(line: String): String {
        var start = line.length
        while (start > 0 && isArabicLetter(line.codePointBefore(start))) start -= Character.charCount(line.codePointBefore(start))
        return line.substring(start)
    }

    private fun leadingArabic(line: String): String {
        var end = 0
        while (end < line.length && isArabicLetter(line.codePointAt(end))) end += Character.charCount(line.codePointAt(end))
        return line.substring(0, end)
    }

    /**
     * The last position at or before [limit] where a line may be cut without splitting a grapheme cluster.
     *
     * Wrapping by character count is what produces the broken words above and worse: a cut between a base
     * letter and its mark moves the mark onto whatever ends up first on the next line, a cut inside a ZWJ
     * sequence separates the letters that were meant to join, and a cut between a surrogate pair leaves an
     * unpaired half that renders as nothing. Positions are UTF-16 indices.
     *
     * Returns 0 when nothing before [limit] is a safe cut, so the caller can decide to overflow the line
     * rather than break a cluster. It does not decide where words end: a caller that wants word boundaries
     * combines this with its own word finder.
     */
    fun safeBreak(text: String, limit: Int): Int {
        var at = minOf(limit, text.length)
        while (at > 0 && !isClusterBoundary(text, at)) at--
        return at
    }

    private fun isClusterBoundary(text: String, at: Int): Boolean {
        if (at <= 0 || at >= text.length) return true
        if (Character.isHighSurrogate(text[at - 1]) && Character.isLowSurrogate(text[at])) return false
        val before = text.codePointBefore(at)
        val after = text.codePointAt(at)
        if (ArabicShaper.isArabicMark(after)) return false
        if (after == ZWJ || after == ZWNJ || before == ZWJ) return false
        if (after in 0xFE00..0xFE0F || after in 0xE0100..0xE01EF) return false
        return true
    }

    private const val ZWJ = 0x200D
    private const val ZWNJ = 0x200C
}
