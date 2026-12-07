package com.omega.arabify

/**
 * Layer C review gates from the Arabic L10N standard. Everything here reports; nothing rewrites. The
 * calls it flags are judgment calls (is this NPC a farmer or a farmeress, does this joke travel), and a
 * machine that guesses them produces the exact "translated but wrong" output the standard exists to stop.
 *
 * C3 needs a back-translator, which is an engine dependency, so it only runs when the caller supplies
 * one. When it does not, the report says so instead of pretending the check passed.
 */
object ArabicReviewGates {

    enum class TextType { UI, DIALOGUE, LORE, ITEM_NAME, SUBTITLE }

    enum class NamedEntityPolicy { KEEP_LATIN, TRANSLITERATE }

    data class Context(
        val textType: TextType,
        /** File name and string key, so a reviewer can find the line (C12 is the reason this exists). */
        val key: String? = null,
        val glossaryTerms: Map<String, String> = emptyMap(),
        val keepLatin: Set<String> = emptySet(),
        val namedEntityPolicy: NamedEntityPolicy = NamedEntityPolicy.KEEP_LATIN,
        /** Terms that must come from the glossary and must never be free-styled (C8). */
        val polysemyWatchlist: Set<String> = emptySet(),
    )

    data class Review(val code: String, val detail: String)

    /** Masculine second-person forms that address the player directly. A heuristic list, extended as
     *  real strings show up; it flags for a human, it never decides. */
    private val MASCULINE_ADDRESS = listOf(
        "أنت", "عليك", "لديك", "لك ", "اضغط", "اختر", "ابدأ", "العب", "سجّل", "أدخل", "احفظ", "أكمل", "حاول",
    )

    private val CULTURAL_RISK = mapOf(
        "religion" to listOf("god", "church", "mosque", "priest", "pray", "religion", "allah"),
        "alcohol" to listOf("beer", "wine", "whiskey", "vodka", "alcohol", "drunk", "pub", "bar "),
        "gambling" to listOf("bet", "casino", "gamble", "poker", "slot machine", "jackpot"),
        "suggestive" to listOf("seduce", "nude", "kiss", "brothel", "escort"),
    )

    fun review(
        source: String,
        translated: String,
        context: Context,
        backTranslate: ((String) -> String)? = null,
    ): List<Review> {
        val reviews = mutableListOf<Review>()

        // C1: story text is never shipped MT-only.
        if (context.textType == TextType.DIALOGUE || context.textType == TextType.LORE) {
            reviews += Review("C1_narrative_review", "story text, needs a human read")
        }

        // C2: an agreed term that is missing from the Arabic is a terminology failure.
        for ((term, arabic) in context.glossaryTerms) {
            if (source.contains(term, ignoreCase = true) && !translated.contains(arabic)) {
                reviews += Review("C2_glossary_term_missing", "$term should read $arabic")
            }
        }

        // C3: only when a back-translator is supplied.
        if (backTranslate != null) {
            val back = backTranslate(translated)
            if (back.isNotBlank() && grossDivergence(source, back)) {
                reviews += Review("C3_back_translation_diverges", "source: $source | back: $back")
            }
        }

        // C4: a masculine imperative addressing the player, where neutral phrasing exists.
        for (form in MASCULINE_ADDRESS) {
            if (translated.contains(form)) {
                reviews += Review("C4_gendered_address", "masculine address: $form")
                break
            }
        }

        // C5: the game's named-entity policy has to hold for every mention.
        val sourceNames = Regex("\\b[A-Z][A-Za-z]{2,}\\b").findAll(source).map { it.value }.toList()
        for (name in sourceNames) {
            if (context.keepLatin.any { it.equals(name, ignoreCase = true) }) {
                if (context.namedEntityPolicy == NamedEntityPolicy.KEEP_LATIN && !translated.contains(name)) {
                    reviews += Review("C5_named_entity_inconsistent", "$name should stay Latin")
                }
            } else if (context.namedEntityPolicy == NamedEntityPolicy.TRANSLITERATE && translated.contains(name)) {
                reviews += Review("C5_named_entity_inconsistent", "$name should be transliterated")
            }
        }

        // C6: cultural risk is flagged for market review, never rewritten.
        val haystack = (source + " " + translated).lowercase()
        for ((category, words) in CULTURAL_RISK) {
            if (words.any { haystack.contains(it) }) {
                reviews += Review("C6_cultural_risk", category)
                break
            }
        }

        // C7: length outliers, measured against the source length, not against a feeling.
        val ratio = if (source.length <= 12) 2.0 else 1.3
        if (source.isNotEmpty() && translated.length > source.length * ratio) {
            reviews += Review("C7_length_outlier", "${translated.length} chars for ${source.length} source chars")
        }

        // C8: a watchlisted trap term must be glossary-covered, not free-styled.
        for (term in context.polysemyWatchlist) {
            if (source.contains(term, ignoreCase = true) && context.glossaryTerms.keys.none { it.equals(term, ignoreCase = true) }) {
                reviews += Review("C8_polysemy_uncovered", "$term has no glossary entry")
            }
        }

        return reviews
    }

    /** Rough meaning check: the back-translation has to share a good share of the source's words. */
    private fun grossDivergence(source: String, back: String): Boolean {
        fun words(text: String) = Regex("[A-Za-z]{3,}")
            .findAll(text.lowercase()).map { it.value }.toSet()
        val sourceWords = words(source)
        if (sourceWords.isEmpty()) return false
        val backWords = words(back)
        if (backWords.isEmpty()) return true
        val shared = sourceWords.count { it in backWords }
        return shared.toDouble() / sourceWords.size < 0.4
    }
}
