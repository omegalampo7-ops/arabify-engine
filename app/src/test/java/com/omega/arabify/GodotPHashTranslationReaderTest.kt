package com.omega.arabify

import java.io.File
import java.util.zip.ZipFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class GodotPHashTranslationReaderTest {
    @Test fun smazDecodesCodebookAndVerbatimRuns() {
        // 1 = "the", 0 = " ", 254 = one verbatim byte, 255 = run of (n+1) bytes
        assertEquals("the the", String(Smaz.decompress(byteArrayOf(1, 0, 1))!!))
        assertEquals("Z", String(Smaz.decompress(byteArrayOf(254.toByte(), 'Z'.code.toByte()))!!))
        assertEquals("ab", String(Smaz.decompress(byteArrayOf(255.toByte(), 1, 'a'.code.toByte(), 'b'.code.toByte()))!!))
        assertNull(Smaz.decompress(byteArrayOf(254.toByte())))
        assertNull(Smaz.decompress(byteArrayOf(255.toByte(), 5, 1)))
    }

    @Test fun refusesNonRsrcAndTruncatedInput() {
        assertNull(GodotPHashTranslationReader.parse(ByteArray(0)))
        assertNull(GodotPHashTranslationReader.parse("not a resource".toByteArray()))
        assertNull(GodotPHashTranslationReader.parse("RSRC".toByteArray() + ByteArray(40)))
    }

    @Test fun readsTheFourRealBall2BoxTranslations() {
        val path = System.getenv("ARABIFY_BALL2BOX_APK")
        assumeTrue("ARABIFY_BALL2BOX_APK not set", path != null)
        ZipFile(File(path!!)).use { zip ->
            val parsed = listOf("en", "de", "es", "it").associateWith { lang ->
                val data = zip.getInputStream(zip.getEntry("assets/assets/i18n/UltimateTossi18n.$lang.translation")).use { it.readBytes() }
                val t = GodotPHashTranslationReader.parse(data)
                assertNotNull("$lang must parse", t)
                t!!
            }
            parsed.forEach { (lang, t) ->
                assertEquals("$lang entries", 17, t.entries.size)
                assertEquals(23, t.hashTable.size)
                if (lang != "en") assertEquals(lang, t.locale)
            }
            // keys are stored only as hashes: uppercase IDs verify through Godot's two-step hash
            assertEquals("level", parsed.getValue("en").lookup("LEVEL"))
            assertEquals("menü", parsed.getValue("de").lookup("MENU"))
            assertEquals("nochmal", parsed.getValue("de").lookup("REPLAY"))
            assertNull(parsed.getValue("en").lookup("level"))
            assertNull(parsed.getValue("en").lookup("NOT_A_KEY"))
            println("GODOT en=" + parsed.getValue("en").entries.map { it.value })
        }
    }
}
