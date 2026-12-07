package com.omega.arabify

/**
 * Layer B style lints from the Arabic L10N standard: punctuation set, digit family, percent
 * format, kashida, hyphenation, diacritic load, register and trailing punctuation.
 *
 * Only the safe rewrites change the text: the Arabic comma/semicolon/question mark next to Arabic
 * letters, the space before a percent sign, and stray soft hyphens. Everything else is reported,
 * because a wrong "fix" here is worse than a flag: turning a real hyphen between two Arabic words
 * into nothing would fuse them.
 */
object ArabicStyleLint {

    enum class Severity { FIXED, WARN, ERROR }

    /**
     * Which digit family the game uses. [REPORT_ONLY] keeps the text untouched and reports a mix,
     * which is what a per-string lint can honestly decide on its own; the standard's product default
     * is Western digits, so a caller that owns the game-level policy passes [WESTERN].
     */
    enum class NumeralPolicy { REPORT_ONLY, WESTERN, ARABIC_INDIC }

    /**
     * Omega's decision on 2026-12-05: the Arabic UI shows Arabic-Indic digits (١، ٢، ٣), and that is the
     * default for every game. A game that wants Western digits passes [NumeralPolicy.WESTERN] (or
     * [NumeralPolicy.REPORT_ONLY] to leave digits alone); this is the value a game-level setting overrides,
     * not a rule baked into the conversion. Digits inside placeholders, codes, versions and paths are never
     * converted, because [isProseNeighbour] refuses to treat those runs as prose.
     */
    val PRODUCT_DEFAULT: NumeralPolicy = NumeralPolicy.ARABIC_INDIC

    /** Characters that mean the digit run is code, a placeholder, a path, a version or a coordinate. */
    private val NON_PROSE_NEIGHBOURS: Set<Char> =
        setOf('$', '{', '}', '<', '>', '_', '/', '\\', '.', ':', '=', '+', '-', ',', ';', '(', ')', '[', ']', '\'', '"', '#', '@', '&', '*', '|', '^', '~', '?', '!', '`')

    data class DigitConversion(val text: String, val runsConverted: Int)

    /** Trailing spaces and tabs, never line breaks: a newline at the end of a string is layout. */
    private fun trimTrailingSpaces(text: String): String {
        var end = text.length
        while (end > 0 && (text[end - 1] == ' ' || text[end - 1] == '\t')) end--
        return text.substring(0, end)
    }

    /** A neighbour is prose when it is Arabic, a space, or ordinary punctuation - never a code character. */
    private fun isProseNeighbour(c: Char): Boolean =
        !NON_PROSE_NEIGHBOURS.contains(c) && !(c in 'A'..'Z') && !(c in 'a'..'z')

    /**
     * Converts digit runs that sit in prose. A run touching a placeholder (`%1$s`), a path, a version,
     * a coordinate or any other code punctuation is left exactly as it is, because changing a digit
     * there changes what the string means.
     */
    fun convertDigits(input: String, policy: NumeralPolicy): DigitConversion {
        if (policy == NumeralPolicy.REPORT_ONLY) return DigitConversion(input, 0)
        val toWestern = policy == NumeralPolicy.WESTERN
        val out = StringBuilder(input.length)
        var converted = 0
        var i = 0
        while (i < input.length) {
            val c = input[i]
            if (!isDigit(c)) {
                out.append(c)
                i++
                continue
            }
            var end = i
            while (end < input.length && isDigit(input[end])) end++
            val run = input.substring(i, end)
            val before = if (i > 0) input[i - 1] else null
            val after = if (end < input.length) input[end] else null
            val inProse = (before == null || isProseNeighbour(before)) &&
                (after == null || isProseNeighbour(after))
            if (inProse && (toWestern && run.any { isArabicIndicDigit(it) } || !toWestern && run.any { isWesternDigit(it) })) {
                out.append(mapDigits(run, toWestern))
                converted++
            } else {
                out.append(run)
            }
            i = end
        }
        return DigitConversion(out.toString(), converted)
    }

    data class Finding(val code: String, val severity: Severity, val detail: String)

    data class Result(val text: String, val findings: List<Finding>) {
        val changed: Boolean get() = findings.any { it.severity == Severity.FIXED }
    }

    private const val ARABIC_COMMA = '\u060C'
    private const val ARABIC_SEMICOLON = '\u061B'
    private const val ARABIC_QUESTION = '\u061F'
    private const val TATWEEL = '\u0640'
    private const val SOFT_HYPHEN = '\u00AD'

    private val DIALECT_MARKERS = listOf(
        "مش", "عايز", "عاوز", "بقى", "كده", "عشان", "بتاع", "حاجة", "إيه", "لسه", "دلوقتي", "خالص",
    )

    /**
     * A logical Arabic letter (0600-06FF and the supplementary blocks). Presentation forms
     * (FB50-FDFF, FE70-FEFF) are compatibility codepoints and are deliberately not counted as Arabic:
     * they are what a broken pipeline writes instead of logical text, and the integrity gate rejects them.
     */
    fun isArabicLetter(c: Char): Boolean =
        c in '\u0620'..'\u064A' || c in '\u066E'..'\u06D3' || c in '\u06FA'..'\u06FF' ||
            c in '\u0750'..'\u077F'

    private fun isWesternDigit(c: Char): Boolean = c in '0'..'9'

    private fun isArabicIndicDigit(c: Char): Boolean = c in '\u0660'..'\u0669' || c in '\u06F0'..'\u06F9'

    private fun isDigit(c: Char): Boolean = isWesternDigit(c) || isArabicIndicDigit(c)

    /** Latin letters, digits and markup symbols belong to a placeholder or a tag, not to prose. */
    private val TOKEN_CHARS: Set<Char> = setOf('%', '$', '{', '}', '<', '>', '_', '[', ']', '\\', '/', '|', '~', '^', '&', '*', '=', '+')

    private fun isTokenChar(c: Char): Boolean = c.isLetterOrDigit() && !isArabicLetter(c) || c in TOKEN_CHARS

    /**
     * A13's one hard rule about storage: a string carries one digit family or the other, never both. The policy then
     * decides which family the stored value holds; a mix means something downstream concatenated two strings written
     * under different policies, and the number it produces is ambiguous to a reader.
     */
    fun hasMixedDigitFamilies(text: String): Boolean =
        text.any { isWesternDigit(it) } && text.any { isArabicIndicDigit(it) }

    fun lint(input: String, numerals: NumeralPolicy = NumeralPolicy.REPORT_ONLY): Result {
        val findings = mutableListOf<Finding>()
        var text = input

        // B5 (safe half): a soft hyphen is never wanted in Arabic; a hard hyphen between two Arabic
        // letters is reported only, because it can be a legitimate compound.
        if (text.contains(SOFT_HYPHEN)) {
            text = text.replace(SOFT_HYPHEN.toString(), "")
            findings += Finding("B5_soft_hyphen_removed", Severity.FIXED, "removed a soft hyphen")
        }
        for (i in 1 until text.length - 1) {
            if (text[i] == '-' && isArabicLetter(text[i - 1]) && isArabicLetter(text[i + 1])) {
                findings += Finding("B5_hyphen_inside_word", Severity.WARN, "hyphen between Arabic letters")
                break
            }
        }

        // B1: the ASCII punctuation marks are defects when they sit between Arabic letters.
        // A mark inside a token is part of that token, not punctuation: rewriting the `;` that closes `&amp;`
        // turns an entity into text and the ampersand disappears from the screen. The token gate found this on
        // the resource lane, so the lint asks it where the tokens are instead of deciding for itself.
        val tokenSpans = TokenIntegrityGate.extract(text).map { it.start until it.start + it.text.length }
        val punctuation = StringBuilder(text.length)
        var replaced = 0
        for (i in text.indices) {
            val c = text[i]
            if (tokenSpans.any { i in it }) {
                punctuation.append(c)
                continue
            }
            val replacement = when (c) {
                ',' -> ARABIC_COMMA
                ';' -> ARABIC_SEMICOLON
                '?' -> ARABIC_QUESTION
                else -> null
            }
            if (replacement == null) {
                punctuation.append(c)
                continue
            }
            val left = previousSignificant(text, i)
            val right = nextSignificant(text, i)
            // Convert when the mark closes an Arabic run (or the string) and does not sit inside a
            // Latin word or a digit group: "10,000" and "Hello, world" keep their ASCII comma.
            val rightIsArabicOrEnd = right == null || isArabicLetter(text[right])
            val leftIsLatin = left != null && text[left].isLetterOrDigit() && !isArabicLetter(text[left])
            val rightIsLatin = right != null && text[right].isLetterOrDigit() && !isArabicLetter(text[right])
            if (rightIsArabicOrEnd && !(leftIsLatin && rightIsLatin)) {
                punctuation.append(replacement)
                replaced++
            } else {
                punctuation.append(c)
            }
        }
        if (replaced > 0) {
            text = punctuation.toString()
            findings += Finding("B1_arabic_punctuation", Severity.FIXED, "replaced $replaced ASCII punctuation mark(s)")
        }

        // B3: no space before a percent sign.
        val tightPercent = text.replace(Regex("([0-9\\u0660-\\u0669\\u06F0-\\u06F9])\\s+([%\u066A])"), "$1$2")
        if (tightPercent != text) {
            text = tightPercent
            findings += Finding("B3_percent_spacing", Severity.FIXED, "removed the space before a percent sign")
        }

        // B2: one digit family per string; a mix is the error the standard names.
        if (hasMixedDigitFamilies(text)) {
            findings += Finding("B2_mixed_digits", Severity.ERROR, "Western and Arabic-Indic digits in one string")
        }
        val digits = convertDigits(text, numerals)
        if (digits.runsConverted > 0) {
            text = digits.text
            val code = if (numerals == NumeralPolicy.WESTERN) "B2_digits_to_western" else "B2_digits_to_arabic_indic"
            findings += Finding(code, Severity.FIXED, "converted ${digits.runsConverted} digit run(s)")
        }

        // B4: tatweel is padding, not a letter. One is tolerated, more is decoration.
        val tatweel = text.count { it == TATWEEL }
        if (tatweel >= 2) {
            findings += Finding("B4_kashida_padding", Severity.WARN, "$tatweel tatweel characters")
        }

        // B7: heavy tashkeel is a reading aid, not UI text.
        val marks = text.count { it in '\u064B'..'\u0652' || it == '\u0670' }
        val letters = text.count { isArabicLetter(it) }
        if (letters >= 8 && marks * 2 > letters) {
            findings += Finding("B7_heavy_diacritics", Severity.WARN, "$marks marks on $letters letters")
        }
        for (i in 0 until text.length - 1) {
            if ((text[i] == '\u064C' || text[i] == '\u064D') && text[i + 1] == '\u0627') {
                findings += Finding("B7_tanween_before_alef", Severity.WARN, "tanween before alef")
                break
            }
        }

        // B8: dialect in a UI string is a register violation.
        for (marker in DIALECT_MARKERS) {
            if (containsWord(text, marker)) {
                findings += Finding("B8_dialect_register", Severity.WARN, "dialect marker: $marker")
                break
            }
        }

        // B9: trailing punctuation. Only spaces and tabs are trimmed: a line break at the end of a string
        // is layout, and the wrapping pass needs it, so it is protected the same way a placeholder is.
        val withoutTrailingSpaces = trimTrailingSpaces(text)
        if (withoutTrailingSpaces != text) {
            text = withoutTrailingSpaces
            findings += Finding("B9_trailing_space", Severity.FIXED, "trimmed trailing spaces")
        }
        if (text.endsWith(",") || text.endsWith(";")) {
            findings += Finding("B9_trailing_punctuation", Severity.WARN, "ends with a comma or semicolon")
        }

        return Result(text, findings)
    }

    private val CASE_TRANSFORM_ON_ARABIC = Regex(
        "\"([^\"\\\\]*[\\u0600-\\u06FF][^\"\\\\]*)\"\\s*\\.\\s*(uppercase|lowercase|toUpperCase|toLowerCase|capitalize)\\(",
    )

    /**
     * B6: a case transform on a literal that already contains Arabic is a no-op guard. It looks like
     * it does something to the string and does nothing, so a reviewer reading the code draws the wrong
     * conclusion. Scanned on source text, because that is where the mistake is written.
     */
    fun findCaseTransformsOnArabicLiterals(source: String): List<Finding> =
        CASE_TRANSFORM_ON_ARABIC.findAll(source).map { match ->
            Finding("B6_case_transform_on_arabic", Severity.WARN, "case transform on an Arabic literal: ${match.groupValues[2]}")
        }.toList()

    private fun previousSignificant(s: String, at: Int): Int? {
        var i = at - 1
        while (i >= 0 && s[i] == ' ') i--
        return if (i >= 0) i else null
    }

    private fun nextSignificant(s: String, at: Int): Int? {
        var i = at + 1
        while (i < s.length && s[i] == ' ') i++
        return if (i < s.length) i else null
    }

    private fun mapDigits(s: String, toWestern: Boolean): String {
        val out = StringBuilder(s.length)
        for (c in s) {
            val mapped = when {
                toWestern && isArabicIndicDigit(c) -> {
                    val base = if (c in '\u0660'..'\u0669') '\u0660'.code else '\u06F0'.code
                    ('0' + (c.code - base))
                }
                !toWestern && isWesternDigit(c) -> ('\u0660' + (c - '0'))
                else -> c
            }
            out.append(mapped)
        }
        return out.toString()
    }

    private fun containsWord(s: String, word: String): Boolean {
        var from = 0
        while (true) {
            val at = s.indexOf(word, from)
            if (at < 0) return false
            val before = at == 0 || !isArabicLetter(s[at - 1])
            val end = at + word.length
            val after = end >= s.length || !isArabicLetter(s[end])
            if (before && after) return true
            from = at + 1
        }
    }
}
