package com.omega.arabify

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.zip.ZipFile

/** Godot 4 scripts (GDSC version 101, zstd body) must be refused untouched: the stage only knows Godot 3 v13. */
class Godot4GdscRefusalTest {
    @Test fun godot4HeaderIsRefused() {
        val header = byteArrayOf('G'.code.toByte(), 'D'.code.toByte(), 'S'.code.toByte(), 'C'.code.toByte(), 0x65, 0, 0, 0) + ByteArray(40)
        assertFalse(GdscV13.isGdsc(header))
        assertNull(GdscV13.parse(header))
    }

    /** Real Pokewilds 0.10 (Godot 4.5, publisher GitHub release): the Godot 3 parser still refuses every script. Local only (285 MB). */
    @Test fun realPokewildsIsRefusedByTheV13Parser() {
        val path = System.getenv("ARABIFY_POKEWILDS_APK")
        assumeTrue("ARABIFY_POKEWILDS_APK not set", path != null)
        var gdc = 0
        ZipFile(File(path!!)).use { z ->
            for (e in z.entries()) {
                if (e.isDirectory || !e.name.endsWith(".gdc")) continue
                assertNull(e.name, GdscV13.parse(z.getInputStream(e).use { it.readBytes() })); gdc++
            }
        }
        assertTrue(gdc > 100)
    }

    /** The member stage on the real Godot 4 game: only .gdc files change, each still parses, markers and keys survive. */
    @Test fun realPokewildsMemberStageChangesOnlyProseInScripts() {
        val path = System.getenv("ARABIFY_POKEWILDS_APK")
        assumeTrue("ARABIFY_POKEWILDS_APK not set", path != null)
        val apk = File(path!!)
        val out = File.createTempFile("pwild", ".apk"); out.delete()
        val (report, stats) = runBlocking { Godot3GdscMemberLocalizer.transform(apk, out, null) { v -> "ترجمة طويلة لهذا النص " + Regex("%[sd]|\\{[^{}]*\\}|\\[/?[A-Za-z][^\\[\\]]*\\]").findAll(v).joinToString(" ") { m -> m.value } } }!!
        println("POKEMEMBER godot4=${stats.godot4Scripts} refused=${stats.godot4Refused} filesTranslated=${report.filesTranslated} strings=${report.stringsTranslated} skipped=${report.stringsSkipped} size=${apk.length()}->${out.length()}")
        assertEquals(0, stats.godot4Refused)
        assertTrue(report.stringsTranslated > 100)
        var changed = 0
        ZipFile(apk).use { a -> ZipFile(out).use { b ->
            for (e in a.entries()) {
                if (e.isDirectory || e.name.uppercase().startsWith("META-INF/")) continue
                val x = a.getInputStream(e).use { it.readBytes() }
                val y = b.getInputStream(b.getEntry(e.name)).use { it.readBytes() }
                if (x.contentEquals(y)) continue
                assertTrue("only .gdc may change: ${e.name}", e.name.endsWith(".gdc"))
                val sa = (GdscV101.parse(x) as GdscV101.Outcome.Ok).script
                val sb = (GdscV101.parse(y) as GdscV101.Outcome.Ok).script
                assertArrayEquals(e.name, sa.prefix, sb.prefix)
                assertArrayEquals(e.name, sa.tail, sb.tail)
                assertEquals(sa.constants.size, sb.constants.size)
                changed++
            }
        } }
        assertEquals(report.filesTranslated, changed)
        out.delete()
    }

    /**
     * CI hook: when ARABIFY_POKEWILDS_APK and ARABIFY_POKEWILDS_OUT are set, write the rebuilt (unsigned) APK.
     * The translator is a fixed Arabic stub, NOT a real translation: it exists to test rendering on a device.
     */
    @Test fun writeStubRebuiltPokewildsForEmulator() {
        val src = System.getenv("ARABIFY_POKEWILDS_APK")
        val dst = System.getenv("ARABIFY_POKEWILDS_OUT")
        assumeTrue("ARABIFY_POKEWILDS_APK/OUT not set", src != null && dst != null)
        val out = File(dst!!); out.delete()
        val marker = Regex("%[sd]|\\{[^{}]*\\}|\\[/?[A-Za-z][^\\[\\]]*\\]")
        val (report, stats) = runBlocking { Godot3GdscMemberLocalizer.transform(File(src!!), out, null) { v -> "عربي تجربة " + marker.findAll(v).joinToString(" ") { m -> m.value } } }!!
        println("POKESTUB scripts=${stats.godot4Scripts} refused=${stats.godot4Refused} strings=${report.stringsTranslated}")
        assertEquals(0, stats.godot4Refused)
        assertTrue(out.length() > 0)
    }
}
