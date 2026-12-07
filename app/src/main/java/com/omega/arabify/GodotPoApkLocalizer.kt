package com.omega.arabify

import android.content.Context
import java.io.File
import java.util.zip.ZipFile
import kotlinx.coroutines.CancellationException

/**
 * Tolerant APK stage for loose-asset Godot 4 games that list `.po` files in
 * project.binary (`internationalization/locale/translations`, verified shape:
 * Libre Memory Game build 9 with Godot 4.5.1). It writes one `ar.po` next to
 * the first listed `.po`, built from the union of the listed files' msgids,
 * and registers it. Godot 4 shapes Arabic with its own text server, so the
 * `.po` is NOT pre-shaped (unlike the libGDX/Unciv slot path). Every other APK
 * entry stays byte-identical. Returns null on any refusal. Patched-file
 * evidence only: no device check, and whether the game's font covers Arabic
 * is unknown.
 */
internal object GodotPoApkLocalizer {
    data class Report(val addedEntry: String, val entries: Int, val translated: Int, val skipped: Int, val outputApk: File)

    private const val PROJECT_BINARY = "assets/project.binary"
    private const val MAX_PO_BYTES = 8L * 1024 * 1024

    suspend fun localizeAndSign(
        context: Context,
        inputApk: File,
        unsignedApk: File,
        signedApk: File,
        translator: OfflineArabicTranslator,
    ): AssetLocalizationReport? {
        val work = File(unsignedApk.parentFile, unsignedApk.nameWithoutExtension + "-godotpowork")
        val report = tryLocalize(
            inputApk, unsignedApk, work,
            spaceProbe = { dir -> StoragePreflight.availableBytes(context, dir) },
        ) { text ->
            if (text.isBlank()) text else translator.translateEnglishToArabic(text)
        } ?: return null
        try {
            ApkSigningService.signAndVerify(context, unsignedApk, signedApk)
        } finally {
            unsignedApk.delete()
        }
        return AssetLocalizationReport(null, 1, 1, report.translated, report.skipped, signedApk)
    }

    suspend fun tryLocalize(
        inputApk: File,
        outputApk: File,
        workDir: File,
        spaceProbe: (File) -> Long = { it.usableSpace },
        translate: suspend (String) -> String,
    ): Report? {
        if (!inputApk.isFile || inputApk.canonicalFile == outputApk.canonicalFile) return null
        workDir.mkdirs()
        return try {
            ZipFile(inputApk).use { zip -> run(zip, inputApk, outputApk, workDir, spaceProbe, translate) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        } finally {
            workDir.deleteRecursively()
        }
    }

    private suspend fun run(
        zip: ZipFile, inputApk: File, outputApk: File, workDir: File,
        spaceProbe: (File) -> Long = { it.usableSpace },
        translate: suspend (String) -> String,
    ): Report? {
        val projectEntry = zip.getEntry(PROJECT_BINARY) ?: return null
        val projectBytes = zip.getInputStream(projectEntry).use { it.readBytes() }
        val settings = GodotProjectBinary.parse(projectBytes) ?: return null
        if (settings.none { it.key == GodotProjectBinary.TRANSLATIONS_KEY_GODOT4 }) return null
        val listed = GodotProjectBinary.translations(projectBytes) ?: return null
        val poPaths = listed.filter { it.startsWith("res://") && it.endsWith(".po") }
        if (poPaths.isEmpty()) return null
        val arPath = poPaths.first().substringBeforeLast('/', "res:/") + "/ar.po"
        if (arPath in listed) return null
        val arEntry = "assets/" + arPath.removePrefix("res://")
        if (zip.getEntry(arEntry) != null) return null

        val seen = LinkedHashMap<Pair<String?, String>, GettextPoLocalizer.PotEntry>()
        for (res in poPaths) {
            val entry = zip.getEntry("assets/" + res.removePrefix("res://")) ?: continue
            if (entry.isDirectory || entry.size > MAX_PO_BYTES) continue
            val text = String(zip.getInputStream(entry).use { it.readBytes() }, Charsets.UTF_8)
            for (e in GettextPoLocalizer.parsePot(text)) seen.putIfAbsent(e.msgctxt to e.msgid, e)
        }
        if (seen.isEmpty()) return null

        var translated = 0
        var skipped = 0
        val arEntries = seen.values.map { e ->
            val one = GettextPoLocalizer.translateValue(e.msgid, translate)
            val singular = one.text.takeIf { one.translated && it.isNotBlank() }
            if (singular != null) translated++ else skipped++
            val plural = e.msgidPlural?.let { id ->
                val r = GettextPoLocalizer.translateValue(id, translate)
                r.text.takeIf { r.translated && it.isNotBlank() }
            }
            e to (singular to plural)
        }
        if (translated == 0) return null
        val arPo = GettextPoLocalizer.buildArPo(arEntries, shaped = false).text
        val patchedProject = GodotProjectBinary.withTranslation(projectBytes, arPath) ?: return null

        val projectFile = File(workDir, "project.binary").apply { writeBytes(patchedProject) }
        val poFile = File(workDir, "ar.po").apply { writeText(arPo, Charsets.UTF_8) }
        UnityTmpStaticApkLocalizer.rebuildApk(
            zip, inputApk, outputApk,
            replacements = mapOf(PROJECT_BINARY to projectFile),
            additions = mapOf(arEntry to poFile),
            spaceProbe = spaceProbe,
        )
        return Report(arEntry, seen.size, translated, skipped, outputApk)
    }
}
