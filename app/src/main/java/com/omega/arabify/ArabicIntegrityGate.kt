package com.omega.arabify

/**
 * The string-level gates from the Arabic localization standard: what must never reach a player's
 * screen, checked before the text is written anywhere.
 *
 * Three failure classes, all visible in shipped games:
 *
 * - **Broken bidi controls.** An isolate that opens and never closes (or the reverse) makes the rest
 *   of the line reorder itself, and Unicode deprecates the older embedding controls precisely
 *   because they leak into neighbouring numbers and punctuation. Balanced isolates only.
 * - **Text that was shaped or reversed by hand.** Arabic must be stored in logical order and shaped
 *   by the renderer. A string holding presentation forms (U+FB50..U+FEFF) was pre-shaped by code,
 *   and a string whose sentence-final punctuation sits at the start was reversed by code. Both are
 *   the "garbled" screenshots the standard is written to prevent.
 * - **A value substituted into Arabic without an isolate.** A player name, a count or a brand inside
 *   an Arabic sentence drags the punctuation around it to the wrong side unless the value is wrapped.
 *   [PlaceholderProtector.restore] can wrap on the way in; [isolateEmbeddedRuns] is the check for
 *   text that arrived already substituted.
 */
internal object ArabicIntegrityGate {
    enum class Severity { REJECT, FLAG }

    data class Finding(val check: String, val severity: Severity, val detail: String)

    const val FSI = '\u2068'
    const val PDI = '\u2069'

    private val isolatesOpen = setOf('\u2066', '\u2067', '\u2068')
    private val embeddings = setOf('\u202A', '\u202B', '\u202C', '\u202D', '\u202E')
    private val presentationForms = '\uFB50'..'\uFEFF'
    private val sentenceFinal = setOf('؟', '!', '.', '،', '؛', ':', '…')

    fun containsArabic(text: String): Boolean = text.any { it in '\u0600'..'\u06FF' }

    /** A3: every isolate closed, no embeddings or overrides, no orphan close. */
    fun bidiFindings(text: String): List<Finding> {
        val findings = ArrayList<Finding>()
        val usedEmbeddings = LinkedHashSet<Char>()
        var depth = 0
        for (c in text) {
            when {
                c in isolatesOpen -> depth++
                c == PDI -> {
                    depth--
                    if (depth < 0) {
                        findings += Finding("bidi_orphan_close", Severity.REJECT, "PDI with no open isolate")
                        depth = 0
                    }
                }
                c in embeddings -> usedEmbeddings += c
            }
        }
        if (usedEmbeddings.isNotEmpty()) {
            findings += Finding(
                "bidi_embedding_used",
                Severity.REJECT,
                usedEmbeddings.joinToString(" ") { "U+%04X".format(it.code) },
            )
        }
        if (depth != 0) {
            findings += Finding("bidi_unbalanced_isolate", Severity.REJECT, "$depth left open")
        }
        return findings
    }

    /** A2: text stored pre-shaped or pre-reversed instead of logical order. */
    fun reversalFindings(text: String): List<Finding> {
        val findings = ArrayList<Finding>()
        if (text.any { it in presentationForms }) {
            findings += Finding(
                "pre_shaped_forms",
                Severity.REJECT,
                "presentation forms in the string; store logical order and let the renderer shape it",
            )
        }
        val trimmed = text.trim()
        if (trimmed.length > 1 && trimmed.first() in sentenceFinal && trimmed.last() !in sentenceFinal) {
            findings += Finding(
                "suspected_reversal",
                Severity.FLAG,
                "sentence-final punctuation at the start of the string",
            )
        }
        return findings
    }

    /**
     * A4: every character the string needs, the font can draw. Whitespace, bidi controls and other
     * format characters are skipped: they are not glyphs and no font maps them.
     */
    fun glyphFindings(text: String, covered: Set<Int>): List<Finding> {
        val missing = text.codePoints()
            .filter { cp -> !isFormatting(cp) && cp !in covered }
            .distinct()
            .sorted()
            .toArray()
        if (missing.isEmpty()) return emptyList()
        return listOf(
            Finding(
                "glyph_missing",
                Severity.REJECT,
                missing.joinToString(" ") { "U+%04X".format(it) },
            ),
        )
    }

    /** Checks one string against one font's cmap. */
    fun glyphFindings(text: String, fontBytes: ByteArray): List<Finding> =
        glyphFindings(text, ArabicFontAnalyzer.coveredCodePoints(fontBytes))

    private fun isFormatting(cp: Int): Boolean =
        Character.isWhitespace(cp) || Character.getType(cp) == Character.FORMAT.toInt()

    /** Every gate that can be decided from the string alone. */
    fun findings(text: String): List<Finding> = bidiFindings(text) + reversalFindings(text)

    /**
     * A1: wraps each Latin-letter or digit run inside Arabic text in FSI..PDI, so the value cannot
     * drag the punctuation around it. Idempotent: runs already inside an isolate are left alone.
     */
    fun isolateEmbeddedRuns(text: String): String {
        if (!containsArabic(text)) return text
        val out = StringBuilder(text.length + 8)
        var index = 0
        while (index < text.length) {
            val c = text[index]
            if (!isRunChar(c)) {
                out.append(c)
                index++
                continue
            }
            var end = index
            while (end < text.length && isRunChar(text[end])) end++
            val run = text.substring(index, end)
            val alreadyIsolated = index > 0 && text[index - 1] in isolatesOpen && end < text.length && text[end] == PDI
            if (alreadyIsolated) {
                out.append(run)
            } else {
                out.append(FSI).append(run).append(PDI)
            }
            index = end
        }
        return out.toString()
    }

    private fun isRunChar(c: Char): Boolean = c.isLetterOrDigit() && c.code < 0x0600
}
