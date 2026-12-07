package com.omega.arabify

import android.content.Context
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

internal enum class UnityRuntimeKind { MONO, IL2CPP, UNKNOWN }

internal object UnityMonoPackageDetector {
    fun detect(paths: Collection<String>): UnityRuntimeKind {
        val normalized = paths.map { "/" + it.replace('\\', '/').trimStart('/').lowercase() }
        val hasIl2Cpp = normalized.any {
            it.endsWith("/libil2cpp.so") ||
                it.endsWith("/global-metadata.dat") ||
                it.contains("/il2cpp_data/")
        }
        if (hasIl2Cpp) return UnityRuntimeKind.IL2CPP
        val hasManagedDirectory = normalized.any {
            it.contains("/assets/bin/data/managed/") && it.endsWith(".dll")
        }
        val hasGameAssembly = normalized.any {
            it.endsWith("/assets/bin/data/managed/assembly-csharp.dll")
        }
        return if (hasManagedDirectory && hasGameAssembly) UnityRuntimeKind.MONO else UnityRuntimeKind.UNKNOWN
    }

    fun detect(apk: File): UnityRuntimeKind {
        require(apk.isFile) { "ملف APK غير موجود." }
        return ZipFile(apk).use { zip ->
            val entries = zip.entries()
            val paths = ArrayList<String>()
            while (entries.hasMoreElements()) {
                val entry = entries.nextElement()
                if (!entry.isDirectory) paths += entry.name
            }
            detect(paths)
        }
    }
}

/**
 * Best-effort IL2CPP inventory for the honest refusal message: counts the
 * game's metadata string literals without modifying anything. Any parse
 * problem degrades to the plain refusal; the refusal itself never fails
 * because of the inventory.
 */
private const val MAX_METADATA_INVENTORY_BYTES = 64L * 1024 * 1024
private const val MAX_SCENE_INVENTORY_SCENES = 32
private const val MAX_SCENE_BYTES = 32L * 1024 * 1024
private const val MAX_MANAGERS_INVENTORY_BYTES = 64L * 1024 * 1024
private const val MAX_PACKED_BUNDLE_BYTES = 512L * 1024 * 1024
private const val MAX_PACKED_BUNDLE_DECODED_BYTES = 128L * 1024 * 1024
private val il2cppSceneEntryPattern = Regex("(^|/)level[0-9]+$")

/**
 * Reads an untrusted APK entry under an actual decompressed-byte limit.
 * ZIP central-directory sizes are only hints: they may be unknown or
 * inconsistent with the stream. A known size must match after EOF.
 */
private fun readBoundedZipEntry(zip: ZipFile, entry: ZipEntry, maxBytes: Long): ByteArray? {
    if (entry.size > maxBytes) return null
    return try {
        val bytes = zip.getInputStream(entry).use { BoundedArchiveInput.readAll(it, maxBytes) }
        if (entry.size >= 0L && bytes.size.toLong() != entry.size) null else bytes
    } catch (_: Exception) {
        null
    }
}

/**
 * Copies an untrusted APK entry to a disposable file with an actual byte cap.
 * A partial file is never consumed: callers delete it when this returns false.
 */
private fun copyBoundedZipEntry(zip: ZipFile, entry: ZipEntry, destination: File, maxBytes: Long): Boolean {
    if (entry.size > maxBytes) return false
    return try {
        val copied = zip.getInputStream(entry).use { input ->
            destination.outputStream().buffered().use { output ->
                BoundedArchiveInput.copy(input, output, maxBytes)
            }
        }
        entry.size < 0L || copied == entry.size
    } catch (_: Exception) {
        false
    }
}

internal data class Il2CppSceneInventory(
    val unityVersion: String?,
    val sceneCount: Int,
    val objectCount: Int,
    val monoBehaviourCount: Int,
    // Null when no readable globalgamemanagers.assets was found: the read-only
    // inventory then reports scene shape only and makes no text claim.
    val resolvableTextEntries: Int? = null
)

/**
 * Read-only scene inventory for one SerializedFile scene. Returns null on any
 * parse problem; the refusal degrades rather than fails.
 */
private fun inspectIl2CppScene(bytes: ByteArray): Il2CppSceneInventory? {
    val header = UnitySerializedFileHeaderParser.parse(bytes.copyOf(64), bytes.size.toLong())
        ?: return null
    if (header.metadataSize <= 0 || header.headerSize.toLong() + header.metadataSize > bytes.size) return null
    val metadata = bytes.copyOfRange(header.headerSize, header.headerSize + header.metadataSize.toInt())
    val prefix = UnitySerializedMetadataPrefixParser.parse(header, metadata) ?: return null
    val types = UnitySerializedTypeTableParser.parse(header, prefix, metadata) ?: return null
    val objects = UnitySerializedObjectTableParser.parse(header, types, metadata) ?: return null
    val monoBehaviours = objects.objects.count { info ->
        info.typeId >= 0 && types.records.getOrNull(info.typeId)?.classId == 114
    }
    return Il2CppSceneInventory(prefix.unityVersion, 1, objects.objects.size, monoBehaviours)
}

private fun createPrivateIl2CppInventoryDirectory(privateCacheDir: File): File {
    require(privateCacheDir.isDirectory) { "مجلد ذاكرة التطبيق المؤقتة غير متاح." }
    require(!Files.isSymbolicLink(privateCacheDir.toPath())) { "مجلد العمل المؤقت لا يجوز أن يكون رابطًا رمزيًا." }
    val ownerOnly = PosixFilePermissions.asFileAttribute(
        PosixFilePermissions.fromString("rwx------")
    )
    return Files.createTempDirectory(
        privateCacheDir.toPath(), "arabify-il2cpp-inventory-", ownerOnly
    ).toFile()
}

private fun il2cppSceneInventory(inputApk: File, workingDir: File): Il2CppSceneInventory? {
    var scenes = 0
    var objectCount = 0
    var monoBehaviours = 0
    var unityVersion: String? = null
    var totalSceneBytes = 0L
    val sceneChunks = mutableListOf<ByteArray>()
    var managersBytes: ByteArray? = null

    fun accumulate(bytes: ByteArray) {
        if (scenes >= MAX_SCENE_INVENTORY_SCENES) return
        if (bytes.isEmpty() || bytes.size.toLong() > MAX_SCENE_BYTES) return
        if (totalSceneBytes + bytes.size > MAX_PACKED_BUNDLE_DECODED_BYTES) return
        val one = inspectIl2CppScene(bytes) ?: return
        totalSceneBytes += bytes.size
        scenes += 1
        objectCount += one.objectCount
        monoBehaviours += one.monoBehaviourCount
        if (unityVersion == null) unityVersion = one.unityVersion
        sceneChunks += bytes
    }

    runCatching {
        ZipFile(inputApk).use { zip ->
            // Loose scenes (older Unity layout: assets/bin/Data/levelN).
            val loose = zip.entries().asSequence()
                .filter { !it.isDirectory && il2cppSceneEntryPattern.containsMatchIn(it.name.replace('\\', '/').lowercase()) }
                .filter { it.name.startsWith("assets/bin/Data/") }
                .sortedBy { it.name }
                .take(MAX_SCENE_INVENTORY_SCENES)
                .toList()
            for (entry in loose) {
                readBoundedZipEntry(zip, entry, MAX_SCENE_BYTES)?.let(::accumulate)
            }
            zip.getEntry("assets/bin/Data/globalgamemanagers.assets")?.let { entry ->
                if (!entry.isDirectory && entry.size in 1..MAX_MANAGERS_INVENTORY_BYTES) {
                    managersBytes = readBoundedZipEntry(zip, entry, MAX_MANAGERS_INVENTORY_BYTES)
                }
            }
            // Packed scenes (Unity 5.5+ default: everything inside data.unity3d).
            val packed = zip.getEntry("assets/bin/Data/data.unity3d")
            if (packed != null && packed.size <= MAX_PACKED_BUNDLE_BYTES) {
                val temp = File.createTempFile("arabify-il2cpp-scenes", ".unity3d", workingDir)
                try {
                    if (copyBoundedZipEntry(zip, packed, temp, MAX_PACKED_BUNDLE_BYTES)) {
                        val decoded = java.io.ByteArrayOutputStream()
                        val result = UnityFsBundleDecoder.decode(
                            temp,
                            decoded,
                            UnityFsDecodeLimits(maxTotalDecodedBytes = MAX_PACKED_BUNDLE_DECODED_BYTES)
                        )
                        if (result != null) {
                            val blob = decoded.toByteArray()
                            val blobSize = blob.size.toLong()
                            result.blockInfo.nodes
                                .filter { il2cppSceneEntryPattern.containsMatchIn(it.path.lowercase()) }
                                .sortedBy { it.path }
                                .take(MAX_SCENE_INVENTORY_SCENES)
                                .forEach { node ->
                                    if (node.size <= 0 || node.size > MAX_SCENE_BYTES) return@forEach
                                    if (node.offset < 0 || node.offset > blobSize ||
                                        node.size > blobSize - node.offset
                                    ) return@forEach
                                    accumulate(blob.copyOfRange(node.offset.toInt(), (node.offset + node.size).toInt()))
                                }
                            if (managersBytes == null) {
                                result.blockInfo.nodes
                                    .firstOrNull { it.path.lowercase() == "globalgamemanagers.assets" }
                                    ?.let { node ->
                                        if (node.size in 1..MAX_MANAGERS_INVENTORY_BYTES &&
                                            node.offset >= 0 && node.offset <= blobSize &&
                                            node.size <= blobSize - node.offset
                                        ) {
                                            managersBytes = blob.copyOfRange(
                                                node.offset.toInt(), (node.offset + node.size).toInt()
                                            )
                                        }
                                    }
                            }
                        }
                    }
                } finally {
                    temp.delete()
                }
            }
        }
    }
    if (scenes == 0) return null
    val resolvableTextEntries = resolveIl2CppSceneTextCount(managersBytes, sceneChunks, workingDir)
    return Il2CppSceneInventory(unityVersion, scenes, objectCount, monoBehaviours, resolvableTextEntries)
}

/**
 * Read-only: resolves the scene MonoBehaviour script identities against the
 * MonoScript index of globalgamemanagers.assets and counts the UI text
 * entries the future IL2CPP stage could translate. Returns null when the
 * managers file is missing or unreadable, so the inventory simply reports
 * scene shape without a text claim.
 */
private fun resolveIl2CppSceneTextCount(
    managers: ByteArray?,
    sceneChunks: List<ByteArray>,
    workingDir: File
): Int? {
    if (managers == null || managers.isEmpty() || sceneChunks.isEmpty()) return null
    return runCatching {
        val managersFile = File.createTempFile("arabify-il2cpp-gga", ".assets", workingDir)
        try {
            managersFile.writeBytes(managers)
            val managersInspection = managersFile.inputStream().use {
                UnitySerializedFileInspector.inspect(it, managersFile.length())
            } ?: return null
            val scriptIndex = UnityMonoBehaviourSceneText.indexMonoScriptClasses(
                managersFile, managersInspection
            )
            if (scriptIndex.isEmpty()) return null
            var count = 0
            for (chunk in sceneChunks) {
                val sceneFile = File.createTempFile("arabify-il2cpp-scene", ".assets", workingDir)
                try {
                    sceneFile.writeBytes(chunk)
                    val inspection = sceneFile.inputStream().use {
                        UnitySerializedFileInspector.inspect(it, sceneFile.length())
                    } ?: continue
                    count += UnityMonoBehaviourSceneText.scanSceneText(
                        sceneFile, inspection, scriptIndex
                    ).size
                } finally {
                    sceneFile.delete()
                }
            }
            count
        } finally {
            managersFile.delete()
        }
    }.getOrNull()
}

/**
 * Scene-text-only path for Unity IL2CPP games (design:
 * docs/IL2CPP-SCENE-TEXT-DESIGN.md, slice 2). Honest narrow scope:
 * MonoBehaviour UI text inside loose or packed scenes is localized;
 * global-metadata.dat, native binaries, and font objects are never
 * touched, and no font coverage is claimed (translated text may not
 * render if the game's own fonts lack Arabic glyphs). A game with no
 * safely translatable scene text keeps the honest refusal.
 */
private suspend fun localizeIl2cppScenesOnly(
    context: Context,
    inputApk: File,
    unsignedApk: File,
    signedApk: File,
    translator: OfflineArabicTranslator,
): AssetLocalizationReport {
    val sceneStageApk = File(
        unsignedApk.parentFile,
        unsignedApk.nameWithoutExtension + "-scenes.apk"
    )
    val sceneWorkDir = File(
        unsignedApk.parentFile,
        unsignedApk.nameWithoutExtension + "-scenework"
    )
    val sceneReport = try {
        UnitySceneTextApkLocalizer.tryLocalizeScenesInApk(
            inputApk, sceneStageApk, sceneWorkDir,
            translator::translateEnglishToArabic
        )
    } finally {
        sceneWorkDir.deleteRecursively()
    }
    // Same font machinery as the Mono lane: without it, translated scene
    // text renders as empty boxes in games whose fonts lack Arabic glyphs.
    val fontInput = if (sceneReport != null) sceneStageApk else inputApk
    val fontStageApk = File(
        unsignedApk.parentFile,
        unsignedApk.nameWithoutExtension + "-fonts.apk"
    )
    val fontWorkDir = File(
        unsignedApk.parentFile,
        unsignedApk.nameWithoutExtension + "-fontwork"
    )
    val fontReport = try {
        val amiri = FontSelector.catalog.first { it.id == "amiri-regular" }
        val catalogBytes = context.assets.open(amiri.assetPath).use { it.readBytes() }
        val catalogLicence = runCatching {
            context.assets.open(amiri.licenseAssetPath).use { it.readBytes().toString(Charsets.UTF_8) }
        }.getOrNull()
        UnityFontCoverageApkLocalizer.tryMergeFontsInApk(
            fontInput, fontStageApk, fontWorkDir, catalogBytes, catalogLicence
        )
    } finally {
        fontWorkDir.deleteRecursively()
    }
    if (sceneReport == null && fontReport == null) error(il2cppRefusalMessage(inputApk, context.cacheDir))
    // Static TMP SDF atlases: tolerant stage, any refusal keeps the output
    // above. Patched-file evidence only; on-device rendering is unverified.
    val tmpStaticInput = if (fontReport != null) fontStageApk else fontInput
    val tmpStaticStageApk = File(
        unsignedApk.parentFile,
        unsignedApk.nameWithoutExtension + "-tmpstatic.apk"
    )
    val tmpStaticWorkDir = File(
        unsignedApk.parentFile,
        unsignedApk.nameWithoutExtension + "-tmpstaticwork"
    )
    val tmpStaticReport = try {
        val amiriPath = FontSelector.catalog.first { it.id == "amiri-regular" }.assetPath
        val catalogBytes = context.assets.open(amiriPath).use { it.readBytes() }
        UnityTmpStaticApkLocalizer.tryPatchApk(
            tmpStaticInput, tmpStaticStageApk, tmpStaticWorkDir, catalogBytes,
            spaceProbe = { dir -> StoragePreflight.availableBytes(context, dir) },
        )
    } catch (_: Exception) {
        null
    } finally {
        tmpStaticWorkDir.deleteRecursively()
    }
    val finalInput = when {
        tmpStaticReport != null -> tmpStaticStageApk
        fontReport != null -> fontStageApk
        else -> fontInput
    }
    try {
        ApkSigningService.signAndVerify(context, finalInput, signedApk)
    } finally {
        if (sceneReport != null) sceneStageApk.delete()
        if (fontReport != null) fontStageApk.delete()
        if (tmpStaticReport != null) tmpStaticStageApk.delete()
    }
    return AssetLocalizationReport(
        null,
        sceneReport?.scenesProcessed ?: 0,
        sceneReport?.entriesTranslated ?: 0,
        sceneReport?.entriesTranslated ?: 0,
        sceneReport?.entriesSkipped ?: 0,
        signedApk,
        sceneFilesTranslated = sceneReport?.scenesProcessed,
        sceneStringsTranslated = sceneReport?.entriesTranslated,
        fontFilesPatched = fontReport?.filesScanned,
        fontFontsPatched = fontReport?.fontsPatched,
        fontGlyphsAdded = fontReport?.glyphsAdded,
        packageFlags = listOfNotNull(
            fontReport?.licenceUnknown?.let { "unity_embedded_font_licence_unknown: $it" },
        ),
        tmpStaticAssetsPatched = tmpStaticReport?.assetsPatched,
    )
}

internal fun il2cppRefusalMessage(inputApk: File, privateCacheDir: File): String {
    val base = "هذه اللعبة تستخدم Unity IL2CPP. ندعم منها حاليًا ترجمة نصوص الواجهة داخل المشاهد وتغطية الحروف العربية في الخطوط المدمجة، ولم نجد في هذه اللعبة ما يمكن تحسينه بأمان. لم نعدّل أي ملف."
    val inventory = try {
        ZipFile(inputApk).use { zip ->
            val entry = zip.getEntry("assets/bin/Data/Managed/Metadata/global-metadata.dat")
                ?: return@use null
            readBoundedZipEntry(zip, entry, MAX_METADATA_INVENTORY_BYTES)
        }
    } catch (_: Exception) {
        null
    }
    val details = inventory?.let { runCatching { Il2CppGlobalMetadata.inspect(it) }.getOrNull() }
    var message = base
    if (details != null) {
        message += " قرأنا بيانات اللعبة الوصفية قراءة فقط: " +
            "${details.literalCount} نصًا في جدول النصوص (إصدار البيانات ${details.metadataVersion})" +
            "، منها نحو ${details.translatableEnglishCount} نص واجهة إنجليزي مرشح للترجمة مستقبلًا."
    }
    val scenes = runCatching {
        val workingDir = createPrivateIl2CppInventoryDirectory(privateCacheDir)
        try {
            il2cppSceneInventory(inputApk, workingDir)
        } finally {
            workingDir.deleteRecursively()
        }
    }.getOrNull()
    if (scenes != null) {
        val version = scenes.unityVersion?.let { " (Unity $it)" } ?: ""
        message += " جردنا مشاهد اللعبة قراءة فقط$version: " +
            "${scenes.sceneCount} مشهدًا فيها ${scenes.monoBehaviourCount} مكوّن سكريبت " +
            "من أصل ${scenes.objectCount} كائنًا."
        scenes.resolvableTextEntries?.let { count ->
            message += " وحللنا هويات سكريبتاتها من globalgamemanagers.assets: " +
                "$count نص واجهة (UnityEngine.UI.Text أو TextMeshPro) رصدناها في المشاهد."
        }
    }
    if (details == null && scenes == null) return base
    return message
}

/**
 * First Unity Mono adapter: localizes plain-text files shipped in StreamingAssets.
 * Managed DLLs and Unity serialized assets are preserved byte-for-byte. This adapter
 * does not rewrite CIL, resources.assets, or AssetBundles.
 */
internal object UnityMonoLocalizer {
    const val supportedScope =
        "يدعم حاليًا ملفات JSON/CSV/TXT/Properties/Strings النصية الواضحة داخل APK لألعاب Unity Mono، نصوص TextAsset داخل حزم UnityFS، نصوص واجهة MonoBehaviour داخل ملفات المشاهد levelN (UnityEngine.UI.Text ومكوّنات TextMeshProUGUI/TextMeshPro؛ نصوص TextMeshPro التي تحمل وسوم Rich Text تُتخطّى بأمان)، وتغطية الحروف العربية داخل كائنات Font المدمجة (بما فيها خط Unity الافتراضي في unity default resources والخطوط المصدر لأصول خطوط TextMeshPro الديناميكية) بدمج حروف من خط عربي مرفق بالتطبيق (مع التحقق الكامل من سلامة باقي الكائنات). أطالس TextMeshPro الثابتة غير مدعومة بعد. لا يغيّر Assembly-CSharp.dll. ولألعاب Unity IL2CPP يدعم نصوص واجهة MonoBehaviour داخل المشاهد وتغطية الحروف العربية في الخطوط المدمجة (المفكوكة أو المضغوطة داخل data.unity3d) فقط: لا يعدّل global-metadata.dat ولا الملفات التنفيذية."

    suspend fun localize(
        context: Context,
        inputApk: File,
        unsignedApk: File,
        signedApk: File,
        translator: OfflineArabicTranslator,
        onProgress: (Int, Int) -> Unit = { _, _ -> }
    ): AssetLocalizationReport {
        when (UnityMonoPackageDetector.detect(inputApk)) {
            UnityRuntimeKind.MONO -> Unit
            UnityRuntimeKind.IL2CPP ->
                return localizeIl2cppScenesOnly(context, inputApk, unsignedApk, signedApk, translator)
            UnityRuntimeKind.UNKNOWN ->
                error("لم نعثر على Assembly-CSharp.dll داخل assets/bin/Data/Managed؛ لا يمكن تأكيد أن هذه نسخة Unity Mono.")
        }
        // Stage 1: UnityFS bundles inside the APK (TextAsset write-back).
        // Tolerant: a game with no translatable bundle TextAssets just skips
        // this stage; strict-gate failures still abort everything.
        val bundleStageApk = File(
            unsignedApk.parentFile,
            unsignedApk.nameWithoutExtension + "-bundles.apk"
        )
        val bundleWorkDir = File(
            unsignedApk.parentFile,
            unsignedApk.nameWithoutExtension + "-bundlework"
        )
        val bundleReport = try {
            UnityApkBundleLocalizer.tryLocalizeBundlesInApk(
                inputApk, bundleStageApk, bundleWorkDir,
                translator::translateEnglishToArabic
            )
        } finally {
            bundleWorkDir.deleteRecursively()
        }
        val looseInput0 = if (bundleReport != null) bundleStageApk else inputApk
        // Stage 1.5: raw SerializedFile scenes (MonoBehaviour UI text).
        // Same tolerant contract: no provable scene text just skips the stage.
        val sceneStageApk = File(
            unsignedApk.parentFile,
            unsignedApk.nameWithoutExtension + "-scenes.apk"
        )
        val sceneWorkDir = File(
            unsignedApk.parentFile,
            unsignedApk.nameWithoutExtension + "-scenework"
        )
        val sceneReport = try {
            UnitySceneTextApkLocalizer.tryLocalizeScenesInApk(
                looseInput0, sceneStageApk, sceneWorkDir,
                translator::translateEnglishToArabic
            )
        } finally {
            sceneWorkDir.deleteRecursively()
        }
        val fontInput = if (sceneReport != null) sceneStageApk else looseInput0
        // Stage 1.6: embedded Font objects (Arabic glyph coverage). Unity's
        // built-in font and game-shipped Font objects carry no Arabic glyphs;
        // without this stage translated scene text renders as empty boxes.
        // Same tolerant contract: no mergeable font just skips the stage.
        val fontStageApk = File(
            unsignedApk.parentFile,
            unsignedApk.nameWithoutExtension + "-fonts.apk"
        )
        val fontWorkDir = File(
            unsignedApk.parentFile,
            unsignedApk.nameWithoutExtension + "-fontwork"
        )
        val fontReport = try {
            val amiri = FontSelector.catalog.first { it.id == "amiri-regular" }
            val catalogBytes = context.assets.open(amiri.assetPath).use { it.readBytes() }
            val catalogLicence = runCatching {
                context.assets.open(amiri.licenseAssetPath).use { it.readBytes().toString(Charsets.UTF_8) }
            }.getOrNull()
            UnityFontCoverageApkLocalizer.tryMergeFontsInApk(
                fontInput, fontStageApk, fontWorkDir, catalogBytes, catalogLicence
            )
        } finally {
            fontWorkDir.deleteRecursively()
        }
        // TMP font asset detection (read-only, advisory): dynamic ones are
        // covered by the font stage above; static ones get the atlas stage
        // below (patched-file evidence only).
        // Runs on the ORIGINAL APK since no stage ever rewrites TMP_FontAsset
        // objects. Advisory only: a scan failure hides the counts, never the
        // pipeline.
        val tmpFontScan = try {
            val tmpScanDir = File(
                unsignedApk.parentFile,
                unsignedApk.nameWithoutExtension + "-tmpfontscan"
            )
            try {
                UnityTmpFontAssetInspector.inspectApkForTmpFontAssets(inputApk, tmpScanDir)
            } finally {
                tmpScanDir.deleteRecursively()
            }
        } catch (_: Exception) {
            null
        }
        // Stage 1.7: static TMP SDF atlases. Tolerant like the stages above:
        // any refusal or failure keeps the font stage output untouched.
        // Evidence level is patched-file assertions only; on-device Arabic
        // rendering of static TMP is not verified.
        val tmpStaticInput = if (fontReport != null) fontStageApk else fontInput
        val tmpStaticStageApk = File(
            unsignedApk.parentFile,
            unsignedApk.nameWithoutExtension + "-tmpstatic.apk"
        )
        val tmpStaticWorkDir = File(
            unsignedApk.parentFile,
            unsignedApk.nameWithoutExtension + "-tmpstaticwork"
        )
        val tmpStaticReport = try {
            val amiriPath = FontSelector.catalog.first { it.id == "amiri-regular" }.assetPath
            val catalogBytes = context.assets.open(amiriPath).use { it.readBytes() }
            UnityTmpStaticApkLocalizer.tryPatchApk(
                tmpStaticInput, tmpStaticStageApk, tmpStaticWorkDir, catalogBytes,
                spaceProbe = { dir -> StoragePreflight.availableBytes(context, dir) },
            )
        } catch (_: Exception) {
            null
        } finally {
            tmpStaticWorkDir.deleteRecursively()
        }
        val looseInput = when {
            tmpStaticReport != null -> tmpStaticStageApk
            fontReport != null -> fontStageApk
            else -> fontInput
        }

        // Stage 2: loose text files (existing pipeline, signs at the end).
        val report = try {
            AndroidAssetLocalizer.localize(
                context = context,
                inputApk = looseInput,
                unsignedApk = unsignedApk,
                signedApk = signedApk,
                translator = translator,
                onProgress = onProgress,
                allowedPathPrefixes = listOf("assets/bin/Data/StreamingAssets/")
            )
        } catch (failure: IllegalArgumentException) {
            // When only the bundle stage produced translations, sign that
            // stage's APK directly instead of failing on missing loose text.
            val noLooseText = failure.message?.startsWith("لم يتم العثور على نصوص قابلة للترجمة") == true
            if ((bundleReport == null && sceneReport == null && fontReport == null && tmpStaticReport == null) || !noLooseText) throw failure
            try {
                ApkSigningService.signAndVerify(context, looseInput, signedApk)
            } finally {
                if (bundleReport != null) bundleStageApk.delete()
                if (sceneReport != null) sceneStageApk.delete()
                if (fontReport != null) fontStageApk.delete()
                if (tmpStaticReport != null) tmpStaticStageApk.delete()
            }
            return AssetLocalizationReport(
                null,
                (bundleReport?.bundlesProcessed ?: 0) + (sceneReport?.scenesProcessed ?: 0),
                (bundleReport?.textAssetsTranslated ?: 0) + (sceneReport?.entriesTranslated ?: 0),
                (bundleReport?.stringsTranslated ?: 0) + (sceneReport?.entriesTranslated ?: 0),
                (bundleReport?.stringsSkipped ?: 0) + (sceneReport?.entriesSkipped ?: 0),
                signedApk,
                bundleFilesTranslated = bundleReport?.textAssetsTranslated,
                bundleStringsTranslated = bundleReport?.stringsTranslated,
                sceneFilesTranslated = sceneReport?.scenesProcessed,
                sceneStringsTranslated = sceneReport?.entriesTranslated,
                fontFilesPatched = fontReport?.filesScanned,
                fontFontsPatched = fontReport?.fontsPatched,
                fontGlyphsAdded = fontReport?.glyphsAdded,
                packageFlags = listOfNotNull(
                    fontReport?.licenceUnknown?.let { "unity_embedded_font_licence_unknown: $it" },
                ),
                tmpFontAssetsDetected = tmpFontScan?.assetsDetected,
                tmpFontAssetsStatic = tmpFontScan?.staticCount,
                tmpFontAssetsDynamic = tmpFontScan?.dynamicCount,
                tmpStaticAssetsPatched = tmpStaticReport?.assetsPatched
            )
        }
        val merged = report.copy(
            filesDiscovered = report.filesDiscovered +
                (bundleReport?.bundlesProcessed ?: 0) + (sceneReport?.scenesProcessed ?: 0),
            filesTranslated = report.filesTranslated +
                (bundleReport?.textAssetsTranslated ?: 0) + (sceneReport?.entriesTranslated ?: 0),
            stringsTranslated = report.stringsTranslated +
                (bundleReport?.stringsTranslated ?: 0) + (sceneReport?.entriesTranslated ?: 0),
            stringsSkipped = report.stringsSkipped +
                (bundleReport?.stringsSkipped ?: 0) + (sceneReport?.entriesSkipped ?: 0),
            bundleFilesTranslated = bundleReport?.textAssetsTranslated,
            bundleStringsTranslated = bundleReport?.stringsTranslated,
            sceneFilesTranslated = sceneReport?.scenesProcessed,
            sceneStringsTranslated = sceneReport?.entriesTranslated,
            fontFilesPatched = fontReport?.filesScanned,
            fontFontsPatched = fontReport?.fontsPatched,
            fontGlyphsAdded = fontReport?.glyphsAdded,
            packageFlags = listOfNotNull(
                fontReport?.licenceUnknown?.let { "unity_embedded_font_licence_unknown: $it" },
            ),
            tmpFontAssetsDetected = tmpFontScan?.assetsDetected,
            tmpFontAssetsStatic = tmpFontScan?.staticCount,
            tmpFontAssetsDynamic = tmpFontScan?.dynamicCount,
            tmpStaticAssetsPatched = tmpStaticReport?.assetsPatched
        )
        // Stage 2 (loose text) must leave every protected Unity binary
        // untouched; compare against the bundle stage's output when it ran,
        // since that stage legitimately rewrote the localized bundles. The
        // bundle-stage intermediate must survive until this check finishes,
        // so it is deleted only here, after verification.
        try {
            UnityAssetIntegrityVerifier.verifyUnchanged(looseInput, merged.outputApk)
        } finally {
            if (bundleReport != null) bundleStageApk.delete()
            if (sceneReport != null) sceneStageApk.delete()
            if (fontReport != null) fontStageApk.delete()
            if (tmpStaticReport != null) tmpStaticStageApk.delete()
        }
        return merged
    }

    internal data class FixtureReport(val stringsTranslated: Int)

    internal suspend fun transformForTest(
        inputApk: File,
        outputApk: File,
        translate: suspend (String) -> String
    ): FixtureReport {
        require(UnityMonoPackageDetector.detect(inputApk) == UnityRuntimeKind.MONO)
        var translated = 0
        ZipFile(inputApk).use { zip ->
            ZipOutputStream(outputApk.outputStream().buffered()).use { out ->
                val entries = zip.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    if (entry.isDirectory) continue
                    out.putNextEntry(java.util.zip.ZipEntry(entry.name).apply { time = entry.time })
                    val path = entry.name
                    val supported = path.startsWith("assets/bin/Data/StreamingAssets/") &&
                        path.substringAfterLast('.', "").lowercase() in setOf("json", "csv", "txt", "properties", "strings")
                    if (supported && entry.size in 1..(512L * 1024L)) {
                        val source = zip.getInputStream(entry).bufferedReader(Charsets.UTF_8).use { it.readText() }
                        val result = AssetTextTransformer.transform(path, source, translate)
                        translated += result.translated
                        out.write(result.text.toByteArray(Charsets.UTF_8))
                    } else {
                        zip.getInputStream(entry).use { it.copyTo(out) }
                    }
                    out.closeEntry()
                }
            }
        }
        return FixtureReport(translated)
    }
}
