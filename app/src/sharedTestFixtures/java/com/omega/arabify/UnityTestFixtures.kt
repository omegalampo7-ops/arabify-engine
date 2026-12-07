package com.omega.arabify

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

/**
 * Shared hand-built Unity binary fixtures for integration tests. Both builders
 * follow the same recipes proven in the unit tests: SerializedFile v17
 * little-endian with a full TextAsset type tree, and UnityFS v7 with an
 * LZ4-compressed block info and mixed raw/LZ4 storage blocks.
 */
internal object UnityTestFixtures {

    data class TextAssetSpec(val pathId: Long, val name: String, val script: String)
    data class NodeSpec(val path: String, val flags: Long, val data: ByteArray)

    private fun le(v: Int) = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array()
    private fun leShort(v: Int) = ByteBuffer.allocate(2).order(ByteOrder.LITTLE_ENDIAN).putShort(v.toShort()).array()
    private fun leLong(v: Long) = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(v).array()
    private fun be32(v: Long) = ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(v.toInt()).array()
    private fun be64(v: Long) = ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN).putLong(v).array()

    private val lz4 = net.jpountz.lz4.LZ4Factory.fastestInstance().fastCompressor()

    private fun lz4Compress(raw: ByteArray): ByteArray {
        val max = lz4.maxCompressedLength(raw.size)
        val buffer = ByteArray(max)
        val written = lz4.compress(raw, 0, raw.size, buffer, 0, max)
        return buffer.copyOf(written)
    }

    // ---- SerializedFile v17 (little-endian) ----

    private val stringBuffer: ByteArray
    private val stringOffsets = mutableMapOf<String, Int>()

    init {
        val names = listOf(
            "", "TextAsset", "MonoScript", "string", "m_Name", "m_Script", "Array", "int", "size", "char", "data",
            "m_ExecutionOrder", "Hash128", "m_PropertiesHash", "m_ClassName", "m_Namespace", "m_AssemblyName"
        )
        val out = ByteArrayOutputStream()
        names.forEach { name ->
            stringOffsets[name] = out.size()
            out.write(name.toByteArray(Charsets.UTF_8))
            out.write(0)
        }
        stringBuffer = out.toByteArray()
    }

    private fun typeNode(level: Int, flags: Int, type: String, name: String, byteSize: Int, index: Int, meta: Int): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(leShort(0))
        out.write(level)
        out.write(flags)
        out.write(le(stringOffsets.getValue(type)))
        out.write(le(stringOffsets.getValue(name)))
        out.write(le(byteSize))
        out.write(le(index))
        out.write(le(meta))
        return out.toByteArray()
    }

    private fun typeTreeBlob(): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(le(9))
        out.write(le(stringBuffer.size))
        out.write(typeNode(0, 0, "TextAsset", "", 1, 0, 0))
        out.write(typeNode(1, 0, "string", "m_Name", -1, 1, 0))
        out.write(typeNode(2, 1, "Array", "Array", -1, 2, 0x4000))
        out.write(typeNode(3, 0, "int", "size", 4, 3, 0))
        out.write(typeNode(3, 0, "char", "data", 1, 4, 0))
        out.write(typeNode(1, 0, "string", "m_Script", -1, 5, 0))
        out.write(typeNode(2, 1, "Array", "Array", -1, 6, 0x4000))
        out.write(typeNode(3, 0, "int", "size", 4, 7, 0))
        out.write(typeNode(3, 0, "char", "data", 1, 8, 0))
        out.write(stringBuffer)
        return out.toByteArray()
    }

    private fun objectPayload(name: String, script: String, absoluteStart: Long): ByteArray {
        val out = ByteArrayOutputStream()
        fun field(text: String) {
            val bytes = text.toByteArray(Charsets.UTF_8)
            out.write(le(bytes.size))
            out.write(bytes)
            val pad = ((4L - ((absoluteStart + out.size()) % 4L)) % 4L).toInt()
            repeat(pad) { out.write(0) }
        }
        field(name)
        field(script)
        return out.toByteArray()
    }

    /** Builds a SerializedFile v17 with one TextAsset per spec, type tree included. */
    fun serializedFileV17(objects: List<TextAssetSpec>): ByteArray {
        val metadata = ByteArrayOutputStream()
        metadata.write("2019.4.40f1".toByteArray(Charsets.US_ASCII))
        metadata.write(0)
        metadata.write(le(13))
        metadata.write(1)
        metadata.write(le(1))
        metadata.write(le(49)) // classId: TextAsset
        metadata.write(0)
        metadata.write(leShort(-1))
        metadata.write(ByteArray(16))
        metadata.write(typeTreeBlob())

        val headerSize = 20
        fun buildTable(byteStarts: List<Long>, byteSizes: List<Long>): ByteArray {
            val table = ByteArrayOutputStream()
            table.write(le(byteStarts.size))
            byteStarts.forEachIndexed { index, byteStart ->
                val pad = ((4L - ((headerSize + metadata.size() + table.size()) % 4L)) % 4L).toInt()
                repeat(pad) { table.write(0) }
                table.write(leLong(objects[index].pathId))
                table.write(le(byteStart.toInt()))
                table.write(le(byteSizes[index].toInt()))
                table.write(le(0))
            }
            return table.toByteArray()
        }
        val zeroes = objects.map { 0L }
        val provisionalTable = buildTable(zeroes, zeroes)
        // Trailing metadata (script refs + externals + empty userInformation)
        // then zero padding: real SerializedFiles align dataOffset to 4.
        val trailingBytes = 9
        val rawDataOffset = headerSize + metadata.size() + provisionalTable.size.toLong() + trailingBytes
        val dataOffset = (rawDataOffset + 3L) / 4L * 4L

        val payloads = mutableListOf<ByteArray>()
        var cursor = dataOffset
        objects.forEach { spec ->
            val payload = objectPayload(spec.name, spec.script, cursor)
            payloads.add(payload)
            cursor += payload.size
        }
        val starts = mutableListOf<Long>()
        var offset = 0L
        payloads.forEach { starts.add(offset); offset += it.size }
        val tableBytes = buildTable(starts, payloads.map { it.size.toLong() })
        require(tableBytes.size == provisionalTable.size) { "fixture table size drifted" }
        metadata.write(tableBytes)
        metadata.write(le(0)) // script references
        metadata.write(le(0)) // externals
        metadata.write(0) // userInformation: empty cstring
        repeat((dataOffset - headerSize - metadata.size()).toInt()) { metadata.write(0) }

        val metadataBytes = metadata.toByteArray()
        val fileSize = dataOffset + offset
        val out = ByteArrayOutputStream()
        out.write(be32(metadataBytes.size.toLong()))
        out.write(be32(fileSize))
        out.write(be32(17))
        out.write(be32(dataOffset))
        out.write(0)
        out.write(byteArrayOf(0, 0, 0))
        out.write(metadataBytes)
        payloads.forEach { out.write(it) }
        return out.toByteArray()
    }

    data class FontSpec(val pathId: Long, val name: String, val fontData: ByteArray)

    private fun fontPayload(name: String, fontData: ByteArray, absoluteStart: Long): ByteArray {
        val out = ByteArrayOutputStream()
        val nameBytes = name.toByteArray(Charsets.UTF_8)
        out.write(le(nameBytes.size))
        out.write(nameBytes)
        var pad = ((4L - ((absoluteStart + out.size()) % 4L)) % 4L).toInt()
        repeat(pad) { out.write(0) }
        out.write(le(fontData.size))
        out.write(fontData)
        pad = ((4L - ((absoluteStart + out.size()) % 4L)) % 4L).toInt()
        repeat(pad) { out.write(0) }
        return out.toByteArray()
    }

    /** Builds a SerializedFile v17 with one classID-128 Font object per spec. */
    fun serializedFontFileV17(fonts: List<FontSpec>): ByteArray {
        val metadata = ByteArrayOutputStream()
        metadata.write("2021.3.45f1".toByteArray(Charsets.US_ASCII))
        metadata.write(0)
        metadata.write(le(13))
        metadata.write(1)
        metadata.write(le(1))
        metadata.write(le(128)) // classId: Font
        metadata.write(0)
        metadata.write(leShort(-1))
        metadata.write(ByteArray(16))
        metadata.write(typeTreeBlob())

        val headerSize = 20
        fun buildTable(byteStarts: List<Long>, byteSizes: List<Long>): ByteArray {
            val table = ByteArrayOutputStream()
            table.write(le(byteStarts.size))
            byteStarts.forEachIndexed { index, byteStart ->
                val pad = ((4L - ((headerSize + metadata.size() + table.size()) % 4L)) % 4L).toInt()
                repeat(pad) { table.write(0) }
                table.write(leLong(fonts[index].pathId))
                table.write(le(byteStart.toInt()))
                table.write(le(byteSizes[index].toInt()))
                table.write(le(0))
            }
            return table.toByteArray()
        }
        val zeroes = fonts.map { 0L }
        val provisionalTable = buildTable(zeroes, zeroes)
        val trailingBytes = 9
        val rawDataOffset = headerSize + metadata.size() + provisionalTable.size.toLong() + trailingBytes
        val dataOffset = (rawDataOffset + 3L) / 4L * 4L

        val payloads = mutableListOf<ByteArray>()
        var cursor = dataOffset
        fonts.forEach { spec ->
            val payload = fontPayload(spec.name, spec.fontData, cursor)
            payloads.add(payload)
            cursor += payload.size
        }
        val starts = mutableListOf<Long>()
        var offset = 0L
        payloads.forEach { starts.add(offset); offset += it.size }
        val tableBytes = buildTable(starts, payloads.map { it.size.toLong() })
        require(tableBytes.size == provisionalTable.size) { "fixture table size drifted" }
        metadata.write(tableBytes)
        metadata.write(le(0)) // script references
        metadata.write(le(0)) // externals
        metadata.write(0) // userInformation: empty cstring
        repeat((dataOffset - headerSize - metadata.size()).toInt()) { metadata.write(0) }

        val metadataBytes = metadata.toByteArray()
        val fileSize = dataOffset + offset
        val out = ByteArrayOutputStream()
        out.write(be32(metadataBytes.size.toLong()))
        out.write(be32(fileSize))
        out.write(be32(17))
        out.write(be32(dataOffset))
        out.write(0)
        out.write(byteArrayOf(0, 0, 0))
        out.write(metadataBytes)
        payloads.forEach { out.write(it) }
        return out.toByteArray()
    }

    /** 32-byte TypeTree node (format >= 19): same fields plus a u64 refTypeHash. */
    private fun typeNode32(level: Int, flags: Int, type: String, name: String, byteSize: Int, index: Int, meta: Int): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(leShort(0))
        out.write(level)
        out.write(flags)
        out.write(le(stringOffsets.getValue(type)))
        out.write(le(stringOffsets.getValue(name)))
        out.write(le(byteSize))
        out.write(le(index))
        out.write(le(meta))
        out.write(leLong(0))
        return out.toByteArray()
    }

    private fun typeTreeBlob32(): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(le(9))
        out.write(le(stringBuffer.size))
        out.write(typeNode32(0, 0, "TextAsset", "", 1, 0, 0))
        out.write(typeNode32(1, 0, "string", "m_Name", -1, 1, 0))
        out.write(typeNode32(2, 1, "Array", "Array", -1, 2, 0x4000))
        out.write(typeNode32(3, 0, "int", "size", 4, 3, 0))
        out.write(typeNode32(3, 0, "char", "data", 1, 4, 0))
        out.write(typeNode32(1, 0, "string", "m_Script", -1, 5, 0))
        out.write(typeNode32(2, 1, "Array", "Array", -1, 6, 0x4000))
        out.write(typeNode32(3, 0, "int", "size", 4, 7, 0))
        out.write(typeNode32(3, 0, "char", "data", 1, 8, 0))
        out.write(stringBuffer)
        return out.toByteArray()
    }

    /**
     * Builds a SerializedFile v22 (little-endian): 48-byte header with 64-bit
     * fileSize/dataOffset, 32-byte TypeTree nodes, i64 object byteStart fields,
     * and the v20+ reference-type count in the trailing metadata.
     */
    fun serializedFileV22(objects: List<TextAssetSpec>): ByteArray {
        val metadata = ByteArrayOutputStream()
        metadata.write("2021.3.45f1".toByteArray(Charsets.US_ASCII))
        metadata.write(0)
        metadata.write(le(13))
        metadata.write(1)
        metadata.write(le(1))
        metadata.write(le(49)) // classId: TextAsset
        metadata.write(0) // isStripped
        metadata.write(leShort(-1)) // scriptTypeIndex
        metadata.write(ByteArray(16)) // oldTypeHash
        metadata.write(typeTreeBlob32())
        metadata.write(le(0)) // v21+ type dependencies

        val headerSize = 48
        fun buildTable(byteStarts: List<Long>, byteSizes: List<Long>): ByteArray {
            val table = ByteArrayOutputStream()
            table.write(le(byteStarts.size))
            byteStarts.forEachIndexed { index, byteStart ->
                val pad = ((4L - ((headerSize + metadata.size() + table.size()) % 4L)) % 4L).toInt()
                repeat(pad) { table.write(0) }
                table.write(leLong(objects[index].pathId))
                table.write(leLong(byteStart))
                table.write(le(byteSizes[index].toInt()))
                table.write(le(0)) // typeId
            }
            return table.toByteArray()
        }
        val zeroes = objects.map { 0L }
        val provisionalTable = buildTable(zeroes, zeroes)
        // Trailing metadata (script refs + externals + v20 ref types + empty
        // userInformation cstring) lives inside the metadata region, so it is
        // part of dataOffset's base.
        val trailingBytes = 13
        val rawDataOffset = headerSize + metadata.size() + provisionalTable.size.toLong() + trailingBytes
        val dataOffset = (rawDataOffset + 3L) / 4L * 4L

        val payloads = mutableListOf<ByteArray>()
        var cursor = dataOffset
        objects.forEach { spec ->
            val payload = objectPayload(spec.name, spec.script, cursor)
            payloads.add(payload)
            cursor += payload.size
        }
        val starts = mutableListOf<Long>()
        var offset = 0L
        payloads.forEach { starts.add(offset); offset += it.size }
        val tableBytes = buildTable(starts, payloads.map { it.size.toLong() })
        require(tableBytes.size == provisionalTable.size) { "fixture table size drifted" }
        metadata.write(tableBytes)
        metadata.write(le(0)) // script references
        metadata.write(le(0)) // externals
        metadata.write(le(0)) // v20+ reference types
        metadata.write(0) // userInformation: empty cstring
        repeat((dataOffset - headerSize - metadata.size()).toInt()) { metadata.write(0) }

        val metadataBytes = metadata.toByteArray()
        val fileSize = dataOffset + offset
        val out = ByteArrayOutputStream()
        out.write(be32(0)) // legacy u32 metadataSize
        out.write(be32(0)) // legacy u32 fileSize
        out.write(be32(22))
        out.write(be32(0)) // legacy u32 dataOffset
        out.write(0) // little endian
        out.write(byteArrayOf(0, 0, 0))
        out.write(be32(metadataBytes.size.toLong()))
        out.write(be64(fileSize))
        out.write(be64(dataOffset))
        out.write(be64(0))
        out.write(metadataBytes)
        payloads.forEach { out.write(it) }
        return out.toByteArray()
    }

    // ---- Serialized scene with MonoScript + MonoBehaviour (v17) ----

    data class MonoScriptSpec(
        val pathId: Long,
        val className: String,
        val namespace: String = when (className) {
            "Text" -> "UnityEngine.UI"
            "TextMeshProUGUI", "TextMeshPro", "TMP_FontAsset" -> "TMPro"
            else -> "Game"
        },
        // Real MonoScript m_AssemblyName values carry the .dll extension
        // ("UnityEngine.UI.dll"); fixtures mirror that so identity matching
        // is tested against the real serialized shape.
        val assemblyName: String = when (className) {
            "Text" -> "UnityEngine.UI.dll"
            "TextMeshProUGUI", "TextMeshPro", "TMP_FontAsset" -> "Unity.TextMeshPro.dll"
            else -> "Assembly-CSharp.dll"
        },
        val scriptName: String = className,
    )
    data class MonoBehaviourSpec(
        val pathId: Long,
        val scriptPathId: Long,
        val text: String,
        /** Zero bytes appended after the m_Text field (stand-ins for color/rect/etc.). */
        val trailingBytes: Int = 16,
        val objectName: String = "",
        val editorClassIdentifier: String = ""
    )

    private fun monoScriptPayload(spec: MonoScriptSpec, absoluteStart: Long): ByteArray {
        val out = ByteArrayOutputStream()
        fun writeString(value: String) {
            val bytes = value.toByteArray(Charsets.UTF_8)
            out.write(le(bytes.size))
            out.write(bytes)
            val pad = ((4L - ((absoluteStart + out.size()) % 4L)) % 4L).toInt()
            repeat(pad) { out.write(0) }
        }
        writeString(spec.scriptName)       // m_Name (asset filename, not class identity)
        out.write(le(0))                   // m_ExecutionOrder
        out.write(ByteArray(16))            // m_PropertiesHash (Hash128)
        writeString(spec.className)        // m_ClassName
        writeString(spec.namespace)        // m_Namespace
        writeString(spec.assemblyName)     // m_AssemblyName
        return out.toByteArray()
    }

    private fun monoScriptTypeTreeBlob(): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(le(19))
        out.write(le(stringBuffer.size))
        out.write(typeNode(0, 0, "MonoScript", "", 1, 0, 0))
        fun stringField(name: String, index: Int) {
            out.write(typeNode(1, 0, "string", name, -1, index, 0))
            out.write(typeNode(2, 1, "Array", "Array", -1, index + 1, 0x4000))
            out.write(typeNode(3, 0, "int", "size", 4, index + 2, 0))
            out.write(typeNode(3, 0, "char", "data", 1, index + 3, 0))
        }
        stringField("m_Name", 1)
        out.write(typeNode(1, 0, "int", "m_ExecutionOrder", 4, 5, 0))
        out.write(typeNode(1, 0, "Hash128", "m_PropertiesHash", 16, 6, 0))
        stringField("m_ClassName", 7)
        stringField("m_Namespace", 11)
        stringField("m_AssemblyName", 15)
        out.write(stringBuffer)
        return out.toByteArray()
    }

    private fun monoBehaviourPayload(
        scriptPathId: Long,
        text: String,
        trailingBytes: Int,
        objectName: String,
        editorClassIdentifier: String,
        absoluteStart: Long
    ): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(le(0))            // m_GameObject fileID
        out.write(leLong(1))        // m_GameObject pathID
        out.write(1)                // m_Enabled
        out.write(ByteArray(3))     // align
        out.write(le(0))            // m_Script fileID (in-file)
        out.write(leLong(scriptPathId))
        fun writeString(value: String) {
            val bytes = value.toByteArray(Charsets.UTF_8)
            out.write(le(bytes.size))
            out.write(bytes)
            val pad = ((4L - ((absoluteStart + out.size()) % 4L)) % 4L).toInt()
            repeat(pad) { out.write(0) }
        }
        writeString(objectName)             // MonoBehaviour base m_Name
        writeString(editorClassIdentifier) // MonoBehaviour base m_EditorClassIdentifier
        require(out.size() <= 64) { "fixture base strings exceed the m_Text offset" }
        repeat((64 - out.size()) / 4) { out.write(le(0)) } // script fields up to m_Text
        val bytes = text.toByteArray(Charsets.UTF_8)
        out.write(le(bytes.size))   // m_Text
        out.write(bytes)
        val pad = ((4L - ((absoluteStart + out.size()) % 4L)) % 4L).toInt()
        repeat(pad) { out.write(0) }
        out.write(ByteArray(trailingBytes))
        return out.toByteArray()
    }

    /**
     * Builds a SerializedFile v17 holding MonoScript objects (classId 115) and
     * MonoBehaviour objects (classId 114) whose m_Script pointers reference the
     * scripts in-file (fileID 0). Type records carry the shared placeholder tree;
     * MonoBehaviour payloads are layout-built, matching release games where 114
     * has no embedded TypeTree.
     */
    data class TmpFontAssetSpec(
        val pathId: Long,
        val scriptPathId: Long,
        val name: String,
        val version: String = "1.1.0",
        val sourceFontFileGuid: String = "source-font-guid",
        val sourceFontPathId: Long = 0L,
        val atlasPopulationMode: Int = 0,
        val trailingBytes: Int = 16,
        /** ugui 2.0 (Unity 6) layout instead of the TMP 2.0.x layout. */
        val unity6Layout: Boolean = false,
        val familyName: String = "Liberation Sans",
        val styleName: String = "Regular",
    )

    /**
     * TMP_FontAsset payload (TMP 2.0.x layout): MonoBehaviour base, then
     * TMP_Asset base (hashCode, material PPtr, materialHashCode), then
     * m_Version, m_SourceFontFileGUID, m_SourceFontFile PPtr and
     * m_AtlasPopulationMode int32.
     */
    private fun tmpFontAssetPayload(spec: TmpFontAssetSpec, absoluteStart: Long): ByteArray {
        if (spec.unity6Layout) return tmpFontAssetPayloadUnity6(spec, absoluteStart)
        return tmpFontAssetPayloadTmp20(spec, absoluteStart)
    }

    /**
     * TMP_FontAsset payload (ugui 2.0 / Unity 6 layout): MonoBehaviour base
     * with NO m_EditorClassIdentifier (player builds strip it), m_Version
     * directly after m_Name, FaceInfo (faceIndex, familyName, styleName,
     * 19 numerics), 8-byte entity id, m_SourceFontFileGUID, m_CreationSettings
     * (sourceFontFileName, sourceFontFileGUID, 9 int32s, characterSequence,
     * referencedFontAssetGUID, referencedTextAssetGUID, fontStyle,
     * fontStyleModifier, renderMode, includeFontFeatures), m_SourceFontFile
     * PPtr, m_SourceFontFilePath, m_AtlasPopulationMode int32. Mirrors the
     * byte layout verified on both pinned Unity 6 games.
     */
    private fun tmpFontAssetPayloadUnity6(spec: TmpFontAssetSpec, absoluteStart: Long): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(le(0))            // m_GameObject fileID
        out.write(leLong(0))        // m_GameObject pathID (null)
        out.write(1)                // m_Enabled
        out.write(ByteArray(3))     // align
        out.write(le(0))            // m_Script fileID (in-file)
        out.write(leLong(spec.scriptPathId))
        fun writeString(value: String) {
            val bytes = value.toByteArray(Charsets.UTF_8)
            out.write(le(bytes.size))
            out.write(bytes)
            val pad = ((4L - ((absoluteStart + out.size()) % 4L)) % 4L).toInt()
            repeat(pad) { out.write(0) }
        }
        writeString(spec.name)      // m_Name, then m_Version directly
        writeString(spec.version)
        out.write(le(0))            // FaceInfo.faceIndex
        writeString(spec.familyName)
        writeString(spec.styleName)
        repeat(19) { out.write(le(0)) } // FaceInfo numerics
        out.write(leLong(0))        // entity id
        writeString(spec.sourceFontFileGuid)
        writeString("")             // creationSettings.sourceFontFileName
        writeString(spec.sourceFontFileGuid)
        out.write(le(0))            // faceIndex
        out.write(le(0))            // pointSizeSamplingMode
        out.write(le(86))           // pointSize
        out.write(le(9))            // padding
        out.write(le(0))            // paddingMode
        out.write(le(4))            // packingMode
        out.write(le(1024))         // atlasWidth
        out.write(le(1024))         // atlasHeight
        out.write(le(1))            // characterSetSelectionMode
        writeString("32 - 126")     // characterSequence
        writeString("")             // referencedFontAssetGUID
        writeString("")             // referencedTextAssetGUID
        out.write(le(0))            // fontStyle
        out.write(le(0))            // fontStyleModifier (float 0)
        out.write(le(4169))         // renderMode (SDFAA)
        out.write(le(1))            // includeFontFeatures
        out.write(le(0))            // m_SourceFontFile fileID
        out.write(leLong(spec.sourceFontPathId))
        writeString("")             // m_SourceFontFilePath
        out.write(le(spec.atlasPopulationMode))
        out.write(ByteArray(spec.trailingBytes))
        return out.toByteArray()
    }

    private fun tmpFontAssetPayloadTmp20(spec: TmpFontAssetSpec, absoluteStart: Long): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(le(0))            // m_GameObject fileID
        out.write(leLong(0))        // m_GameObject pathID (null)
        out.write(1)                // m_Enabled
        out.write(ByteArray(3))     // align
        out.write(le(0))            // m_Script fileID (in-file)
        out.write(leLong(spec.scriptPathId))
        fun writeString(value: String) {
            val bytes = value.toByteArray(Charsets.UTF_8)
            out.write(le(bytes.size))
            out.write(bytes)
            val pad = ((4L - ((absoluteStart + out.size()) % 4L)) % 4L).toInt()
            repeat(pad) { out.write(0) }
        }
        writeString(spec.name)      // m_Name
        writeString("")             // m_EditorClassIdentifier
        out.write(le(spec.name.hashCode())) // TMP_Asset.hashCode
        out.write(le(0))            // material fileID
        out.write(leLong(0))        // material pathID
        out.write(le(0))            // materialHashCode
        writeString(spec.version)   // m_Version
        writeString(spec.sourceFontFileGuid) // m_SourceFontFileGUID
        out.write(le(0))            // m_SourceFontFile fileID
        out.write(leLong(spec.sourceFontPathId))
        out.write(le(spec.atlasPopulationMode))
        out.write(ByteArray(spec.trailingBytes))
        return out.toByteArray()
    }

    fun serializedSceneV17(
        scripts: List<MonoScriptSpec>,
        behaviours: List<MonoBehaviourSpec>,
        tmpFontAssets: List<TmpFontAssetSpec> = emptyList(),
        /** Release games ship enableTypeTree=0; false mirrors that shape. */
        embedTypeTrees: Boolean = true,
        unityVersion: String = "2019.4.40f1",
    ): ByteArray {
        val metadata = ByteArrayOutputStream()
        metadata.write(unityVersion.toByteArray(Charsets.US_ASCII))
        metadata.write(0)
        metadata.write(le(13))
        metadata.write(if (embedTypeTrees) 1 else 0)
        metadata.write(le(2))            // two type records
        metadata.write(le(114))          // classId: MonoBehaviour
        metadata.write(0)
        metadata.write(leShort(-1))
        metadata.write(ByteArray(16))    // scriptId (classId 114 carries one for format >= 16)
        metadata.write(ByteArray(16))    // oldTypeHash
        if (embedTypeTrees) metadata.write(typeTreeBlob())
        metadata.write(le(115))          // classId: MonoScript
        metadata.write(0)
        metadata.write(leShort(-1))
        metadata.write(ByteArray(16))    // oldTypeHash
        if (embedTypeTrees) metadata.write(monoScriptTypeTreeBlob())

        data class Obj(val pathId: Long, val typeId: Int, val payload: (Long) -> ByteArray)
        val objects = behaviours.map { Obj(it.pathId, 0) { start ->
            monoBehaviourPayload(
                it.scriptPathId, it.text, it.trailingBytes,
                it.objectName, it.editorClassIdentifier, start
            )
        } } + tmpFontAssets.map { Obj(it.pathId, 0) { start -> tmpFontAssetPayload(it, start) } } +
            scripts.map { Obj(it.pathId, 1) { start -> monoScriptPayload(it, start) } }

        val headerSize = 20
        fun buildTable(byteStarts: List<Long>, byteSizes: List<Long>): ByteArray {
            val table = ByteArrayOutputStream()
            table.write(le(byteStarts.size))
            byteStarts.forEachIndexed { index, byteStart ->
                val pad = ((4L - ((headerSize + metadata.size() + table.size()) % 4L)) % 4L).toInt()
                repeat(pad) { table.write(0) }
                table.write(leLong(objects[index].pathId))
                table.write(le(byteStart.toInt()))
                table.write(le(byteSizes[index].toInt()))
                table.write(le(objects[index].typeId))
            }
            return table.toByteArray()
        }
        val zeroes = objects.map { 0L }
        val provisionalTable = buildTable(zeroes, zeroes)
        val trailingBytes = 9
        val rawDataOffset = headerSize + metadata.size() + provisionalTable.size.toLong() + trailingBytes
        val dataOffset = (rawDataOffset + 3L) / 4L * 4L

        val payloads = mutableListOf<ByteArray>()
        var cursor = dataOffset
        objects.forEach { obj ->
            val payload = obj.payload(cursor)
            payloads.add(payload)
            cursor += payload.size
        }
        val starts = mutableListOf<Long>()
        var offset = 0L
        payloads.forEach { starts.add(offset); offset += it.size }
        val tableBytes = buildTable(starts, payloads.map { it.size.toLong() })
        require(tableBytes.size == provisionalTable.size) { "fixture table size drifted" }
        metadata.write(tableBytes)
        metadata.write(le(0)) // script references
        metadata.write(le(0)) // externals
        metadata.write(0) // userInformation: empty cstring
        repeat((dataOffset - headerSize - metadata.size()).toInt()) { metadata.write(0) }

        val metadataBytes = metadata.toByteArray()
        val fileSize = dataOffset + offset
        val out = ByteArrayOutputStream()
        out.write(be32(metadataBytes.size.toLong()))
        out.write(be32(fileSize))
        out.write(be32(17))
        out.write(be32(dataOffset))
        out.write(0)
        out.write(byteArrayOf(0, 0, 0))
        out.write(metadataBytes)
        payloads.forEach { out.write(it) }
        return out.toByteArray()
    }

    // ---- UnityFS v7 ----

    /** Builds a UnityFS v7 bundle: LZ4 block info, raw + LZ4 storage blocks. */
    fun unityFs(nodes: List<NodeSpec>): ByteArray {
        val stream = ByteArrayOutputStream()
        nodes.forEach { stream.write(it.data) }
        val streamBytes = stream.toByteArray()

        val split = streamBytes.size / 2
        val chunk1 = streamBytes.copyOfRange(0, split)
        val chunk2 = streamBytes.copyOfRange(split, streamBytes.size)
        val chunk2Compressed = lz4Compress(chunk2)
        val blocks = listOf(
            Triple(chunk1.size.toLong(), chunk1.size.toLong(), 0),
            Triple(chunk2.size.toLong(), chunk2Compressed.size.toLong(), 2)
        )

        val info = ByteArrayOutputStream()
        info.write(MessageDigest.getInstance("SHA-256").digest(streamBytes).copyOf(16))
        info.write(be32(blocks.size.toLong()))
        blocks.forEach { (uncompressed, compressed, flags) ->
            info.write(be32(uncompressed))
            info.write(be32(compressed))
            info.write(ByteBuffer.allocate(2).order(ByteOrder.BIG_ENDIAN).putShort(flags.toShort()).array())
        }
        info.write(be32(nodes.size.toLong()))
        var nodeOffset = 0L
        nodes.forEach { node ->
            info.write(be64(nodeOffset))
            info.write(be64(node.data.size.toLong()))
            info.write(be32(node.flags))
            info.write(node.path.toByteArray(Charsets.UTF_8))
            info.write(0)
            nodeOffset += node.data.size
        }
        val infoBytes = info.toByteArray()
        val compressedInfo = lz4Compress(infoBytes)

        val header = ByteArrayOutputStream()
        header.write("UnityFS".toByteArray(Charsets.US_ASCII))
        header.write(0)
        header.write(be32(7))
        header.write("5.x".toByteArray(Charsets.US_ASCII))
        header.write(0)
        header.write("2019.4.40f1".toByteArray(Charsets.US_ASCII))
        header.write(0)
        val headerSize = header.size() + 20

        val dataRegion = ByteArrayOutputStream()
        dataRegion.write(chunk1)
        dataRegion.write(chunk2Compressed)

        val alignedHeaderEnd = (headerSize + 15) / 16 * 16
        val declaredSize = alignedHeaderEnd + compressedInfo.size + dataRegion.size()

        header.write(be64(declaredSize.toLong()))
        header.write(be32(compressedInfo.size.toLong()))
        header.write(be32(infoBytes.size.toLong()))
        header.write(be32(2L))

        val out = ByteArrayOutputStream()
        out.write(header.toByteArray())
        repeat(alignedHeaderEnd - header.size()) { out.write(0) }
        out.write(compressedInfo)
        out.write(dataRegion.toByteArray())
        return out.toByteArray()
    }
}
