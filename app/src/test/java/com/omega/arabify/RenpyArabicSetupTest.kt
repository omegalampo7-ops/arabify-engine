package com.omega.arabify

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RenpyArabicSetupTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private fun project(): File {
        val project = temporary.newFolder("game-project")
        assertTrue(File(project, "game/tl/arabic").mkdirs())
        return project
    }

    @Test
    fun `the generated file sets the four fonts and the direction`() {
        val text = RenpyArabicSetup.render("arabic")

        assertTrue(text.contains("translate arabic python:"))
        assertTrue(text.contains("    gui.text_font = \"fonts/Arabic.ttf\""))
        assertTrue(text.contains("    gui.name_text_font = \"fonts/Arabic.ttf\""))
        assertTrue(text.contains("    gui.interface_text_font = \"fonts/Arabic.ttf\""))
        assertTrue(text.contains("    gui.button_text_font = \"fonts/Arabic.ttf\""))
        assertTrue(text.contains("    config.rtl = True"))
    }

    @Test
    fun `without the opt-in it points at the font and says when it is missing`() {
        val project = project()

        val written = RenpyArabicSetup.write(project, "arabic")

        assertTrue(File(project, "game/tl/arabic/zz_arabic_setup.rpy").isFile)
        assertTrue(written.lines.any { it.contains("font missing") && it.contains("game/fonts/Arabic.ttf") })
        // Nothing was copied into the project: that only happens when someone asks for it.
        assertFalse(File(project, "game/fonts/Arabic.ttf").exists())
    }

    @Test
    fun `the opt-in copies the font and the licence that has to travel with it`() {
        val project = project()
        val fontDir = temporary.newFolder("bundle")
        File(fontDir, "Vazirmatn-RD-UI-Light.ttf").writeText("not really a font")
        File(fontDir, "LICENSE-Vazirmatn.txt").writeText("SIL Open Font License 1.1")

        val written = RenpyArabicSetup.write(
            project,
            "arabic",
            copyFontFrom = File(fontDir, "Vazirmatn-RD-UI-Light.ttf"),
        )

        assertEquals("not really a font", File(project, "game/fonts/Arabic.ttf").readText())
        assertEquals("SIL Open Font License 1.1", File(project, "game/fonts/LICENSE-Vazirmatn.txt").readText())
        assertTrue(written.lines.any { it.contains("OFL requires the licence") })
        assertFalse(written.lines.any { it.contains("font missing") })
    }

    @Test
    fun `the opt-in refuses a font whose licence is not next to it`() {
        val project = project()
        val fontDir = temporary.newFolder("bundle-without-licence")
        File(fontDir, "SomeFont.ttf").writeText("bytes")

        val error = runCatching {
            RenpyArabicSetup.write(project, "arabic", copyFontFrom = File(fontDir, "SomeFont.ttf"))
        }.exceptionOrNull() as IllegalArgumentException

        assertTrue(error.message!!.contains("no licence"))
        assertFalse(File(project, "game/fonts/Arabic.ttf").exists())
    }

    @Test
    fun `refuses a font path that escapes the game directory`() {
        val project = project()

        val error = runCatching { RenpyArabicSetup.write(project, "arabic", fontPath = "../outside.ttf") }
            .exceptionOrNull() as IllegalArgumentException

        assertTrue(error.message!!.contains("relative to the game directory"))
    }
}
