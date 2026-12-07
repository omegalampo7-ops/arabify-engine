package com.omega.arabify

/**
 * Rich-text tags in a translation are a per-string contract with the source, not a global allow-list:
 * the tags the source line carries are the tags the output may carry, in the same relative order, and
 * they have to be balanced and nested correctly. Anything else is refused like a foreign placeholder,
 * because a stray tag either loses formatting or breaks the renderer.
 *
 * The tag itself is never translated; the text inside it is checked as ordinary text by the other gates.
 */
object ArabicTagGuard {

    data class Tag(val name: String, val closing: Boolean, val selfClosing: Boolean)

    data class Result(
        val rejected: Boolean,
        val code: String? = null,
        val detail: String? = null,
        /** A14 findings: a space inside a tag, or an element holding nothing but a space. */
        val spacing: List<ArabicTagSpacing.Problem> = emptyList(),
    )

    private val TAG = Regex("<[^<>]*>")
    private val NAME = Regex("^</?\\s*([A-Za-z][A-Za-z0-9]*)")
    private val VOID = setOf("br", "img", "hr", "wbr")

    fun tags(text: String): List<Tag> = TAG.findAll(text).mapNotNull { match ->
        val body = match.value
        val name = NAME.find(body)?.groupValues?.get(1)?.lowercase() ?: return@mapNotNull null
        Tag(name, closing = body.startsWith("</"), selfClosing = body.endsWith("/>") || name in VOID)
    }.toList()

    fun check(source: String, translated: String): Result {
        val sourceTags = tags(source)
        val outputTags = tags(translated)
        val allowed = sourceTags.map { it.name }.toSet()

        // A tag the source line never had is refused, the same way an invented placeholder is.
        outputTags.firstOrNull { it.name !in allowed }?.let { stray ->
            return Result(true, "tag_unexpected", "<${stray.name}> is not in the source")
        }

        // Balance and nesting: a closing tag has to close the tag that is actually open.
        val open = ArrayDeque<String>()
        for (tag in outputTags) {
            when {
                tag.selfClosing -> Unit
                !tag.closing -> open.addLast(tag.name)
                open.isEmpty() -> return Result(true, "tag_unbalanced", "</${tag.name}> closes nothing")
                open.removeLast() != tag.name -> return Result(true, "tag_misnested", "</${tag.name}> closes the wrong tag")
            }
        }
        if (open.isNotEmpty()) return Result(true, "tag_unbalanced", "<${open.last()}> is never closed")

        // Relative order: the source's tag sequence has to survive, whatever the word order around it.
        var cursor = 0
        for (tag in outputTags) {
            if (cursor >= sourceTags.size) break
            if (sourceTags[cursor].name == tag.name && sourceTags[cursor].closing == tag.closing) cursor++
        }
        if (cursor < sourceTags.size) {
            val missing = sourceTags[cursor]
            return Result(true, "tag_order_changed", "<${if (missing.closing) "/" else ""}${missing.name}> is missing or out of order")
        }

        return Result(false, spacing = ArabicTagSpacing.check(translated))
    }
}
