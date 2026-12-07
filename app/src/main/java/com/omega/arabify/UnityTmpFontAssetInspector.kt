package com.omega.arabify

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.SortedMap
import java.util.zip.ZipFile

/**
 * Read-only detection of TextMeshPro font assets (TMP_FontAsset) inside
 * SerializedFile containers and, when the layout is recognized, their atlas
 * population mode. The mode decides whether Arabic rendering is even
 * reachable for a game's TMP text:
 *
 * - STATIC atlases bake glyph tables and SDF textures at build time. Adding
 *   Arabic would require regenerating the atlas, which this pipeline does
 *   not do: static TMP rendering stays honestly unsupported.
 * - DYNAMIC assets rasterize glyphs at runtime from their source Font
 *   object, which ships as an ordinary classID-128 Font and is therefore
 *   already covered by the font-coverage stage's Arabic merge.
 *
 * Layout contract, two verified shapes:
 *
 * TMP 2.0.x (Unity 2019.3-2020.x, editor builds): every classID-114 object
 * serializes the MonoBehaviour base (m_GameObject PPtr, m_Enabled, m_Script
 * PPtr, m_Name, m_EditorClassIdentifier for Unity 2018.3+), then the
 * TMP_Asset base (hashCode int32, material PPtr, materialHashCode int32),
 * then TMP_FontAsset fields in declaration order: m_Version string,
 * m_SourceFontFileGUID string, m_SourceFontFile PPtr,
 * m_AtlasPopulationMode int32 (0 = Static, 1 = Dynamic).
 *
 * Unity 6 (ugui 2.0, Unity.TextMeshPro assembly; verified byte-exact against
 * all 8 TMP_FontAsset payloads on both pinned Unity 6 games): player builds
 * strip m_EditorClassIdentifier, so m_Name is followed directly by
 * m_Version ("1.1.0" still), then TMP_Asset carries m_FaceInfo (faceIndex
 * int32, familyName string, styleName string, 19 numeric fields) and an
 * 8-byte entity id, then m_SourceFontFileGUID string, then
 * m_CreationSettings (sourceFontFileName string, sourceFontFileGUID string,
 * 9 int32 fields, characterSequence string, referencedFontAssetGUID string,
 * referencedTextAssetGUID string, fontStyle int32, fontStyleModifier float,
 * renderMode int32, includeFontFeatures bool32), then m_SourceFontFile PPtr,
 * m_SourceFontFilePath string, m_AtlasPopulationMode int32 (0 = Static,
 * 1 = Dynamic, 2 = DynamicOS: populated at runtime from the OS font, counted
 * as Dynamic).
 *
 * The m_Version string gates both walks: any other version, a structurally
 * different payload, or an unrecognized enum value yields UNKNOWN_LAYOUT
 * rather than a guessed answer.
 */
internal object UnityTmpFontAssetInspector {

    enum class AtlasPopulation { STATIC, DYNAMIC, UNKNOWN_LAYOUT }

    data class TmpFontAssetInfo(
        val pathId: Long,
        val name: String,
        val population: AtlasPopulation,
        /** m_SourceFontFile target pathId (0 = no source font reference). */
        val sourceFontPathId: Long,
        /** Payload offset of the m_AtlasPopulationMode int (-1 when unknown). */
        val modeOffset: Int = -1,
    )

    private const val MONO_BEHAVIOUR_CLASS_ID = 114
    private const val MAX_OBJECT_PAYLOAD_BYTES = 4L * 1024L * 1024L
    private const val TMP_FONT_ASSET_CLASS = "TMP_FontAsset"
    private const val SUPPORTED_TMP_VERSION = "1.1.0"

    // Unity 6 FaceInfo: pointSize, scale, unitsPerEM and 16 more numeric
    // fields (lineHeight through tabWidth) after familyName/styleName.
    private const val FACE_INFO_NUMERIC_BYTES = 19 * 4
    // TMP_Asset entity id (Unity 6 EntityId), 8 bytes.
    private const val ENTITY_ID_BYTES = 8
    // FontAssetCreationSettings: faceIndex, pointSizeSamplingMode, pointSize,
    // padding, paddingMode, packingMode, atlasWidth, atlasHeight,
    // characterSetSelectionMode.
    private const val CREATION_SETTINGS_INT_BYTES = 9 * 4

    data class TmpFontAssetApkScan(
        val filesScanned: Int,
        val assetsDetected: Int,
        val staticCount: Int,
        val dynamicCount: Int,
        val unknownLayoutCount: Int,
    )

    private const val DATA_PREFIX = "assets/bin/Data/"
    private const val MAX_ARCHIVE_ENTRIES = 20_000
    private const val MAX_SINGLE_CONTAINER_BYTES = 512L * 1024L * 1024L
    // Packed layout (Unity 5.5+ default): same bounds the scene stage uses.
    private const val PACKED_BUNDLE_ENTRY = DATA_PREFIX + "data.unity3d"
    private const val MAX_PACKED_BUNDLE_BYTES = 512L * 1024L * 1024L
    private const val MAX_PACKED_DECODED_BYTES = 2L * 1024L * 1024L * 1024L
    private val INDEX_NAME = Regex(
        "^globalgamemanagers\\.assets(\\.split(\\d+))?$"
    )
    private val CONTAINER_NAME = Regex(
        "^(resources\\.assets|sharedassets\\d+\\.assets|level\\d+)(\\.split(\\d+))?$"
    )

    /**
     * Read-only APK pass: counts TMP_FontAsset objects by atlas population
     * across the serialized containers that can hold them, loose or packed
     * inside data.unity3d (Unity 5.5+ default). Returns null when the
     * MonoScript index cannot be built (no globalgamemanagers.assets, or
     * an unreadable one) - honest absence of data, never a zero. Never
     * rewrites anything; the strict writer stages are untouched.
     */
    fun inspectApkForTmpFontAssets(inputApk: File, workingDir: File): TmpFontAssetApkScan? {
        require(inputApk.isFile) { "ملف APK غير موجود." }
        val operationDir = File(workingDir, "tmp-font-scan-${System.nanoTime()}")
        require(operationDir.mkdirs() || operationDir.isDirectory) { "تعذر تجهيز مجلد العمل." }
        try {
            ZipFile(inputApk).use { zip ->
                val indexParts = java.util.TreeMap<Int, String>()
                val containerParts = java.util.TreeMap<String, SortedMap<Int, String>>()
                var entryCount = 0
                val seenEntryNames = HashSet<String>()
                val all = zip.entries()
                while (all.hasMoreElements()) {
                    val entry = all.nextElement()
                    if (entry.isDirectory) continue
                    require(++entryCount <= MAX_ARCHIVE_ENTRIES) { "عدد عناصر APK يتجاوز الحد الآمن." }
                    require(seenEntryNames.add(entry.name)) { "عنصر ZIP مكرر داخل APK: " + entry.name }
                    if (!entry.name.startsWith(DATA_PREFIX)) continue
                    val relative = entry.name.removePrefix(DATA_PREFIX)
                    when {
                        INDEX_NAME.matches(relative) ->
                            indexParts[relative.substringAfterLast(".split").toIntOrNull() ?: -1] = entry.name
                        CONTAINER_NAME.matches(relative) -> {
                            val base = relative.substringBefore(".split")
                            val part = if (relative.contains(".split"))
                                relative.substringAfterLast(".split").toInt() else -1
                            containerParts.getOrPut(base) { java.util.TreeMap() }[part] = entry.name
                        }
                    }
                }
                if (indexParts.isEmpty()) {
                    // Unity 5.5+ default: containers live as members of
                    // data.unity3d. Mirror the scene/font stages' packed
                    // path so the scan is not blind on Unity 6 games.
                    return inspectPackedBundleForTmpFontAssets(zip, operationDir)
                }
                UnitySceneTextApkLocalizer.validateSplitLayout(indexParts, "globalgamemanagers.assets")
                containerParts.forEach { (base, parts) ->
                    UnitySceneTextApkLocalizer.validateSplitLayout(parts, base)
                }
                val ggaFile = UnitySceneTextApkLocalizer.assembleEntryBounded(
                    zip, indexParts.values.toList(), File(operationDir, "gga"),
                    MAX_SINGLE_CONTAINER_BYTES,
                ) ?: return null
                val monoScriptClasses = try {
                    val ggaInspection = ggaFile.inputStream().use {
                        UnitySerializedFileInspector.inspect(it, ggaFile.length())
                    } ?: return null
                    UnityMonoBehaviourSceneText.indexMonoScriptClasses(ggaFile, ggaInspection)
                } finally {
                    ggaFile.delete()
                }
                if (monoScriptClasses.isEmpty()) return null
                var filesScanned = 0
                var detected = 0
                var staticCount = 0
                var dynamicCount = 0
                var unknownLayout = 0
                containerParts.forEach { (base, parts) ->
                    val containerFile = UnitySceneTextApkLocalizer.assembleEntryBounded(
                        zip, parts.values.toList(), File(operationDir, "scan-$base"),
                        MAX_SINGLE_CONTAINER_BYTES,
                    ) ?: return@forEach
                    try {
                        val inspection = containerFile.inputStream().use {
                            UnitySerializedFileInspector.inspect(it, containerFile.length())
                        } ?: return@forEach
                        filesScanned++
                        inspectTmpFontAssets(containerFile, inspection, monoScriptClasses).forEach { asset ->
                            detected++
                            when (asset.population) {
                                AtlasPopulation.STATIC -> staticCount++
                                AtlasPopulation.DYNAMIC -> dynamicCount++
                                AtlasPopulation.UNKNOWN_LAYOUT -> unknownLayout++
                            }
                        }
                    } finally {
                        containerFile.delete()
                    }
                }
                return TmpFontAssetApkScan(
                    filesScanned = filesScanned,
                    assetsDetected = detected,
                    staticCount = staticCount,
                    dynamicCount = dynamicCount,
                    unknownLayoutCount = unknownLayout,
                )
            }
        } finally {
            operationDir.deleteRecursively()
        }
    }

    fun inspectTmpFontAssets(
        assetFile: File,
        inspection: UnitySerializedFileInspection,
        monoScriptClasses: Map<Long, UnityMonoScriptIdentity>,
    ): List<TmpFontAssetInfo> {
        val table = inspection.objectTable ?: return emptyList()
        val types = inspection.typeTable ?: return emptyList()
        val externals = inspection.trailingMetadata?.externals ?: emptyList()
        val longIds = inspection.header.formatVersion >= 14
        val order = UnityMonoBehaviourSceneText.byteOrderOf(inspection.header)
        val unityVersion = inspection.metadataPrefix?.unityVersion ?: ""
        val out = mutableListOf<TmpFontAssetInfo>()
        table.objects.forEach { info ->
            val classId = UnityTextAssetReader.findTypeRecord(inspection.header, types, info)?.classId
                ?: info.classId ?: return@forEach
            if (classId != MONO_BEHAVIOUR_CLASS_ID || info.byteSize !in 24..MAX_OBJECT_PAYLOAD_BYTES) return@forEach
            val payload = UnityMonoBehaviourSceneText.readPayload(assetFile, info) ?: return@forEach
            val buffer = ByteBuffer.wrap(payload).order(order)
            val scriptPointerSize = if (longIds) 12 else 8
            val scriptFileId = buffer.getInt(16)
            val scriptPathId = if (longIds) buffer.getLong(20) else buffer.getInt(20).toLong()
            val inScope = when {
                scriptFileId == 0 -> monoScriptClasses.containsKey(scriptPathId)
                scriptFileId - 1 in externals.indices ->
                    externals[scriptFileId - 1].path.contains("globalgamemanagers.assets") &&
                        monoScriptClasses.containsKey(scriptPathId)
                else -> false
            }
            val identity = monoScriptClasses[scriptPathId] ?: return@forEach
            if (!inScope || identity.className != TMP_FONT_ASSET_CLASS ||
                identity.namespace != "TMPro" ||
                UnityMonoBehaviourSceneText.normalizeAssemblyName(identity.assemblyName) != "Unity.TextMeshPro"
            ) return@forEach
            out += inspectObject(
                payload, info, unityVersion, longIds, order, scriptPointerSize
            )
        }
        return out
    }

    /**
     * Packed counterpart of the loose APK pass: the MonoScript index and
     * the containers that can hold TMP_FontAsset objects are members of
     * data.unity3d. Members are matched by basename, decoded once to a
     * stream file, and extracted as temp files so the same per-file scan
     * runs unchanged. Returns null on the same honest-absence conditions
     * as the loose path (no bundle, no index, unreadable index).
     */
    private fun inspectPackedBundleForTmpFontAssets(
        zip: ZipFile,
        operationDir: File
    ): TmpFontAssetApkScan? {
        val bundleEntry = zip.getEntry(PACKED_BUNDLE_ENTRY) ?: return null
        if (bundleEntry.isDirectory || bundleEntry.size <= 0 ||
            bundleEntry.size > MAX_PACKED_BUNDLE_BYTES
        ) return null
        val bundleFile = UnitySceneTextApkLocalizer.assembleEntryBounded(
            zip, listOf(PACKED_BUNDLE_ENTRY), File(operationDir, "bundle"),
            MAX_PACKED_BUNDLE_BYTES,
        ) ?: return null
        val streamFile = File(operationDir, "bundle.stream")
        val decoded = try {
            streamFile.outputStream().buffered().use { out ->
                UnityFsBundleDecoder.decode(
                    bundleFile, out,
                    UnityFsDecodeLimits(maxTotalDecodedBytes = MAX_PACKED_DECODED_BYTES)
                )
            }
        } catch (failure: Exception) {
            null
        } ?: return null
        val streamSize = streamFile.length()
        fun memberFile(node: UnityBundleNode, label: String): File? {
            if (node.size <= 0 || node.size > MAX_SINGLE_CONTAINER_BYTES) return null
            if (node.offset < 0 || node.offset > streamSize || node.size > streamSize - node.offset) return null
            val file = File(operationDir, label)
            UnitySceneTextApkLocalizer.extractStreamRange(streamFile, node.offset, node.size, file)
            return file
        }
        val managersNode = decoded.blockInfo.nodes.firstOrNull {
            it.path.substringAfterLast('/').lowercase() == "globalgamemanagers.assets"
        } ?: return null
        val managersFile = memberFile(managersNode, "gga") ?: return null
        val monoScriptClasses = try {
            val inspection = managersFile.inputStream().use {
                UnitySerializedFileInspector.inspect(it, managersFile.length())
            } ?: return null
            UnityMonoBehaviourSceneText.indexMonoScriptClasses(managersFile, inspection)
        } finally {
            managersFile.delete()
        }
        if (monoScriptClasses.isEmpty()) return null
        var filesScanned = 0
        var detected = 0
        var staticCount = 0
        var dynamicCount = 0
        var unknownLayout = 0
        decoded.blockInfo.nodes
            .filter { CONTAINER_NAME.matches(it.path.substringAfterLast('/').lowercase()) }
            .sortedBy { it.path }
            .forEachIndexed { index, node ->
                val containerFile = memberFile(node, "scan-$index") ?: return@forEachIndexed
                try {
                    val inspection = containerFile.inputStream().use {
                        UnitySerializedFileInspector.inspect(it, containerFile.length())
                    } ?: return@forEachIndexed
                    filesScanned++
                    inspectTmpFontAssets(containerFile, inspection, monoScriptClasses).forEach { asset ->
                        detected++
                        when (asset.population) {
                            AtlasPopulation.STATIC -> staticCount++
                            AtlasPopulation.DYNAMIC -> dynamicCount++
                            AtlasPopulation.UNKNOWN_LAYOUT -> unknownLayout++
                        }
                    }
                } finally {
                    containerFile.delete()
                }
            }
        return TmpFontAssetApkScan(
            filesScanned = filesScanned,
            assetsDetected = detected,
            staticCount = staticCount,
            dynamicCount = dynamicCount,
            unknownLayoutCount = unknownLayout,
        )
    }

    /** Walks one TMP_FontAsset payload; every structural doubt is UNKNOWN_LAYOUT. */
    private fun inspectObject(
        payload: ByteArray,
        info: UnitySerializedObjectInfo,
        unityVersion: String,
        longIds: Boolean,
        order: ByteOrder,
        scriptPointerSize: Int,
    ): TmpFontAssetInfo {
        val major = unityVersion.substringBefore('.').toIntOrNull()
        if (major != null && major >= 6000) {
            return inspectObjectUnity6(payload, info, longIds, order, scriptPointerSize)
        }
        return inspectObjectTmp20(payload, info, unityVersion, longIds, order, scriptPointerSize)
    }

    /** TMP 2.0.x layout (Unity 2019.3-2020.x). */
    private fun inspectObjectTmp20(
        payload: ByteArray,
        info: UnitySerializedObjectInfo,
        unityVersion: String,
        longIds: Boolean,
        order: ByteOrder,
        scriptPointerSize: Int,
    ): TmpFontAssetInfo {
        fun unknown(name: String = "", sourceFontPathId: Long = 0L) =
            TmpFontAssetInfo(info.pathId, name, AtlasPopulation.UNKNOWN_LAYOUT, sourceFontPathId)

        val buffer = ByteBuffer.wrap(payload).order(order)
        if (unityVersion.isEmpty()) return unknown()
        val afterName = UnityMonoBehaviourSceneText.skipLengthPrefixedString(
            payload, 16 + scriptPointerSize, order, info.absoluteDataOffset
        ) ?: return unknown()
        val nameLength = buffer.getInt(16 + scriptPointerSize)
        val name = runCatching {
            String(payload, 16 + scriptPointerSize + 4, nameLength, Charsets.UTF_8)
        }.getOrDefault("")
        val afterEditorClassIdentifier = if (UnityMonoBehaviourSceneText.hasEditorClassIdentifier(unityVersion)) {
            UnityMonoBehaviourSceneText.skipLengthPrefixedString(
                payload, afterName, order, info.absoluteDataOffset
            ) ?: return unknown(name)
        } else afterName

        // TMP_Asset base: hashCode int32, material PPtr, materialHashCode int32.
        val versionOffset = afterEditorClassIdentifier + 4 + scriptPointerSize + 4
        val afterVersion = UnityMonoBehaviourSceneText.skipLengthPrefixedString(
            payload, versionOffset, order, info.absoluteDataOffset
        ) ?: return unknown(name)
        val versionLength = buffer.getInt(versionOffset)
        val version = runCatching {
            String(payload, versionOffset + 4, versionLength, Charsets.UTF_8)
        }.getOrDefault("")
        // m_Version gates the rest of the walk: only the TMP 2.0.x layout is known.
        if (version != SUPPORTED_TMP_VERSION) return unknown(name)

        val sourceFontOffset = UnityMonoBehaviourSceneText.skipLengthPrefixedString(
            payload, afterVersion, order, info.absoluteDataOffset
        ) ?: return unknown(name)
        if (sourceFontOffset + scriptPointerSize + 4 > payload.size) return unknown(name)
        val sourceFontPathId =
            if (longIds) buffer.getLong(sourceFontOffset + 4)
            else buffer.getInt(sourceFontOffset + 4).toLong()
        return when (buffer.getInt(sourceFontOffset + scriptPointerSize)) {
            0 -> TmpFontAssetInfo(info.pathId, name, AtlasPopulation.STATIC, sourceFontPathId)
            1 -> TmpFontAssetInfo(info.pathId, name, AtlasPopulation.DYNAMIC, sourceFontPathId)
            else -> unknown(name, sourceFontPathId)
        }
    }

    /**
     * Unity 6 layout (ugui 2.0 TMP_FontAsset). Player builds strip
     * m_EditorClassIdentifier, so m_Name is followed directly by m_Version.
     * Every field is bounds-checked and the value-bearing ones are range- or
     * pattern-checked; any doubt yields UNKNOWN_LAYOUT. Verified byte-exact
     * against all 8 real TMP_FontAsset payloads on the pinned Unity 6 games.
     */
    private fun inspectObjectUnity6(
        payload: ByteArray,
        info: UnitySerializedObjectInfo,
        longIds: Boolean,
        order: ByteOrder,
        scriptPointerSize: Int,
    ): TmpFontAssetInfo {
        fun unknown(name: String = "", sourceFontPathId: Long = 0L) =
            TmpFontAssetInfo(info.pathId, name, AtlasPopulation.UNKNOWN_LAYOUT, sourceFontPathId)

        val buffer = ByteBuffer.wrap(payload).order(order)

        // Length-prefixed aligned string: value plus the offset just past it.
        fun readString(offset: Int, maxLength: Int = 8192): Pair<String, Int>? {
            if (offset < 0 || offset + 4 > payload.size) return null
            val length = buffer.getInt(offset)
            if (length < 0 || length > maxLength || offset + 4 + length > payload.size) return null
            val value = String(payload, offset + 4, length, Charsets.UTF_8)
            var next = offset + 4 + length
            if (next % 4 != 0) next += 4 - (next % 4)
            return value to next
        }
        fun isGuid(value: String) =
            value.isEmpty() || (value.length == 32 && value.all { it in '0'..'9' || it in 'a'..'f' })

        val nameResult = readString(16 + scriptPointerSize) ?: return unknown()
        val name = nameResult.first
        val versionResult = readString(nameResult.second) ?: return unknown(name)
        // Same "1.1.0" string as TMP 2.0.x; the layout around it is what changed.
        if (versionResult.first != SUPPORTED_TMP_VERSION) return unknown(name)

        // m_FaceInfo: faceIndex int32, familyName, styleName, 19 numerics.
        var offset = versionResult.second
        if (offset + 4 > payload.size) return unknown(name)
        offset += 4 // faceIndex
        val family = readString(offset) ?: return unknown(name)
        offset = family.second
        val style = readString(offset) ?: return unknown(name)
        offset = style.second
        if (offset + FACE_INFO_NUMERIC_BYTES + ENTITY_ID_BYTES > payload.size) return unknown(name)
        offset += FACE_INFO_NUMERIC_BYTES + ENTITY_ID_BYTES

        // m_SourceFontFileGUID, then m_CreationSettings.
        val sourceGuid = readString(offset) ?: return unknown(name)
        if (!isGuid(sourceGuid.first)) return unknown(name)
        offset = sourceGuid.second
        val creationName = readString(offset) ?: return unknown(name)
        offset = creationName.second
        val creationGuid = readString(offset) ?: return unknown(name)
        if (!isGuid(creationGuid.first)) return unknown(name)
        offset = creationGuid.second
        if (offset + CREATION_SETTINGS_INT_BYTES > payload.size) return unknown(name)
        val creationFaceIndex = buffer.getInt(offset)
        val pointSizeMode = buffer.getInt(offset + 4)
        val pointSize = buffer.getInt(offset + 8)
        val padding = buffer.getInt(offset + 12)
        val atlasWidth = buffer.getInt(offset + 24)
        val atlasHeight = buffer.getInt(offset + 28)
        val characterSetMode = buffer.getInt(offset + 32)
        if (creationFaceIndex !in 0..64 || pointSizeMode !in 0..8 ||
            pointSize !in 0..4096 || padding !in 0..256 ||
            atlasWidth !in 8..65536 || atlasHeight !in 8..65536 ||
            characterSetMode !in 0..16
        ) return unknown(name)
        offset += CREATION_SETTINGS_INT_BYTES
        val characterSequence = readString(offset) ?: return unknown(name)
        offset = characterSequence.second
        val referencedFontGuid = readString(offset) ?: return unknown(name)
        if (!isGuid(referencedFontGuid.first)) return unknown(name)
        offset = referencedFontGuid.second
        val referencedTextGuid = readString(offset) ?: return unknown(name)
        if (!isGuid(referencedTextGuid.first)) return unknown(name)
        offset = referencedTextGuid.second
        // fontStyle int32, fontStyleModifier float, renderMode int32, includeFontFeatures bool32.
        if (offset + 16 > payload.size) return unknown(name)
        offset += 16

        // m_SourceFontFile PPtr, m_SourceFontFilePath, m_AtlasPopulationMode.
        if (offset + scriptPointerSize > payload.size) return unknown(name)
        val sourceFontPathId =
            if (longIds) buffer.getLong(offset + 4)
            else buffer.getInt(offset + 4).toLong()
        offset += scriptPointerSize
        val sourcePath = readString(offset) ?: return unknown(name, sourceFontPathId)
        offset = sourcePath.second
        if (offset + 4 > payload.size) return unknown(name, sourceFontPathId)
        return when (buffer.getInt(offset)) {
            0 -> TmpFontAssetInfo(
                info.pathId, name, AtlasPopulation.STATIC, sourceFontPathId, offset
            )
            // DynamicOS (2) populates its atlas at runtime from the OS font:
            // for Arabic reachability it behaves like a dynamic asset.
            1, 2 -> TmpFontAssetInfo(
                info.pathId, name, AtlasPopulation.DYNAMIC, sourceFontPathId, offset
            )
            else -> unknown(name, sourceFontPathId)
        }
    }
}
