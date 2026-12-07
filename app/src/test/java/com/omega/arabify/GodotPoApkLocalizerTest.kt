package com.omega.arabify

import java.io.File
import java.util.zip.ZipFile
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class GodotPoApkLocalizerTest {
    @Test fun missingInputReturnsNull() {
        val dir = createTempDir("godotpo")
        try {
            assertNull(runBlocking { GodotPoApkLocalizer.tryLocalize(File(dir, "x.apk"), File(dir, "o.apk"), File(dir, "w")) { it } })
        } finally { dir.deleteRecursively() }
    }

    @Test fun addsUnshapedArabicPoToRealLibreMemoryAndKeepsEverythingElse() {
        val path = System.getenv("ARABIFY_LIBREMEMORY_APK")
        assumeTrue("ARABIFY_LIBREMEMORY_APK not set", path != null)
        val input = File(path!!)
        val dir = createTempDir("godotpoapk")
        try {
            val out = File(dir, "out.apk")
            val report = runBlocking { GodotPoApkLocalizer.tryLocalize(input, out, File(dir, "w")) { "مرحبا " + it } }
            assertNotNull("stage must run on Libre Memory", report)
            assertEquals("assets/locale/ar.po", report!!.addedEntry)
            assertTrue(report.translated > 0)
            ZipFile(input).use { a -> ZipFile(out).use { b ->
                val po = b.getInputStream(b.getEntry("assets/locale/ar.po")).use { String(it.readBytes(), Charsets.UTF_8) }
                assertTrue(po.contains("\"Language: ar\\n\""))
                assertTrue(po.contains("msgid \"Menu\""))
                assertTrue("not pre-shaped", po.contains("مرحبا"))
                assertFalse("no presentation-form letters", po.any { it in '\uFE70'..'\uFEFF' })
                val project = b.getInputStream(b.getEntry("assets/project.binary")).use { it.readBytes() }
                val listed = GodotProjectBinary.translations(project)!!
                assertEquals(13, listed.size)
                assertEquals("res://locale/ar.po", listed.last())
                var compared = 0
                a.entries().asSequence().forEach { e ->
                    if (e.name.uppercase().startsWith("META-INF/") || e.name == "assets/project.binary" || e.isDirectory) return@forEach
                    assertTrue("changed ${e.name}", a.getInputStream(e).use { it.readBytes() }.contentEquals(b.getInputStream(b.getEntry(e.name)).use { it.readBytes() }))
                    compared++
                }
                assertTrue(compared > 100)
                println("GODOTPO entries=${report.entries} translated=${report.translated} skipped=${report.skipped} compared=$compared")
            } }
        } finally { dir.deleteRecursively() }
    }
}
