package com.omega.arabify

/**
 * Layer A coverage checks from the Arabic L10N standard:
 *
 * - A8: a "translation" that is still Latin script is not a translation. Above the threshold of Latin
 *   letters it is reported as untranslated, never quietly accepted.
 * - A9: a Latin run inside an Arabic string is the classic machine-translation failure: a name that
 *   should have been transliterated, or a phrase that was never translated. Whitelisted brands and
 *   names pass; everything else is flagged for review.
 *
 * Both report. Neither edits: choosing between a transliteration and a kept Latin name is a human call
 * that depends on the game's policy.
 */
object ArabicCoverageGate {

    enum class Verdict { ARABIC, MIXED, UNTRANSLATED }

    data class Coverage(
        val verdict: Verdict,
        val arabicLetters: Int,
        val latinLetters: Int,
        val latinRuns: List<String>,
    ) {
        val untranslated: Boolean get() = verdict == Verdict.UNTRANSLATED
    }

    /** Default share of Latin letters at which a string counts as not translated at all. */
    const val UNTRANSLATED_LATIN_SHARE = 0.8

    private val LATIN_RUN = Regex("[A-Za-z][A-Za-z'\\u2019-]{2,}")

    fun arabicLetters(text: String): Int = text.count { ArabicStyleLint.isArabicLetter(it) }

    /** Presentation forms (FB50-FDFF, FE70-FEFF): compatibility codepoints that must never be written. */
    fun presentationForms(text: String): Int =
        text.count { it in '\uFB50'..'\uFDFF' || it in '\uFE70'..'\uFEFF' }

    fun latinLetters(text: String): Int = text.count { it in 'A'..'Z' || it in 'a'..'z' }

    /**
     * A8. [keepLatin] holds the terms the game decided to keep in Latin (brands, engine names); a string
     * made only of those is a deliberate choice, not a missed translation.
     */
    fun untranslated(text: String, keepLatin: Set<String> = emptySet(), threshold: Double = UNTRANSLATED_LATIN_SHARE): Boolean {
        val arabic = arabicLetters(text)
        val latin = latinLetters(text)
        if (latin == 0) return false
        if (arabic > 0) return false
        if (latin.toDouble() / (latin + arabic) < threshold) return false
        val words = text.split(Regex("[^A-Za-z']+")).filter { it.isNotBlank() }
        return !(words.isNotEmpty() && words.all { word -> keepLatin.any { it.equals(word, ignoreCase = true) } })
    }

    /**
     * A9. Latin runs of three letters or more inside a string that also has Arabic. Runs that are
     * whitelisted, or that sit inside a placeholder or a URL, are not reported.
     */
    fun latinRuns(text: String, keepLatin: Set<String> = emptySet()): List<String> {
        if (arabicLetters(text) == 0) return emptyList()
        val scrubbed = stripTokens(text)
        return LATIN_RUN.findAll(scrubbed)
            .map { it.value }
            .filter { run -> keepLatin.none { it.equals(run, ignoreCase = true) } }
            .toList()
    }

    fun coverage(text: String, keepLatin: Set<String> = emptySet()): Coverage {
        val arabic = arabicLetters(text)
        val latin = latinLetters(text)
        val runs = latinRuns(text, keepLatin)
        val verdict = when {
            untranslated(text, keepLatin) -> Verdict.UNTRANSLATED
            runs.isNotEmpty() -> Verdict.MIXED
            else -> Verdict.ARABIC
        }
        return Coverage(verdict, arabic, latin, runs)
    }

    /** Placeholders, URLs and file paths are code, not prose, so a Latin run inside them is not a defect. */
    private fun stripTokens(text: String): String {
        var out = text
        out = out.replace(Regex("%(\\d+\\$)?[-#+ 0,(]*\\d*(\\.\\d+)?[A-Za-z]"), " ")
        // Android's engine (ICU) rejects a bare closing brace; the JVM tolerates it, so a JVM test cannot
        // catch this. That difference cost 3,342 strings on the Mindustry run: "Syntax error in regexp pattern
        // near index 9". Every brace here is escaped.
        out = out.replace(Regex("\\{[^{}]*\\}"), " ")
        out = out.replace(Regex("<[^<>]*>"), " ")
        out = out.replace(Regex("https?://\\S+"), " ")
        out = out.replace(Regex("\\S*/\\S*"), " ")
        out = out.replace(Regex("\\S+\\.(png|jpg|jpeg|json|txt|xml|html|css|js|kt|java|unity|asset|bundle|dll|so|apk)\\b"), " ")
        return out
    }
}
