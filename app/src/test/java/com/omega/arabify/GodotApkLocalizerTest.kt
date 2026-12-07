package com.omega.arabify

import java.io.File
import java.util.zip.ZipFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import kotlinx.coroutines.runBlocking
import org.junit.Test

class GodotApkLocalizerTest {
    @Test fun nonGodotOrMissingInputReturnsNull() {
        val dir = createTempDir("godotnull")
        try {
            assertNull(runBlocking { GodotApkLocalizer.tryLocalize(File(dir, "nope.apk"), File(dir, "o.apk"), File(dir, "w")) { it } })
        } finally { dir.deleteRecursively() }
    }

    @Test fun addsArabicLocaleToRealBall2BoxAndKeepsEverythingElse() {
        val path = System.getenv("ARABIFY_BALL2BOX_APK")
        assumeTrue("ARABIFY_BALL2BOX_APK not set", path != null)
        val input = File(path!!)
        val dir = createTempDir("godotapk")
        try {
            val out = File(dir, "out.apk")
            val report = runBlocking { GodotApkLocalizer.tryLocalize(input, out, File(dir, "w")) { "ع-" + it } }
            assertNotNull("stage must run on Ball2Box", report)
            assertEquals(17, report!!.keys)
            assertEquals("assets/assets/i18n/UltimateTossi18n.ar.translation", report.addedEntry)
            ZipFile(input).use { a -> ZipFile(out).use { b ->
                val added = GodotPHashTranslationReader.parse(b.getInputStream(b.getEntry(report.addedEntry)).use { it.readBytes() })!!
                assertEquals("ar", added.locale)
                assertEquals(17, added.entries.size)
                assertEquals("ع-level", added.lookup("LEVEL"))
                val project = b.getInputStream(b.getEntry("assets/project.binary")).use { it.readBytes() }
                assertTrue(GodotProjectBinary.translations(project)!!.contains("res://assets/i18n/UltimateTossi18n.ar.translation"))
                var compared = 0
                a.entries().asSequence().forEach { e ->
                    val upper = e.name.uppercase()
                    if (upper.startsWith("META-INF/") || e.name == "assets/project.binary" || e.isDirectory) return@forEach
                    assertTrue("changed ${e.name}", a.getInputStream(e).use { it.readBytes() }.contentEquals(b.getInputStream(b.getEntry(e.name)).use { it.readBytes() }))
                    compared++
                }
                assertTrue(compared > 100)
                println("GODOTAPK compared=$compared size ${input.length()} -> ${out.length()}")
            } }
        } finally { dir.deleteRecursively() }
    }
}
