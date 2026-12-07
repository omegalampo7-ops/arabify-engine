package com.omega.arabify

import java.io.File
import java.util.zip.ZipFile
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Env-gated survey probes: print what the stages do on extra real APKs (no assertions on support). */
class SurveyRealApkProbeTest {
    @Test
    fun jigsawGodotStage() {
        val p = System.getenv("ARABIFY_JIGSAW_APK"); assumeTrue(p != null)
        val dir = createTempDir()
        val r = runBlocking { GodotApkLocalizer.tryLocalize(File(p!!), File(dir, "o.apk"), File(dir, "w")) { "ع-" + it } }
        println("SURVEY jigsaw report=$r")
    }

    @Test
    fun halmaSiblingBundle() {
        val p = System.getenv("ARABIFY_HALMA_APK"); assumeTrue(p != null)
        val dir = createTempDir()
        val out = File(dir, "o.apk")
        val r = runBlocking { LocaleSlotLocalizer.addArabicLocaleSlotWithFont(File(p!!), out, LocaleSlotLocalizer.FontInjection { f -> File("src/main/assets", f.assetPath).readBytes() }) { "\u0645\u0631\u062D\u0628\u0627" } }
        println("SURVEY halma base=${r.baseEntry} added=${r.addedEntry} tr=${r.stringsTranslated} sk=${r.stringsSkipped} font=${r.fontReplaced}")
        ZipFile(out).use { z -> println("SURVEY halma skin=" + z.entries().asSequence().filter { it.name.endsWith(".json") }.map { it.name }.toList()) }
    }
}
