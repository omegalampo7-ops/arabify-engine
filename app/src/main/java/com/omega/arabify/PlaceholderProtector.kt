package com.omega.arabify

import java.util.UUID

internal data class ProtectedText(
    val text: String,
    val tokens: List<String>,
    val markerPrefix: String
) {
    val markers: List<String>
        get() = tokens.indices.map { "$markerPrefix${it}__" }
}

/**
 * A marker as it appears in protected text: the fixed word, the per-string nonce, then the occurrence index.
 * Group 1 is the index, so callers that recover a mangled marker can put the right token back in the right slot.
 */
internal val MarkerPattern = Regex("__ARABIFY_TOKEN_[A-Za-z0-9]+_(\\d+)__")

internal object PlaceholderProtector {
    private const val LEGACY_MARKER_PREFIX = "__ARABIFY_TOKEN_"
    // Preserve common Java/C-style format strings (including width/precision),
    // literal percent escapes, named game tokens, markup tags and escaped newlines.
    private val tokenPattern = Regex(
        "%(?:[0-9]+\\$)?[-#+0,(<]*[0-9]*(?:\\.[0-9]+)?(?:[bBhHsScCdioxXuUeEfgGaApP]|[tT][a-zA-Z])|%%|%n|%#|\\$\\{[^}]+\\}|\\{[^{}]+\\}|<[^>]+>|\\[[^\\]\\[\\n]{0,64}\\]|\\\\[nt]"
    )

    /**
     * Splits [source] into literal text and placeholder tokens, in order. The flag is true for a
     * token. Used to translate around placeholders so a translator cannot drop one.
     */
    fun split(source: String): List<Pair<Boolean, String>> {
        val pieces = mutableListOf<Pair<Boolean, String>>()
        var last = 0
        tokenPattern.findAll(source).forEach { match ->
            if (match.range.first > last) pieces += false to source.substring(last, match.range.first)
            pieces += true to match.value
            last = match.range.last + 1
        }
        if (last < source.length) pieces += false to source.substring(last)
        return pieces
    }

    /**
     * Swaps the placeholders for markers the engine cannot mistake for text.
     *
     * The prefix always carries a nonce, even when the source does not contain the legacy sequence: a marker has to be
     * a sequence a real string could never hold, or a game whose own text contains that literal gets it eaten or
     * rewritten. The index in the marker makes each occurrence unique inside its string, so two placeholders can never
     * collapse into one marker and come back in the wrong order.
     */
    fun protect(source: String): ProtectedText {
        val markerPrefix = collisionFreeMarkerPrefix(source)
        val tokens = mutableListOf<String>()
        val protected = tokenPattern.replace(source) { match ->
            val index = tokens.size
            tokens += match.value
            "$markerPrefix${index}__"
        }
        return ProtectedText(protected, tokens, markerPrefix)
    }

    /**
     * Puts the placeholders back. With [isolateInArabic] each value is wrapped in FSI..PDI when the
     * text around it is Arabic, so a player name, a count or a brand cannot drag the punctuation
     * next to it to the wrong side of the line. Off by default: callers that render through a
     * platform that already isolates stay byte-identical.
     */
    fun restore(translated: String, protectedText: ProtectedText, isolateInArabic: Boolean = PlaceholderIsolation.enabled): String {
        var result = translated
        protectedText.markers.forEachIndexed { index, marker ->
            val token = protectedText.tokens[index]
            val replacement = if (isolateInArabic && ArabicIntegrityGate.containsArabic(result)) {
                "${ArabicIntegrityGate.FSI}$token${ArabicIntegrityGate.PDI}"
            } else {
                token
            }
            result = result.replace(marker, replacement)
        }
        return result
    }

    private fun collisionFreeMarkerPrefix(source: String): String {
        var candidate: String
        do {
            val nonce = UUID.randomUUID().toString().replace("-", "")
            candidate = "${LEGACY_MARKER_PREFIX}${nonce}_"
        } while (source.contains(candidate))
        return candidate
    }

    /** Count non-overlapping exact occurrences so duplicated game variables are rejected. */
    fun countOccurrences(text: String, token: String): Int {
        if (token.isEmpty()) return 0
        var count = 0
        var offset = 0
        while (true) {
            val index = text.indexOf(token, offset)
            if (index < 0) return count
            count++
            offset = index + token.length
        }
    }

    /**
     * Detects placeholder-like syntax that a translator introduced instead of
     * preserving through the protected markers. Such output must not be written
     * into a game's format string or markup.
     */
    fun containsUnprotectedTokens(text: String): Boolean =
        tokenPattern.containsMatchIn(text)
}
