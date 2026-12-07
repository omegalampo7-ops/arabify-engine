package com.omega.arabify

import java.io.File
import java.util.zip.ZipFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assume.assumeTrue
import org.junit.Test

class GodotRsrcV4ReaderTest {
    @Test fun readsRealGodot4OptimizedTranslationFilesFromJigsaw() {
        val p = System.getenv("ARABIFY_JIGSAW_APK"); assumeTrue("ARABIFY_JIGSAW_APK not set", p != null)
        ZipFile(File(p!!)).use { z ->
            val de = GodotPHashTranslationReader.parse(z.getInputStream(z.getEntry("assets/ui/lang.de.translation")).readBytes())
            assertNotNull(de)
            assertEquals("de", de!!.locale)
            assertEquals(12, de.entries.size)
            val en = GodotPHashTranslationReader.parse(z.getInputStream(z.getEntry("assets/ui/lang.en.translation")).readBytes())!!
            // Keys recovered from the APK's text resources, confirmed by the engine hash.
            assertEquals("Information", en.lookup("INFORMATION"))
            assertEquals("Puzzle Size", en.lookup("PUZZLE_SIZE"))
            assertNull(en.lookup("NOT_A_REAL_KEY"))
        }
    }

    @Test fun stillRefusesUnknownMajorVersions() {
        val bytes = ByteArray(64).also { "RSRC".toByteArray().copyInto(it); it[12] = 9 }
        assertNull(GodotPHashTranslationReader.parse(bytes))
    }
}
