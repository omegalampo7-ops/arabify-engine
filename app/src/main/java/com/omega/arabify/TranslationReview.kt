package com.omega.arabify

/**
 * Pre-build review of one translated string. It catches what a reader would
 * catch in two seconds. It does not judge meaning or grammar.
 */
internal object TranslationReview {
    private val arabicLetter = Regex("[\\u0600-\\u06FF\\u0750-\\u077F\\uFB50-\\uFDFF\\uFE70-\\uFEFF]")
    private val protectedSyntax = Regex("%(?:[0-9]+\\$)?[-#+0,(<]*[0-9]*(?:\\.[0-9]+)?[a-zA-Z]|\\$\\{[^}]+\\}|\\{[^{}]+\\}|<[^>]+>|\\[[^\\]\\[\\n]{0,64}\\]|__ARABIFY_[A-Za-z0-9_]*__|\\\\[nt]")
    private val latinWord = Regex("[A-Za-z]{3,}")
    private val punctuation = Regex("[\\p{P}\\p{S}\\s]+")

    fun review(source: String, output: String, glossary: GameGlossary?): List<String> {
        val flags = mutableListOf<String>()
        val cleaned = protectedSyntax.replace(output, " ")
        val hasArabic = arabicLetter.containsMatchIn(cleaned)

        // 1. Repeated adjacent token (also across a line break).
        val tokens = cleaned.split(Regex("\\s+")).map { it.trim { c -> !c.isLetterOrDigit() } }.filter { it.isNotEmpty() }
        for (i in 1 until tokens.size) {
            if (tokens[i].length >= 3 && tokens[i] == tokens[i - 1]) { flags += "repeated_adjacent_token"; break }
        }
        // 2. Glossary violation: the source has a game term and the glossary Arabic is missing.
        if (glossary != null) {
            val missing = glossary.termsIn(source).filter { !output.contains(it.ar) }
            if (missing.isNotEmpty()) flags += "glossary_violation"
        }
        // 3. Leftover English inside Arabic output (proper names on the keep list are fine).
        val keep = glossary?.keepEnglish.orEmpty()
        val leftovers = latinWord.findAll(cleaned).map { it.value.lowercase() }.filter { it !in keep }.toList()
        if (hasArabic && leftovers.isNotEmpty()) flags += "leftover_english"
        if (!hasArabic && source.trim().split(Regex("\\s+")).size >= 2 && leftovers.isNotEmpty()) flags += "untranslated"
        // 4. Mixed direction: Latin words between Arabic words, or a line that starts with Latin in Arabic text.
        if (hasArabic) {
            val forDirection = if (keep.isEmpty()) cleaned else Regex("(?i)\\b(?:" + keep.joinToString("|") { Regex.escape(it) } + ")\\b").replace(cleaned, " ")
            val bad = forDirection.lines().any { line ->
                val arCount = arabicLetter.findAll(line).count()
                if (arCount == 0) return@any false
                val firstStrong = line.firstOrNull { it.isLetter() }
                val startsLatin = firstStrong != null && firstStrong in 'A'..'z' && arCount > 3
                val inner = Regex("${arabicLetter.pattern}[\\s]+[A-Za-z]{2,}(?:\\s+[A-Za-z]+)*[\\s]+${arabicLetter.pattern}").containsMatchIn(line)
                startsLatin || inner
            }
            if (bad) flags += "mixed_direction"
        }
        return flags
    }
}

/** Counts where each string came from and what the review flagged. */
internal class GameQuality(val glossary: GameGlossary) {
    val provenance = linkedMapOf("glossary_exact" to 0, "game_glossary_exact" to 0, "phrase_terms" to 0, "game_override" to 0, "mt_with_glossary_terms" to 0, "mt" to 0)
    val flagCounts = sortedMapOf<String, Int>()
    val contexts = sortedMapOf<String, Int>()
    var flaggedStrings = 0
    val samples = mutableListOf<String>()
    /** Per-flag samples ("T:" prefix = the source contained a glossary term). */
    val flagSamples = sortedMapOf<String, MutableList<String>>()
    val skipSamples = mutableListOf<String>()

    fun recordSkip(reason: String, sourceText: String, output: String) {
        if (skipSamples.size < 25) skipSamples += "$reason :: " + sourceText.trim().take(60) + " -> " + output.trim().take(70)
    }
    val phraseBase by lazy { PhraseTermBase(ArabicUiGlossary.terms + glossary.phraseMap()) }

    fun tag(key: String?, value: String): StringContext {
        val c = StringContextTagger.classify(key, value)
        contexts[c.name] = (contexts[c.name] ?: 0) + 1
        return c
    }

    fun record(source: Provenance, sourceText: String, output: String) {
        provenance[source.label] = (provenance[source.label] ?: 0) + 1
        val flags = TranslationReview.review(sourceText, output, glossary)
        if (flags.isNotEmpty()) {
            flaggedStrings++
            flags.forEach { flagCounts[it] = (flagCounts[it] ?: 0) + 1 }
            val tag = if (glossary.termsIn(sourceText).isNotEmpty()) "T:" else "-:"
            for (f in flags) {
                val l = flagSamples.getOrPut(f) { mutableListOf() }
                if (l.size < 30) l += tag + sourceText.trim().take(60) + " -> " + output.trim().take(80)
            }
            if (samples.size < 12) samples += flags.joinToString("+") + " :: " + sourceText.trim().take(50) + " -> " + output.trim().take(70)
        }
    }

    enum class Provenance(val label: String) {
        GLOSSARY_EXACT("glossary_exact"), GAME_OVERRIDE("game_override"), GAME_EXACT("game_glossary_exact"), PHRASE("phrase_terms"),
        MT_TERMS("mt_with_glossary_terms"), MT("mt")
    }

    fun summary(): String {
        val total = provenance.values.sum().coerceAtLeast(1)
        fun pct(n: Int) = "%.1f%%".format(100.0 * n / total)
        val glossaryShare = provenance["glossary_exact"]!! + provenance["game_glossary_exact"]!! + provenance["phrase_terms"]!! + provenance["game_override"]!!
        return "game=${glossary.name} glossaryNativeReviewed=${glossary.nativeReviewed} strings=$total glossaryOnly=$glossaryShare(${pct(glossaryShare)}) " +
            "mtWithGlossaryTerms=${provenance["mt_with_glossary_terms"]}(${pct(provenance["mt_with_glossary_terms"]!!)}) " +
            "mtOnly=${provenance["mt"]}(${pct(provenance["mt"]!!)}) flagged=$flaggedStrings(${pct(flaggedStrings)}) " +
            "breakdown=$provenance flags=$flagCounts contexts=$contexts" +
            " " + ArabicUiGlossary.reviewSummary
    }
}
