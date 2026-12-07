package com.omega.arabify

import java.io.File
import java.util.zip.ZipFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertArrayEquals
import org.junit.Assume.assumeTrue
import org.junit.Test

class GodotPHashTranslationWriterTest {
    // Keys recovered from the real Ball2Box APK and confirmed by Godot's two-step hash.
    private val ball2boxKeys = listOf(
        "BALLS", "BOUNCE", "BUY", "FOLLOW", "GO", "HELP", "HELP_INSTRUCTIONS", "LEVEL", "LEVELS",
        "MASS", "MENU", "MORE_GAMES", "NEXT", "PASTE", "PLAY", "REPLAY", "SELECT",
    )

    @Test fun largerPrimeMatchesGodotList() {
        assertEquals(23, GodotPHashTranslationWriter.largerPrime(17))
        assertEquals(5, GodotPHashTranslationWriter.largerPrime(1))
        assertEquals(13, GodotPHashTranslationWriter.largerPrime(5))
    }

    @Test fun rejectsEmptyOrForeignTemplate() {
        assertNull(GodotPHashTranslationWriter.generate(mapOf("A" to "b"), "ar", ByteArray(10)))
    }

    @Test fun regeneratesRealTablesAndWritesArabicThatReadsBack() {
        val path = System.getenv("ARABIFY_BALL2BOX_APK")
        assumeTrue("ARABIFY_BALL2BOX_APK not set", path != null)
        ZipFile(File(path!!)).use { zip ->
            fun load(lang: String) = zip.getInputStream(zip.getEntry("assets/assets/i18n/UltimateTossi18n.$lang.translation")).use { it.readBytes() }
            val enBytes = load("en")
            val en = GodotPHashTranslationReader.parse(enBytes)!!
            val messages = ball2boxKeys.associateWith { assertNotNull("key $it must verify", en.lookup(it)); en.lookup(it)!! }
            assertEquals(17, messages.size)

            // Same messages through our writer must reproduce Godot's own hash table and per-bucket function ids.
            val again = GodotPHashTranslationReader.parse(GodotPHashTranslationWriter.generate(messages, null, enBytes)!!)!!
            assertArrayEquals(en.hashTable, again.hashTable)
            en.hashTable.distinct().filter { it != -1 }.forEach { slot ->
                assertEquals("hash function id of bucket $slot", en.bucketTable[slot + 1], again.bucketTable[slot + 1])
                assertEquals(en.bucketTable[slot], again.bucketTable[slot])
            }

            // An Arabic locale reads back through the same reader and keeps every key.
            val arabic = messages.mapValues { (k, _) -> "عربي-" + k }
            val arBytes = GodotPHashTranslationWriter.generate(arabic, "ar", enBytes)!!
            val ar = GodotPHashTranslationReader.parse(arBytes)!!
            assertEquals("ar", ar.locale)
            ball2boxKeys.forEach { assertEquals(arabic.getValue(it), ar.lookup(it)) }
            println("GODOTWRITE en=${enBytes.size} ar=${arBytes.size}")
        }
    }
}
