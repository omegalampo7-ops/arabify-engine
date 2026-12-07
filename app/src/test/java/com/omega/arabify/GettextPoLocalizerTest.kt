package com.omega.arabify

import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import java.util.concurrent.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.Test

class GettextPoLocalizerTest {

    // These tests assert the exact text a pipeline produces, so the default FSI/PDI isolation is off for
    // them; PlaceholderIsolationTest covers the default itself.
    @Before
    fun isolationOffForExactTextAssertions() { PlaceholderIsolation.enabled = false }

    @After
    fun isolationBackOn() { PlaceholderIsolation.enabled = true }

    private fun writeApk(file: File, entries: Map<String, ByteArray>) {
        ZipOutputStream(file.outputStream().buffered()).use { out ->
            for ((name, bytes) in entries) {
                out.putNextEntry(ZipEntry(name))
                out.write(bytes)
                out.closeEntry()
            }
        }
    }

    private fun readEntry(apk: File, name: String): ByteArray? =
        ZipFile(apk).use { zip -> zip.getEntry(name)?.let { zip.getInputStream(it).use { s -> s.readBytes() } } }

    private val languagesXml = """<Languages>
    <Language id="en" name="English" fontSet="xolonium-kwajong"/>
    <Language id="de" name="Deutsch" fontSet="xolonium-kwajong"/>

    <FontSet id="xolonium-kwajong"
        defaultFontName="Xolonium-Regular.ttf"
        defaultBoldFontName="Xolonium-Bold.ttf"
        defaultFontSize="24"

        titleFontName="Kwajong-Italic.otf"
        titleFontSize="36"

        hudFontName="Xolonium-Regular.ttf"
    />
</Languages>
"""

    // This existing font already covers the shaper's output. The test proves
    // gettext still pre-shapes Arabic even when no glyph merge is necessary.
    private val arabicCapableLanguagesXml = """<Languages>
    <Language id="en" name="English" fontSet="base"/>
    <FontSet id="base"
        defaultFontName="Amiri-Regular.ttf"
        defaultBoldFontName="Amiri-Regular.ttf"
        defaultFontSize="24"
        titleFontName="Amiri-Regular.ttf"
        titleFontSize="36"
        hudFontName="Amiri-Regular.ttf"
    />
</Languages>
"""

    private val pot = """msgid ""
msgstr ""
"Content-Type: text/plain; charset=UTF-8\n"

#: core/src/Menu.java:1
msgid "New Game"
msgstr ""

#: core/src/Reward.java:2
msgid "Hit one vehicle"
msgid_plural "Hit %# vehicles"
msgstr[0] ""
msgstr[1] ""

#: core/src/Menu.java:3
msgctxt "menu"
msgid "Quit"
msgstr ""
"""

    private fun buildGameApk(
        dir: File,
        potText: String = pot,
        languageXmlText: String = languagesXml,
    ): File {
        val apk = File(dir, "pw.apk")
        writeApk(apk, linkedMapOf(
            "classes.dex" to byteArrayOf(100, 101, 120, 10),
            "assets/po/messages.pot" to potText.toByteArray(),
            "assets/po/de.po" to "msgid \"\"\nmsgstr \"\"\n".toByteArray(),
            "assets/ui/languages.xml" to languageXmlText.toByteArray(),
            // Labelled fixture licence: these fonts are synthetic test doubles, not real typefaces.
            "assets/fonts/OFL.txt" to FIXTURE_FONT_LICENCE.toByteArray(),
            "assets/fonts/Xolonium-Regular.ttf" to TinyFont.build("Xolonium"),
            "assets/fonts/Xolonium-Bold.ttf" to TinyFont.build("Xolonium Bold"),
            "assets/fonts/Xolonium-Title.ttf" to TinyFont.build("Xolonium Title"),
            "assets/fonts/Amiri-Regular.ttf" to File("src/main/assets/fonts/Amiri-Regular.ttf").readBytes(),
        ))
        return apk
    }

    private fun fakeArabic(text: String) = "العربية ${text.length}"

    @Test
    fun addsArPoRegistersLanguageAndMergesFonts() {
        runBlocking {
            val dir = createTempDir()
            val input = buildGameApk(dir)
            val output = File(dir, "out.apk")
            val assets = File("src/main/assets")
            val fonts = GettextPoLocalizer.FontInjection(licenseText = { f -> File(assets, f.licenseAssetPath).takeIf { it.isFile }?.readText() }) { f -> File(assets, f.assetPath).readBytes() }

            val report = GettextPoLocalizer.addArabicGettextSlot(input, output, fonts) { fakeArabic(it) }

            assertEquals("assets/po/ar.po", report.addedEntry)
            assertEquals(3, report.stringsTranslated) // one per entry
            assertTrue(report.fontsMerged.isNotEmpty())

            val arPo = String(readEntry(output, "assets/po/ar.po")!!, Charsets.UTF_8)
            assertTrue(arPo.contains("\"Language: ar\\n\""))
            assertTrue(arPo.contains("nplurals=6"))
            assertTrue(arPo.contains("msgid \"New Game\""))
            assertTrue(arPo.contains("msgid_plural \"Hit %# vehicles\""))
            assertTrue(arPo.contains("msgstr[5]"))
            assertTrue(arPo.contains("msgctxt \"menu\""))
            // pre-shaped: presentation forms, placeholders intact
            assertTrue(arPo.any { it.code in 0xFE70..0xFEFF })
            assertTrue(arPo.contains("%#"))

            val xml = String(readEntry(output, "assets/ui/languages.xml")!!, Charsets.UTF_8)
            assertTrue(xml.contains("<Language id=\"ar\" name=\"العربية\" fontSet=\"arabic\"/>"))
            assertTrue(xml.contains("<FontSet id=\"arabic\""))
            assertTrue(xml.contains("Xolonium-Regular-Ar.ttf"))

            val mergedFont = readEntry(output, "assets/fonts/Xolonium-Regular-Ar.ttf")!!
            val profile = FontAnalyzer.analyze(mergedFont)
            assertTrue(profile.hasArabicCore)
            assertTrue(profile.supports(0x41)) // Latin kept

            // originals untouched
            assertTrue(readEntry(output, "assets/fonts/Xolonium-Regular.ttf")!!
                .contentEquals(readEntry(input, "assets/fonts/Xolonium-Regular.ttf")!!))
            assertTrue(readEntry(output, "assets/po/de.po")!!.contentEquals(readEntry(input, "assets/po/de.po")!!))
            dir.deleteRecursively()
        }
    }

    @Test
    fun selectsCatalogFontsIndependentlyForUiAndTitleRoles() {
        runBlocking {
            val dir = createTempDir()
            val roleXml = languagesXml.replace("Kwajong-Italic.otf", "Xolonium-Title.ttf")
            val input = buildGameApk(dir, languageXmlText = roleXml)
            val output = File(dir, "role-specific-out.apk")
            val assets = File("src/main/assets")
            val fonts = GettextPoLocalizer.FontInjection(licenseText = { f -> File(assets, f.licenseAssetPath).takeIf { it.isFile }?.readText() }) { font -> File(assets, font.assetPath).readBytes() }

            val report = GettextPoLocalizer.addArabicGettextSlot(input, output, fonts) { fakeArabic(it) }
            val patchedXml = String(readEntry(output, "assets/ui/languages.xml")!!, Charsets.UTF_8)

            assertTrue(patchedXml.contains("defaultFontName=\"Xolonium-Regular-Ar.ttf\""))
            assertTrue(patchedXml.contains("titleFontName=\"Xolonium-Title-Ar.ttf\""))
            assertTrue(readEntry(output, "assets/fonts/Xolonium-Title-Ar.ttf") != null)
            assertTrue(report.fontReason.orEmpty().contains("Noto Naskh Arabic"))
            assertTrue(report.fontReason.orEmpty().contains("Amiri"))
            dir.deleteRecursively()
        }
    }

    @Test
    fun refusesWhenPotMissing() {
        runBlocking {
            val dir = createTempDir()
            val apk = File(dir, "no-pot.apk")
            writeApk(apk, mapOf("classes.dex" to byteArrayOf(1)))
            val assets = File("src/main/assets")
            val fonts = GettextPoLocalizer.FontInjection(licenseText = { f -> File(assets, f.licenseAssetPath).takeIf { it.isFile }?.readText() }) { f -> File(assets, f.assetPath).readBytes() }
            try {
                GettextPoLocalizer.addArabicGettextSlot(apk, File(dir, "o.apk"), fonts) { fakeArabic(it) }
                throw AssertionError("expected refusal")
            } catch (expected: IllegalArgumentException) {
                // honest refusal
            }
            dir.deleteRecursively()
        }
    }

    @Test
    fun keepsUntranslatableEntriesAsSource() {
        runBlocking {
            val dir = createTempDir()
            // Use a msgid outside the reviewed glossary so the empty translator
            // really leaves it untranslatable (glossary hits are intentional).
            val untranslatablePot = """msgid ""
msgstr ""
"Content-Type: text/plain; charset=UTF-8\n"

msgid "Zzq Blorf"
msgstr ""
"""
            val input = buildGameApk(dir, untranslatablePot)
            val output = File(dir, "out2.apk")
            val assets = File("src/main/assets")
            val fonts = GettextPoLocalizer.FontInjection(licenseText = { f -> File(assets, f.licenseAssetPath).takeIf { it.isFile }?.readText() }) { f -> File(assets, f.assetPath).readBytes() }
            val report = GettextPoLocalizer.addArabicGettextSlot(input, output, fonts) { "" } // nothing translatable
            val arPo = String(readEntry(output, "assets/po/ar.po")!!, Charsets.UTF_8)
            assertTrue(arPo.contains("msgstr \"Zzq Blorf\"")) // falls back to source text
            assertEquals(0, report.stringsTranslated)
            assertFalse(report.addedEntry.isEmpty())
            dir.deleteRecursively()
        }
    }

    @Test
    fun cancellationDuringTranslationPropagatesWithoutCreatingOutput() {
        val dir = createTempDir()
        val input = buildGameApk(dir)
        val output = File(dir, "cancelled-out.apk")
        val assets = File("src/main/assets")
        val fonts = GettextPoLocalizer.FontInjection(licenseText = { f -> File(assets, f.licenseAssetPath).takeIf { it.isFile }?.readText() }) { f -> File(assets, f.assetPath).readBytes() }

        val error = assertThrows(CancellationException::class.java) {
            runBlocking {
                GettextPoLocalizer.addArabicGettextSlot(input, output, fonts) {
                    throw CancellationException("cancelled gettext translation")
                }
            }
        }

        assertTrue(error.message!!.contains("cancelled gettext"))
        assertFalse("cancelled translation must not emit a partial APK", output.exists())
        dir.deleteRecursively()
    }

    @Test
    fun refusesMissingFontSetBeforeTranslatingOrCreatingOutput() {
        val dir = createTempDir()
        val input = buildGameApk(dir, languageXmlText = "<Languages/>")
        val output = File(dir, "unsupported-out.apk")
        var translationCalls = 0
        val fonts = GettextPoLocalizer.FontInjection {
            throw AssertionError("No font should be loaded when the language registry is missing.")
        }

        val error = assertThrows(UnsupportedOperationException::class.java) {
            runBlocking {
                GettextPoLocalizer.addArabicGettextSlot(input, output, fonts) {
                    translationCalls++
                    fakeArabic(it)
                }
            }
        }

        assertTrue(error.message!!.contains("خانة عربية"))
        assertEquals("translation must not run for an unusable gettext target", 0, translationCalls)
        assertFalse("no unusable ar.po APK should be emitted", output.exists())
        dir.deleteRecursively()
    }

    @Test
    fun gettextUsesReviewedGlossaryAndProtectsFormatTokens() {
        runBlocking {
            val customPot = """msgid ""
msgstr ""
"Content-Type: text/plain; charset=UTF-8\n"

msgid "Quit"
msgstr ""

msgid "Collect %s"
msgstr ""

msgid "Hit one vehicle"
msgid_plural "Hit %# vehicles"
msgstr[0] ""
msgstr[1] ""
"""
            val dir = createTempDir()
            val input = buildGameApk(dir, customPot, arabicCapableLanguagesXml)
            val output = File(dir, "reviewed-out.apk")
            val fonts = GettextPoLocalizer.FontInjection {
                throw AssertionError("An Arabic-capable FontSet must not request a replacement font.")
            }

            val report = GettextPoLocalizer.addArabicGettextSlot(input, output, fonts) { value ->
                val marker = Regex("__ARABIFY_TOKEN_[A-Za-z0-9]+_\\d+__").find(value)?.value
                when {
                    // Deliberately drops the placeholder: the repair tier must
                    // recover it by translating the bare segment instead of
                    // rejecting the whole string.
                    value.startsWith("Collect") -> "اجمع"
                    marker != null -> "اضرب $marker مركبات"
                    else -> "اضرب مركبة واحدة"
                }
            }

            val arPo = String(readEntry(output, "assets/po/ar.po")!!, Charsets.UTF_8)
            assertTrue(arPo.contains("msgid \"Quit\"\nmsgstr \"${ArabicShaper.toVisual("خروج")}\""))
            assertTrue(arPo.contains("msgid \"Collect %s\"\nmsgstr \"${ArabicShaper.toVisual("اجمع %s")}\""))
            // msgstr[0] is the zero slot, and zero governs the singular: «اضرب مركبة واحدة». The plural wording sits
            // in the 3..10 and 11..99 slots.
            assertTrue(arPo.contains("msgid_plural \"Hit %# vehicles\"\nmsgstr[0] \"${ArabicShaper.toVisual("اضرب مركبة واحدة")}\""))
            assertFalse(arPo.contains("__ARABIFY_TOKEN_"))
            assertTrue("existing Arabic fonts still require pre-shaped output", arPo.any { it.code in 0xFE70..0xFEFF })
            assertTrue("no font merge is needed for the Amiri fixture", report.fontsMerged.isEmpty())
            assertEquals(3, report.stringsTranslated)
            assertEquals(0, report.stringsSkipped)
            // The dropped-placeholder repair is visible in the report, not
            // just in the output text: "Collect %s" was recovered by the
            // segmented tier (or marker recovery, depending on the path).
            assertEquals(1, report.stringsRepaired)
            assertEquals(1, (report.repairReasons["segmented_placeholders"] ?: 0) + (report.repairReasons["marker_recovered"] ?: 0))
            assertTrue(report.skipReasons.isEmpty())
            dir.deleteRecursively()
        }
    }

    @Test
    fun reportSurfacesSkipReasons() {
        runBlocking {
            // A translator that returns pure digits for one entry triggers the
            // quality gate; the reason must reach PoReport, not collapse into
            // a bare skip count.
            val customPot = """msgid ""
msgstr ""

msgid "Play"
msgstr ""

msgid "Collect all five stars now"
msgstr ""
"""
            val dir = createTempDir()
            val input = buildGameApk(dir, customPot, arabicCapableLanguagesXml)
            val output = File(dir, "skip-out.apk")
            val fonts = GettextPoLocalizer.FontInjection {
                throw AssertionError("An Arabic-capable FontSet must not request a replacement font.")
            }

            val report = GettextPoLocalizer.addArabicGettextSlot(input, output, fonts) { value ->
                if (value.startsWith("Collect")) "12345" else "العب"
            }

            assertEquals(1, report.stringsTranslated)
            assertEquals(1, report.stringsSkipped)
            assertEquals(1, report.skipReasons.size)
            assertTrue(report.skipReasons.keys.first().startsWith("quality_gate:") || report.skipReasons.keys.first() == "not_translatable")
            dir.deleteRecursively()
        }
    }


    @Test
    fun reportsStringsTheChosenFontCannotDraw() {
        val entries = listOf(
            GettextPoLocalizer.PotEntry(emptyList(), null, "New Game", null) to ("لعبة جديدة" to null),
        )

        val result = GettextPoLocalizer.buildArPo(entries, shaped = false, coveredGlyphs = setOf(0x0644))

        assertEquals(1, result.stringsWithMissingGlyphs)
        assertTrue(result.missingGlyphs.isNotEmpty())
        assertFalse(result.missingGlyphs.contains(0x0644))
    }

    @Test
    fun aFontThatCoversTheStringReportsNothing() {
        val entries = listOf(
            GettextPoLocalizer.PotEntry(emptyList(), null, "New Game", null) to ("لعبة جديدة" to null),
        )
        val covered = ArabicFontAnalyzer.coveredCodePoints(
            File("src/main/assets/fonts/Amiri-Regular.ttf").readBytes(),
        )

        val result = GettextPoLocalizer.buildArPo(entries, shaped = false, coveredGlyphs = covered)

        assertEquals(0, result.stringsWithMissingGlyphs)
        assertTrue(result.missingGlyphs.isEmpty())
    }

    @Test
    fun withoutAFontNothingIsClaimedAboutGlyphs() {
        val entries = listOf(
            GettextPoLocalizer.PotEntry(emptyList(), null, "New Game", null) to ("لعبة جديدة" to null),
        )

        val result = GettextPoLocalizer.buildArPo(entries, shaped = false)

        assertEquals(0, result.stringsWithMissingGlyphs)
        assertTrue(result.text.contains("msgstr \"لعبة جديدة\""))
    }

    @Test
    fun countsPluralEntriesThatStillNeedMorphology() {
        val entries = listOf(
            GettextPoLocalizer.PotEntry(emptyList(), null, "Hit one vehicle", "Hit %# vehicles") to
                ("اصطدم بمركبة" to "اصطدم بـ %# مركبات"),
        )

        val result = GettextPoLocalizer.buildArPo(entries, shaped = false)

        assertEquals(1, result.pluralsNeedingMorphology)
        assertTrue(result.text.contains("msgstr[0]"))
        assertTrue(result.text.contains("msgstr[5]"))
    }

    @Test
    fun flagsAPlainNumericLineAndLeavesAPluralEntrysFormsAlone() = runBlocking {
        val dir = createTempDir()
        val potWithCounts = """msgid ""
msgstr ""
"Content-Type: text/plain; charset=UTF-8\n"

msgid "You have {n} coins"
msgstr ""

msgid "You hit {n} cars"
msgid_plural "You hit {n} cars"
msgstr[0] ""
msgstr[1] ""
"""
        val input = buildGameApk(dir, potWithCounts)
        val output = File(dir, "counts-out.apk")
        val assets = File("src/main/assets")
        val fonts = GettextPoLocalizer.FontInjection(
            licenseText = { f -> File(assets, f.licenseAssetPath).takeIf { it.isFile }?.readText() },
        ) { f -> File(assets, f.assetPath).readBytes() }

        val report = GettextPoLocalizer.addArabicGettextSlot(input, output, fonts) { "لديك عربات" }

        println("PO-FLAGS ${report.flagReasons}")
        File("build/licence-lines.txt").appendText("PO-FLAGS ${report.flagReasons}\n", Charsets.UTF_8)
        // One plain msgid with a count: one Arabic form cannot cover the six categories.
        assertEquals(1, report.flagReasons["plural_categories_uncovered"])
        // Every string translated here addresses the player, and msgid_plural carries no gendered form: the plain
        // entry is one string, the plural entry is two (its msgid and its msgid_plural), so three in total.
        assertEquals(3, report.flagReasons["gender_unresolved"])
        dir.deleteRecursively()
        Unit
    }
}
