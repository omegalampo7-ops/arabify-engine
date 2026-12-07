package com.omega.arabify

/**
 * A19 and A20: a glossary term has one preferred form and a small set of allowed forms, and the game uses
 * the same form everywhere. A per-string check cannot see the second failure, which is why this one takes
 * the whole file: a term rendered two different ways in one file reads as two different things.
 *
 * Using an allowed form is not an error. Using a form the glossary does not list is. Mixing forms inside
 * one file is a finding on the file, not on the string, and the report names every variant it saw.
 */
object ArabicGlossaryConsistency {

    data class Term(val english: String, val preferred: String, val allowed: Set<String> = emptySet()) {
        val permitted: Set<String> get() = allowed + preferred
    }

    data class Entry(val key: String, val source: String, val translated: String)

    data class Finding(val code: String, val detail: String)

    fun checkFile(entries: List<Entry>, terms: List<Term>): List<Finding> {
        val findings = mutableListOf<Finding>()

        for (term in terms) {
            val forms = mutableMapOf<String, MutableList<String>>()
            for (entry in entries) {
                if (!entry.source.contains(term.english, ignoreCase = true)) continue
                // Matching runs on the normalized copy, never on the shipped text: a term written with a
                // different hamza or a final ya still matches the glossary entry it belongs to.
                val used = term.permitted.filter { ArabicNormalizer.contains(entry.translated, it) }
                if (used.isEmpty()) {
                    findings += Finding(
                        "A19_term_form_not_allowed",
                        "${entry.key}: ${term.english} reads without any permitted form of ${term.preferred}",
                    )
                    continue
                }
                forms.getOrPut(used.first()) { mutableListOf() } += entry.key
            }
            if (forms.size > 1) {
                val variants = forms.entries.joinToString(", ") { (form, keys) -> "$form (${keys.joinToString("/")})" }
                findings += Finding("A20_term_inconsistent", "${term.english}: $variants")
            }
        }
        return findings
    }
}
