package com.omega.arabify

/**
 * Last-resort translation for strings the offline translator breaks by dropping a placeholder.
 *
 * The source is cut at its placeholders, each literal piece is translated on its own, and the
 * original placeholders are rejoined in their original order, so a placeholder cannot be lost.
 * The result can read less fluently than a whole-sentence translation, which is why it is only
 * tried when the normal attempt fails the placeholder checks.
 */
internal suspend fun translateAroundPlaceholders(
    source: String,
    translate: suspend (String) -> String,
): String? {
    val pieces = PlaceholderProtector.split(source)
    val out = StringBuilder()
    var translatedAnyText = false
    for ((isToken, text) in pieces) {
        if (isToken || text.isBlank()) {
            out.append(text)
            continue
        }
        val translated = ArabicUiGlossary.translateExact(text) ?: translate(text)
        if (translated.isBlank()) return null
        // Keep the spacing that sat around the fragment so the rejoined string still reads.
        val leading = text.takeWhile { it.isWhitespace() }
        val trailing = text.takeLastWhile { it.isWhitespace() }
        out.append(leading).append(translated.trim()).append(trailing)
        translatedAnyText = true
    }
    if (!translatedAnyText) return null
    val result = out.toString()
    // The join keeps every placeholder in order; check it instead of trusting it.
    val tokens = pieces.filter { it.first }.map { it.second }
    for (token in tokens.distinct()) {
        if (PlaceholderProtector.countOccurrences(result, token) !=
            PlaceholderProtector.countOccurrences(source, token)
        ) {
            return null
        }
    }
    return result
}
