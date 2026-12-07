package com.omega.arabify

/**
 * Translation memory: every string the app has translated becomes an asset,
 * so repeats and near-repeats (menus love near-repeats: "Delete world?" /
 * "Delete this world?") resolve locally instead of hitting the translator.
 *
 * Two tiers:
 *  - exact after normalization (diacritics, alef variants, whitespace, case),
 *    exposed by [lookupExact] for safe automatic reuse
 *  - fuzzy: Levenshtein similarity >= [fuzzyThreshold] returns a suggestion
 *    from [lookup]. Near-identical strings can still have different meanings,
 *    so fuzzy suggestions must never be silently written into a game.
 *
 * Placeholder-bearing fuzzy suggestions retain their original tokens. A
 * future review UI must still revalidate placeholder compatibility before
 * accepting one.
 */
class TranslationMemory(
    private val fuzzyThreshold: Double = 0.85,
    private val maxEntries: Int = 50_000,
) {
    enum class MatchKind { NONE, EXACT, FUZZY }

    data class Match(val kind: MatchKind, val source: String, val translation: String, val similarity: Double)

    private data class Entry(val source: String, val translation: String)

    private val entries = LinkedHashMap<String, Entry>()

    init {
        require(fuzzyThreshold.isFinite() && fuzzyThreshold in 0.0..1.0) {
            "fuzzyThreshold must be a finite value between 0 and 1"
        }
        require(maxEntries > 0) { "maxEntries must be greater than zero" }
    }

    var exactHits = 0; private set
    var fuzzyHits = 0; private set
    var misses = 0; private set

    val size: Int get() = entries.size

    /**
     * Starts a clean translation-memory scope for a different game/project.
     * Entries and counters are intentionally kept only within one localization
     * run so an identical label from another game cannot leak into this one.
     */
    fun clear() {
        entries.clear()
        exactHits = 0
        fuzzyHits = 0
        misses = 0
    }

    fun add(source: String, translation: String) {
        if (source.isBlank() || translation.isBlank()) return
        val key = normalize(source)
        if (key.isEmpty()) return
        if (!entries.containsKey(key) && entries.size >= maxEntries) {
            entries.remove(entries.keys.first())
        }
        entries[key] = Entry(source, translation)
    }

    /**
     * Reuses only a normalized exact match. This is the safe lookup for the
     * production localization pipeline; it never performs an approximate
     * substitution that could silently change a game's meaning.
     */
    fun lookupExact(source: String): Match {
        val key = normalize(source)
        exactMatch(key, source)?.let { return it }
        misses++
        return Match(MatchKind.NONE, source, "", 0.0)
    }

    /**
     * Returns an exact match or the best fuzzy suggestion. Do not use this
     * method for automatic localization write-back.
     */
    fun lookup(source: String): Match {
        val key = normalize(source)
        exactMatch(key, source)?.let { return it }
        if (key.isEmpty()) { misses++; return Match(MatchKind.NONE, source, "", 0.0) }
        var best: Entry? = null
        var bestSim = 0.0
        for (entry in entries.values) {
            val candidate = normalize(entry.source)
            if (kotlin.math.abs(candidate.length - key.length) > key.length) continue
            val sim = similarity(key, candidate)
            if (sim > bestSim) { bestSim = sim; best = entry }
        }
        if (best != null && bestSim >= fuzzyThreshold) {
            fuzzyHits++
            return Match(MatchKind.FUZZY, best.source, best.translation, bestSim)
        }
        misses++
        return Match(MatchKind.NONE, source, "", 0.0)
    }

    private fun exactMatch(key: String, source: String): Match? {
        if (key.isEmpty()) return null
        val entry = entries[key] ?: return null
        exactHits++
        return Match(MatchKind.EXACT, entry.source, entry.translation, 1.0)
    }

    /**
     * Normalization is the difference between a TM that hits and one that
     * doesn't: Arabic diacritics and alef hamza variants must not split
     * otherwise-identical strings, and game sources mix cases/whitespace.
     */
    internal fun normalize(value: String): String {
        val sb = StringBuilder(value.length)
        for (ch in value) {
            when {
                ch in 'ً'..'ْ' || ch == 'ـ' -> Unit // harakat + tatweel
                ch == 'أ' || ch == 'إ' || ch == 'آ' || ch == 'ٱ' -> sb.append('ا')
                ch == 'ى' -> sb.append('ي')
                ch.isWhitespace() -> sb.append(' ')
                else -> sb.append(ch.lowercaseChar())
            }
        }
        return sb.toString().replace(Regex(" +"), " ").trim()
    }

    /**
     * Fuzzy hits are only safe when both strings carry the same placeholder
     * pattern - otherwise the stored translation slots the wrong arguments.
     * Callers compare signatures before accepting a fuzzy match.
     */
    internal fun placeholderSignature(value: String): String =
        placeholderRegex.findAll(value).map { it.value }.sorted().joinToString(" ")

    private val placeholderRegex = Regex(
        "%\\d*\\$?[sdifx]|%\\([^)]+\\)s|%[0-9]*\\.?[0-9]*[sdif]|\\{[^}]*\\}"
    )

    internal fun similarity(a: String, b: String): Double {
        if (a == b) return 1.0
        val maxLen = maxOf(a.length, b.length)
        if (maxLen == 0) return 1.0
        return 1.0 - levenshtein(a, b).toDouble() / maxLen
    }

    private fun levenshtein(a: String, b: String): Int {
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        var prev = IntArray(b.length + 1) { it }
        var curr = IntArray(b.length + 1)
        for (i in 1..a.length) {
            curr[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                curr[j] = minOf(prev[j] + 1, curr[j - 1] + 1, prev[j - 1] + cost)
            }
            val tmp = prev; prev = curr; curr = tmp
        }
        return prev[b.length]
    }
}
