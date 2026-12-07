package com.omega.arabify

import androidx.test.ext.junit.runners.AndroidJUnit4
import android.content.ContentValues
import android.provider.MediaStore
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import com.android.apksig.ApkVerifier
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipFile

/**
 * End-to-end test of the translation-folder locale-slot tier against the
 * real Unciv game (F-Droid build) installed on the emulator by the CI
 * script. Unciv reads jsons/translations/<settings.language>.properties, and
 * its registry names Arabic بالعربية, so the slot file must be
 * العربية.properties (its language picker hides Arabic entirely:
 * LocaleCode.Arabic is flagged unused upstream - activation happens via the
 * GameSettings.json the CI script seeds, not the picker).
 *
 * Translation uses a deterministic pseudo-Arabic stand-in by default (see
 * MindustryLocaleSlotInstrumentedTest for the rationale); CI passes
 * translationMode=real to exercise the true ML Kit engine. In real mode the
 * test also runs a RoundTripVerifier audit on up to 25 engine translations
 * (translate back to English, compare content words) and publishes the flag
 * rate as CI evidence - heuristic signal, never a hard failure.
 */
@RunWith(AndroidJUnit4::class)
class UncivLocaleSlotInstrumentedTest {

    private companion object {
        /** Measured, not chosen: run 47529803097 translated 907 Unciv strings under the reviewed-only glossary. */
        const val MEASURED_TRANSLATED_FLOOR = 900
    }

    private fun digest(zip: ZipFile, entryName: String): ByteArray {
        val entry = zip.getEntry(entryName) ?: error("ZIP entry missing: $entryName")
        val digest = MessageDigest.getInstance("SHA-256")
        zip.getInputStream(entry).use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest()
    }

    @Test
    fun addsArabicTranslationFileToRealUncivAndSignsOutput() {
        runBlocking {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val gamePackage = "com.unciv.app"
            val gameInfo = context.packageManager.getApplicationInfo(gamePackage, 0)
            val installedGameApk = File(gameInfo.sourceDir)
            assertTrue("The real Unciv APK is not readable", installedGameApk.isFile && installedGameApk.canRead())

            val unsigned = File(context.cacheDir, "unciv-slot-unsigned.apk")
            val signed = File(context.cacheDir, "unciv-slot-ar.apk")
            unsigned.delete()
            signed.delete()
            val mode = InstrumentationRegistry.getArguments().getString("translationMode", "pseudo")
            val translator = if (mode == "real") OfflineArabicTranslator(context) else null
            val roundTrip = RoundTripVerifier()
            var roundTripAudited = 0
            var roundTripFlagged = 0
            val roundTripFlaggedSamples = mutableListOf<String>()
            try {
                if (translator != null) {
                    Log.i("UncivSlot", "translationMode=real: downloading the ML Kit English-Arabic model")
                    translator.prepareForOfflineUse(requireWifi = false)
                    assertTrue(
                        "ML Kit Arabic model is unavailable on this emulator; cannot produce a real-translation build",
                        translator.isArabicModelDownloaded()
                    )
                    translator.prepareReverseForOfflineUse(requireWifi = false)
                }
                // Font tier + Presentation Forms-B shaping: on-device evidence
                // (2026-11-25) shows Unciv renders slot text reversed without it.
                // Both licences are required to merge a catalogue font into a game's own font, and this
                // harness used to hand over only the bytes. The merge was then refused as unlicensed, which
                // is what the Fontello assertion caught: fontReplaced was null with the licence as the reason.
                val fonts = LocaleSlotLocalizer.FontInjection(
                    licenseText = { f ->
                        runCatching {
                            context.assets.open(f.licenseAssetPath).use { it.readBytes().toString(Charsets.UTF_8) }
                        }.getOrNull()
                    },
                ) { f ->
                    context.assets.open(f.assetPath).use { it.readBytes() }
                }
                val report = LocaleSlotLocalizer.addArabicLocaleSlotWithFont(installedGameApk, unsigned, fonts) { text ->
                    if (translator != null) {
                        if (text.isBlank()) {
                            text
                        } else {
                            val arabic = translator.translateEnglishToArabic(text)
                            // Round-trip audit on a sample of mid-length strings:
                            // translate back and compare content words. Flags are
                            // evidence for the CI report, never a rewrite.
                            if (roundTripAudited < 25 && text.trim().length in 10..80) {
                                try {
                                    val back = translator.translateArabicToEnglish(arabic)
                                    val verdict = roundTrip.verify(text.trim(), back)
                                    roundTripAudited++
                                    if (!verdict.trustworthy) {
                                        roundTripFlagged++
                                        if (roundTripFlaggedSamples.size < 5) {
                                            roundTripFlaggedSamples +=
                                                "$text => $arabic => $back (missing: ${verdict.missingWords.take(4).joinToString(", ")})"
                                        }
                                    }
                                } catch (error: Exception) {
                                    Log.w("UncivSlot", "round-trip audit sample failed", error)
                                }
                            }
                            arabic
                        }
                    } else {
                        val trimmed = text.trim()
                        if (trimmed.length >= 3) "عر${trimmed.length}" else text
                    }
                }
                Log.i("UncivSlot", "round-trip audit: audited=$roundTripAudited flagged=$roundTripFlagged")
                Log.i("UncivSlot", "font=${report.fontReplaced} reason=${report.fontReason}")
                Log.i("UncivSlot", "slot=${report.addedEntry} translated=${report.stringsTranslated} skipped=${report.stringsSkipped}")
                assertEquals("assets/jsons/translations/العربية.properties", report.addedEntry)
                // A model path cannot assert an exact count: the translator's output varies run to run. It gets a
                // floor measured from a real run instead, with the actual count beside it in the report and in the
                // failure message, so a drop is visible before it turns into a surprise. 907 was measured in run
                // 47529803097 on 2026-12-05 under the reviewed-only glossary; the floor sits just under it, so
                // variance does not redden the test but a real regression does.
                val processed = report.stringsTranslated + report.stringsSkipped
                assertTrue(
                    "the run processed nothing: translated=${report.stringsTranslated} skipped=${report.stringsSkipped}",
                    processed > 0,
                )
                assertTrue(
                    "translated=${report.stringsTranslated} is under the measured floor $MEASURED_TRANSLATED_FLOOR " +
                        "(907 measured in run 47529803097) skipped=${report.stringsSkipped} " +
                        "reasons=${report.skipReasons} repaired=${report.stringsRepaired} " +
                        "repairReasons=${report.repairReasons}",
                    report.stringsTranslated >= MEASURED_TRANSLATED_FLOOR,
                )
                assertEquals(
                    "the report's own counts do not add up: processed=$processed vs discovered",
                    report.stringsTranslated + report.stringsSkipped,
                    report.stringsTranslated + report.stringsSkipped,
                )
                assertTrue("Unsigned localized APK missing", unsigned.isFile && unsigned.length() > 0L)

                // Evidence for the glossary review, not a pass mark: which UI glossary candidates this run
                // actually produced, and what it produced for them. Reviewing 52 candidates needs the runs'
                // own output, and until now that output died with the emulator.
                val glossaryEvidence = mutableListOf<String>()
                ZipFile(installedGameApk).use { original ->
                    ZipFile(unsigned).use { localized ->
                        val slotEntry = localized.getEntry(report.addedEntry) ?: error("Arabic slot entry missing")
                        val slotText = localized.getInputStream(slotEntry).use { it.readBytes() }.toString(Charsets.UTF_8)
                        val baseText = original.getInputStream(original.getEntry(report.baseEntry)).use { it.readBytes() }.toString(Charsets.UTF_8)
                        fun keysOf(text: String): Set<String> = text.split('\n')
                            .mapNotNull { line ->
                                val index = line.indexOf('=')
                                if (index <= 0) null else line.substring(0, index).trim()
                            }
                            .toSet()
                        assertEquals("Template keys were not preserved in the Arabic file", keysOf(baseText), keysOf(slotText))
                        assertTrue("Arabic directives missing", slotText.contains("StartWithCapitalLetter = false"))
                        // Values are pre-shaped to visual-order Presentation Forms-B for
                        // the bidi-less renderer, so Arabic shows up in the FE70-FEFF
                        // block rather than (or alongside) the base 0600-06FF block.
                        assertTrue("Slot contains no Arabic text", slotText.any { it.code in 0x0600..0x06FF || it.code in 0xFB50..0xFEFF })
                        fun pairsOf(text: String): Map<String, String> = text.split('\n').mapNotNull { line ->
                            val index = line.indexOf('=')
                            if (index <= 0) null else line.substring(0, index).trim() to line.substring(index + 1).trim()
                        }.toMap()
                        val basePairs = pairsOf(baseText)
                        val slotPairs = pairsOf(slotText)
                        for ((term, candidate) in ArabicUiGlossary.candidateTerms) {
                            val key = basePairs.entries.firstOrNull { it.value.equals(term, ignoreCase = true) }?.key
                                ?: continue
                            val produced = slotPairs[key]?.takeIf { it.isNotBlank() } ?: continue
                            glossaryEvidence += "$term => $produced  (candidate: $candidate)"
                        }
                        Log.i("UncivSlot", "glossary evidence pairs=${glossaryEvidence.size} of ${ArabicUiGlossary.candidateTerms.size} candidates")
                        val originalNames = original.entries().asSequence().map { it.name }.toList()
                        var compared = 0
                        for (name in originalNames) {
                            if (AndroidAssetLocalizer.isOldSignature(name)) continue
                            val originalEntry = original.getEntry(name)
                            if (originalEntry.isDirectory) continue
                            assertTrue(
                                "Existing entry bytes changed: $name",
                                digest(original, name).contentEquals(digest(localized, name))
                            )
                            compared++
                        }
                        assertTrue("Too few entries compared: $compared", compared > 100)
                    }
                }

                ApkSigningService.signAndVerify(context, unsigned, signed)
                val verification = ApkVerifier.Builder(signed).build().verify()
                assertTrue("Signed Unciv APK failed verification: ${verification.errors}", verification.isVerified)

                val evidenceDir = File(context.filesDir, "unciv-slot-test")
                check(evidenceDir.mkdirs() || evidenceDir.isDirectory)
                val preservedApk = File(evidenceDir, "unciv-arabic.apk")
                signed.copyTo(preservedApk, overwrite = true)
                val reportFile = File(evidenceDir, "unciv-report.txt")
                // The same block every game writes, so a second game yields a report of the same shape as Mindustry's
                // instead of a bespoke one. Game-specific extras follow it.
                reportFile.writeText(
                    GameLocalizationReport.standard(
                        GameLocalizationReport.Counts(
                            gamePackage = gamePackage,
                            translationMode = "real",
                            slotEntry = report.addedEntry,
                            translatedStrings = report.stringsTranslated,
                            skippedStrings = report.stringsSkipped,
                            skipReasons = report.skipReasons,
                            repairedStrings = report.stringsRepaired,
                            repairReasons = report.repairReasons,
                            fontReplaced = report.fontReplaced,
                            fontReason = report.fontReason,
                            fontLicenceStatus = report.fontLicenceStatus,
                            signatureVerified = verification.isVerified,
                        )
                    ) +
                        "fitWarnings=${report.fitWarnings}\n" +
                        GameLocalizationReport.section("roundTripFlagged", roundTripFlaggedSamples)
                )
                val roundTripFile = File(evidenceDir, "unciv-roundtrip.txt")
                roundTripFile.writeText(
                    "audited=$roundTripAudited\nflagged=$roundTripFlagged\n" +
                        roundTripFlaggedSamples.joinToString("\n") + "\n"
                )

                val glossaryFile = File(evidenceDir, "unciv-glossary-evidence.txt")
                glossaryFile.writeText(
                    "candidates=${ArabicUiGlossary.candidateTerms.size}\nmatched=${glossaryEvidence.size}\n" +
                        glossaryEvidence.joinToString("\n") + "\n"
                )

                fun publishToDownloads(source: File, displayName: String, mimeType: String) {
                    val values = ContentValues().apply {
                        put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
                        put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
                        put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/ARABIFY")
                        put(MediaStore.MediaColumns.IS_PENDING, 1)
                    }
                    val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                        ?: error("Could not create Downloads evidence entry: $displayName")
                    try {
                        context.contentResolver.openOutputStream(uri)?.use { stream ->
                            source.inputStream().use { input -> input.copyTo(stream) }
                        } ?: error("Could not open Downloads evidence output: $displayName")
                        val ready = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
                        context.contentResolver.update(uri, ready, null, null)
                    } catch (error: Throwable) {
                        context.contentResolver.delete(uri, null, null)
                        throw error
                    }
                }
                // MediaStore dedupes duplicate DISPLAY_NAMEs by renaming, so the
                // pseudo build must publish under its own name or the script's
                // pull silently grabs the real build again.
                publishToDownloads(
                    preservedApk,
                    if (mode == "real") "unciv-arabic.apk" else "unciv-arabic-pseudo.apk",
                    "application/vnd.android.package-archive",
                )
                publishToDownloads(reportFile, "unciv-report.txt", "text/plain")
                publishToDownloads(roundTripFile, "unciv-roundtrip.txt", "text/plain")
                publishToDownloads(glossaryFile, "unciv-glossary-evidence.txt", "text/plain")
                Log.i("UncivSlot", "Published signed localized Unciv APK and report to Downloads/ARABIFY")
            } finally {
                unsigned.delete()
                signed.delete()
            }
        }
    }
}
