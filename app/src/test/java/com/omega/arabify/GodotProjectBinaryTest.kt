package com.omega.arabify

import java.io.File
import java.util.zip.ZipFile
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assume.assumeTrue
import org.junit.Test

class GodotProjectBinaryTest {
    private fun sample(translations: List<String>?): ByteArray {
        val settings = mutableListOf(
            GodotProjectBinary.Setting("application/config/name", GodotProjectBinary.encodeStringArray(listOf("x"))),
        )
        if (translations != null) settings += GodotProjectBinary.Setting(GodotProjectBinary.TRANSLATIONS_KEY, GodotProjectBinary.encodeStringArray(translations))
        return GodotProjectBinary.write(settings)
    }

    @Test fun roundTripsAndAddsPathWithPadding() {
        val data = sample(listOf("res://a.translation"))
        val patched = GodotProjectBinary.withTranslation(data, "res://b.ar.translation")!!
        assertEquals(listOf("res://a.translation", "res://b.ar.translation"), GodotProjectBinary.translations(patched))
        assertArrayEquals(data, GodotProjectBinary.withTranslation(data, "res://a.translation"))
    }

    @Test fun refusesMissingSettingOrBadFile() {
        assertNull(GodotProjectBinary.withTranslation(sample(null), "res://x"))
        assertNull(GodotProjectBinary.parse("nope".toByteArray()))
        assertNull(GodotProjectBinary.parse("ECFG".toByteArray() + byteArrayOf(5, 0, 0, 0)))
    }

    @Test fun patchesTheRealBall2BoxProjectBinary() {
        val path = System.getenv("ARABIFY_BALL2BOX_APK")
        assumeTrue("ARABIFY_BALL2BOX_APK not set", path != null)
        ZipFile(File(path!!)).use { zip ->
            val data = zip.getInputStream(zip.getEntry("assets/project.binary")).use { it.readBytes() }
            val before = GodotProjectBinary.parse(data)!!
            assertEquals(32, before.size)
            assertEquals(4, GodotProjectBinary.translations(data)!!.size)
            assertEquals("res://assets/i18n/UltimateTossi18n.de.translation", GodotProjectBinary.translations(data)!!.first())
            // decode then encode must reproduce the original setting bytes exactly
            val orig = before.first { it.key == GodotProjectBinary.TRANSLATIONS_KEY }.value
            assertArrayEquals(orig, GodotProjectBinary.encodeStringArray(GodotProjectBinary.translations(data)!!))
            assertArrayEquals(data, GodotProjectBinary.write(before)) // byte-exact round trip
            val ar = "res://assets/i18n/UltimateTossi18n.ar.translation"
            val patched = GodotProjectBinary.withTranslation(data, ar)!!
            val after = GodotProjectBinary.parse(patched)!!
            assertEquals(before.size, after.size)
            before.zip(after).forEach { (a, b) ->
                assertEquals(a.key, b.key)
                if (a.key != GodotProjectBinary.TRANSLATIONS_KEY) assertArrayEquals(a.value, b.value)
            }
            assertEquals(5, GodotProjectBinary.translations(patched)!!.size)
            assertEquals(ar, GodotProjectBinary.translations(patched)!!.last())
        }
    }
}

class GodotProjectBinaryGodot4Test {
    @Test fun patchesGodot4PackedStringArrayKeepingItsType() {
        val key = GodotProjectBinary.TRANSLATIONS_KEY_GODOT4
        val data = GodotProjectBinary.write(listOf(GodotProjectBinary.Setting(key, GodotProjectBinary.encodeStringArray(listOf("res://locale/fr.po"), 34))))
        val patched = GodotProjectBinary.withTranslation(data, "res://locale/ar.po")!!
        assertEquals(listOf("res://locale/fr.po", "res://locale/ar.po"), GodotProjectBinary.translations(patched))
        val value = GodotProjectBinary.parse(patched)!!.single().value
        assertEquals(34, java.nio.ByteBuffer.wrap(value).order(java.nio.ByteOrder.LITTLE_ENDIAN).getInt(0))
    }

    @Test fun patchesTheRealLibreMemoryProjectBinary() {
        val path = System.getenv("ARABIFY_LIBREMEMORY_APK")
        assumeTrue("ARABIFY_LIBREMEMORY_APK not set", path != null)
        ZipFile(File(path!!)).use { zip ->
            val data = zip.getInputStream(zip.getEntry("assets/project.binary")).use { it.readBytes() }
            val before = GodotProjectBinary.parse(data)!!
            assertEquals(25, before.size)
            assertEquals(12, GodotProjectBinary.translations(data)!!.size)
            assertEquals("res://locale/fr.po", GodotProjectBinary.translations(data)!!.first())
            val orig4 = before.first { it.key == GodotProjectBinary.TRANSLATIONS_KEY_GODOT4 }.value
            assertArrayEquals(orig4, GodotProjectBinary.encodeStringArray(GodotProjectBinary.translations(data)!!, 34))
            assertArrayEquals(data, GodotProjectBinary.write(before))
            val patched = GodotProjectBinary.withTranslation(data, "res://locale/ar.po")!!
            val after = GodotProjectBinary.parse(patched)!!
            before.zip(after).forEach { (a, b) ->
                assertEquals(a.key, b.key)
                if (a.key != GodotProjectBinary.TRANSLATIONS_KEY_GODOT4) assertArrayEquals(a.value, b.value)
            }
            assertEquals("res://locale/ar.po", GodotProjectBinary.translations(patched)!!.last())
        }
    }
}
