package com.omega.arabify

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RenpyGlossaryTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private val skeleton = "\uFEFF# TODO: Translation updated at 2026-12-05 07:45\n" +
        "\n" +
        "translate arabic strings:\n" +
        "\n" +
        "    # game/options.rpy:15\n" +
        "    old \"The game is saved.\"\n" +
        "    new \"اللعبة اتحفظت.\"\n" +
        "\n" +
        "    # game/options.rpy:20\n" +
        "    old \"Save the cat.\"\n" +
        "    new \"احفظ القطة.\"\n"

    private fun glossary(vararg lines: String): List<RenpyGlossary.Term> =
        RenpyGlossary.read(
            temporary.newFile("glossary.tsv").apply { writeText(lines.joinToString("\n", postfix = "\n")) },
        )

    @Test
    fun `reads terms and ignores comments and blank lines`() {
        val terms = glossary("# game terms", "game\tلعبة", "", "save\tيحفظ")

        assertEquals(listOf("game" to "لعبة", "save" to "يحفظ"), terms.map { it.english to it.arabic })
    }

    @Test
    fun `agrees when the arabic carries the glossary word, including with a prefix`() {
        val terms = glossary("game\tلعبة")
        val text = skeleton.replace("اللعبة اتحفظت.", "اللعبة اتحفظت.")

        val (used, findings) = RenpyGlossary.check("options.rpy", text, terms)

        assertEquals(1, used)
        assertTrue(findings.isEmpty())
    }

    @Test
    fun `flags a unit whose arabic uses a different word for a glossary term`() {
        val terms = glossary("save\tيحفظ")
        val text = skeleton.replace("احفظ القطة.", "خزّن القطة.")

        val (used, findings) = RenpyGlossary.check("options.rpy", text, terms)

        assertEquals(0, used)
        assertEquals(1, findings.size)
        assertEquals("options.rpy", findings.single().file)
        assertEquals(11, findings.single().line)
        assertEquals("save", findings.single().term.english)
        assertEquals("خزّن القطة.", findings.single().actual)
    }

    @Test
    fun `an english term only matches as a whole word`() {
        val terms = glossary("cat\tقطة")
        val text = skeleton.replace("Save the cat.", "Save the category.")

        val (_, findings) = RenpyGlossary.check("options.rpy", text, terms)

        assertTrue(findings.isEmpty())
    }

    @Test
    fun `units still in english are not judged`() {
        val terms = glossary("save\tيحفظ")
        val text = skeleton.replace("احفظ القطة.", "Save the cat.")

        val (used, findings) = RenpyGlossary.check("options.rpy", text, terms)

        assertEquals(0, used)
        assertTrue(findings.isEmpty())
    }
}
