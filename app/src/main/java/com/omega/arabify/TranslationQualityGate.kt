package com.omega.arabify

internal data class TranslationQualityResult(
    val accepted: Boolean,
    val reason: String? = null,
    /** Accepted, but a human should look: the Arabic integrity checks that flagged rather than rejected. */
    val flags: List<String> = emptyList()
)

/**
 * Conservative offline quality gate. It does not claim to be an AI reviewer:
 * it rejects empty output, lost/duplicated/reordered placeholders, newly
 * introduced placeholder syntax, and English-only output for English
 * sentences, while allowing short labels and proper names through.
 */
internal object TranslationQualityGate {
    private val arabic = Regex("[\\u0600-\\u06FF]")

    fun review(source: String, translated: String, expectedTokens: List<String> = emptyList()): TranslationQualityResult {
        if (translated.isBlank()) return TranslationQualityResult(false, "empty_translation")
        if (expectedTokens.any { PlaceholderProtector.countOccurrences(translated, it) == 0 }) {
            return TranslationQualityResult(false, "placeholder_lost")
        }
        if (expectedTokens.any { PlaceholderProtector.countOccurrences(translated, it) > 1 }) {
            return TranslationQualityResult(false, "placeholder_duplicated")
        }
        val markerPositions = expectedTokens.map { translated.indexOf(it) }
        if (markerPositions.zipWithNext().any { (previous, next) -> previous >= next }) {
            return TranslationQualityResult(false, "placeholder_order_changed")
        }
        if (PlaceholderProtector.containsUnprotectedTokens(translated)) {
            return TranslationQualityResult(false, "unexpected_placeholder")
        }
        val sourceHasLatinWords = Regex("[A-Za-z]{3,}").containsMatchIn(source)
        val sourceLooksLikeSentence = source.trim().length >= 12 && source.any(Char::isWhitespace)
        if (sourceHasLatinWords && sourceLooksLikeSentence && !arabic.containsMatchIn(translated)) {
            return TranslationQualityResult(false, "no_arabic_output")
        }
        if (translated.length > maxOf(1200, source.length * 4)) {
            return TranslationQualityResult(false, "unexpected_expansion")
        }
        val integrity = ArabicIntegrityGate.findings(translated)
        integrity.firstOrNull { it.severity == ArabicIntegrityGate.Severity.REJECT }?.let { finding ->
            return TranslationQualityResult(false, finding.check)
        }
        // A8 and A9 from the Arabic standard: coverage failures are reported, never silently passed.
        // A8 cannot reject here on its own, because the engine's own "no arabic at all" check above
        // already refuses the sentence-sized cases, and a short label like OK is a legitimate carry-over.
        val coverage = ArabicCoverageGate.coverage(translated)
        val coverageFlags = buildList {
            if (coverage.untranslated) add("a8_untranslated")
            if (coverage.latinRuns.isNotEmpty()) add("a9_latin_run")
        }
        return TranslationQualityResult(true, flags = integrity.map { it.check } + coverageFlags)
    }
}
