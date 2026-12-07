package com.omega.arabify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The resources under `renpy/the_question/tl/arabic/` are the four files
 * `renpy.sh the_question translate arabic` wrote with Ren'Py 8.6.2, unmodified. They are the
 * smallest honest fixture for "does this handle a whole real project", because they contain the
 * awkward cases the trimmed fixture does not: hundreds of interface strings, text tags inside
 * interface strings, and escaped newlines.
 */
class RenpyTranslationRealProjectTest {
    private val files = listOf("script.rpy", "options.rpy", "screens.rpy", "common.rpy")

    private fun resource(name: String): String =
        checkNotNull(javaClass.getResourceAsStream("/renpy/the_question/tl/arabic/$name")) {
            "missing fixture $name"
        }.use { it.readBytes().toString(Charsets.UTF_8) }

    @Test
    fun `parses every translation unit renpy wrote for a real project`() {
        val counts = files.associateWith { RenpyTranslation.parse(resource(it)).size }

        assertEquals(77, counts["script.rpy"])
        assertEquals(2, counts["options.rpy"])
        assertEquals(99, counts["screens.rpy"])
        assertEquals(319, counts["common.rpy"])
        assertEquals(497, counts.values.sum())
    }

    @Test
    fun `filling a whole project changes nothing outside the literals`() {
        for (name in files) {
            val original = resource(name)
            val before = RenpyTranslation.parse(original)
            val result = RenpyTranslation.fill(original) { "نص عربي" }
            val after = RenpyTranslation.parse(result.text)

            assertEquals("$name: unit count moved", before.size, after.size)
            assertEquals("$name: not every unit was offered", before.size, result.entries)
            assertEquals("$name: line count moved", original.split("\n").size, result.text.split("\n").size)

            // Every unit that carries a text tag or interpolation was refused, with that reason,
            // and every other unit now reads Arabic.
            val tagged = before.count { RenpyTranslation.tags(it.original).isNotEmpty() }
            assertEquals("$name: tagged units were not all refused", tagged, result.skipped.size)
            assertEquals("$name: wrong number filled", before.size - tagged, result.filled)
            result.skipped.forEach { assertTrue("$name: ${it.reason}", it.reason.startsWith("وسوم أو متغيرات")) }

            // Line by line, every unit's own line is either exactly the prefix and suffix Ren'Py
            // wrote around the literal with the Arabic between them, or untouched. That covers the
            // menu-choice say statements, which carry a trailing `nointeract` the line must keep.
            val filledLines = result.text.split("\n")
            val refused = result.skipped.map { it.original }.toSet()
            for (entry in before) {
                val expected = if (entry.original in refused) {
                    original.split("\n")[entry.startLine]
                } else {
                    entry.prefix + "\"نص عربي\"" + entry.suffix
                }
                assertEquals("$name:${entry.startLine + 1}", expected, filledLines[entry.startLine])
            }
        }
    }
}
