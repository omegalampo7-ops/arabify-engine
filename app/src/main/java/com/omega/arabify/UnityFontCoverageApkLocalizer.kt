package com.omega.arabify

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.SortedMap
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

internal data class UnityFontCoverageReport(
    val filesScanned: Int,
    val fontsFound: Int,
    val fontsPatched: Int,
    val fontsAlreadyArabic: Int,
    val fontsMergeFailed: Int,
    val glyphsAdded: Int,
    val codepointsAdded: Int,
    val outputApk: File,
    val rewrittenEntries: Set<String>,
    /**
     * Set when the glyph source's licence was read but the game's own embedded font licence could not be located:
     * the font lives inside a Unity serialized container, not as a file with a sidecar beside it. An unknown, named
     * as an unknown, so a package report never reads as fully checked. Cleared the day an embedded font can name
     * its licence through a sidecar or a manifest.
     */
    val licenceUnknown: String? = null,
)

/**
 * APK stage that gives Unity games Arabic glyph coverage in their own
 * embedded fonts. Unity's built-in default font ("Arial", really a Latin-only
 * Liberation Sans subset embedded in "unity default resources") and any
 * game-shipped classID-128 Font objects carry no Arabic glyphs, so translated
 * UI text renders as empty boxes even after the scene-text stage writes
 * perfect Arabic. This stage scans the serialized containers that can hold
 * Font objects (unity default resources, unity_builtin_extra,
 * sharedassets*.assets, resources.assets), merges Arabic outlines from the
 * app-bundled catalog font into every embedded font that lacks them, and
 * writes the merged font back with the same integrity contract as the scene
 * stage: every other ZIP entry and every other object payload byte-identical.
 *
 * Honest-coverage rules:
 * - A font that already covers the Arabic core and Presentation Forms-B is
 *   reported as already covered and left untouched.
 * - A payload whose font span is ambiguous (zero or several valid embedded
 *   fonts) is skipped by the scanner and never written.
 * - A merge the catalog font cannot serve is counted as failed, not faked.
 */
internal object UnityFontCoverageApkLocalizer {
    private const val DATA_PREFIX = "assets/bin/Data/"
    private val CONTAINER_BASE = Regex(
        "^(unity default resources|unity_builtin_extra|resources\\.assets|sharedassets\\d+\\.assets)$"
    )
    private val CONTAINER_PART = Regex(
        "^(unity default resources|unity_builtin_extra|resources\\.assets|sharedassets\\d+\\.assets)\\.split(\\d+)$"
    )
    private const val MAX_ARCHIVE_ENTRIES = 20_000
    private const val MAX_TOTAL_REBUILT_BYTES = 2L * 1024L * 1024L * 1024L
    private const val MAX_SINGLE_REBUILT_ENTRY_BYTES = 512L * 1024L * 1024L
    private const val PACKED_BUNDLE_ENTRY = DATA_PREFIX + "data.unity3d"
    private const val MAX_PACKED_BUNDLE_BYTES = 512L * 1024L * 1024L
    private const val MAX_PACKED_DECODED_BYTES = 2L * 1024L * 1024L * 1024L
    private const val MAX_PACKED_CONTAINERS = 64

    /** Presentation Forms-B floor below Amiri's 140/144: what our shaper emits. */
    private const val PRESENTATION_FORMS_B_REQUIRED = 100

    fun tryMergeFontsInApk(
        inputApk: File,
        outputApk: File,
        workingDir: File,
        catalogFont: ByteArray,
        catalogLicenseText: String? = null,
    ): UnityFontCoverageReport? {
        require(inputApk.isFile) { "ملف APK غير موجود." }
        require(inputApk.canonicalFile != outputApk.canonicalFile) {
            "لا يمكن الكتابة فوق ملف APK الأصلي نفسه، حتى عبر مسار بديل."
        }
        // The catalog font must be a real Arabic font before anything runs.
        val catalogProfile = FontAnalyzer.analyze(catalogFont)
        require(catalogProfile.hasArabicCore) { "خط الفهرس لا يغطي العربية؛ أُوقفت العملية." }
        // Unity text engines we serve do not shape Arabic, so translations go
        // out pre-shaped (ArabicShaper.toVisual). A catalog font missing the
        // presentation forms would drop those glyphs silently at render time.
        require(ArabicShaper.emittedCodepoints.all(catalogProfile::supports)) {
            "خط الفهرس لا يغطي الأشكال التقديمية العربية؛ أُوقفت العملية."
        }
        // The glyph source's licence is ours to read, so it is required before anything merges.
        val catalogueLicenceBlock = ArabicFontLicenseAudit.assess(
            catalogLicenseText, catalogProfile.familyName, catalogProfile.familyName,
        ).firstOrNull {
            it.severity == ArabicFontLicenseAudit.Severity.REJECT || it.code == "license_unverified"
        }
        if (catalogueLicenceBlock != null) return null
        val operationDir = File(workingDir, "fonts-${System.nanoTime()}")
        require(operationDir.mkdirs() || operationDir.isDirectory) { "تعذر تجهيز مجلد العمل." }
        var temporaryApk: File? = null
        try {
            val containerParts = java.util.TreeMap<String, SortedMap<Int, String>>()
            var entryCount = 0
            val seenEntryNames = HashSet<String>()
            ZipFile(inputApk).use { zip ->
                val all = zip.entries()
                while (all.hasMoreElements()) {
                    val entry = all.nextElement()
                    if (entry.isDirectory) continue
                    require(++entryCount <= MAX_ARCHIVE_ENTRIES) { "عدد عناصر APK يتجاوز الحد الآمن." }
                    val name = entry.name
                    require(seenEntryNames.add(name)) { "عنصر ZIP مكرر داخل APK: " + name }
                    if (!name.startsWith(DATA_PREFIX)) continue
                    val relative = name.removePrefix(DATA_PREFIX)
                    when {
                        CONTAINER_BASE.matches(relative) ->
                            containerParts.getOrPut(relative) { java.util.TreeMap() }[-1] = name
                        CONTAINER_PART.matches(relative) -> {
                            val match = CONTAINER_PART.matchEntire(relative)!!
                            containerParts.getOrPut(match.groupValues[1]) { java.util.TreeMap() }[
                                match.groupValues[2].toInt()] = name
                        }
                    }
                }
                // Same layout contract as the scene stage: whole or
                // contiguously split, never mixed or gapped.
                containerParts.forEach { (base, parts) ->
                    UnitySceneTextApkLocalizer.validateSplitLayout(parts, base)
                }
                if (containerParts.isEmpty()) {
                    // Unity 5.5+ default: the font containers are members of
                    // data.unity3d, not loose entries.
                    val stats = FontStats()
                    val rebuiltBundle = tryMergePackedFonts(zip, operationDir, catalogFont, stats)
                        ?: return null
                    return rebuildApkWithFontReplacements(
                        zip, inputApk, outputApk,
                        mapOf(PACKED_BUNDLE_ENTRY to rebuiltBundle), stats,
                    ) { temporaryApk = it }
                }

                data class FontPlan(
                    val base: String,
                    val partNames: List<String>,
                    val pathIds: List<Long>,
                )

                val stats = FontStats()
                val plans = mutableListOf<FontPlan>()
                containerParts.forEach { (base, parts) ->
                    val containerFile = UnitySceneTextApkLocalizer.assembleEntryBounded(
                        zip, parts.values.toList(), File(operationDir, "scan-$base"),
                        MAX_SINGLE_REBUILT_ENTRY_BYTES,
                    ) ?: return@forEach
                    val pathIds = try {
                        planContainerFonts(containerFile, stats)
                    } finally {
                        containerFile.delete()
                    } ?: return@forEach
                    if (pathIds.isNotEmpty()) {
                        plans += FontPlan(base, parts.values.toList(), pathIds)
                    }
                }
                if (plans.isEmpty()) return null

                // Apply the merges font by font; each patch runs on a fresh
                // re-scan so object-table shifts from earlier patches are
                // always reflected in the span the writer verifies.
                val replacements = mutableMapOf<String, File>()
                plans.forEachIndexed { planIndex, plan ->
                    val assembled = UnitySceneTextApkLocalizer.assembleEntryBounded(
                        zip, plan.partNames, File(operationDir, "font-$planIndex"),
                        MAX_SINGLE_REBUILT_ENTRY_BYTES,
                    ) ?: error("تعذر تجميع ملف الخطوط من أجزائه.")
                    val patched = patchContainerFonts(
                        assembled, plan.pathIds, catalogFont, operationDir, planIndex, stats,
                    )
                    assembled.delete()
                    if (patched == null) return@forEachIndexed
                    val partFiles = UnitySceneTextApkLocalizer.resplit(
                        patched, plan.partNames.map {
                            UnitySceneTextApkLocalizer.partEntrySize(zip, it)
                        }, operationDir, planIndex,
                    )
                    patched.delete()
                    plan.partNames.forEachIndexed { index, partName ->
                        replacements[partName] = partFiles[index]
                    }
                }
                if (replacements.isEmpty()) return null

                return rebuildApkWithFontReplacements(
                    zip, inputApk, outputApk, replacements, stats,
                ) { temporaryApk = it }
            }
        } finally {
            temporaryApk?.delete()
            operationDir.deleteRecursively()
        }
    }

    private class FontStats {
        var filesScanned = 0
        var fontsFound = 0
        var alreadyArabic = 0
        var mergeFailed = 0
        var fontsPatched = 0
        var glyphsAdded = 0
        var codepointsAdded = 0
    }

    /**
     * Scans one assembled container file for embedded fonts; returns the
     * pathIds of fonts that need an Arabic merge, or null when the file is
     * not a readable serialized container.
     */
    private fun planContainerFonts(containerFile: File, stats: FontStats): List<Long>? {
        val inspection = containerFile.inputStream().use {
            UnitySerializedFileInspector.inspect(it, containerFile.length())
        } ?: return null
        stats.filesScanned++
        val fonts = UnitySerializedFontPatcher.scanEmbeddedFonts(
            containerFile, inspection.header, inspection.typeTable!!,
            inspection.objectTable!!,
        )
        stats.fontsFound += fonts.size
        val needsMerge = fonts.filter { font ->
            val covered = font.profile.hasArabicCore &&
                font.profile.presentationFormsB >= PRESENTATION_FORMS_B_REQUIRED
            if (covered) stats.alreadyArabic++
            !covered
        }
        return needsMerge.map { it.pathId }
    }

    /**
     * Merges and patches one container font by font, each patch on a fresh
     * re-scan so object-table shifts are always reflected, then re-scans the
     * result to prove every patched font now covers Arabic. The source file
     * is left untouched (the caller owns it); intermediate steps are deleted.
     * Returns the patched file, or null when no font could be merged.
     */
    private fun patchContainerFonts(
        sourceFile: File,
        pathIds: List<Long>,
        catalogFont: ByteArray,
        operationDir: File,
        planIndex: Int,
        stats: FontStats,
    ): File? {
        var current = sourceFile
        var step = 0
        val patchedIds = mutableListOf<Long>()
        pathIds.forEach { pathId ->
            val inspection = current.inputStream().use {
                UnitySerializedFileInspector.inspect(it, current.length())
            } ?: error("تعذر فحص ملف الخطوط أثناء الكتابة.")
            val fresh = UnitySerializedFontPatcher.scanEmbeddedFonts(
                current, inspection.header, inspection.typeTable!!,
                inspection.objectTable!!,
            ).singleOrNull { it.pathId == pathId }
                ?: error("اختفى كائن الخط أثناء إعادة الكتابة؛ أُوقفت العملية.")
            val merged = try {
                FontMerger.mergeArabicInto(fresh.fontBytes, catalogFont)
            } catch (mergeFailure: FontMerger.FontMergeException) {
                stats.mergeFailed++
                return@forEach
            }
            val next = File(operationDir, "font-$planIndex-step-${step++}")
            UnitySerializedFontPatcher.patchEmbeddedFont(
                current, next, inspection.header, inspection.typeTable!!,
                inspection.objectTable!!, fresh, merged.fontBytes,
            )
            stats.glyphsAdded += merged.glyphsAdded
            stats.codepointsAdded += merged.codepointsAdded
            stats.fontsPatched++
            patchedIds += pathId
            if (current != sourceFile) current.delete()
            current = next
        }
        if (step == 0) return null
        // Final verification: the patched container must re-scan and every
        // merged font must now carry Arabic coverage.
        val finalInspection = current.inputStream().use {
            UnitySerializedFileInspector.inspect(it, current.length())
        } ?: error("تعذر فحص ملف الخطوط النهائي.")
        val finalFonts = UnitySerializedFontPatcher.scanEmbeddedFonts(
            current, finalInspection.header, finalInspection.typeTable!!,
            finalInspection.objectTable!!,
        )
        patchedIds.forEach { pathId ->
            val patched = finalFonts.singleOrNull { it.pathId == pathId }
                ?: error("فشل التحقق: اختفى الخط بعد الكتابة.")
            require(patched.profile.hasArabicCore) {
                "فشل التحقق: الخط المكتوب لا يغطي العربية."
            }
        }
        return current
    }

    /**
     * Packed counterpart of the loose flow: the font containers are members
     * of data.unity3d (matched by basename, so Resources/unity_builtin_extra
     * counts). Members are extracted from the decoded stream as files,
     * merged with the same contract as loose containers, and the bundle is
     * rebuilt once with all patched members. Returns the rebuilt bundle
     * file, or null when no member held a mergeable font.
     */
    private fun tryMergePackedFonts(
        zip: ZipFile,
        operationDir: File,
        catalogFont: ByteArray,
        stats: FontStats,
    ): File? {
        val bundleEntry = zip.getEntry(PACKED_BUNDLE_ENTRY) ?: return null
        if (bundleEntry.isDirectory || bundleEntry.size <= 0 ||
            bundleEntry.size > MAX_PACKED_BUNDLE_BYTES
        ) return null
        val bundleFile = UnitySceneTextApkLocalizer.assembleEntryBounded(
            zip, listOf(PACKED_BUNDLE_ENTRY), File(operationDir, "font-bundle"),
            MAX_PACKED_BUNDLE_BYTES,
        ) ?: return null
        val streamFile = File(operationDir, "font-bundle.stream")
        val decoded = try {
            streamFile.outputStream().buffered().use { out ->
                UnityFsBundleDecoder.decode(
                    bundleFile, out, UnityFsDecodeLimits(maxTotalDecodedBytes = MAX_PACKED_DECODED_BYTES)
                )
            }
        } catch (_: Exception) {
            null
        } ?: return null
        val streamSize = streamFile.length()

        val replacements = linkedMapOf<String, File>()
        decoded.blockInfo.nodes
            .filter { CONTAINER_BASE.matches(it.path.substringAfterLast('/')) }
            .sortedBy { it.path }
            .take(MAX_PACKED_CONTAINERS)
            .forEachIndexed { index, node ->
                if (node.size <= 0 || node.size > MAX_SINGLE_REBUILT_ENTRY_BYTES) return@forEachIndexed
                if (node.offset < 0 || node.offset > streamSize ||
                    node.size > streamSize - node.offset
                ) return@forEachIndexed
                val containerFile = File(operationDir, "pfont-$index")
                UnitySceneTextApkLocalizer.extractStreamRange(
                    streamFile, node.offset, node.size, containerFile
                )
                val pathIds = planContainerFonts(containerFile, stats)
                if (pathIds.isNullOrEmpty()) {
                    containerFile.delete()
                    return@forEachIndexed
                }
                val patched = patchContainerFonts(
                    containerFile, pathIds, catalogFont, operationDir, 10_000 + index, stats
                )
                containerFile.delete()
                if (patched != null) replacements[node.path] = patched
            }
        if (replacements.isEmpty()) return null

        val rebuilt = File(operationDir, "font-bundle-ar")
        UnityFsBundleRewriter.rewriteNodes(bundleFile, rebuilt, replacements)
        return rebuilt
    }

    /**
     * Rebuilds the APK replacing only the given entries, verifies every
     * untouched entry stayed byte-identical, and moves the staged APK into
     * place atomically. Shared by the loose-container and packed-container
     * flows; [trackTemporary] lets the caller clean up on failure.
     */
    private fun rebuildApkWithFontReplacements(
        zip: ZipFile,
        inputApk: File,
        outputApk: File,
        replacements: Map<String, File>,
        stats: FontStats,
        trackTemporary: (File?) -> Unit,
    ): UnityFontCoverageReport {
        val outputParent = outputApk.absoluteFile.parentFile
            ?: error("مجلد APK الناتج غير صالح.")
        require(outputParent.isDirectory || outputParent.mkdirs()) { "تعذر إنشاء مجلد APK الناتج." }
        val stagedApk = Files.createTempFile(outputParent.toPath(), ".arabify-apk-", ".tmp").toFile()
        trackTemporary(stagedApk)

        val countingOutput = CountingOutputStream(stagedApk.outputStream().buffered())
        ZipOutputStream(countingOutput).use { out ->
            val all = zip.entries()
            var writtenEntries = 0
            var copiedArchiveBytes = 0L
            while (all.hasMoreElements()) {
                val entry = all.nextElement()
                writtenEntries++
                require(writtenEntries <= MAX_ARCHIVE_ENTRIES) { "عدد عناصر APK تغير أثناء إعادة البناء." }
                if (isOldSignature(entry.name)) continue
                val replacement = replacements[entry.name]
                val target = ApkZipEntryPolicy.createWithFileReplacement(
                    entry, replacement, countingOutput.bytesWritten
                )
                out.putNextEntry(target)
                if (!entry.isDirectory) {
                    val remaining = MAX_TOTAL_REBUILT_BYTES - copiedArchiveBytes
                    require(remaining >= 0L) { "الحجم المفكوك للأرشيف تجاوز حد إعادة البناء الآمن." }
                    val entryBudget = minOf(MAX_SINGLE_REBUILT_ENTRY_BYTES, remaining)
                    if (replacement != null) {
                        val expectedBytes = replacement.length()
                        require(expectedBytes <= entryBudget) { "ملف الخطوط المعرب تجاوز حد الحجم الآمن." }
                        val copied = replacement.inputStream().buffered().use {
                            BoundedArchiveInput.copy(it, out, entryBudget)
                        }
                        require(copied == expectedBytes) { "تغير حجم ملف الخطوط المعرب أثناء إعادة بناء APK." }
                        copiedArchiveBytes = Math.addExact(copiedArchiveBytes, copied)
                    } else {
                        val copied = zip.getInputStream(entry).use {
                            BoundedArchiveInput.copy(it, out, entryBudget)
                        }
                        require(entry.size < 0L || copied == entry.size) {
                            "حجم عنصر ZIP الفعلي لا يطابق بياناته: ${entry.name}"
                        }
                        copiedArchiveBytes = Math.addExact(copiedArchiveBytes, copied)
                    }
                }
                out.closeEntry()
            }
        }

        UnityAssetIntegrityVerifier.verifyUnchanged(inputApk, stagedApk, replacements.keys)
        Files.move(
            stagedApk.toPath(),
            outputApk.absoluteFile.toPath(),
            StandardCopyOption.ATOMIC_MOVE,
            StandardCopyOption.REPLACE_EXISTING,
        )
        trackTemporary(null)
        return UnityFontCoverageReport(
            filesScanned = stats.filesScanned,
            fontsFound = stats.fontsFound,
            fontsPatched = stats.fontsPatched,
            fontsAlreadyArabic = stats.alreadyArabic,
            fontsMergeFailed = stats.mergeFailed,
            glyphsAdded = stats.glyphsAdded,
            codepointsAdded = stats.codepointsAdded,
            outputApk = outputApk,
            rewrittenEntries = replacements.keys.toSet(),
            licenceUnknown = "تم قراءة ترخيص خط الفهرس؛ وترخيص خط اللعبة المدفون لا يمكن تحديده " +
                "لأن الخط داخل حاوية Unity المتسلسلة وليس ملفاً بجانبه ملف ترخيص.",
        )
    }

    private fun isOldSignature(path: String): Boolean {
        val upper = path.uppercase()
        return upper.startsWith("META-INF/") &&
            (upper.endsWith(".SF") || upper.endsWith(".RSA") ||
                upper.endsWith(".DSA") || upper.endsWith(".EC") || upper == "META-INF/MANIFEST.MF")
    }
}
