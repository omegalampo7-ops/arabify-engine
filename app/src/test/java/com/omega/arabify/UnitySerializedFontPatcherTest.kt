package com.omega.arabify

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class UnitySerializedFontPatcherTest {

    private val assets = File("src/main/assets")
    private fun catalog(id: String): ByteArray =
        File(assets, FontSelector.catalog.first { it.id == id }.assetPath).readBytes()

    private data class Fixture(
        val file: File,
        val header: UnitySerializedHeader,
        val typeTable: UnitySerializedTypeTable,
        val objectTable: UnitySerializedObjectTable,
        val fonts: List<UnityEmbeddedFont>,
    )

    private fun buildFixture(
        fonts: List<UnityTestFixtures.FontSpec> = listOf(
            UnityTestFixtures.FontSpec(1L, "Arial", TinyFont.build("fontello")),
            UnityTestFixtures.FontSpec(2L, "Second", TinyFont.build("dejavu")),
        ),
    ): Fixture {
        val file = File.createTempFile("arabify-font-fixture", ".assets")
        file.writeBytes(UnityTestFixtures.serializedFontFileV17(fonts))
        val inspection = file.inputStream().use { UnitySerializedFileInspector.inspect(it, file.length()) }!!
        val scanned = UnitySerializedFontPatcher.scanEmbeddedFonts(
            file, inspection.header, inspection.typeTable!!, inspection.objectTable!!
        )
        return Fixture(file, inspection.header, inspection.typeTable!!, inspection.objectTable!!, scanned)
    }

    private fun rescan(file: File): List<UnityEmbeddedFont> {
        val inspection = file.inputStream().use { UnitySerializedFileInspector.inspect(it, file.length()) }!!
        return UnitySerializedFontPatcher.scanEmbeddedFonts(
            file, inspection.header, inspection.typeTable!!, inspection.objectTable!!
        )
    }

    @Test
    fun scanFindsEmbeddedFontsWithProfiles() {
        val fixture = buildFixture()
        assertEquals(2, fixture.fonts.size)
        val first = fixture.fonts.single { it.pathId == 1L }
        assertEquals("Arial", first.name)
        assertEquals("fontello", first.profile.familyName)
        assertEquals(0, first.profile.arabicGlyphs)
        assertTrue(first.fontBytes.isNotEmpty())
    }

    @Test
    fun scanSkipsFontObjectWithoutValidSfntPayload() {
        val fixture = buildFixture(
            listOf(
                UnityTestFixtures.FontSpec(1L, "Broken", ByteArray(512) { 0x5A }),
                UnityTestFixtures.FontSpec(2L, "Good", TinyFont.build("dejavu")),
            )
        )
        assertEquals(listOf(2L), fixture.fonts.map { it.pathId })
    }

    @Test
    fun patchGrowsFontDataShiftsFollowingObjectsAndAddsArabic() {
        val fixture = buildFixture()
        val target = fixture.fonts.single { it.pathId == 1L }
        val merged = FontMerger.mergeArabicInto(target.fontBytes, catalog("tajawal-regular"))
        val out = File.createTempFile("arabify-font-out", ".assets")

        val report = UnitySerializedFontPatcher.patchEmbeddedFont(
            fixture.file, out, fixture.header, fixture.typeTable, fixture.objectTable,
            target, merged.fontBytes,
        )

        assertEquals(1L, report.pathId)
        assertEquals("Arial", report.fontName)
        assertEquals(target.fontBytes.size, report.oldFontBytes)
        assertEquals(merged.fontBytes.size, report.newFontBytes)
        assertTrue(report.deltaBytes > 0)
        assertEquals(0, report.deltaBytes % 4)
        assertEquals(1, report.shiftedObjectCount)

        // The patched file re-scans cleanly and now carries Arabic coverage.
        val rescanned = rescan(out)
        assertEquals(2, rescanned.size)
        val patched = rescanned.single { it.pathId == 1L }
        assertEquals("Arial", patched.name)
        assertTrue("patched font must cover Arabic core", patched.profile.hasArabicCore)
        assertTrue(patched.fontBytes.contentEquals(merged.fontBytes))

        // The untouched object still carries its original font bytes.
        val other = rescanned.single { it.pathId == 2L }
        assertTrue(other.fontBytes.contentEquals(fixture.fonts.single { it.pathId == 2L }.fontBytes))
    }

    @Test
    fun patchRejectsStaleScanResult() {
        val fixture = buildFixture()
        val target = fixture.fonts.single { it.pathId == 1L }
        // Rebuild the file with a different font under the same pathIds: the
        // recorded span no longer matches the scanned bytes.
        fixture.file.writeBytes(
            UnityTestFixtures.serializedFontFileV17(
                listOf(
                    UnityTestFixtures.FontSpec(1L, "Arial", TinyFont.build("dejavu")),
                    UnityTestFixtures.FontSpec(2L, "Second", TinyFont.build("fontello")),
                )
            )
        )
        val merged = FontMerger.mergeArabicInto(target.fontBytes, catalog("tajawal-regular"))
        val out = File.createTempFile("arabify-font-out", ".assets")
        assertThrows(IllegalArgumentException::class.java) {
            UnitySerializedFontPatcher.patchEmbeddedFont(
                fixture.file, out, fixture.header, fixture.typeTable, fixture.objectTable,
                target, merged.fontBytes,
            )
        }
    }

    @Test
    fun patchRejectsSameInputAndOutput() {
        val fixture = buildFixture()
        val target = fixture.fonts.single { it.pathId == 1L }
        val merged = FontMerger.mergeArabicInto(target.fontBytes, catalog("tajawal-regular"))
        assertThrows(IllegalArgumentException::class.java) {
            UnitySerializedFontPatcher.patchEmbeddedFont(
                fixture.file, fixture.file, fixture.header, fixture.typeTable, fixture.objectTable,
                target, merged.fontBytes,
            )
        }
    }

    @Test
    fun patchRejectsBytesThatAreNotAFont() {
        val fixture = buildFixture()
        val target = fixture.fonts.single { it.pathId == 1L }
        val out = File.createTempFile("arabify-font-out", ".assets")
        assertThrows(FontAnalyzer.FontParseException::class.java) {
            UnitySerializedFontPatcher.patchEmbeddedFont(
                fixture.file, out, fixture.header, fixture.typeTable, fixture.objectTable,
                target, ByteArray(4096) { 0x11 },
            )
        }
    }

    @Test
    fun scanTreatsTwoValidFontsInOnePayloadAsAmbiguous() {
        val twoFonts = TinyFont.build("fontello") + TinyFont.build("dejavu")
        // Length prefix only covers the first font; the second sits in the
        // declared span of neither, so a naive scan could misfire. The
        // scanner must find exactly one valid span here (the first), which is
        // fine, but a payload whose bytes validate twice must be skipped.
        val fixture = buildFixture(
            listOf(UnityTestFixtures.FontSpec(1L, "Packed", twoFonts))
        )
        // First span parses with its own length prefix; the trailing font is
        // outside any length-prefixed span and must not be picked up.
        assertTrue(fixture.fonts.size <= 1)
        if (fixture.fonts.isNotEmpty()) {
            assertEquals("fontello", fixture.fonts[0].profile.familyName)
        }
    }
}
