package com.omega.arabify

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Visual RTL/font proof for the gettext runtime on the REAL Pixel Wheels
 * game. The CI script installs the deterministic pseudo build ("العربية N"
 * labels), confirms immersive-mode prompts are disabled, reboots into an ar-MA
 * locale and launches the game; this test then
 * screenshots the running game and checks that rendered menu lines actually
 * contain the shaped Arabic word the pipeline wrote, template-matched against
 * an in-test Canvas render of ArabicShaper.toVisual("العربية") drawn with the
 * app's bundled Amiri, whose Arabic glyph outlines the merge copies verbatim
 * into the game's fonts (so the template is exactly a correct render).
 *
 * This is the pixel-level leg the uiautomator hierarchy cannot give (libGDX
 * renders labels in OpenGL with zero text nodes): it proves the pre-shaped
 * presentation-form strings survive rasterization into VISIBLE Arabic glyph
 * shapes, not tofu, not missing glyphs, not Latin leftovers. Shared analysis
 * lives in ArabicVisualRenderCheck; frames stay in the private workflow
 * artifact per the repo privacy rule.
 */
@RunWith(AndroidJUnit4::class)
class PixelWheelsVisualArabicInstrumentedTest {

    @Test
    fun arabicMenuLabelsAreVisiblyRenderedWithMergedFont() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val amiri = ArabicVisualRenderCheck.renderTypefaceFromAsset(
            context, "fonts/Amiri-Regular.ttf", "amiri-template.ttf",
        )
        val outcome = ArabicVisualRenderCheck.run(
            context = context,
            instrumentation = InstrumentationRegistry.getInstrumentation(),
            templateWord = "العربية",
            typefaces = listOf(amiri),
            reportPrefix = "pixelwheels",
            expectedPackageName = "com.agateau.tinywheels.android",
            minMatchedLines = 3,
            minF1 = 0.35,
        )
        assertTrue(
            "expected the Pixel Wheels package to own the foreground activity and focused window. " + outcome.report,
            outcome.foregroundVerified,
        )
        assertTrue(
            "expected at least 3 menu lines visibly rendering the shaped Arabic word. " + outcome.report,
            outcome.matchedLines >= 3,
        )
    }
    @Test
    fun foregroundGateRejectsLauncherAndAndroidCrashDialog() {
        val expected = "com.agateau.tinywheels.android"
        val gameActivity = "topResumedActivity=ActivityRecord{abc u0 com.agateau.tinywheels.android/com.agateau.pixelwheels.android.AndroidLauncher t1}"
        val gameWindow = "mCurrentFocus=Window{abc u0 com.agateau.tinywheels.android/com.agateau.pixelwheels.android.AndroidLauncher}"
        assertTrue(
            ArabicVisualRenderCheck.isExpectedForeground(
                expected,
                ArabicVisualRenderCheck.foregroundPackagesFromDumps(gameActivity, gameWindow),
            ),
        )
        // A top-resumed game underneath an unreported system overlay is not
        // sufficient evidence; unknown focus ownership must fail closed.
        assertFalse(
            ArabicVisualRenderCheck.isExpectedForeground(
                expected,
                ArabicVisualRenderCheck.foregroundPackagesFromDumps(gameActivity, ""),
            ),
        )
        val focusedApp = ArabicVisualRenderCheck.foregroundPackagesFromDumps(
            gameActivity,
            "mFocusedApp=ActivityRecord{abc u0 com.agateau.tinywheels.android/com.agateau.pixelwheels.android.AndroidLauncher t1}",
        )
        assertEquals(expected, focusedApp.focusedWindow)
        assertTrue(ArabicVisualRenderCheck.isExpectedForeground(expected, focusedApp))

        val launcherActivity = "topResumedActivity=ActivityRecord{abc u0 com.android.launcher3/.Launcher t1}"
        val crashDialogWindow = "mCurrentFocus=Window{abc u0 android/com.android.internal.app.AlertActivity}"
        assertFalse(
            ArabicVisualRenderCheck.isExpectedForeground(
                expected,
                ArabicVisualRenderCheck.foregroundPackagesFromDumps(launcherActivity, crashDialogWindow),
            ),
        )
        assertFalse(
            ArabicVisualRenderCheck.isExpectedForeground(
                expected,
                ArabicVisualRenderCheck.foregroundPackagesFromDumps(gameActivity, crashDialogWindow),
            ),
        )
        val immersiveConfirmation = "mCurrentFocus=Window{abc u0 com.android.systemui/com.android.systemui.SomeConfirmationActivity}"
        assertFalse(
            ArabicVisualRenderCheck.isExpectedForeground(
                expected,
                ArabicVisualRenderCheck.foregroundPackagesFromDumps(gameActivity, immersiveConfirmation),
            ),
        )
        assertFalse(
            ArabicVisualRenderCheck.isExpectedForeground(
                expected,
                ArabicVisualRenderCheck.ForegroundPackages(
                    activity = expected,
                    focusedWindow = expected,
                    accessibilityRoot = "com.android.systemui",
                ),
            ),
        )
        assertTrue(
            ArabicVisualRenderCheck.isExpectedForeground(
                expected,
                ArabicVisualRenderCheck.ForegroundPackages(
                    activity = expected,
                    focusedWindow = expected,
                    accessibilityRoot = expected,
                ),
            ),
        )
        assertFalse(
            ArabicVisualRenderCheck.isExpectedForeground(
                expected,
                ArabicVisualRenderCheck.foregroundPackagesFromDumps(launcherActivity, ""),
            ),
        )
    }


}
