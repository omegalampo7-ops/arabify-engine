package com.omega.arabify

/**
 * Rules that protect a string the game finishes at runtime.
 *
 * 1. A game that substitutes `{0}` or `%s` replaces text after our pass, and shaping or diacritics added
 *    before that substitution break the substitution in Arabic: the marks land inside the token or the
 *    joined form no longer matches. So a string carrying a runtime slot must arrive unshaped and
 *    unvocalised, and any diacritic in it is a defect.
 * 2. Unnumbered `%s` placeholders cannot be reordered in Arabic, where the verb and object swap places,
 *    so two of them in one string is a defect that cannot be repaired by reordering: the source has to be
 *    numbered. A single unnumbered specifier is fine, and numbered `%1$d` is always fine.
 */
object ArabicRuntimeSafety {

    data class Finding(val code: String, val detail: String)

    private val NUMBERED = Regex("%(\\d+)\\$[-#+ 0,(]*\\d*(\\.\\d+)?[a-zA-Z]")
    private val UNNUMBERED = Regex("%[-#+ 0,(]*\\d*(\\.\\d+)?[a-zA-Z]")
    private val RUNTIME_SLOT = Regex("\\{\\d+\\}|\\{[A-Za-z_][A-Za-z0-9_]*\\}|%[-#+ 0,(]*\\d*(\\.\\d+)?[a-zA-Z]|%%")

    private fun isDiacritic(c: Char): Boolean = c in '\u064B'..'\u0652' || c == '\u0670' || c == '\u0653' || c == '\u0654'

    fun hasRuntimeSlot(text: String): Boolean = RUNTIME_SLOT.containsMatchIn(text)

    /** Diacritic marks, including the Quranic range that a careless model sometimes emits. */
    fun diacriticCount(text: String): Int = text.count { isDiacritic(it) }

    /**
     * A21: diacritics are never added automatically. What the source carries, or what the glossary says, is
     * the only tashkeel allowed through; a translation with more marks than its source had them added.
     */
    fun checkTashkeel(source: String, translated: String): List<Finding> {
        val sourceMarks = diacriticCount(source)
        val translatedMarks = diacriticCount(translated)
        if (translatedMarks > sourceMarks) {
            return listOf(
                Finding(
                    "automatic_tashkeel",
                    "$translatedMarks marks in the output for $sourceMarks in the source",
                ),
            )
        }
        return emptyList()
    }

    fun check(text: String): List<Finding> {
        val findings = mutableListOf<Finding>()

        if (hasRuntimeSlot(text) && text.any { isDiacritic(it) }) {
            findings += Finding(
                "runtime_diacritics_before_substitution",
                "diacritics in a string that carries a runtime slot",
            )
        }

        val unnumbered = UNNUMBERED.findAll(text).count()
        val numbered = NUMBERED.findAll(text).count()
        val unnumberedOnly = unnumbered - numbered
        if (unnumberedOnly >= 2) {
            findings += Finding(
                "unnumbered_multiple_placeholders",
                "$unnumberedOnly unnumbered specifiers cannot be reordered in Arabic",
            )
        }
        return findings
    }
}
