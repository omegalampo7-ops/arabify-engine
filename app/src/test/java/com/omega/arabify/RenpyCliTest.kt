package com.omega.arabify

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RenpyCliTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private val skeleton = "\uFEFF# TODO: Translation updated at 2026-12-05 07:45\n" +
        "\n" +
        "# game/script.rpy:18\n" +
        "translate arabic start_915cb944:\n" +
        "\n" +
        "    # \"Good morning.\"\n" +
        "    \"Good morning.\"\n" +
        "\n" +
        "# game/script.rpy:22\n" +
        "translate arabic start_1b0e2b8a:\n" +
        "\n" +
        "    # \"{b}Wait{/b} for me.\"\n" +
        "    \"{b}Wait{/b} for me.\"\n"

    private fun project(): File {
        val project = temporary.newFolder("game-project")
        val tl = File(project, "game/tl/arabic")
        assertTrue(tl.mkdirs())
        File(tl, "script.rpy").writeText(skeleton)
        return project
    }

    private fun translations(vararg lines: String): File =
        temporary.newFile("translations.tsv").apply { writeText(lines.joinToString("\n", postfix = "\n")) }

    @Test
    fun `fills what it can and reports what it refused and what matched nothing`() {
        val project = project()
        val file = translations(
            "Good morning.\tصباح الخير.",
            "{b}Wait{/b} for me.\tاستنى عليّا.",
            "A line from an older script.\tسطر قديم.",
        )

        val report = RenpyCli.run(listOf(project.path, "arabic", file.path))

        val filled = File(project, "game/tl/arabic/script.rpy").readText()
        assertTrue(filled.contains("    \"صباح الخير.\""))
        // The tag was dropped, so that unit keeps Ren'Py's own English line.
        assertTrue(filled.contains("    \"{b}Wait{/b} for me.\""))
        assertTrue(report.contains("total: 2 units, 1 filled, 1 left"))
        assertTrue(report.any { it.contains("left because وسوم أو متغيرات") })
        assertTrue(report.any { it.contains("unused translations (no unit matched): 1") })
    }

    @Test
    fun `writes a report a translator can work from, one line per string`() {
        val project = project()
        val file = translations(
            "Good morning.\tصباح الخير.",
            "{b}Wait{/b} for me.\tاستنى عليّا.",
        )

        RenpyCli.run(listOf(project.path, "arabic", file.path))

        val report = File(project, "game/tl/arabic/${RenpyCli.REPORT_FILE}").readText()
        assertTrue(report.contains("# Arabify: 2 units, 1 filled, 1 left untranslated"))
        val rows = report.lines().filter { it.isNotBlank() && !it.startsWith("#") }
        assertEquals(1, rows.size)
        assertEquals(
            "script.rpy:13\tوسوم أو متغيرات ناقصة: {/b} {b}\t{b}Wait{/b} for me.",
            rows.single(),
        )
    }

    @Test
    fun `the glossary runs over the filled files and lands in the report`() {
        val project = project()
        val file = translations("Good morning.\tصباح الخير.")
        val agreeing = temporary.newFile("glossary-ok.tsv").apply { writeText("morning\tصباح\n") }
        val disagreeing = temporary.newFile("glossary-bad.tsv").apply { writeText("morning\tفجر\n") }

        val ok = RenpyCli.run(listOf(project.path, "arabic", file.path, "--glossary", agreeing.path))
        assertTrue(ok.any { it == "glossary: 1 terms, 1 uses agree, 0 disagree" })

        val bad = RenpyCli.run(listOf(project.path, "arabic", file.path, "--glossary", disagreeing.path))
        assertTrue(bad.any { it == "glossary: 1 terms, 0 uses agree, 1 disagree" })
        val report = File(project, "game/tl/arabic/${RenpyCli.REPORT_FILE}").readText()
        assertTrue(report.contains("# glossary disagreements: file:line<TAB>term<TAB>actual"))
        assertTrue(report.contains("script.rpy:7\tmorning -> فجر\tصباح الخير."))
    }

    @Test
    fun `refuses to run before renpy has generated the skeleton`() {
        val empty = temporary.newFolder("no-skeleton")
        val file = translations("Good morning.\tصباح الخير.")

        val error = runCatching { RenpyCli.run(listOf(empty.path, "arabic", file.path)) }
            .exceptionOrNull() as IllegalArgumentException

        assertTrue(error.message!!.contains("translate arabic"))
    }

    @Test
    fun `reads escaped newlines and tabs from the translations file`() {
        val file = translations(
            "First.\\nSecond.\tأول.\\nتاني.",
            "# a comment",
            "",
            "Tab\\there\tتاب\\tهنا",
        )

        val map = RenpyCli.readTranslations(file)

        assertEquals(mapOf("First.\nSecond." to "أول.\nتاني.", "Tab\there" to "تاب\tهنا"), map)
    }

    @Test
    fun `rejects arguments that are not the documented three`() {
        val error = runCatching { RenpyCli.run(listOf("only-one")) }
            .exceptionOrNull() as IllegalArgumentException

        assertEquals(RenpyCli.USAGE, error.message)
    }
}
