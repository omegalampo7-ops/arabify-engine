package com.omega.arabify

import java.io.File
import java.util.zip.ZipFile
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class LocaleSlotSiblingBundleTest {
    @Test
    fun findsDefaultBundleWithLocaleSiblingsOnly() {
        val names = listOf(
            "assets/i18n/strings.properties", "assets/i18n/strings_de.properties",
            "assets/i18n/strings_en.properties", "assets/lonely.properties",
            "assets/gameconfig.properties", "assets/x_y.properties"
        )
        assertEquals(listOf("assets/i18n/strings.properties"), LocaleSlotLocalizer.siblingBaseBundles(names))
    }

    @Test
    fun realFeudalTacticsApkGetsArSlotAndEverythingElseIsIdentical() {
        val path = System.getenv("ARABIFY_FEUDAL_APK")
        assumeTrue("ARABIFY_FEUDAL_APK not set", path != null)
        runBlocking {
            val dir = createTempDir()
            val out = File(dir, "out.apk")
            val r = LocaleSlotLocalizer.addArabicLocaleSlot(File(path!!), out) { "ع:" + it }
            assertEquals("assets/i18n/strings.properties", r.baseEntry)
            assertEquals("assets/i18n/strings_ar.properties", r.addedEntry)
            assertTrue(r.stringsTranslated > 20)
            ZipFile(File(path)).use { a -> ZipFile(out).use { b ->
                var same = 0
                for (e in a.entries()) {
                    val o = b.getEntry(e.name) ?: continue
                    if (e.isDirectory) continue
                    if (a.getInputStream(e).readBytes().contentEquals(b.getInputStream(o).readBytes())) same++
                }
                assertTrue(same > 100)
                println("FEUDAL translated=${r.stringsTranslated} skipped=${r.stringsSkipped} identical=$same")
            } }
        }
    }
}

class LibGdxProbeSiblingTest {
    @Test
    fun probeMatchesSiblingBundleLayout() {
        runBlocking {
            val f = File.createTempFile("sib", ".apk")
            java.util.zip.ZipOutputStream(f.outputStream()).use { z ->
                for (n in listOf("assets/i18n/strings.properties", "assets/i18n/strings_de.properties")) {
                    z.putNextEntry(java.util.zip.ZipEntry(n)); z.write("a=b\n".toByteArray()); z.closeEntry()
                }
            }
            val ref = ArtifactRef(id = f.name, displayName = f.name, uri = f.absolutePath, kind = ArtifactKind.APK, sizeBytes = f.length())
            val p = LibGdxLocaleSlotAdapter().probe(ref, ResourceBudget())
            assertTrue(p.matched)
            assertEquals(listOf("assets/i18n/strings.properties"), p.evidence)
        }
    }
}

class SkinFreeTypePatchTest {
    @Test
    fun appendsOnlyUsedArabicCharsToEachCharactersField() {
        val json = "com.badlogic.gdx.graphics.g2d.freetype.FreeTypeFontGenerator: {\n A: {\n font: F.ttf\n characters: \"abc\\n\"\n }\n}"
        val patched = LocaleSlotLocalizer.patchSkinCharacters(json, "k= \uFE91\uFE92 x")!!
        assertTrue(patched.contains("characters: \"abc\\n\uFE91\uFE92\""))
        assertEquals(null, LocaleSlotLocalizer.patchSkinCharacters("{}", "\uFE91"))
        assertEquals(setOf("F.ttf"), LocaleSlotLocalizer.skinFontNames(json))
    }

    @Test
    fun realFeudalTacticsGetsArabicCapableSkinFontsAndCharacters() {
        val path = System.getenv("ARABIFY_FEUDAL_APK")
        assumeTrue("ARABIFY_FEUDAL_APK not set", path != null)
        runBlocking {
            val dir = createTempDir()
            val out = File(dir, "out.apk")
            val assets = File("src/main/assets")
            val fonts = LocaleSlotLocalizer.FontInjection(licenseText = { f -> File(assets, f.licenseAssetPath).takeIf { it.isFile }?.readText() }) { f -> File(assets, f.assetPath).readBytes() }
            val r = LocaleSlotLocalizer.addArabicLocaleSlotWithFont(File(path!!), out, fonts) { "\u0645\u0631\u062D\u0628\u0627" }
            ZipFile(out).use { z ->
                fun read(n: String) = z.getInputStream(z.getEntry(n)).readBytes()
                assertTrue(FontAnalyzer.analyze(read("assets/skin/FreeSans.ttf")).hasArabicCore)
                assertTrue(FontAnalyzer.analyze(read("assets/skin/FreeSansBold.ttf")).hasArabicCore)
                val json = String(read("assets/skin/pixthulhu-ui.json"), Charsets.UTF_8)
                assertTrue(json.any { it.code in 0xFE70..0xFEFF })
                println("FEUDALSKIN reason=${r.fontReason}")
            }
        }
    }
}

class CaramelosSiblingBundleTest {
    @Test
    fun realCaramelosApkGetsMenusArSlotAndOthersAreIdentical() {
        val path = System.getenv("ARABIFY_CARAMELOS_APK")
        assumeTrue("ARABIFY_CARAMELOS_APK not set", path != null)
        runBlocking {
            val dir = createTempDir()
            val out = File(dir, "out.apk")
            val r = LocaleSlotLocalizer.addArabicLocaleSlot(File(path!!), out) { "\u0645\u0631\u062D\u0628\u0627" }
            assertEquals("assets/Messages/menus.properties", r.baseEntry)
            assertEquals("assets/Messages/menus_ar.properties", r.addedEntry)
            assertTrue(r.stringsTranslated > 5)
            ZipFile(File(path)).use { a -> ZipFile(out).use { b ->
                var same = 0; var total = 0
                for (e in a.entries()) {
                    if (e.isDirectory || e.name.startsWith("META-INF/")) continue
                    total++
                    val o = b.getEntry(e.name) ?: continue
                    if (a.getInputStream(e).readBytes().contentEquals(b.getInputStream(o).readBytes())) same++
                }
                assertEquals(total, same)
                println("CARAMELOS translated=${r.stringsTranslated} skipped=${r.stringsSkipped} identical=$same/$total")
            } }
        }
    }
}
