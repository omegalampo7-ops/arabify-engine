package com.omega.arabify

/**
 * B10: a heading, a menu button or a standalone item name carries no full stop. The rule comes out of a
 * real community style guide for a shipped game, where it is a named checkable rule, and it is the same
 * rule the standard lists: a label is not a sentence.
 *
 * Only terminal stops are removed; the punctuation inside the line is left to B1 and B9.
 */
object ArabicLabelPunctuation {

    private val TERMINAL = charArrayOf('.', '،', ',', '؛', ';')

    data class Result(val text: String, val removed: Boolean)

    fun stripTerminalStop(text: String): Result {
        var end = text.length
        while (end > 0 && text[end - 1].isWhitespace()) end--
        if (end == 0) return Result(text, false)
        val last = text[end - 1]
        if (last !in TERMINAL) return Result(text, false)
        // A full stop that ends an ellipsis is content, not a label stop.
        if (last == '.' && end >= 3 && text.substring(end - 3, end) == "...") return Result(text, false)
        return Result(text.substring(0, end - 1) + text.substring(end), true)
    }
}
