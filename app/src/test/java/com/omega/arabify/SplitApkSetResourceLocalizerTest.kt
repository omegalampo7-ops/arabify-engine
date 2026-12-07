package com.omega.arabify

import com.reandroid.apk.ApkModule
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Split-set resources path: the base member (real aapt2-built table with
 * strings + plurals) gets a full -ar config; a member without resources or
 * translatable text is still rebuilt unsigned so the set can share one
 * signer, and the set succeeds because at least one member transformed.
 */
class SplitApkSetResourceLocalizerTest {

    private val fakeArabic: suspend (String) -> String = { text ->
        when {
            text == "Start Game" -> "ابدأ اللعبة"
            text == "Zorblax" -> "زوربلاكس"
            text.endsWith("coins") -> text.removeSuffix("coins") + "عملات"
            text.endsWith("coin") -> text.removeSuffix("coin") + "عملة"
            else -> error("unexpected text: $text")
        }
    }

    @Test
    fun baseTransformsAndEmptySplitIsRebuiltUnsigned() {
        runBlocking {
            val dir = createTempDir()
            val base = ArscFixtureBuilder.build()
            val emptySplit = ArscFixtureBuilder.buildEmptySplit(dir)
            val outDir = File(dir, "out")

            val setReport = SplitApkSetLocalizer.transformResourceSetToUnsigned(
                listOf(base, emptySplit), outDir, tx = fakeArabic
            )

            assertEquals(2, setReport.members.size)
            assertTrue(setReport.anyTransformed)
            assertTrue(setReport.members[0].transformed)
            assertFalse("empty split must not count as transformed", setReport.members[1].transformed)
            // 1 string + 2 plural source keys + 3 array items from the base.
            assertEquals(6, setReport.stringsTranslated)

            val outBase = File(outDir, "base.apk")
            val outSplit = File(outDir, "split_01.apk")
            assertTrue(outBase.isFile && outSplit.isFile)

            ApkModule.loadApkFile(outBase).use { module ->
                module.setLoadDefaultFramework(false)
                val pkg = module.getTableBlock().first()
                val title = pkg.getEntry(com.reandroid.arsc.value.ResConfig.parse("-ar"), "string", "title")
                assertNotNull("base lost its -ar strings", title)
                assertEquals("ابدأ اللعبة", title!!.getValueAsString())
                val coins = pkg.getEntry(com.reandroid.arsc.value.ResConfig.parse("-ar"), "plurals", "coins")
                assertNotNull("base lost its -ar plurals", coins)
                assertEquals(6, coins!!.getResValueMapArray().size())
            }
            dir.deleteRecursively()
            base.delete()
        }
    }

    @Test
    fun setWithNoTranslatableTextAnywhereFails() {
        runBlocking {
            val dir = createTempDir()
            val only = ArscFixtureBuilder.buildEmptySplit(dir)
            var failed = false
            try {
                SplitApkSetLocalizer.transformResourceSetToUnsigned(
                    listOf(only), File(dir, "out"), tx = fakeArabic
                )
            } catch (expected: IllegalArgumentException) {
                failed = true
            }
            assertTrue(failed)
            dir.deleteRecursively()
        }
    }
}
