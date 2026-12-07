package com.omega.arabify

import java.io.File
import java.util.zip.ZipFile
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Godot 4 `.translation` resources on a real game: Jigsaw (io.gitlab.derjosef.jigsaw, build 10302), a Godot 4.4
 * Android game whose three locales are `OptimizedTranslation` resources listed in `project.binary`.
 *
 * The reader and the writer were written from the engine's own source (`core/string/optimized_translation.cpp`,
 * `OptimizedTranslation::generate` and its `hash()`), so this test is what ties that source reading to a file the
 * engine actually shipped. It asserts the file shape and the registration; whether the game renders the Arabic is
 * a device question and is answered by the emulator job, not here.
 */
class Godot4TranslationApkTest {

    private fun fixture(): File {
        val file = File(System.getenv("ARABIFY_JIGSAW_APK") ?: "../build/godot4-game-inputs/jigsaw.apk")
        if (!file.isFile) {
            if (System.getenv("ARABIFY_REQUIRE_GODOT4_FIXTURE") == "true") {
                throw AssertionError("Required Godot 4 fixture APK is missing: ${file.path}")
            }
            assumeTrue("the Godot 4 fixture APK is downloaded only in its own workflow", false)
        }
        return file
    }

    private fun entries(zip: ZipFile) = zip.entries().asSequence().map { it.name }.toList()

    @Test
    fun theRealGameTranslationIsAnOptimizedTranslationResource() {
        val apk = fixture()
        ZipFile(apk).use { zip ->
            val source = zip.getInputStream(zip.getEntry("assets/ui/lang.en.translation")).use { it.readBytes() }
            val parsed = GodotPHashTranslationReader.parse(source)
            assertNotNull("the game's English translation must parse", parsed)
            parsed!!
            assertTrue("Godot 4 resources are OptimizedTranslation", parsed.godot4)
            assertEquals(12, parsed.entries.size)
            assertEquals(
                listOf("res://ui/lang.en.translation", "res://ui/lang.de.translation", "res://ui/lang.hu.translation"),
                GodotProjectBinary.translations(
                    zip.getInputStream(zip.getEntry("assets/project.binary")).use { it.readBytes() },
                ),
            )
        }
    }

    @Test
    fun theLocalizedApkCarriesAnArabicLocaleTheEngineWillLoad() = runBlocking {
        val apk = fixture()
        val out = File("build/godot4/jigsaw-ar-unsigned.apk")
        out.parentFile.mkdirs()
        out.delete()
        val report = GodotApkLocalizer.tryLocalize(apk, out, File("build/godot4/work"), "ar") { text ->
            // A fixed stand-in, so this proves the resource path and not translation quality.
            "مرحبا $text"
        }
        assertNotNull("the stage must accept this game", report)
        report!!
        assertEquals("assets/ui/lang.en.translation", report.sourceEntry)
        assertEquals("assets/ui/lang.ar.translation", report.addedEntry)
        // Measured on this game: the keys are recovered from the strings its own scripts carry, and three of the
        // twelve are not written anywhere the scan can see them, so the engine falls back to English for those.
        assertTrue("recovered ${report.keys} keys, expected at least 9", report.keys >= 9)
        assertEquals(12, report.keys + report.unrecoveredKeys)

        ZipFile(apk).use { original ->
            ZipFile(out).use { localized ->
                val added = localized.getEntry("assets/ui/lang.ar.translation")
                assertNotNull("the Arabic locale file must be added", added)
                val arabic = GodotPHashTranslationReader.parse(
                    localized.getInputStream(added).use { it.readBytes() },
                )
                assertNotNull(arabic)
                arabic!!
                assertEquals("ar", arabic.locale)
                assertEquals(report.keys, arabic.entries.size)
                assertTrue(
                    "the Arabic must be logical order: Godot 4 shapes text itself",
                    arabic.entries.none { e -> e.value.any { it in '\uFE70'..'\uFEFF' } },
                )
                assertTrue(
                    "the values must be Arabic",
                    arabic.entries.all { e -> e.value.any { it in '\u0600'..'\u06FF' } },
                )

                val project = localized.getInputStream(localized.getEntry("assets/project.binary")).use { it.readBytes() }
                assertEquals(
                    listOf(
                        "res://ui/lang.en.translation",
                        "res://ui/lang.de.translation",
                        "res://ui/lang.hu.translation",
                        "res://ui/lang.ar.translation",
                    ),
                    GodotProjectBinary.translations(project),
                )

                // Everything else is the game's own bytes, and the source locale is not touched. The old signature
                // entries are the one thing the rebuild drops: a rebuilt APK is signed again by the caller.
                for (name in entries(original)) {
                    if (name == "assets/project.binary" || name.startsWith("META-INF/")) continue
                    val a = original.getInputStream(original.getEntry(name)).use { it.readBytes() }
                    val b = localized.getInputStream(localized.getEntry(name))?.use { it.readBytes() }
                    assertNotNull("$name must still be present", b)
                    assertTrue("$name must be byte-identical", a.contentEquals(b))
                }
            }
        }
    }

    @Test
    fun writeRebuiltApkForTheEmulatorJob() = runBlocking {
        val outPath = System.getenv("ARABIFY_JIGSAW_OUT") ?: return@runBlocking
        val apk = fixture()
        val out = File(outPath)
        out.parentFile.mkdirs()
        val report = GodotApkLocalizer.tryLocalize(apk, out, File(out.parentFile, "work"), "ar") { text ->
            ArabicStub.translate(text)
        }
        assertNotNull("the stage must accept this game", report)
        println("GODOT4-REBUILT ${out.path} keys=${report!!.keys} unrecovered=${report.unrecoveredKeys}")
    }
}

/** Fixed Arabic for the emulator run: it proves the resource path renders, not translation quality. */
internal object ArabicStub {
    private val known = mapOf(
        "With Rotations" to "مع الدوران",
        "Generate Puzzle" to "أنشئ اللغز",
        "Puzzle Picture" to "صورة اللغز",
        "Puzzle Size" to "حجم اللغز",
        "Information" to "معلومات",
        "Well done" to "أحسنت",
    )

    fun translate(text: String): String = known.entries.firstOrNull { text.startsWith(it.key) }?.value ?: text
}

// touched 1796495455
