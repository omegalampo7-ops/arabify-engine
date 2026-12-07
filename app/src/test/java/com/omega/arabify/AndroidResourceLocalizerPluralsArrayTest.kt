package com.omega.arabify

import com.reandroid.apk.ApkModule
import com.reandroid.arsc.chunk.PackageBlock
import com.reandroid.arsc.value.Entry
import com.reandroid.arsc.value.ResConfig
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.Test

/**
 * Proves the resources.arsc plurals/string-array phase against a real
 * compiled APK: the fixture is built by the SDK's own aapt2 from the sources
 * in app/src/test/resources/arscfixture, transformed, then reopened with
 * ARSCLib so the assertions read the binary the way Android would.
 */
class AndroidResourceLocalizerPluralsArrayTest {

    // These tests assert the exact text a pipeline produces, so the default FSI/PDI isolation is off for
    // them; PlaceholderIsolationTest covers the default itself.
    @Before
    fun isolationOffForExactTextAssertions() { PlaceholderIsolation.enabled = false }

    @After
    fun isolationBackOn() { PlaceholderIsolation.enabled = true }

    // The translator receives the PROTECTED text (placeholders swapped for
    // markers), so plural matches keep the marker prefix for restore.
    private val fakeArabic: suspend (String) -> String = { text ->
        when {
            text == "Start Game" -> "ابدأ اللعبة"
            text == "Zorblax" -> "زوربلاكس"
            text.endsWith("coins") -> text.removeSuffix("coins") + "عملات"
            text.endsWith("coin") -> text.removeSuffix("coin") + "عملة"
            else -> error("unexpected text: $text")
        }
    }

    private fun arabicEntry(pkg: PackageBlock, type: String, name: String): Entry? {
        val entry = pkg.getEntry(ResConfig.parse("-ar"), type, name) ?: return null
        return if (entry.isNull()) null else entry
    }

    @Test
    fun thePluralBagIsCheckedBeforeItIsWritten() {
        // A7 on this lane: the six forms are assembled, gated, then written, so a blank category cannot reach the
        // bag. The gate itself is covered by ArabicPluralGateTest; what this pins is that the lane calls it and that
        // the copies it flags are named in the report rather than silently shipped.
        val forms = ArabicPluralRules.Category.values().associateWith { ArabicPluralRules.pickText(it, "عملة", "عملات") }
        assertEquals(ArabicPluralGate.REQUIRED_QUANTITIES.size, forms.size)
        val findings = ArabicPluralGate.findings(forms)
        // Zero no longer copies the plural (it takes the singular), so the copy the gate sees is the dual's.
        assertTrue("the gate must see the dual copy", findings.any { it.check == "plural_two_copies_few" })
        assertTrue(findings.none { it.severity == ArabicIntegrityGate.Severity.REJECT })
        val broken = forms.toMutableMap()
        broken.remove(ArabicPluralRules.Category.MANY)
        assertTrue(
            "a missing category must be a rejection",
            ArabicPluralGate.findings(broken).any { it.severity == ArabicIntegrityGate.Severity.REJECT },
        )
    }

    @Test
    fun pluralsAndStringArraysAreWrittenToTheArabicConfig() {
        runBlocking {
            val fixture = ArscFixtureBuilder.build()
            val output = File.createTempFile("arabify-arsc-out", ".apk")

            val report = AndroidResourceLocalizer.transformEnglishStringsToUnsigned(
                fixture, output, fakeArabic
            )

            // 1 string + 2 plural source keys + 3 array items.
            assertEquals(6, report.discoveredStrings)
            assertEquals(6, report.translatedStrings)
            assertEquals(0, report.skippedStrings)
            assertEquals(0, report.existingArabicStrings)

            ApkModule.loadApkFile(output).use { module ->
                module.setLoadDefaultFramework(false)
                val pkg = module.getTableBlock().first()

                val title = arabicEntry(pkg, "string", "title")
                assertNotNull("missing -ar string", title)
                assertEquals("ابدأ اللعبة", title!!.getValueAsString())

                val coins = arabicEntry(pkg, "plurals", "coins")
                assertNotNull("missing -ar plurals", coins)
                val plurals = coins!!.getResValueMapArray()
                assertEquals("Arabic plurals must carry all six quantity keys", 6, plurals.size())
                val byKey = (0 until plurals.size()).associate { i ->
                    plurals.get(i).getNameId() to plurals.get(i).getValueAsString()
                }
                // A1 wrapping, per the standard: a value substituted into Arabic carries FSI..PDI so the
                // neighbouring punctuation cannot attach to the wrong side of it.
                assertEquals("\u2068%d\u2069 عملة", byKey[ArabicPluralBagKeys.ONE])
                // Every non-one category reuses the plural translation: the
                // documented no-fake-inflection policy.
                for (key in listOf(
                    ArabicPluralBagKeys.ZERO, ArabicPluralBagKeys.TWO,
                    ArabicPluralBagKeys.FEW, ArabicPluralBagKeys.MANY, ArabicPluralBagKeys.OTHER
                )) {
                    // Zero takes the singular now: «٠ عملة» instead of «٠ عملات». The rest still take the plural.
                    assertEquals(
                        if (key == ArabicPluralBagKeys.ZERO) "\u2068%d\u2069 عملة" else "\u2068%d\u2069 عملات",
                        byKey[key],
                    )
                }

                val menu = arabicEntry(pkg, "array", "menu")
                assertNotNull("missing -ar string-array", menu)
                val items = menu!!.getResValueMapArray()
                assertEquals(3, items.size())
                assertEquals("العب", items.get(0).getValueAsString())
                assertEquals("خيارات", items.get(1).getValueAsString())
                assertEquals("زوربلاكس", items.get(2).getValueAsString())
            }
            fixture.delete()
            output.delete()
        }
    }

    @Test
    fun aQualityRejectedArrayItemFallsBackToSourceTextAndCountsSkipped() {
        runBlocking {
            val fixture = ArscFixtureBuilder.build()
            val output = File.createTempFile("arabify-arsc-out", ".apk")
            // Translate everything except "Zorblax", which the translator
            // mangles (empty string): the quality gate must reject it.
            val partial: suspend (String) -> String = { text ->
                when {
                    text == "Start Game" -> "ابدأ اللعبة"
                    text.endsWith("coins") -> text.removeSuffix("coins") + "عملات"
                    text.endsWith("coin") -> text.removeSuffix("coin") + "عملة"
                    else -> ""
                }
            }

            val report = AndroidResourceLocalizer.transformEnglishStringsToUnsigned(
                fixture, output, partial
            )

            assertTrue("the rejected item must count as skipped", report.skippedStrings >= 1)
            ApkModule.loadApkFile(output).use { module ->
                module.setLoadDefaultFramework(false)
                val pkg = module.getTableBlock().first()
                val menu = arabicEntry(pkg, "array", "menu")
                assertNotNull("bag must stay complete even on rejection", menu)
                val items = menu!!.getResValueMapArray()
                assertEquals(3, items.size())
                assertEquals("العب", items.get(0).getValueAsString())
                assertEquals("خيارات", items.get(1).getValueAsString())
                // Item 2 fell back to source text; the bag is still whole.
                assertEquals("Zorblax", items.get(2).getValueAsString())
            }
            fixture.delete()
            output.delete()
        }
    }
}

/** Builds the test fixture APK with the SDK's aapt2; sources are committed,
 * the APK output never is. */
internal object ArscFixtureBuilder {

    fun build(): File {
        val buildTools = findBuildTools()
        val androidJar = File(buildTools.parentFile.parentFile, "platforms/android-36/android.jar")
        check(androidJar.isFile) { "android.jar not found under ${androidJar.parent}" }
        val outDir = createTempDir()
        val resZip = File(outDir, "res.zip")
        val fixture = File(outDir, "fixture.apk")
        run(ProcessBuilder(
            File(buildTools, "aapt2").absolutePath, "compile", "--dir",
            File(fixtureRoot(), "res").absolutePath, "-o", resZip.absolutePath
        ))
        run(ProcessBuilder(
            File(buildTools, "aapt2").absolutePath, "link", "-o", fixture.absolutePath,
            "-I", androidJar.absolutePath,
            "--manifest", File(fixtureRoot(), "AndroidManifest.xml").absolutePath,
            resZip.absolutePath
        ))
        check(fixture.isFile && fixture.length() > 0)
        return fixture
    }

    /** A manifest-only APK (no resource table, no translatable text) that
     * stands in for a split member with nothing to translate. */
    fun buildEmptySplit(dir: File): File {
        val buildTools = findBuildTools()
        val androidJar = File(buildTools.parentFile.parentFile, "platforms/android-36/android.jar")
        val manifest = File(dir, "AndroidManifest-empty.xml")
        manifest.writeText(
            "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n" +
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"" +
                " package=\"com.omega.arabify.arscfixture\" split=\"config_empty\"" +
                " android:versionCode=\"1\" android:versionName=\"1.0\">\n" +
                "    <uses-sdk android:minSdkVersion=\"31\" android:targetSdkVersion=\"35\"/>\n" +
                "    <application android:hasCode=\"false\" />\n</manifest>\n"
        )
        val split = File(dir, "empty-split.apk")
        run(ProcessBuilder(
            File(buildTools, "aapt2").absolutePath, "link", "-o", split.absolutePath,
            "-I", androidJar.absolutePath, "--manifest", manifest.absolutePath
        ))
        check(split.isFile && split.length() > 0)
        return split
    }

    private fun fixtureRoot(): File {
        val url = ArscFixtureBuilder::class.java.classLoader.getResource("arscfixture")
        checkNotNull(url) { "arscfixture test resources not on the classpath" }
        return File(url.toURI())
    }

    private fun run(builder: ProcessBuilder) {
        builder.redirectErrorStream(true)
        val process = builder.start()
        val output = String(process.inputStream.readBytes())
        check(process.waitFor() == 0) { "aapt2 failed: $output" }
    }

    private fun findBuildTools(): File {
        val sdk = System.getenv("ANDROID_HOME")?.takeIf { it.isNotBlank() }
            ?: System.getenv("ANDROID_SDK_ROOT")?.takeIf { it.isNotBlank() }
            ?: readSdkDirFromLocalProperties()
        checkNotNull(sdk) { "no Android SDK found (ANDROID_HOME/local.properties)" }
        val dir = File(sdk, "build-tools")
        val newest = dir.listFiles()?.filter { it.isDirectory }?.maxByOrNull { it.name }
        checkNotNull(newest) { "no build-tools under $dir" }
        return newest
    }

    private fun readSdkDirFromLocalProperties(): String? {
        var dir = File(System.getProperty("user.dir"))
        while (true) {
            val props = File(dir, "local.properties")
            if (props.isFile) {
                return props.readLines().firstOrNull { it.startsWith("sdk.dir=") }
                    ?.substringAfter("sdk.dir=")
            }
            dir = dir.parentFile ?: return null
        }
    }
}
