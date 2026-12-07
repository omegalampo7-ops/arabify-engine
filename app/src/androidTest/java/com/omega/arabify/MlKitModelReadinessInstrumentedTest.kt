package com.omega.arabify

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Environment preflight for the real-translation jobs, run before the tests that need a model.
 *
 * A translation job can fail in two very different places and the failure used to look the same
 * either way: the ML Kit model is not on the device, or the model is there and inference is not
 * working, so the pipeline silently falls back to the bundled engine and translates far fewer
 * strings than the threshold. Both surfaced as "Too few Mindustry strings translated", which reads
 * as a translation regression when it is an environment failure.
 *
 * This test states the environment instead: it downloads the model (with retries, because a cold
 * Play Store device often needs more than one attempt), asserts the model is reported downloaded,
 * then runs one real translation through the production path and asserts the engine that answered
 * was ML Kit. The last part is the one that catches a model that is present but cannot infer.
 *
 * Failure messages start with ML_KIT_ENVIRONMENT so the CI script can annotate them as an
 * environment failure at the top of the log, and the threshold in the real tests stays where it is.
 */
@RunWith(AndroidJUnit4::class)
class MlKitModelReadinessInstrumentedTest {

    private val probe = "New Game"

    @Test
    fun theMlKitArabicModelIsPresentAndActuallyTranslates() {
        runBlocking {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val translator = OfflineArabicTranslator(context)
            try {
                var lastError: Exception? = null
                var downloaded = false
                for (attempt in 1..3) {
                    try {
                        translator.prepareForOfflineUse(requireWifi = false)
                    } catch (error: Exception) {
                        lastError = error
                        Log.w("MlKitReadiness", "download attempt $attempt failed", error)
                    }
                    downloaded = translator.isArabicModelDownloaded()
                    Log.i("MlKitReadiness", "attempt=$attempt downloaded=$downloaded error=${lastError?.message}")
                    if (downloaded) break
                    Thread.sleep(5_000)
                }
                assertTrue(
                    "ML_KIT_ENVIRONMENT model not downloaded after 3 attempts: " +
                        "${lastError?.message ?: "no error reported"}; " +
                        "the real-translation jobs need the Play Store image with network access",
                    downloaded,
                )

                val translated = translator.translateEnglishToArabic(probe)
                assertTrue(
                    "ML_KIT_ENVIRONMENT the model is downloaded but inference produced no Arabic for \"$probe\": \"$translated\"",
                    translated != probe && translated.any { it in '\u0600'..'\u06FF' },
                )
                assertTrue(
                    "ML_KIT_ENVIRONMENT the model is downloaded but the answer came from ${translator.lastEngine} " +
                        "instead of mlkit, so ML Kit inference is not working on this device; " +
                        "the bundled engine is what translated \"$probe\" as \"$translated\"",
                    translator.lastEngine == "mlkit",
                )
                Log.i("MlKitReadiness", "ok engine=${translator.lastEngine} probe=\"$probe\" -> \"$translated\"")
            } finally {
                translator.close()
            }
        }
    }
}
