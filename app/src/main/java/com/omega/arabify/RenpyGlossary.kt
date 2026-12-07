package com.omega.arabify

import java.io.File

/**
 * A per-game glossary: the English term and the Arabic rendering the game has agreed to use.
 *
 * The tool does not rewrite a translation to match. It checks the ones that are already Arabic and
 * says where the agreed rendering is missing, because silently swapping a word inside a sentence can
 * break the grammar around it. What the glossary buys is that the same term is the same word
 * everywhere, and that a disagreement is visible instead of being buried in the file.
 *
 * English terms match on word boundaries and ignore case. Arabic terms match as a substring: Arabic
 * attaches prefixes and suffixes to the word itself, so a word-boundary rule would miss `اللعبة` when
 * the glossary says `لعبة`, and a rule that missed real uses would be worse than a loose one.
 */
internal object RenpyGlossary {
    data class Term(val english: String, val arabic: String)

    data class Finding(val file: String, val line: Int, val term: Term, val actual: String)

    data class Result(val terms: Int, val used: Int, val findings: List<Finding>)

    fun read(file: File): List<Term> {
        val terms = ArrayList<Term>()
        file.forEachLine { line ->
            if (line.isBlank() || line.startsWith("#")) return@forEachLine
            val tab = line.indexOf('\t')
            require(tab > 0 && tab < line.length - 1) { "glossary line needs english<TAB>arabic: $line" }
            terms += Term(line.substring(0, tab).trim(), line.substring(tab + 1).trim())
        }
        return terms
    }

    /** One file's units, checked against the glossary. Only units already in Arabic are judged. */
    fun check(fileName: String, text: String, terms: List<Term>): Pair<Int, List<Finding>> {
        var used = 0
        val findings = ArrayList<Finding>()
        for (entry in RenpyTranslation.parse(text)) {
            val translated = currentTranslation(text, entry) ?: continue
            if (!translated.any { it in '\u0600'..'\u06FF' }) continue
            for (term in terms) {
                if (!mentions(entry.original, term.english)) continue
                if (translated.contains(term.arabic)) {
                    used++
                } else {
                    findings += Finding(fileName, entry.startLine + 1, term, translated)
                }
            }
        }
        return used to findings
    }

    /** The literal as it stands in the file now: the translation for a filled unit. */
    private fun currentTranslation(text: String, entry: RenpyTranslation.Entry): String? {
        val line = text.split("\n").getOrNull(entry.startLine) ?: return null
        val quoted = line.substringAfter('"', "").substringBeforeLast('"', "")
        return RenpyTranslation.unescape(quoted)
    }

    private fun mentions(text: String, term: String): Boolean =
        Regex("\\b" + Regex.escape(term) + "\\b", RegexOption.IGNORE_CASE).containsMatchIn(text)
}
