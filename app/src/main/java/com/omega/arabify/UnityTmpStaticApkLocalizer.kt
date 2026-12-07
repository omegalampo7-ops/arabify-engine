package com.omega.arabify

import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * Tolerant APK stage: grows the SDF atlas of every static TMP font asset in
 * the packed data.unity3d and adds Arabic presentation-form glyphs from the
 * catalog font. Any refusal or surprise returns null and the caller keeps its
 * current output, so this stage can never make a result worse than the
 * pipeline without it.
 *
 * Evidence level: patched-file assertions (re-read bundle, TMP tables,
 * Texture2D and materials). It does not prove Arabic renders on a device.
 */
internal object UnityTmpStaticApkLocalizer {
    private const val DATA_PREFIX = "assets/bin/Data/"
    private const val BUNDLE_ENTRY = DATA_PREFIX + "data.unity3d"
    private const val MAX_BUNDLE_BYTES = 512L * 1024L * 1024L
    private const val MAX_ENTRIES = 20_000
    private const val MAX_TOTAL_REBUILT_BYTES = 2L * 1024L * 1024L * 1024L
    private const val MAX_SINGLE_REBUILT_ENTRY_BYTES = 512L * 1024L * 1024L
    private const val MIN_FREE_SPACE_RESERVE_BYTES = 32L * 1024L * 1024L
    private val CONTAINER = Regex("^(resources\\.assets|sharedassets\\d+\\.assets)$")

    data class Report(
        val assetsPatched: Int,
        val assetsRefused: Int,
        val glyphsAddedPerAsset: Int,
        val outputApk: File,
    )

    internal data class RebuildLimits(
        val maxEntries: Int = MAX_ENTRIES,
        val maxSingleEntryBytes: Long = MAX_SINGLE_REBUILT_ENTRY_BYTES,
        val maxTotalBytes: Long = MAX_TOTAL_REBUILT_BYTES,
        val reserveBytes: Long = MIN_FREE_SPACE_RESERVE_BYTES,
    )

    fun tryPatchApk(
        inputApk: File,
        outputApk: File,
        workDir: File,
        fontBytes: ByteArray,
        spaceProbe: (File) -> Long = { it.usableSpace },
    ): Report? {
        if (!inputApk.isFile || inputApk.canonicalFile == outputApk.canonicalFile) return null
        workDir.mkdirs()
        return try {
            ZipFile(inputApk).use { zip -> patch(zip, inputApk, outputApk, workDir, fontBytes, spaceProbe) }
        } catch (_: Exception) {
            null
        } finally {
            workDir.deleteRecursively()
        }
    }

    private fun patch(
        zip: ZipFile,
        inputApk: File,
        outputApk: File,
        workDir: File,
        fontBytes: ByteArray,
        spaceProbe: (File) -> Long = { it.usableSpace },
    ): Report? {
        val bundleEntry = zip.getEntry(BUNDLE_ENTRY) ?: return null
        if (bundleEntry.isDirectory || bundleEntry.size <= 0 || bundleEntry.size > MAX_BUNDLE_BYTES) return null
        val bundle = UnitySceneTextApkLocalizer.assembleEntryBounded(
            zip, listOf(BUNDLE_ENTRY), File(workDir, "bundle"), MAX_BUNDLE_BYTES
        ) ?: return null
        val stream = File(workDir, "discover.stream")
        val decoded = stream.outputStream().buffered().use { UnityFsBundleDecoder.decode(bundle, it) } ?: return null

        val members = decoded.blockInfo.nodes.filter { it.size > 0 }
        val managers = members.firstOrNull {
            it.path.substringAfterLast('/').equals("globalgamemanagers.assets", true)
        } ?: return null
        val managersFile = File(workDir, "ggm")
        UnitySceneTextApkLocalizer.extractStreamRange(stream, managers.offset, managers.size, managersFile)
        val managersInspection = managersFile.inputStream().use {
            UnitySerializedFileInspector.inspect(it, managersFile.length())
        } ?: return null
        val scripts = UnityMonoBehaviourSceneText.indexMonoScriptClasses(managersFile, managersInspection)
        if (scripts.isEmpty()) return null

        val targets = ArrayList<UnityTmpStaticBundlePatcher.Target>()
        members.forEachIndexed { index, node ->
            val name = node.path.substringAfterLast('/').lowercase()
            if (!CONTAINER.matches(name)) return@forEachIndexed
            val file = File(workDir, "scan-$index")
            UnitySceneTextApkLocalizer.extractStreamRange(stream, node.offset, node.size, file)
            val inspection = file.inputStream().use { UnitySerializedFileInspector.inspect(it, file.length()) }
            if (inspection?.typeTable != null && inspection.objectTable != null) {
                UnityTmpFontAssetInspector.inspectTmpFontAssets(file, inspection, scripts)
                    .filter { it.population == UnityTmpFontAssetInspector.AtlasPopulation.STATIC }
                    .forEach { targets += UnityTmpStaticBundlePatcher.Target(name, it.pathId) }
            }
            file.delete()
        }
        stream.delete()
        if (targets.isEmpty()) return null

        val patchedBundle = File(workDir, "bundle-ar")
        val report = UnityTmpStaticBundlePatcher.patchAll(
            bundle, patchedBundle, targets, fontBytes, ArabicShaper.emittedCodepoints, File(workDir, "patch")
        ) ?: return null
        if (report.patched.isEmpty()) return null

        rebuildApk(zip, inputApk, outputApk, mapOf(BUNDLE_ENTRY to patchedBundle), spaceProbe = spaceProbe)
        return Report(
            report.patched.size, report.refused.size,
            report.patched.maxOf { it.addedUnicodes.size }, outputApk
        )
    }

    /**
     * Validates the complete APK entry set before creating the staged output.
     * The returned value is the maximum uncompressed output working set.
     */
    internal fun validateArchiveEntries(
        entries: List<ZipEntry>,
        replacements: Map<String, File>,
        limits: RebuildLimits,
        additions: Map<String, File> = emptyMap(),
    ): Long {
        require(limits.maxEntries in 1..MAX_ENTRIES)
        require(limits.maxSingleEntryBytes > 0L)
        require(limits.maxTotalBytes > 0L)
        require(limits.reserveBytes >= 0L)
        require(entries.size <= limits.maxEntries) { "عدد عناصر APK يتجاوز الحد الآمن." }
        require(replacements.keys.none { AndroidAssetLocalizer.isOldSignature(it) }) {
            "لا يمكن استبدال ملفات توقيع APK القديمة."
        }

        val names = HashSet<String>(entries.size)
        var totalBytes = 0L
        entries.forEach { entry ->
            require(isSafeApkEntryName(entry.name)) {
                "مسار عنصر ZIP غير آمن داخل APK: " + entry.name
            }
            require(names.add(entry.name)) {
                "عنصر ZIP مكرر داخل APK: " + entry.name
            }
            if (AndroidAssetLocalizer.isOldSignature(entry.name)) return@forEach

            val replacement = replacements[entry.name]
            if (entry.isDirectory) {
                require(replacement == null) { "لا يمكن استبدال مجلد داخل APK." }
                return@forEach
            }

            require(entry.size >= 0L) {
                "حجم عنصر ZIP غير معروف؛ أُوقفت إعادة بناء APK."
            }
            require(entry.size <= limits.maxSingleEntryBytes) {
                "عنصر ZIP يتجاوز حد الحجم الآمن: " + entry.name
            }
            if (replacement != null) {
                require(replacement.isFile) { "ملف الاستبدال غير موجود: " + entry.name }
            }
            val outputSize = replacement?.length() ?: entry.size
            require(outputSize <= limits.maxSingleEntryBytes) {
                "عنصر APK الناتج يتجاوز حد الحجم الآمن: " + entry.name
            }
            totalBytes = Math.addExact(totalBytes, outputSize)
            require(totalBytes <= limits.maxTotalBytes) {
                "الحجم الإجمالي المفكوك لـ APK يتجاوز الحد الآمن."
            }
        }
        require(replacements.keys.all { it in names }) {
            "عنصر الاستبدال غير موجود داخل APK."
        }
        additions.forEach { (name, file) ->
            require(isSafeApkEntryName(name) && !name.endsWith("/") && !AndroidAssetLocalizer.isOldSignature(name)) {
                "مسار عنصر مضاف غير آمن: " + name
            }
            require(name !in names) { "العنصر المضاف موجود مسبقًا: " + name }
            require(file.isFile && !Files.isSymbolicLink(file.toPath()) && file.length() <= limits.maxSingleEntryBytes) { "ملف العنصر المضاف غير صالح: " + name }
            totalBytes = Math.addExact(totalBytes, file.length())
            require(totalBytes <= limits.maxTotalBytes) {
                "الحجم الإجمالي المفكوك لـ APK يتجاوز الحد الآمن."
            }
        }
        return totalBytes
    }

    /** Copy an added APK entry under both its declared-size and actual-byte budgets. */
    internal fun copyBoundedAddition(
        input: InputStream,
        output: OutputStream,
        expectedBytes: Long,
        maxBytes: Long,
    ): Long {
        require(expectedBytes >= 0L && maxBytes >= 0L && expectedBytes <= maxBytes) {
            "عنصر APK المضاف يتجاوز حد الحجم الآمن."
        }
        val copied = BoundedArchiveInput.copy(input, output, maxBytes)
        require(copied == expectedBytes) {
            "حجم عنصر APK المضاف الفعلي لا يطابق الحجم المعلن."
        }
        return copied
    }

    private fun isSafeApkEntryName(name: String): Boolean {
        if (name.isBlank() || name.length > 4_096 || name.startsWith("/") ||
            '\\' in name || '\u0000' in name || ':' in name
        ) return false
        val path = name.removeSuffix("/")
        if (path.isEmpty()) return false
        return path.split('/').all { it.isNotEmpty() && it != "." && it != ".." }
    }

    internal fun rebuildApk(
        zip: ZipFile,
        inputApk: File,
        outputApk: File,
        replacements: Map<String, File>,
        limits: RebuildLimits = RebuildLimits(),
        additions: Map<String, File> = emptyMap(),
        // The Android callers pass the platform's own figure (StoragePreflight). The default keeps
        // the raw directory reading for pure JVM callers and tests.
        spaceProbe: (File) -> Long = { it.usableSpace },
    ) {
        require(inputApk.isFile) { "ملف APK الأصلي غير موجود." }
        require(inputApk.canonicalFile != outputApk.canonicalFile) {
            "لا يمكن الكتابة فوق APK الأصلي."
        }
        val parent = outputApk.absoluteFile.parentFile ?: error("output directory invalid")
        require(parent.isDirectory || parent.mkdirs())

        // Do not trust ZipFile.size() alone: enumerate and cap before retaining
        // entries, then reject duplicate names before any output is created.
        val entries = ArrayList<ZipEntry>()
        val all = zip.entries()
        while (all.hasMoreElements()) {
            require(entries.size < limits.maxEntries) { "عدد عناصر APK يتجاوز الحد الآمن." }
            entries += all.nextElement()
        }
        val outputBytes = validateArchiveEntries(entries, replacements, limits, additions)
        require(BoundedArchiveInput.hasSufficientSpace(
            spaceProbe(parent),
            outputBytes,
            limits.maxTotalBytes,
            limits.reserveBytes,
        )) {
            "المساحة المتاحة لا تكفي لإعادة بناء APK بأمان."
        }

        val staged = Files.createTempFile(parent.toPath(), ".arabify-tmpstatic-", ".tmp").toFile()
        try {
            val counting = CountingOutputStream(staged.outputStream().buffered())
            var copiedArchiveBytes = 0L
            ZipOutputStream(counting).use { out ->
                entries.forEach { entry ->
                    if (AndroidAssetLocalizer.isOldSignature(entry.name)) return@forEach
                    val replacement = replacements[entry.name]
                    out.putNextEntry(
                        ApkZipEntryPolicy.createWithFileReplacement(entry, replacement, counting.bytesWritten)
                    )
                    if (!entry.isDirectory) {
                        val remaining = limits.maxTotalBytes - copiedArchiveBytes
                        require(remaining >= 0L) {
                            "الحجم المفكوك للأرشيف تجاوز حد إعادة البناء الآمن."
                        }
                        val entryBudget = minOf(limits.maxSingleEntryBytes, remaining)
                        val expectedBytes = replacement?.length() ?: entry.size
                        require(expectedBytes <= entryBudget) {
                            "عنصر APK يتجاوز حد الحجم المتبقي: " + entry.name
                        }
                        val input = replacement?.inputStream()?.buffered() ?: zip.getInputStream(entry)
                        val copied = input.use { BoundedArchiveInput.copy(it, out, entryBudget) }
                        require(copied == expectedBytes) {
                            "حجم عنصر ZIP الفعلي لا يطابق بياناته: " + entry.name
                        }
                        copiedArchiveBytes = Math.addExact(copiedArchiveBytes, copied)
                    }
                    out.closeEntry()
                }
                additions.forEach { (name, file) ->
                    val remaining = limits.maxTotalBytes - copiedArchiveBytes
                    require(remaining >= 0L) {
                        "الحجم المفكوك للأرشيف تجاوز حد إعادة البناء الآمن."
                    }
                    val entryBudget = minOf(limits.maxSingleEntryBytes, remaining)
                    val expectedBytes = file.length()
                    require(expectedBytes <= entryBudget) {
                        "عنصر APK المضاف يتجاوز حد الحجم المتبقي: " + name
                    }
                    out.putNextEntry(ZipEntry(name))
                    val copied = file.inputStream().buffered().use {
                        copyBoundedAddition(it, out, expectedBytes, entryBudget)
                    }
                    out.closeEntry()
                    copiedArchiveBytes = Math.addExact(copiedArchiveBytes, copied)
                }
            }
            require(copiedArchiveBytes == outputBytes) {
                "الحجم الفعلي لإعادة بناء APK لا يطابق فحص الحدود المسبق."
            }
            UnityAssetIntegrityVerifier.verifyUnchanged(inputApk, staged, replacements.keys)
            Files.move(
                staged.toPath(),
                outputApk.absoluteFile.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING,
            )
        } finally {
            staged.delete()
        }
    }
}
