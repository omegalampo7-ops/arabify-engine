package com.omega.arabify

/**
 * A17: everything the source says that carries meaning has to survive into the target, and nothing that
 * the source does not say may appear. Omission and hallucination are two different failures, so they get
 * two different codes: a missing number is a line the player cannot trust, an invented one is a line that
 * says something the game never said.
 *
 * Numbers are compared as digit runs with placeholders stripped, so a count that was translated away and a
 * count that was invented are both visible. Names are compared as Latin runs; a name the game keeps in
 * Latin must still be there, and a Latin run that the source never had is an invented name.
 */
object ArabicContentCoverage {

    data class Finding(val code: String, val detail: String)

    private val DIGITS = Regex("[0-9]+")
    private val LATIN_NAME = Regex("\\b[A-Z][A-Za-z]{2,}\\b")

    private fun stripPlaceholders(text: String): String {
        var out = text
        out = out.replace(Regex("%(\\d+\\$)?[-#+ 0,(]*\\d*(\\.\\d+)?[a-zA-Z]"), " ")
        // Escaped closing braces: Android's ICU engine rejects a bare "}", the JVM does not.
        out = out.replace(Regex("\\{\\d+\\}"), " ")
        out = out.replace(Regex("\\{[A-Za-z_][A-Za-z0-9_]*\\}"), " ")
        out = out.replace(Regex("<[^<>]*>"), " ")
        out = out.replace(Regex("https?://\\S+"), " ")
        out = out.replace(Regex("\\S*/\\S*"), " ")
        return out
    }

    fun check(source: String, translated: String, keepLatin: Set<String> = emptySet()): List<Finding> {
        val findings = mutableListOf<Finding>()
        val sourceText = stripPlaceholders(source)
        val translatedText = stripPlaceholders(translated)

        val sourceNumbers = DIGITS.findAll(sourceText).map { it.value }.toSet()
        val translatedNumbers = DIGITS.findAll(translatedText).map { it.value }.toSet()
        for (number in sourceNumbers - translatedNumbers) {
            findings += Finding("A17_number_missing", number)
        }
        for (number in translatedNumbers - sourceNumbers) {
            findings += Finding("A17_number_added", number)
        }

        val sourceNames = LATIN_NAME.findAll(sourceText).map { it.value }.toSet()
        val translatedNames = LATIN_NAME.findAll(translatedText).map { it.value }.toSet()
        for (name in sourceNames.filter { sourceName -> keepLatin.any { it.equals(sourceName, ignoreCase = true) } }) {
            if (translatedNames.none { it.equals(name, ignoreCase = true) }) {
                findings += Finding("A17_name_missing", name)
            }
        }
        for (name in translatedNames - sourceNames) {
            if (keepLatin.none { it.equals(name, ignoreCase = true) }) {
                findings += Finding("A17_name_added", name)
            }
        }
        return findings
    }
}
