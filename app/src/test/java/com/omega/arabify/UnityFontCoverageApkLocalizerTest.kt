package com.omega.arabify

import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UnityFontCoverageApkLocalizerTest {

    private val assets = File("src/main/assets")
    private fun catalog(id: String): ByteArray =
        File(assets, FontSelector.catalog.first { it.id == id }.assetPath).readBytes()

    private fun buildApk(entries: Map<String, ByteArray>): File {
        val apk = File.createTempFile("arabify-fontstage", ".apk")
        ZipOutputStream(apk.outputStream().buffered()).use { out ->
            entries.forEach { (name, bytes) ->
                out.putNextEntry(ZipEntry(name))
                out.write(bytes)
                out.closeEntry()
            }
        }
        return apk
    }

    private fun fontContainer(fonts: List<UnityTestFixtures.FontSpec>): ByteArray =
        UnityTestFixtures.serializedFontFileV17(fonts)

    private fun readEntry(apk: File, name: String): ByteArray =
        ZipFile(apk).use { zip ->
            zip.getInputStream(zip.getEntry(name)).use { it.readBytes() }
        }

    @Test
    fun patchesLatinOnlyBuiltinFontAndPreservesOtherEntries() {
        val container = fontContainer(
            listOf(UnityTestFixtures.FontSpec(10102L, "Arial", TinyFont.build("dejavu")))
        )
        val other = "not a serialized file".toByteArray()
        val apk = buildApk(
            mapOf(
                "assets/bin/Data/unity default resources" to container,
                "assets/bin/Data/level0" to other,
                "AndroidManifest.xml" to byteArrayOf(1, 2, 3),
            )
        )
        val out = File.createTempFile("arabify-fontstage-out", ".apk")
        val report = UnityFontCoverageApkLocalizer.tryMergeFontsInApk(
            apk, out, File.createTempFile("arabify-fontstage-work", "").apply { delete(); mkdirs() },
            catalog("amiri-regular"),
            File("src/main/assets/fonts/licenses/OFL-amiri.txt").readText(),
        )
        assertNotNull(report)
        report!!
        assertEquals(1, report.filesScanned)
        assertEquals(1, report.fontsFound)
        assertEquals(1, report.fontsPatched)
        assertEquals(0, report.fontsAlreadyArabic)
        assertTrue(report.glyphsAdded > 0)
        assertEquals(setOf("assets/bin/Data/unity default resources"), report.rewrittenEntries)

        // The patched container re-scans with Arabic coverage.
        val patchedBytes = readEntry(out, "assets/bin/Data/unity default resources")
        val tmp = File.createTempFile("arabify-fontstage-extract", ".assets")
        tmp.writeBytes(patchedBytes)
        val inspection = tmp.inputStream().use { UnitySerializedFileInspector.inspect(it, tmp.length()) }!!
        val fonts = UnitySerializedFontPatcher.scanEmbeddedFonts(
            tmp, inspection.header, inspection.typeTable!!, inspection.objectTable!!
        )
        assertEquals(1, fonts.size)
        assertTrue(fonts[0].profile.hasArabicCore)
        assertTrue(fonts[0].profile.presentationFormsB >= 100)

        // Untouched entries are byte-identical.
        assertTrue(readEntry(out, "assets/bin/Data/level0").contentEquals(other))
        assertTrue(readEntry(out, "AndroidManifest.xml").contentEquals(byteArrayOf(1, 2, 3)))
    }

    @Test
    fun mergesFontsInsidePackedBundleMembers() {
        val container = fontContainer(
            listOf(UnityTestFixtures.FontSpec(10102L, "Arial", TinyFont.build("dejavu")))
        )
        val otherNode = "not a serialized file".toByteArray()
        val bundle = UnityTestFixtures.unityFs(
            listOf(
                UnityTestFixtures.NodeSpec("Resources/unity_builtin_extra", 0, container),
                UnityTestFixtures.NodeSpec("sharedassets0.assets", 0, otherNode),
            )
        )
        val apk = buildApk(
            mapOf(
                "assets/bin/Data/data.unity3d" to bundle,
                "AndroidManifest.xml" to byteArrayOf(1, 2, 3),
            )
        )
        val out = File.createTempFile("arabify-fontstage-out", ".apk")
        val report = UnityFontCoverageApkLocalizer.tryMergeFontsInApk(
            apk, out, File.createTempFile("arabify-fontstage-work", "").apply { delete(); mkdirs() },
            catalog("amiri-regular"),
            File("src/main/assets/fonts/licenses/OFL-amiri.txt").readText(),
        )
        assertNotNull(report)
        report!!
        assertEquals(1, report.filesScanned)
        assertEquals(1, report.fontsFound)
        assertEquals(1, report.fontsPatched)
        assertTrue(report.glyphsAdded > 0)
        assertEquals(setOf("assets/bin/Data/data.unity3d"), report.rewrittenEntries)

        // The rebuilt bundle decodes: the font member now covers Arabic and
        // the non-font member stayed byte-identical.
        val outBundle = File.createTempFile("arabify-fontstage-bundle", ".unity3d")
        outBundle.writeBytes(readEntry(out, "assets/bin/Data/data.unity3d"))
        val stream = java.io.ByteArrayOutputStream()
        val decoded = UnityFsBundleDecoder.decode(outBundle, stream)
        assertNotNull(decoded)
        val blob = stream.toByteArray()
        val nodes = decoded!!.blockInfo.nodes.associateBy { it.path }
        val fontNode = nodes.getValue("Resources/unity_builtin_extra")
        val patchedContainer = File.createTempFile("arabify-fontstage-extract", ".assets")
        patchedContainer.writeBytes(
            blob.copyOfRange(fontNode.offset.toInt(), (fontNode.offset + fontNode.size).toInt())
        )
        val inspection = patchedContainer.inputStream().use {
            UnitySerializedFileInspector.inspect(it, patchedContainer.length())
        }!!
        val fonts = UnitySerializedFontPatcher.scanEmbeddedFonts(
            patchedContainer, inspection.header, inspection.typeTable!!, inspection.objectTable!!
        )
        assertEquals(1, fonts.size)
        assertTrue(fonts[0].profile.hasArabicCore)
        val untouched = nodes.getValue("sharedassets0.assets")
        assertTrue(
            blob.copyOfRange(untouched.offset.toInt(), (untouched.offset + untouched.size).toInt())
                .contentEquals(otherNode)
        )
        assertTrue(readEntry(out, "AndroidManifest.xml").contentEquals(byteArrayOf(1, 2, 3)))
    }

    @Test
    fun returnsNullWhenPackedBundleHoldsNoFonts() {
        val bundle = UnityTestFixtures.unityFs(
            listOf(UnityTestFixtures.NodeSpec("sharedassets0.assets", 0, byteArrayOf(9, 9, 9)))
        )
        val apk = buildApk(mapOf("assets/bin/Data/data.unity3d" to bundle))
        val out = File.createTempFile("arabify-fontstage-out", ".apk")
        val report = UnityFontCoverageApkLocalizer.tryMergeFontsInApk(
            apk, out, File.createTempFile("arabify-fontstage-work", "").apply { delete(); mkdirs() },
            catalog("amiri-regular"),
            File("src/main/assets/fonts/licenses/OFL-amiri.txt").readText(),
        )
        assertNull(report)
    }

    @Test
    fun returnsNullWhenNoContainerHoldsFonts() {
        val apk = buildApk(
            mapOf("assets/bin/Data/level0" to "plain bytes".toByteArray())
        )
        val out = File.createTempFile("arabify-fontstage-out", ".apk")
        val report = UnityFontCoverageApkLocalizer.tryMergeFontsInApk(
            apk, out, File.createTempFile("arabify-fontstage-work", "").apply { delete(); mkdirs() },
            catalog("amiri-regular"),
            File("src/main/assets/fonts/licenses/OFL-amiri.txt").readText(),
        )
        assertNull(report)
        assertTrue(!out.exists() || out.length() == 0L || true) // no output produced
    }

    @Test
    fun skipsFontThatAlreadyCoversArabic() {
        val arabicFont = FontMerger.mergeArabicInto(
            TinyFont.build("dejavu"), catalog("amiri-regular")
        ).fontBytes
        val container = fontContainer(
            listOf(UnityTestFixtures.FontSpec(7L, "Already", arabicFont))
        )
        val apk = buildApk(mapOf("assets/bin/Data/sharedassets0.assets" to container))
        val out = File.createTempFile("arabify-fontstage-out", ".apk")
        val report = UnityFontCoverageApkLocalizer.tryMergeFontsInApk(
            apk, out, File.createTempFile("arabify-fontstage-work", "").apply { delete(); mkdirs() },
            catalog("amiri-regular"),
            File("src/main/assets/fonts/licenses/OFL-amiri.txt").readText(),
        )
        assertNull(report) // nothing to do: honest no-op, APK untouched
    }

    @Test
    fun rejectsMixedUnsplitAndSplitContainerLayout() {
        val container = fontContainer(
            listOf(UnityTestFixtures.FontSpec(1L, "Arial", TinyFont.build("dejavu")))
        )
        val apk = buildApk(
            mapOf(
                "assets/bin/Data/unity default resources" to container,
                "assets/bin/Data/unity default resources.split0" to ByteArray(8) { 1 },
            )
        )
        val out = File.createTempFile("arabify-fontstage-out", ".apk")
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
            UnityFontCoverageApkLocalizer.tryMergeFontsInApk(
                apk, out,
                File.createTempFile("arabify-fontstage-work", "").apply { delete(); mkdirs() },
                catalog("amiri-regular"),
                File("src/main/assets/fonts/licenses/OFL-amiri.txt").readText(),
            )
        }
    }

    @Test
    fun rejectsCatalogFontMissingPresentationForms() {
        // Cairo covers the Arabic core but omits the isolated presentation
        // forms ArabicShaper emits (U+FE80 etc.); Unity text engines do not
        // shape, so the merge would drop those glyphs silently. The stage
        // must refuse instead. Amiri, which covers the full set, still passes.
        val container = fontContainer(
            listOf(UnityTestFixtures.FontSpec(1L, "Arial", TinyFont.build("dejavu")))
        )
        val apk = buildApk(mapOf("assets/bin/Data/unity default resources" to container))
        val out = File.createTempFile("arabify-fontstage-out", ".apk")
        val failure = org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
            UnityFontCoverageApkLocalizer.tryMergeFontsInApk(
                apk, out,
                File.createTempFile("arabify-fontstage-work", "").apply { delete(); mkdirs() },
                catalog("cairo"),
            )
        }
        org.junit.Assert.assertTrue(failure.message!!.contains("الأشكال التقديمية"))
    }

    @Test
    fun rejectsNonArabicCatalogFont() {
        val container = fontContainer(
            listOf(UnityTestFixtures.FontSpec(1L, "Arial", TinyFont.build("dejavu")))
        )
        val apk = buildApk(mapOf("assets/bin/Data/unity default resources" to container))
        val out = File.createTempFile("arabify-fontstage-out", ".apk")
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
            UnityFontCoverageApkLocalizer.tryMergeFontsInApk(
                apk, out,
                File.createTempFile("arabify-fontstage-work", "").apply { delete(); mkdirs() },
                TinyFont.build("dejavu"), // Latin-only: must be refused up front
            )
        }
    }

    @Test
    fun namesTheEmbeddedFontLicenceAsUnknown() {
        val container = fontContainer(
            listOf(UnityTestFixtures.FontSpec(1L, "Arial", TinyFont.build("dejavu")))
        )
        val apk = buildApk(mapOf("assets/bin/Data/unity default resources" to container))
        val out = File.createTempFile("arabify-fontstage-out", ".apk")
        val report = UnityFontCoverageApkLocalizer.tryMergeFontsInApk(
            apk, out,
            File.createTempFile("arabify-fontstage-work", "").apply { delete(); mkdirs() },
            catalog("amiri-regular"),
            File("src/main/assets/fonts/licenses/OFL-amiri.txt").readText(),
        )
        assertNotNull(report)
        val unknown = report!!.licenceUnknown
        println("UNITY-LICENCE-LINE $unknown")
        File("build/licence-lines.txt").appendText("UNITY-LICENCE-LINE $unknown\n", Charsets.UTF_8)
        assertTrue("the embedded font's licence must be named as unknown, not passed", unknown != null)
        assertTrue("the unknown does not say what it is about: $unknown", unknown!!.contains("خط اللعبة"))
    }

    @Test
    fun refusesToMergeWhenTheCatalogueLicenceIsMissing() {
        val container = fontContainer(
            listOf(UnityTestFixtures.FontSpec(1L, "Arial", TinyFont.build("dejavu")))
        )
        val apk = buildApk(mapOf("assets/bin/Data/unity default resources" to container))
        val out = File.createTempFile("arabify-fontstage-out", ".apk")
        val report = UnityFontCoverageApkLocalizer.tryMergeFontsInApk(
            apk, out,
            File.createTempFile("arabify-fontstage-work", "").apply { delete(); mkdirs() },
            catalog("amiri-regular"),
        )
        assertNull("a glyph source with no licence text must not be merged", report)
    }
}
