package com.omega.arabify

/**
 * A14: rich-text tag spacing. A space inside a tag, or a space just inside an element's edge, is the
 * documented RTLTMPro bug class: the renderer keeps the space on the wrong side of the tag once the
 * line runs right-to-left, and the sentence reads with a gap in the middle of a word or a word glued
 * to the next.
 *
 * The rule is simple and worth rejecting over: spaces belong outside tags, never inside them.
 */
object ArabicTagSpacing {

    data class Problem(val code: String, val detail: String)

    private val TAG = Regex("<[^<>]*>")
    private val ELEMENT = Regex("<([A-Za-z][A-Za-z0-9]*)([^<>]*)>(.*?)</\\1\\s*>", RegexOption.DOT_MATCHES_ALL)

    fun check(text: String): List<Problem> {
        val problems = mutableListOf<Problem>()

        for (tag in TAG.findAll(text)) {
            val body = tag.value
            val inner = body.removePrefix("<").removeSuffix(">")
            if (inner.isNotEmpty() && (inner.first().isWhitespace() || inner.last().isWhitespace())) {
                problems += Problem("A14_space_inside_tag", body)
            }
        }

        for (element in ELEMENT.findAll(text)) {
            val content = element.groupValues[3]
            if (content.isNotEmpty() && content.isBlank()) {
                problems += Problem("A14_space_only_element", element.value)
            } else if (content.isNotEmpty() && (content.first() == ' ' || content.last() == ' ')) {
                problems += Problem("A14_space_inside_element", element.value)
            }
        }

        return problems
    }

    /** True when the string is safe to write. Used by the gates; the reasons come from [check]. */
    fun ok(text: String): Boolean = check(text).isEmpty()
}
