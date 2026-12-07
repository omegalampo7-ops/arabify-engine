package com.omega.arabify

/**
 * Runs the two file-level review checks the pipeline already had but never called: glossary consistency (one
 * preferred form per term, a small set of allowed forms, the same form everywhere in the file) and register
 * consistency (one register for the UI, one per speaker).
 *
 * Both are file-level because a per-string check cannot see either failure: a term rendered two ways in one file
 * reads as two different things, and a character who switches between MSA and dialect between two lines reads as
 * two different people.
 *
 * The checks report; they do not block. A wrong form is a finding for review, and the choice of register belongs
 * to the game's own style guide.
 */
internal object ArabicFileReview {

    data class Entry(val key: String, val source: String, val translated: String, val speaker: String? = null)

    /** Findings from both checks, as report lines, in the order the checks produce them. */
    fun findings(
        entries: List<Entry>,
        terms: List<ArabicGlossaryConsistency.Term> = emptyList(),
    ): List<String> {
        if (entries.isEmpty()) return emptyList()
        val glossary = if (terms.isEmpty()) emptyList() else ArabicGlossaryConsistency.checkFile(
            entries.map { ArabicGlossaryConsistency.Entry(it.key, it.source, it.translated) },
            terms,
        )
        val register = ArabicRegisterConsistency.checkFile(
            entries.map { ArabicRegisterConsistency.Entry(it.key, it.translated, it.speaker) },
        )
        return glossary.map { "${it.code}: ${it.detail}" } + register.map { "${it.code}: ${it.detail}" }
    }

    /**
     * Glossary terms the reviewed glossaries can vouch for. Only reviewed entries are used: an unreviewed term has no
     * preferred form to hold a file to, so checking against it would report findings nobody agreed to.
     */
    fun reviewedTerms(glossary: GameGlossary): List<ArabicGlossaryConsistency.Term> =
        glossary.terms.filter { it.reviewed }.map { ArabicGlossaryConsistency.Term(it.en, it.ar, setOf(it.arDef)) }
}
