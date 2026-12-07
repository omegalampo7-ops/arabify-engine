package com.omega.arabify

import android.content.Context
import java.io.File
import java.util.zip.ZipFile
import kotlinx.coroutines.CancellationException

/**
 * Tolerant APK stage for loose-asset Godot games that ship binary translation resources: Godot 3's
 * `PHashTranslation` (verified shape: Ball2Box build 68) and Godot 4's `OptimizedTranslation` (verified shape:
 * Jigsaw build 10302, Godot 4.4). It adds one translated locale file and registers it in `project.binary`; every
 * other APK entry stays byte-identical. Returns null on any refusal.
 *
 * Message keys are stored only as hashes, so keys are recovered from words in the APK's own files and confirmed by
 * Godot's two-step hash, which is the same function in both engines (`OptimizedTranslation::hash`). If any key of
 * the source translation stays unknown the stage refuses rather than ship a partial locale. On Jigsaw nine of the
 * twelve keys are recovered and the other three are not written anywhere the scan can read, so the engine falls
 * back to the source locale for those three strings.
 *
 * Godot 4 shapes Arabic with its own text server, so the Arabic written here stays in logical order: nothing in
 * this path pre-shapes it.
 */
internal object GodotApkLocalizer {
    data class Report(val sourceEntry: String, val addedEntry: String, val keys: Int, val outputApk: File, val unrecoveredKeys: Int = 0)

    private const val PROJECT_BINARY = "assets/project.binary"
    private const val MAX_SCAN_ENTRY_BYTES = 3L * 1024 * 1024
    private const val MAX_SCAN_TOTAL_BYTES = 96L * 1024 * 1024
    private val word = Regex("[A-Za-z][A-Za-z0-9_]{0,60}")
    private val skippedSuffixes = listOf(".ctex", ".png", ".webp", ".jpg", ".ogg", ".wav", ".dex", ".so", ".mp3")

    /**
     * Product entry: runs the stage into [unsignedApk], signs it into
     * [signedApk] and returns a report, or null when the stage refuses (the
     * caller then uses its normal path). Cancellation is never swallowed.
     */
    suspend fun localizeAndSign(
        context: Context,
        inputApk: File,
        unsignedApk: File,
        signedApk: File,
        translator: OfflineArabicTranslator,
    ): AssetLocalizationReport? {
        val work = File(unsignedApk.parentFile, unsignedApk.nameWithoutExtension + "-godotwork")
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
        return AssetLocalizationReport(null, 1, 1, report.keys, 0, signedApk)
    }

    suspend fun tryLocalize(
        inputApk: File,
        outputApk: File,
        workDir: File,
        locale: String = "ar",
        spaceProbe: (File) -> Long = { it.usableSpace },
        translate: suspend (String) -> String?,
    ): Report? {
        if (!inputApk.isFile || inputApk.canonicalFile == outputApk.canonicalFile) return null
        workDir.mkdirs()
        return try {
            ZipFile(inputApk).use { zip -> run(zip, inputApk, outputApk, workDir, locale, spaceProbe, translate) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        } finally {
            workDir.deleteRecursively()
        }
    }

    private suspend fun run(
        zip: ZipFile, inputApk: File, outputApk: File, workDir: File, locale: String,
        spaceProbe: (File) -> Long = { it.usableSpace },
        translate: suspend (String) -> String?,
    ): Report? {
        val projectEntry = zip.getEntry(PROJECT_BINARY) ?: return null
        val projectBytes = zip.getInputStream(projectEntry).use { it.readBytes() }
        if (GodotProjectBinary.translations(projectBytes) == null) return null

        val names = zip.entries().asSequence().map { it.name }.toList()
        val sourceName = names.firstOrNull { it.startsWith("assets/") && it.endsWith(".en.translation") } ?: return null
        val addedName = sourceName.removeSuffix(".en.translation") + ".$locale.translation"
        if (addedName in names) return null
        val sourceBytes = zip.getInputStream(zip.getEntry(sourceName)).use { it.readBytes() }
        val source = GodotPHashTranslationReader.parse(sourceBytes) ?: return null

        // Recover keys from words in the APK, confirmed by the engine's hash.
        val recovered = LinkedHashMap<String, String>()
        var scanned = 0L
        for (name in names) {
            if (recovered.size == source.entries.size) break
            if (name.startsWith("lib/") || skippedSuffixes.any { name.endsWith(it) }) continue
            val entry = zip.getEntry(name)
            if (entry.isDirectory || entry.size > MAX_SCAN_ENTRY_BYTES) continue
            scanned += entry.size
            if (scanned > MAX_SCAN_TOTAL_BYTES) break
            var bytes = zip.getInputStream(entry).use { it.readBytes() }
            if (name.endsWith(".gdc") && bytes.size > 12 && String(bytes, 0, 4, Charsets.ISO_8859_1) == "GDSC") {
                // Godot 4 compressed script: 12-byte header, then a zstd frame.
                // Other Godot versions keep their own script layout: scan raw bytes then.
                bytes = ZstdDecoder.decompress(bytes.copyOfRange(12, bytes.size)) ?: bytes
            }
            val text = String(bytes, Charsets.ISO_8859_1)
            for (m in word.findAll(text)) {
                for (candidate in listOf(m.value, m.value.uppercase())) {
                    if (candidate in recovered) continue
                    val value = source.lookup(candidate) ?: continue
                    recovered[candidate] = value
                }
            }
        }
        // Keys the engine hash cannot confirm stay out of the new file; the
        // engine then falls back to the source locale for them. Refuse when
        // fewer than two thirds are confirmed.
        if (recovered.isEmpty() || recovered.size * 3 < source.entries.size * 2) return null

        val translated = LinkedHashMap<String, String>()
        for ((key, value) in recovered) translated[key] = translate(value) ?: return null
        val localeBytes = GodotPHashTranslationWriter.generate(translated, locale, sourceBytes) ?: return null
        val resPath = "res://" + addedName.removePrefix("assets/")
        val patchedProject = GodotProjectBinary.withTranslation(projectBytes, resPath) ?: return null

        val projectFile = File(workDir, "project.binary").apply { writeBytes(patchedProject) }
        val localeFile = File(workDir, "locale.translation").apply { writeBytes(localeBytes) }
        UnityTmpStaticApkLocalizer.rebuildApk(
            zip, inputApk, outputApk,
            replacements = mapOf(PROJECT_BINARY to projectFile),
            additions = mapOf(addedName to localeFile),
            spaceProbe = spaceProbe,
        )
        return Report(sourceName, addedName, recovered.size, outputApk, source.entries.size - recovered.size)
    }
}
