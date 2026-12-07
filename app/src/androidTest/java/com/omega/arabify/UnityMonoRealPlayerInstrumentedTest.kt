package com.omega.arabify

import android.content.ContentValues
import android.provider.MediaStore
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.android.apksig.ApkVerifier
import kotlinx.coroutines.runBlocking
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Unity Mono issue #6 evidence on the REAL Car Runner game (MIT-licensed,
 * pinned GitHub release v1.2.0, downloaded + SHA-256-checked by the CI
 * workflow). Car Runner is Unity 2019 Mono (libmonobdwgc-2.0.so, Managed
 * DLLs, assets/bin/Data layout).
 *
 * Honest scope: the game keeps its UI text in serialized scenes and ships
 * NO loose text files and NO StreamingAssets bundles. Since the scene-text
 * stage landed, the production localizer TRANSLATES this game for real:
 * 22 MonoBehaviour UI strings across level0/level1/level2, written back
 * into the serialized scenes and verified byte-for-byte everywhere else.
 * What this test proves on the real game:
 *  - UnityMonoPackageDetector recognizes a real Unity Mono player (not a
 *    synthetic fixture);
 *  - the production pipeline localizes the real game end-to-end through
 *    the bundled offline engine and signs an APK that verifies;
 *  - the repackaging route's re-sign + verify step works on a real Mono
 *    game APK.
 *
 * The CI script pushes the pinned APK to /sdcard instead of installing it:
 * the game is armeabi-v7a-only and every x86_64 emulator image available to
 * CI (verified on API 33 and API 35) rejects 32-bit ARM with
 * NO_MATCHING_ABIS, so install/launch of this ARM32-only Mono game class is
 * permanently out of scope for x86_64 CI - provable only on an ARM device.
 * Whether the game's own font renders the shaped Arabic is a separate,
 * still-open coverage question and is NOT claimed here.
 */
@RunWith(AndroidJUnit4::class)
class UnityMonoRealPlayerInstrumentedTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val gamePackage = "com.PotneAEiI.CarRunner"
    // Scoped storage: the script adb-pushes the pinned APK into the app's
    // own external files dir, the only location readable without storage
    // permissions on API 31+.
    private val pushedApk: File
        get() = File(context.getExternalFilesDir(null), "carrunner-original.apk")

    @Test
    fun realMonoPlayerDetectedTranslatedAndRepackaged() {
        runBlocking {
            val original = pushedApk
            assertTrue(
                "pinned Car Runner APK missing at ${pushedApk.absolutePath} (script pushes it before the test)",
                original.isFile && original.length() > 0,
            )

            // Real-game Mono detection (no synthetic fixture involved).
            val kind = UnityMonoPackageDetector.detect(original)
            assertEquals("Car Runner must be detected as Unity Mono", UnityRuntimeKind.MONO, kind)
            Log.i("UnityMonoReal", "detector=$kind on the real game")

            // Real translation: the scene-text stage localizes the game's 22
            // MonoBehaviour UI strings (level0/1/2) through the bundled
            // offline engine, then the pipeline signs the result.
            val translator = OfflineArabicTranslator(context)
            try {
                val unsigned = File(context.cacheDir, "carrunner-unsigned.apk")
                val signed = File(context.cacheDir, "carrunner-signed.apk")
                unsigned.delete()
                signed.delete()
                val report = UnityMonoLocalizer.localize(context, original, unsigned, signed, translator)
                assertEquals(
                    "the bundled offline engine must drive CI translation",
                    "bundled-bergamot", translator.lastEngine,
                )
                assertEquals(
                    "Car Runner ships UI text in exactly 3 scenes",
                    3, report.sceneFilesTranslated,
                )
                // 22 UI strings are scanned; the bundled engine echoes 2
                // untranslatable placeholder strings back unchanged, and the
                // stage honestly skips identity echoes instead of writing
                // no-op "translations".
                assertEquals(
                    "every translatable scanned UI string must translate",
                    20, report.sceneStringsTranslated,
                )
                assertEquals(
                    "identity engine echoes must be counted as skips, never written",
                    2, report.stringsSkipped,
                )
                // Font coverage: Car Runner's UI uses Unity's built-in font
                // (Latin-only Liberation Sans subset embedded in "unity
                // default resources"). The font stage must merge Arabic
                // outlines into it so translated text can actually render.
                assertEquals(
                    "the built-in Latin-only font must gain Arabic glyphs",
                    1, report.fontFontsPatched,
                )
                assertTrue(
                    "glyphs must actually be added to the game font",
                    (report.fontGlyphsAdded ?: 0) > 0,
                )
                assertTrue("a localized APK must be produced", signed.isFile)
                val localizedVerification = ApkVerifier.Builder(signed).build().verify()
                assertTrue(
                    "localized Car Runner failed verification: ${localizedVerification.errors}",
                    localizedVerification.isVerified,
                )
                // The signed APK's embedded font must re-scan with Arabic
                // core and the Presentation Forms-B our shaper emits.
                val udrBytes = java.util.zip.ZipFile(signed).use { zip ->
                    zip.getInputStream(zip.getEntry("assets/bin/Data/unity default resources")).use {
                        it.readBytes()
                    }
                }
                val udrFile = File(context.cacheDir, "carrunner-udr-assets.bin")
                udrFile.writeBytes(udrBytes)
                val udrInspection = udrFile.inputStream().use {
                    UnitySerializedFileInspector.inspect(it, udrFile.length())
                }!!
                val fonts = UnitySerializedFontPatcher.scanEmbeddedFonts(
                    udrFile, udrInspection.header, udrInspection.typeTable!!,
                    udrInspection.objectTable!!,
                )
                assertEquals("Car Runner ships exactly one embedded font", 1, fonts.size)
                assertTrue("embedded font must cover Arabic core", fonts[0].profile.hasArabicCore)
                assertTrue(
                    "embedded font must cover Presentation Forms-B",
                    fonts[0].profile.presentationFormsB >= 100,
                )
                Log.i(
                    "UnityMonoReal",
                    "real translation verified: scenes=${report.sceneFilesTranslated} " +
                        "strings=${report.sceneStringsTranslated} skipped=${report.stringsSkipped} " +
                        "fonts=${report.fontFontsPatched} glyphs=${report.fontGlyphsAdded} " +
                        "engine=${translator.lastEngine}",
                )
            } finally {
                translator.close()
            }

            // Repackaging route on a real Mono game: re-sign the untouched
            // original with ARABIFY's key and verify, exactly what the user
            // installs through the normal package installer.
            val resigned = File(context.cacheDir, "carrunner-resigned.apk")
            resigned.delete()
            ApkSigningService.signAndVerify(context, original, resigned)
            val verification = ApkVerifier.Builder(resigned).build().verify()
            assertTrue("re-signed Car Runner failed verification: ${verification.errors}", verification.isVerified)

            // Publish for the script's install/launch leg.
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "carrunner-resigned.apk")
                put(MediaStore.MediaColumns.MIME_TYPE, "application/vnd.android.package-archive")
                put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/ARABIFY")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: error("Could not create Downloads entry for the re-signed Car Runner APK")
            try {
                context.contentResolver.openOutputStream(uri)?.use { stream ->
                    resigned.inputStream().use { input -> input.copyTo(stream) }
                } ?: error("Could not open Downloads output for the re-signed Car Runner APK")
                val ready = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
                context.contentResolver.update(uri, ready, null, null)
            } catch (error: Throwable) {
                context.contentResolver.delete(uri, null, null)
                throw error
            }
            resigned.delete()
            Log.i("UnityMonoReal", "re-signed real Mono game published for the install/launch leg")
        }
    }
}
