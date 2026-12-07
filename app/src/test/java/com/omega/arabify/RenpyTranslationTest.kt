package com.omega.arabify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The fixture below is the real output of `renpy.sh the_question translate arabic` (Ren'Py 8.6.2),
 * trimmed to a few units. Nothing about the format is assumed: the header, the block ids, the
 * commented original, the `old`/`new` pairs and the escaped `\n` are exactly as Ren'Py wrote them.
 */
class RenpyTranslationTest {
    private val fixture = "\uFEFF# TODO: Translation updated at 2026-12-05 07:45\n" +
        "\n" +
        "# game/script.rpy:18\n" +
        "translate arabic start_915cb944:\n" +
        "\n" +
        "    # \"It's only when I hear the sounds of shuffling feet and supplies being put away that I realize how quiet it is.\"\n" +
        "    \"It's only when I hear the sounds of shuffling feet and supplies being put away that I realize how quiet it is.\"\n" +
        "\n" +
        "# game/script.rpy:22\n" +
        "translate arabic start_1b0e2b8a:\n" +
        "\n" +
        "    # e \"I don't want to be late for class, so let's get going.\"\n" +
        "    e \"I don't want to be late for class, so let's get going.\"\n" +
        "\n" +
        "translate arabic strings:\n" +
        "\n" +
        "    # game/options.rpy:15\n" +
        "    old \"The Question\"\n" +
        "    new \"The Question\"\n" +
        "\n" +
        "    # game/common.rpy:510\n" +
        "    old \"Loading will lose unsaved progress.\\nAre you sure you want to do this?\"\n" +
        "    new \"Loading will lose unsaved progress.\\nAre you sure you want to do this?\"\n"

    @Test
    fun `parses every unit in a file renpy generated`() {
        val entries = RenpyTranslation.parse(fixture)

        assertEquals(4, entries.size)
        assertEquals(
            listOf(
                RenpyTranslation.Kind.DIALOGUE,
                RenpyTranslation.Kind.DIALOGUE,
                RenpyTranslation.Kind.STRING,
                RenpyTranslation.Kind.STRING,
            ),
            entries.map { it.kind },
        )
        assertTrue(entries[0].original.startsWith("It's only when I hear"))
        assertEquals("I don't want to be late for class, so let's get going.", entries[1].original)
        assertEquals("The Question", entries[2].original)
        assertEquals(
            "Loading will lose unsaved progress.\nAre you sure you want to do this?",
            entries[3].original,
        )
    }

    @Test
    fun `writes arabic in place and leaves the rest of the file alone`() {
        val answers = mapOf(
            "It's only when I hear the sounds of shuffling feet and supplies being put away that I realize how quiet it is." to
                "بس لما بسمع صوت الجزم وهي بتتحرك والأغراض وهي بتترتب، بدرك قد إيه المكان ساكت.",
            "I don't want to be late for class, so let's get going." to "مش عايز أتأخر على المحاضرة، يلا نمشي.",
            "The Question" to "السؤال",
            "Loading will lose unsaved progress.\nAre you sure you want to do this?" to
                "التحميل هيضيع التقدم اللي مش محفوظ.\nمتأكد إنك عايز تعمل كده؟",
        )

        val result = RenpyTranslation.fill(fixture) { answers[it] }

        assertEquals(4, result.entries)
        assertEquals(4, result.filled)
        assertTrue(result.skipped.isEmpty())
        val lines = result.text.split("\n")
        assertEquals("    \"بس لما بسمع صوت الجزم وهي بتتحرك والأغراض وهي بتترتب، بدرك قد إيه المكان ساكت.\"", lines[6])
        assertEquals("    e \"مش عايز أتأخر على المحاضرة، يلا نمشي.\"", lines[12])
        assertEquals("    new \"السؤال\"", lines[18])
        assertEquals(
            "    new \"التحميل هيضيع التقدم اللي مش محفوظ.\\nمتأكد إنك عايز تعمل كده؟\"",
            lines[22],
        )
        // Everything that is not a translated literal is untouched, BOM and comments included.
        assertEquals(fixture.split("\n").size, lines.size)
        assertEquals("\uFEFF# TODO: Translation updated at 2026-12-05 07:45", lines[0])
        assertEquals("    # \"It's only when I hear the sounds of shuffling feet and supplies being put away that I realize how quiet it is.\"", lines[5])
        assertEquals("    old \"The Question\"", lines[17])
        assertEquals("translate arabic start_915cb944:", lines[3])
    }

    @Test
    fun `a filled file can be filled again because the original comes from the comment`() {
        val filledOnce = RenpyTranslation.fill(fixture) { "نص عربي" }.text

        val entries = RenpyTranslation.parse(filledOnce)
        assertEquals(
            "It's only when I hear the sounds of shuffling feet and supplies being put away that I realize how quiet it is.",
            entries.first().original,
        )
        assertEquals(4, entries.size)

        val filledTwice = RenpyTranslation.fill(filledOnce) { "نص تاني" }
        assertEquals(4, filledTwice.filled)
        assertTrue(filledTwice.text.contains("    \"نص تاني\""))
        assertTrue(filledTwice.text.contains("    e \"نص تاني\""))
    }

    @Test
    fun `keeps renpy line and reports it when no translation arrives`() {
        val result = RenpyTranslation.fill(fixture) { original ->
            if (original == "The Question") null else "نص عربي"
        }

        assertEquals(4, result.entries)
        assertEquals(3, result.filled)
        assertEquals(1, result.skipped.size)
        assertEquals("The Question", result.skipped.single().original)
        assertEquals("لم يصل نص بديل", result.skipped.single().reason)
        assertTrue(result.text.contains("    new \"The Question\""))
    }

    @Test
    fun `refuses a translation that drops a text tag or an interpolation`() {
        val original = "{b}Chapter One{/b}, [player_name]"
        val missing = RenpyTranslation.validationFailure(original, "الفصل الأول")
        assertTrue(missing!!.startsWith("وسوم أو متغيرات ناقصة:"))
        assertTrue(missing, missing.contains("[player_name]"))
        assertTrue(missing, missing.contains("{b}"))
        assertTrue(missing, missing.contains("{/b}"))
        assertNull(RenpyTranslation.validationFailure(original, "{b}الفصل الأول{/b}، [player_name]"))
        assertEquals("النص فارغ", RenpyTranslation.validationFailure(original, "   "))
        assertEquals("لا يحتوي نصًا عربيًا", RenpyTranslation.validationFailure(original, "Chapter One"))
    }

    @Test
    fun `a block whose first statement is not dialogue still finds its line`() {
        // NVL-mode blocks start with `nvl clear` before the say statement; the real tutorial has four.
        val text = "\uFEFF# TODO: Translation updated at 2026-12-05 08:37\n" +
            "\n" +
            "translate arabic nvl_1c8e74cd:\n" +
            "\n" +
            "    # nvle \"Good!\"\n" +
            "    nvl clear\n" +
            "    nvle \"Good!\"\n" +
            "\n" +
            "translate arabic nvl_76b2fe88:\n" +
            "\n" +
            "    nvl clear\n"

        val entries = RenpyTranslation.parse(text)

        assertEquals(1, entries.size)
        assertEquals("Good!", entries.single().original)
        val filled = RenpyTranslation.fill(text) { "تمام!" }
        assertTrue(filled.text.contains("    nvl clear"))
        assertTrue(filled.text.contains("    nvle \"تمام!\""))
    }

    @Test
    fun `escape and unescape are exact inverses`() {
        val text = "سطر أول\nسطر \"تاني\" بشرطة مائلة \\ ونهاية"
        assertEquals(text, RenpyTranslation.unescape(RenpyTranslation.escape(text)))
        assertEquals("سطر أول\\nسطر \\\"تاني\\\" بشرطة مائلة \\\\ ونهاية", RenpyTranslation.escape(text))
    }

    @Test
    fun `a translation carrying quotes is escaped, never left to break the literal`() {
        val quoted = RenpyTranslation.fill(fixture) { "نص \"مقتبس\" من غير هروب" }

        assertEquals(4, quoted.filled)
        assertTrue(quoted.text.contains("\"نص \\\"مقتبس\\\" من غير هروب\""))
        // The rewritten literal still parses as one unit, which is the property that matters.
        val reparsed = RenpyTranslation.parse(quoted.text)
        assertEquals(4, reparsed.size)
        // The comment above the unit is still the original, so the Arabic sits where it belongs.
        assertTrue(reparsed.first().original.startsWith("It's only when I hear"))
    }
}
