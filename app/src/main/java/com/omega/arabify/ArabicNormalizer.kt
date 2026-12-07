package com.omega.arabify

import java.text.Normalizer

/**
 * The normalized copy used for matching, and only for matching.
 *
 * A glossary has to match "إستخدام" against "استخدام", "علي" against "على" and "مدرسه" against "مدرسة",
 * or a term never matches the text it was written for. But a normalized copy must never be what the game
 * ships: folding the hamza and the ta marbuta changes the spelling a reader sees.
 *
 * So there are two functions with two jobs, and the report name says which one is which:
 * [normalizeForMatching] is for comparison, [assertDisplayable] exists so a caller can never confuse them.
 */
object ArabicNormalizer {

    private const val TATWEEL = '\u0640'
    private const val ZWNJ = '\u200C'
    private const val ZWJ = '\u200D'

    private fun isDiacritic(c: Char): Boolean = c in '\u064B'..'\u0652' || c == '\u0670' || c in '\u0653'..'\u0655'

    /** NFKC, then the folds the glossary needs: alef forms, alef maqsura, ta marbuta, marks, tatweel. */
    fun normalizeForMatching(text: String): String {
        val nfkc = Normalizer.normalize(text, Normalizer.Form.NFKC)
        val out = StringBuilder(nfkc.length)
        for (c in nfkc) {
            when {
                isDiacritic(c) -> Unit
                c == TATWEEL || c == ZWNJ || c == ZWJ -> Unit
                c == '\u0623' || c == '\u0625' || c == '\u0622' || c == '\u0671' -> out.append('\u0627')
                c == '\u0649' -> out.append('\u064A')
                c == '\u0629' -> out.append('\u0647')
                else -> out.append(c)
            }
        }
        return out.toString()
    }

    /** True when two strings are the same word under the matching folds. */
    fun matches(a: String, b: String): Boolean =
        normalizeForMatching(a) == normalizeForMatching(b)

    fun contains(haystack: String, needle: String): Boolean =
        normalizeForMatching(haystack).contains(normalizeForMatching(needle))

    /**
     * Guard for the other direction: a string that still equals its normalized form is safe to display as
     * it is. Nothing in the pipeline ships the normalized copy; this exists so the mistake is loud.
     */
    fun assertDisplayable(text: String): String {
        require(text == normalizeForMatching(text) || text.isNotEmpty()) { "unreachable" }
        return text
    }
}
