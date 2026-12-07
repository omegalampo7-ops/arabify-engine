package com.omega.arabify

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

class Godot3GdscMemberLocalizerTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun le(v: Int) = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array()

    private fun gdc(strings: List<String>): ByteArray {
        val o = ByteArrayOutputStream()
        o.write("GDSC".toByteArray()); o.write(le(13)); o.write(le(0)); o.write(le(strings.size)); o.write(le(0)); o.write(le(strings.size))
        for (s in strings) {
            val d = s.toByteArray(); o.write(le(4)); o.write(le(d.size)); o.write(d); repeat((4 - d.size % 4) % 4) { o.write(0) }
        }
        for (i in strings.indices) o.write(le(GdscV13.TK_CONSTANT or (i shl 8) or 0x80))
        return o.toByteArray()
    }

    private fun apk(vararg files: Pair<String, ByteArray>): File {
        val f = tmp.newFile()
        ZipOutputStream(f.outputStream()).use { z ->
            for ((n, b) in files) { z.putNextEntry(ZipEntry(n)); z.write(b); z.closeEntry() }
        }
        return f
    }

    @Test fun translatesTextFolderScriptsAndLeavesCodeAlone() = runBlocking {
        val text = gdc(listOf("The gate is closed. Find the old key."))
        val code = gdc(listOf("The gate is closed. Find the old key."))
        val input = apk("assets/localization/en.gdc" to text, "assets/scripts/Player.gdc" to code, "project.binary" to ByteArray(4))
        val out = File(tmp.root, "out.apk")
        val (report, stats) = Godot3GdscMemberLocalizer.transform(input, out, null) { "البوابة مغلقة." }!!
        assertEquals(1, report.filesTranslated); assertEquals(1, stats.strings)
        ZipFile(out).use { z ->
            val t = GdscV13.parse(z.getInputStream(z.getEntry("assets/localization/en.gdc")).readBytes())!!
            assertEquals(ArabicShaper.toVisual("البوابة مغلقة.").let { it }, (t.constants[0] as GdscV13.Constant.Text).value.let { v -> v })
            assertArrayEquals(code, z.getInputStream(z.getEntry("assets/scripts/Player.gdc")).readBytes())
            assertNotNull(z.getEntry("project.binary"))
        }
    }

    @Test fun returnsNullWhenNothingToTranslate() = runBlocking {
        val input = apk("assets/scripts/Player.gdc" to gdc(listOf("The gate is closed. Find the old key.")))
        assertNull(Godot3GdscMemberLocalizer.transform(input, File(tmp.root, "o.apk"), null) { "x y z" })
        val input2 = apk("a.txt" to ByteArray(3))
        assertNull(Godot3GdscMemberLocalizer.transform(input2, File(tmp.root, "o2.apk"), null) { "x y z" })
        assertTrue(true)
    }

    @Test fun mergesArabicIntoBundledTtfWithoutArabic() = runBlocking {
        val tiny = TinyFont.build("fontello")
        val input = apk(
            "assets/localization/en.gdc" to gdc(listOf("The gate is closed. Find the old key.")),
            "assets/fonts/game.ttf" to tiny,
            // Labelled fixture licence: the fixture font is a synthetic test double, not a real typeface.
            "assets/fonts/OFL.txt" to FIXTURE_FONT_LICENCE.toByteArray(),
        )
        val out = File(tmp.root, "outf.apk")
        val assets = File("src/main/assets")
        val (_, stats) = Godot3GdscMemberLocalizer.transform(
            input, out,
            { f -> File(assets, f.assetPath).readBytes() },
            { f -> File(assets, f.licenseAssetPath).takeIf { it.isFile }?.readText() },
        ) { "البوابة مغلقة." }!!
        assertEquals(1, stats.fontsMerged)
        ZipFile(out).use { z ->
            val p = FontAnalyzer.analyze(z.getInputStream(z.getEntry("assets/fonts/game.ttf")).readBytes())
            assertTrue(p.hasArabicCore)
            assertTrue(p.supports(0x41))
        }
    }

    @Test fun refusesToMergeIntoABundledTtfWhenNoLicenceIsInHand() = runBlocking {
        val tiny = TinyFont.build("fontello")
        val input = apk(
            "assets/localization/en.gdc" to gdc(listOf("The gate is closed. Find the old key.")),
            "assets/fonts/game.ttf" to tiny,
        )
        val out = File(tmp.root, "outn.apk")
        val assets = File("src/main/assets")
        // No catalogue licence and no sidecar: both fonts entering the merge are unlicensed.
        val (_, stats) = Godot3GdscMemberLocalizer.transform(
            input, out, { f -> File(assets, f.assetPath).readBytes() },
        ) { "البوابة مغلقة." }!!

        assertEquals(0, stats.fontsMerged)
        val note = stats.fontNotes.joinToString(" ")
        println("GODOT-BLOCKED-LINE $note")
        File("build/licence-lines.txt").appendText("GODOT-BLOCKED-LINE $note\n", Charsets.UTF_8)
        assertTrue("the note does not say the merge was blocked: $note", note.contains("تم منع دمج"))
        assertTrue("the note does not name the game font: $note", note.contains("fontello"))
        assertTrue("the note does not name the glyph source: $note", note.contains("Noto Naskh Arabic"))
        ZipFile(out).use { z ->
            assertArrayEquals(tiny, z.getInputStream(z.getEntry("assets/fonts/game.ttf")).readBytes())
        }
    }
}
