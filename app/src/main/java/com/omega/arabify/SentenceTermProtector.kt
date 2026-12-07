package com.omega.arabify

/**
 * A game's own name has to survive the engine inside a sentence, not only as a whole string. The reviewed
 * exact-match path answers a whole value; a sentence like "More information about supporting Minesweeper." went to
 * the engine and came back with the name mangled to «كسات», which a player reads as a typo in the game's own name.
 *
 * So the name is swapped for a marker before the engine sees the sentence and put back afterwards, the same idea the
 * per-game glossary uses for its terms. The marker is restored tolerantly because engines lowercase it, pad it and
 * drop underscores; a marker that does not come back at all is reported as residue so the caller can translate the
 * sentence without protection instead of shipping the junk.
 */
internal object SentenceTermProtector {
    private const val PREFIX = "__ARABIFY_NAME_"

    /** [text] with the names replaced by markers, and the markers with what they stand for. */
    class Protected(val text: String, val terms: List<Pair<String, String>>)

    fun protect(text: String, terms: Map<String, String>): Protected? {
        if (terms.isEmpty() || text.isEmpty()) return null
        val forms = terms.keys.filter { it.isNotBlank() }.sortedByDescending { it.length }
        if (forms.isEmpty()) return null
        val pattern = Regex(
            "(?i)(?<![A-Za-z])(" + forms.joinToString("|") { Regex.escape(it) } + ")(?![A-Za-z])"
        )
        val found = mutableListOf<Pair<String, String>>()
        val out = pattern.replace(text) { m ->
            val arabic = terms[m.value.lowercase()] ?: return@replace m.value
            val marker = "$PREFIX${found.size}__"
            found += marker to arabic
            marker
        }
        return if (found.isEmpty()) null else Protected(out, found)
    }

    /** [text] with the markers back as their Arabic. Tolerant of case, spacing and dropped underscores. */
    fun restore(text: String, terms: List<Pair<String, String>>): String {
        var out = text
        terms.forEachIndexed { index, (_, arabic) ->
            // Surrounding whitespace is never part of the marker: eating it would join the name to the words
            // around it ("supportingكانسة"). Only the underscores the marker itself carries are consumed.
            val re = Regex(
                "(?i)(?<![A-Za-z])_*arabify[\\s_]*name[\\s_]*" + index + "_*(?![0-9])"
            )
            out = re.replace(out, Regex.escapeReplacement(arabic))
        }
        return out
    }

    /** True when a marker the engine did not return is still in the text, so the caller must not ship it. */
    fun hasResidue(text: String): Boolean = text.contains("ARABIFY_NAME", ignoreCase = true)
}
