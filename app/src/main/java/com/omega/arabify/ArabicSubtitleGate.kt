package com.omega.arabify

/**
 * C13: subtitle constraints, from the published Arabic timed-text style guides. 42 characters per line,
 * two lines per cue, the single-character ellipsis U+2026 instead of three dots, and no trailing dash or
 * ellipsis when a sentence runs on into the next cue, because the reader sees the two cues as one line.
 *
 * The count is reported with the measured number, so a fix is a decision about words, not a guess about
 * how long the line looked.
 */
object ArabicSubtitleGate {

    /** Read from the one place that holds the layout numbers, not re-declared here. */
    const val MAX_CHARS_PER_LINE = ArabicTypographyLimits.SUBTITLE_CHARS_PER_LINE
    const val MAX_LINES_PER_CUE = ArabicTypographyLimits.SUBTITLE_LINES_PER_CUE

    data class Problem(val code: String, val detail: String)

    fun checkLine(line: String): List<Problem> {
        val problems = mutableListOf<Problem>()
        val trimmed = line.trimEnd()
        if (trimmed.length > MAX_CHARS_PER_LINE) {
            problems += Problem("C13_line_too_long", "${trimmed.length} characters, limit $MAX_CHARS_PER_LINE")
        }
        if (trimmed.contains("...")) {
            problems += Problem("C13_three_dots", "use U+2026 instead of three dots")
        }
        if (trimmed.endsWith("-") || trimmed.endsWith("–")) {
            problems += Problem("C13_trailing_dash", "line ends with a dash")
        }
        return problems
    }

    fun checkCue(text: String): List<Problem> {
        val lines = text.split('\n')
        val problems = mutableListOf<Problem>()
        if (lines.size > MAX_LINES_PER_CUE) {
            problems += Problem("C13_too_many_lines", "${lines.size} lines, limit $MAX_LINES_PER_CUE")
        }
        lines.forEach { problems += checkLine(it) }
        return problems
    }

    /**
     * Cross-cue rules need the neighbours, so this takes the cue track in order. A cue that ends with a
     * dash or an ellipsis while another cue follows is the split-sentence defect the guide names.
     */
    fun checkSequence(cues: List<String>): List<Problem> {
        val problems = mutableListOf<Problem>()
        cues.forEachIndexed { index, cue ->
            problems += checkCue(cue)
            if (index == cues.lastIndex) return@forEachIndexed
            val lastLine = cue.split('\n').lastOrNull()?.trimEnd().orEmpty()
            if (lastLine.endsWith("-") || lastLine.endsWith("–")) {
                problems += Problem("C13_dash_across_cues", "cue ${index + 1} ends with a dash")
            }
            if (lastLine.endsWith("\u2026") || lastLine.endsWith("...")) {
                problems += Problem("C13_ellipsis_across_cues", "cue ${index + 1} ends with an ellipsis")
            }
        }
        return problems
    }
}
