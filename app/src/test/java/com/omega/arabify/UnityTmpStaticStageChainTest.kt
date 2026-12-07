package com.omega.arabify

import java.io.File
import java.util.zip.ZipFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Chains the font stage and then the static TMP stage the same way
 * UnityMonoLocalizer does, on the real pinned APKs. localize() itself needs an
 * Android Context and is not exercised here. Patched-file evidence only.
 */
class UnityTmpStaticStageChainTest {
    private val amiri get() = File("src/main/assets/fonts/catalog/amiri-regular.ttf").readBytes()

    private fun chain(env: String, expectedAssets: Int) {
        val path = System.getenv(env)
        assumeTrue("$env not set", path != null)
        val input = File(path!!)
        val dir = createTempDir("stagechain")
        try {
            val fontOut = File(dir, "fonts.apk")
            val fontReport = UnityFontCoverageApkLocalizer.tryMergeFontsInApk(input, fontOut, File(dir, "fw"), amiri)
            val tmpInput = if (fontReport != null) fontOut else input
            val tmpOut = File(dir, "tmpstatic.apk")
            val tmpReport = UnityTmpStaticApkLocalizer.tryPatchApk(tmpInput, tmpOut, File(dir, "tw"), amiri)
            assertNotNull("$env: static stage must patch after font stage", tmpReport)
            assertEquals(expectedAssets, tmpReport!!.assetsPatched)
            assertEquals(0, tmpReport.assetsRefused)
            ZipFile(tmpOut).use { z ->
                val e = z.getEntry("assets/bin/Data/data.unity3d")
                assertNotNull(e)
                assertTrue(e.size >= (ZipFile(tmpInput).use { it.getEntry("assets/bin/Data/data.unity3d").size }))
            }
            println("STAGECHAIN $env fontStage=${fontReport != null} static=${tmpReport.assetsPatched} sizes ${input.length()} -> ${tmpInput.length()} -> ${tmpOut.length()}")
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun neonDropFontThenStatic() = chain("ARABIFY_NEONDROP_APK", 5)
    @Test fun flappyBappyFontThenStatic() = chain("ARABIFY_FLAPPYBAPPY_APK", 1)
}
