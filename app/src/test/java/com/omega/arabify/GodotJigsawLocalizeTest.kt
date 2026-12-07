package com.omega.arabify

import java.io.File
import java.util.zip.ZipFile
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Patched-file level only: nothing here runs the game. */
class GodotJigsawLocalizeTest {
    private fun bytes(z: ZipFile, n: String) = z.getInputStream(z.getEntry(n)).readBytes()

    @Test fun godot4WriterRoundTripsAndKeepsStructure() {
        val p = System.getenv("ARABIFY_JIGSAW_APK"); assumeTrue("ARABIFY_JIGSAW_APK not set", p != null)
        ZipFile(File(p!!)).use { z ->
            val de = bytes(z, "assets/ui/lang.de.translation")
            val parsed = GodotPHashTranslationReader.parse(de)!!
            assertTrue(parsed.godot4)
            val msgs = linkedMapOf("INFORMATION" to "x", "PUZZLE_SIZE" to "y", "A_KEY" to "ز")
            val out = GodotPHashTranslationWriter.generate(msgs, "ar", de)!!
            val back = GodotPHashTranslationReader.parse(out)!!
            assertEquals("ar", back.locale)
            assertEquals("ز", back.lookup("A_KEY"))
            // Header up to the resource and the file tail are the game's own bytes.
            assertTrue(out.copyOfRange(0, parsed.resourceOffset).contentEquals(de.copyOfRange(0, parsed.resourceOffset)))
            assertTrue(out.copyOfRange(out.size - 4, out.size).contentEquals("RSRC".toByteArray()))
        }
    }

    @Test fun stageLocalizesRealJigsawApk() {
        val p = System.getenv("ARABIFY_JIGSAW_APK"); assumeTrue("ARABIFY_JIGSAW_APK not set", p != null)
        val dir = createTempDir("jigsaw")
        try {
            val out = File(dir, "out.apk")
            val report = runBlocking { GodotApkLocalizer.tryLocalize(File(p!!), out, File(dir, "w")) { "ع-" + it } }
            assertNotNull("stage refused", report)
            assertEquals(9, report!!.keys)
            assertEquals(3, report.unrecoveredKeys)
            assertEquals("assets/ui/lang.ar.translation", report.addedEntry)
            ZipFile(File(p)).use { src -> ZipFile(out).use { dst ->
                val t = GodotPHashTranslationReader.parse(bytes(dst, report.addedEntry))!!
                assertEquals("ar", t.locale)
                assertEquals(9, t.entries.size)
                assertEquals("ع-Information", t.lookup("INFORMATION"))
                assertTrue(GodotProjectBinary.translations(bytes(dst, "assets/project.binary"))!!.contains("res://ui/lang.ar.translation"))
                for (e in src.entries()) if (e.name != "assets/project.binary" && !e.name.startsWith("META-INF/")) {
                    assertTrue(e.name, bytes(src, e.name).contentEquals(bytes(dst, e.name)))
                }
            } }
        } finally { dir.deleteRecursively() }
    }
}
