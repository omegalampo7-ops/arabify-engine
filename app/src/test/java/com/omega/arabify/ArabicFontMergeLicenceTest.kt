package com.omega.arabify

import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The font-planning step has to be reachable from a test before anything can be said about what blocks it.
 *
 * Tajawal covers only part of what the pre-shaper emits, so the merge branch runs; Vazirmatn covers all of it and
 * the step returns the original font untouched, which is what an earlier fixture of mine did without saying so.
 */
class ArabicFontMergeLicenceTest {

    private val amiri = File("src/main/assets/fonts/Amiri-Regular.ttf").readBytes()
    private val gameFont = File("src/main/assets/fonts/catalog/tajawal-regular.ttf").readBytes()

    private val languagesXml = """
        <languages>
          <FontSet id="default" defaultFontName="tajawal.ttf" defaultBoldFontName="tajawal.ttf" />
        </languages>
    """.trimIndent()

    private fun zipWith(sidecar: String? = null): ZipFile {
        val file = File.createTempFile("font-merge", ".zip")
        file.deleteOnExit()
        ZipOutputStream(file.outputStream()).use { out ->
            out.putNextEntry(ZipEntry("assets/fonts/tajawal.ttf"))
            out.write(gameFont)
            out.closeEntry()
            if (sidecar != null) {
                out.putNextEntry(ZipEntry("assets/fonts/tajawal-OFL.txt"))
                out.write(sidecar.toByteArray())
                out.closeEntry()
            }
        }
        return ZipFile(file)
    }

    private fun plan(licenseText: String? = null, sidecar: String? = null) = zipWith(sidecar).use { zip ->
        GettextPoLocalizer.planFonts(
            zip,
            languagesXml,
            GettextPoLocalizer.FontInjection(licenseText = { licenseText }, fontBytes = { amiri }),
        )
    }

    private fun report(line: String) {
        println(line)
        File("build/licence-lines.txt").appendText(line + "\n", Charsets.UTF_8)
    }

    private val amiriLicense = File("src/main/assets/fonts/licenses/OFL-amiri.txt").readText()
    private val tajawalLicense = File("src/main/assets/fonts/licenses/OFL-tajawal.txt").readText()

    @Test
    fun theMergeBranchIsReachableAtAll() {
        val plan = plan(licenseText = amiriLicense, sidecar = tajawalLicense)

        assertTrue("no merged font was produced: reason=${plan.reason}", plan.fontsMerged.contains("assets/fonts/tajawal-Ar.ttf"))
        assertTrue("the merged bytes are missing", plan.newFontEntries.containsKey("assets/fonts/tajawal-Ar.ttf"))
    }

    @Test
    fun aGameFontWithNoLicenceTextMergesBecauseTheBuildIsTheOwnersOwn() {
        // This used to be blocked outright. The rule now: a game font with no readable licence may be merged only
        // for the owner's own build, never for a distributed one, and never when the licence text forbids
        // modification. This path is the on-device localizer, which is always the owner's own build. The refusal
        // cases live in ArabicFontMergeAuthorityTest.
        val plan = plan(licenseText = amiriLicense)
        report("OWNER-AUTHORITY-LINE merged=${plan.fontsMerged} reason=${plan.reason}")

        assertTrue(
            "the owner's own build should merge a game font with no licence text: ${plan.reason}",
            plan.fontsMerged.isNotEmpty(),
        )
    }

    @Test
    fun theGlyphSourcesLicenceIsRequiredToo() {
        val plan = plan(sidecar = tajawalLicense)

        assertTrue("nothing should have been merged: ${plan.fontsMerged}", plan.fontsMerged.isEmpty())
        assertTrue("the reason does not name the glyph source: ${plan.reason}", plan.reason?.contains("Noto Naskh Arabic") == true)
    }

    @Test
    fun aSidecarNextToTheGameFontPlusACatalogueLicenceLetsItThrough() {
        val plan = plan(licenseText = amiriLicense, sidecar = tajawalLicense)
        report("CLEARED-LINE reason=${plan.reason} merged=${plan.fontsMerged}")

        assertTrue("the sidecar licence was not read: ${plan.reason}", plan.fontsMerged.isNotEmpty())
    }
}
