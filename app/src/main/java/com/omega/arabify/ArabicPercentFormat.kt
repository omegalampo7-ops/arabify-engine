package com.omega.arabify

/**
 * Percent in Arabic text. The measured behaviour (Chromium, and only Chromium, so this is a warning and not
 * an absolute rule) is that the percent sign moves to the front inside a sentence: `%73.625` where a value
 * standing alone reads `73.625%`.
 *
 * The fix that survives that is not to move the sign by hand in the string. It is to treat the number and
 * the sign as one unit, format it with the locale's own formatter, and pass a ratio into the game rather
 * than a percentage string. So this module reports the patterns that go wrong and formats the unit; it never
 * repositions a sign inside existing text.
 */
object ArabicPercentFormat {

    data class Finding(val code: String, val detail: String)

    /** The source measured one engine; a different engine may place the sign differently. */
    const val ENGINE_NOTE = "percent sign placement measured on Chromium only; treat as a warning"

    private val LEADING = Regex("^\\s*%\\s*[0-9]")
    private val DETACHED = Regex("[0-9]\\s+%")
    private val TRAILING = Regex("[0-9]\\s*%")

    fun check(text: String): List<Finding> {
        val findings = mutableListOf<Finding>()
        if (LEADING.containsMatchIn(text)) {
            findings += Finding("percent_sign_leading", "sign placed before the number: $ENGINE_NOTE")
        }
        if (DETACHED.containsMatchIn(text)) {
            findings += Finding("percent_sign_detached", "space between the number and the sign")
        }
        return findings
    }

    /**
     * Formats a ratio as one unit, isolated so it cannot attach to the neighbouring punctuation. [decimals]
     * follows the game's own precision; the default keeps three like the measurement that produced the rule.
     */
    fun formatRatio(ratio: Double, decimals: Int = 3, percentAlready: Boolean = false): String {
        val percent = if (percentAlready) ratio else ratio * 100.0
        val number = String.format(java.util.Locale.US, "%.${decimals}f", percent)
        return ArabicBidiWrap.unicodeWrap("$number%")
    }

    /** True when the string already reads as a formatted percent unit. */
    fun isUnit(text: String): Boolean = TRAILING.containsMatchIn(text) && !DETACHED.containsMatchIn(text)
}
