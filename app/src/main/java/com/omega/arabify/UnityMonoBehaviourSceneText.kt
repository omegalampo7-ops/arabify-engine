package com.omega.arabify

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Read-side inventory of user-visible UI text inside raw SerializedFile scene
 * assets (level0, level1, ...). Release MonoBehaviour objects do not carry an
 * embedded TypeTree, so their m_Script pointer is resolved through the file's
 * externals table to a MonoScript in globalgamemanagers.assets (classId 115).
 *
 * A MonoScript's first string is m_Name, NOT its C# class identity. We parse
 * the complete bounded MonoScript TypeTree schema and read m_ClassName,
 * m_Namespace and m_AssemblyName; only exact known Unity UI/TMP identities are
 * eligible. Missing TypeTrees, unknown schemas and lookalike user classes stay
 * read-only. Within an admitted component, only one unambiguous user-facing
 * string is considered; neighbouring strings such as Button state triggers
 * ("Normal"), input axes ("Horizontal") or audio names are never translated.
 *
 * Split scenes (level0.split0..N) are a single logical SerializedFile and
 * must be concatenated in order before inspection (see [assembleSplitFile]).
 */
internal data class UnityMonoScriptIdentity(
    val name: String,
    val className: String,
    val namespace: String,
    val assemblyName: String,
)

internal object UnityMonoBehaviourSceneText {

    /**
     * Exact MonoScript identities eligible for scene-text localization.
     * Class-name-only matching is unsafe: a game can define its own class
     * named Text or TextMeshProUGUI in Assembly-CSharp.
     * Assembly names are stored WITHOUT the .dll suffix Unity appends in
     * real serialized files (see [normalizeAssemblyName]).
     */
    private val UI_TEXT_SCRIPT_IDENTITIES = mapOf(
        Triple("Text", "UnityEngine.UI", "UnityEngine.UI") to "Text",
        Triple("TextMeshProUGUI", "TMPro", "Unity.TextMeshPro") to "TextMeshProUGUI",
        Triple("TextMeshPro", "TMPro", "Unity.TextMeshPro") to "TextMeshPro",
    )

    /**
     * Real MonoScript m_AssemblyName values carry the file extension
     * ("UnityEngine.UI.dll", "Assembly-CSharp.dll"); identity matching
     * compares the bare module name.
     */
    internal fun normalizeAssemblyName(assemblyName: String): String =
        if (assemblyName.endsWith(".dll", ignoreCase = true)) {
            assemblyName.dropLast(4)
        } else {
            assemblyName
        }

    /** TMP classes parse rich-text markup ("<b>..</b>") at render time. */
    private val TMP_TEXT_SCRIPT_CLASSES = setOf("TextMeshProUGUI", "TextMeshPro")

    private const val MONO_BEHAVIOUR_CLASS_ID = 114
    private const val MONO_SCRIPT_CLASS_ID = 115
    private const val MAX_OBJECT_PAYLOAD_BYTES = 4L * 1024L * 1024L
    private const val MAX_CANDIDATE_STRING_BYTES = 64 * 1024
    private const val MAX_MONO_SCRIPT_STRING_BYTES = 1024
    private const val ALIGN_BYTES_FLAG = 0x4000

    data class SceneTextEntry(
        val pathId: Long,
        val byteStart: Long,
        val byteSize: Long,
        val absoluteDataOffset: Long,
        val scriptClass: String,
        /** Offset of the m_Text length prefix inside the object payload. */
        val textFieldOffset: Int,
        val value: String,
    )

    /**
     * Concatenates `base.split0..splitN` (in numeric order) into [target].
     * Returns false when no split parts exist for [base].
     */
    fun assembleSplitFile(parts: List<File>, target: File): Boolean {
        if (parts.isEmpty()) return false
        val indexed = parts.map { p -> p to (p.name.substringAfterLast(".split").toIntOrNull() ?: return false) }
        val ordered = indexed.sortedBy { it.second }.map { it.first }
        target.outputStream().use { out -> ordered.forEach { it.inputStream().use { p -> p.copyTo(out) } } }
        return true
    }

    /**
     * Indexes MonoScript pathIds to their complete serialized identities.
     * Objects without the exact supported MonoScript TypeTree are omitted.
     */
    fun indexMonoScriptClasses(
        managersAssets: File,
        inspection: UnitySerializedFileInspection,
    ): Map<Long, UnityMonoScriptIdentity> {
        val table = inspection.objectTable ?: return emptyMap()
        val types = inspection.typeTable ?: return emptyMap()
        val order = byteOrderOf(inspection.header)
        val index = mutableMapOf<Long, UnityMonoScriptIdentity>()
        table.objects.forEach { info ->
            val typeRecord = UnityTextAssetReader.findTypeRecord(inspection.header, types, info)
                ?: return@forEach
            if (typeRecord.classId != MONO_SCRIPT_CLASS_ID ||
                info.byteSize !in 8..MAX_OBJECT_PAYLOAD_BYTES
            ) return@forEach
            val payload = readPayload(managersAssets, info) ?: return@forEach
            // Release SerializedFiles ship without embedded TypeTrees
            // (enableTypeTree=0, e.g. Unity 2019.3 Car Runner). The
            // MonoScript field layout is stable since Unity 5.x, so the
            // same identity is parsed by layout when no TypeTree exists;
            // when one is present it is validated first.
            val tree = typeRecord.typeTree
            val identity = if (tree != null) {
                parseMonoScriptIdentity(payload, tree, order, info.absoluteDataOffset)
            } else {
                parseMonoScriptIdentityByLayout(payload, order, info.absoluteDataOffset)
            } ?: return@forEach
            index[info.pathId] = identity
        }
        return index
    }

    /**
     * Lists the UI text entries of one parsed scene file. [monoScriptClasses]
     * maps MonoScript pathIds in referenced manager/shared files to complete
     * identities (see [indexMonoScriptClasses]). Objects whose script cannot
     * be resolved or whose exact identity is not allowlisted are skipped.
     */
    fun scanSceneText(
        sceneFile: File,
        inspection: UnitySerializedFileInspection,
        monoScriptClasses: Map<Long, UnityMonoScriptIdentity>,
    ): List<SceneTextEntry> {
        val table = inspection.objectTable ?: return emptyList()
        val types = inspection.typeTable ?: return emptyList()
        val externals = inspection.trailingMetadata?.externals ?: emptyList()
        val longIds = inspection.header.formatVersion >= 14
        val order = byteOrderOf(inspection.header)
        val entries = mutableListOf<SceneTextEntry>()
        table.objects.forEach { info ->
            val classId = UnityTextAssetReader.findTypeRecord(inspection.header, types, info)?.classId
                ?: info.classId ?: return@forEach
            if (classId != MONO_BEHAVIOUR_CLASS_ID || info.byteSize !in 24..MAX_OBJECT_PAYLOAD_BYTES) return@forEach
            val payload = readPayload(sceneFile, info) ?: return@forEach
            val buffer = ByteBuffer.wrap(payload).order(order)
            // MonoBehaviour base layout: m_GameObject PPtr (12B), m_Enabled u8 (+3 align), m_Script PPtr.
            val scriptFileId = buffer.getInt(16)
            val scriptPathId = if (longIds) buffer.getLong(20) else buffer.getInt(20).toLong()
            val inScope = when {
                scriptFileId == 0 -> monoScriptClasses.containsKey(scriptPathId)
                scriptFileId - 1 in externals.indices ->
                    externals[scriptFileId - 1].path.contains("globalgamemanagers.assets") &&
                        monoScriptClasses.containsKey(scriptPathId)
                else -> false
            }
            if (!inScope) return@forEach
            val identity = monoScriptClasses[scriptPathId] ?: return@forEach
            val scriptClass = UI_TEXT_SCRIPT_IDENTITIES[
                Triple(identity.className, identity.namespace, normalizeAssemblyName(identity.assemblyName))
            ] ?: return@forEach
            // MonoBehaviour serializes two base strings before script fields:
            // m_Name, then m_EditorClassIdentifier (Unity 2018.3+). They are
            // object metadata, never user-facing text. Skip them by their
            // length-prefixed layout before looking for the component text.
            val unityVersion = inspection.metadataPrefix?.unityVersion ?: return@forEach
            val scriptPointerSize = if (longIds) 12 else 8
            val afterName = skipLengthPrefixedString(
                payload, 16 + scriptPointerSize, order, info.absoluteDataOffset
            ) ?: return@forEach
            val afterEditorClassIdentifier = if (hasEditorClassIdentifier(unityVersion)) {
                skipLengthPrefixedString(payload, afterName, order, info.absoluteDataOffset)
                    ?: return@forEach
            } else afterName

            val candidates = scanLengthPrefixedStrings(
                payload, order, minLength = 1, startOffset = afterEditorClassIdentifier
            ).filter { it.second.isNotEmpty() }
            // More than one candidate means the object has additional serialized
            // strings (for example event callbacks). Its m_Text field is ambiguous,
            // so preserve it rather than rewriting the wrong string.
            if (candidates.size != 1) return@forEach
            val textField = candidates.single()
            // TMP components interpret "<...>" as rich-text markup. Rewriting a
            // tagged string without tag-aware translation could mangle the
            // markup, so skip those entries honestly instead. Legacy UI.Text
            // renders "<" literally, so no gate applies there.
            if (scriptClass in TMP_TEXT_SCRIPT_CLASSES && textField.second.contains('<')) return@forEach
            entries += SceneTextEntry(
                pathId = info.pathId,
                byteStart = info.byteStart,
                byteSize = info.byteSize,
                absoluteDataOffset = info.absoluteDataOffset,
                scriptClass = scriptClass,
                textFieldOffset = textField.first,
                value = textField.second,
            )
        }
        return entries
    }

    /**
     * Accept only the complete MonoScript TypeTree emitted for the supported
     * Unity Mono layout:
     * m_Name, m_ExecutionOrder, m_PropertiesHash, m_ClassName, m_Namespace,
     * m_AssemblyName. Unknown/new layouts are deliberately not guessed.
     */
    private fun matchesMonoScriptTypeTree(tree: UnityTypeTree): Boolean {
        val nodes = tree.nodes
        if (tree.unresolvedCommonStringReferences != 0 ||
            nodes.firstOrNull()?.let { it.level == 0 && it.typeName == "MonoScript" } != true
        ) return false

        var index = 1
        fun readStringField(name: String): Boolean {
            val field = nodes.getOrNull(index++) ?: return false
            val array = nodes.getOrNull(index++) ?: return false
            val size = nodes.getOrNull(index++) ?: return false
            val data = nodes.getOrNull(index++) ?: return false
            return field.level == 1 && field.typeName == "string" &&
                field.fieldName == name && field.byteSize == -1 &&
                array.level == 2 && array.typeName == "Array" &&
                array.fieldName == "Array" && array.byteSize == -1 &&
                array.typeFlags == 1 && (array.metaFlags and ALIGN_BYTES_FLAG) != 0 &&
                size.level == 3 && size.typeName == "int" &&
                size.fieldName == "size" && size.byteSize == 4 &&
                data.level == 3 && data.typeName == "char" &&
                data.fieldName == "data" && data.byteSize == 1 &&
                nodes.getOrNull(index)?.level?.let { it > 1 } != true
        }

        fun readScalarField(typeName: String, fieldName: String, byteSize: Int): Boolean {
            val field = nodes.getOrNull(index++) ?: return false
            return field.level == 1 && field.typeName == typeName &&
                field.fieldName == fieldName && field.byteSize == byteSize &&
                nodes.getOrNull(index)?.level?.let { it > 1 } != true
        }

        return readStringField("m_Name") &&
            readScalarField("int", "m_ExecutionOrder", 4) &&
            readScalarField("Hash128", "m_PropertiesHash", 16) &&
            readStringField("m_ClassName") &&
            readStringField("m_Namespace") &&
            readStringField("m_AssemblyName") &&
            index == nodes.size
    }

    private fun parseMonoScriptIdentity(
        payload: ByteArray,
        tree: UnityTypeTree,
        order: ByteOrder,
        absoluteDataOffset: Long,
    ): UnityMonoScriptIdentity? {
        if (!matchesMonoScriptTypeTree(tree)) return null
        return parseMonoScriptIdentityByLayout(payload, order, absoluteDataOffset)
    }

    /**
     * Walks the stable MonoScript layout (m_Name, m_ExecutionOrder,
     * m_PropertiesHash, m_ClassName, m_Namespace, m_AssemblyName) without
     * requiring an embedded TypeTree; any structural doubt returns null.
     */
    private fun parseMonoScriptIdentityByLayout(
        payload: ByteArray,
        order: ByteOrder,
        absoluteDataOffset: Long,
    ): UnityMonoScriptIdentity? {
        var offset = 0

        fun readString(): String? {
            val parsed = readAlignedMonoScriptString(
                payload, offset, order, absoluteDataOffset
            ) ?: return null
            offset = parsed.second
            return parsed.first
        }

        val name = readString() ?: return null
        // m_ExecutionOrder (int32) followed by m_PropertiesHash (16 bytes).
        if (offset > payload.size - 20) return null
        offset += 20
        val className = readString() ?: return null
        val namespace = readString() ?: return null
        val assemblyName = readString() ?: return null

        // The supported TypeTree has no fields after m_AssemblyName. Permit
        // only the small zero tail some writers leave for object alignment.
        val trailingBytes = payload.size - offset
        if (trailingBytes !in 0..3 ||
            (offset until payload.size).any { payload[it] != 0.toByte() }
        ) return null
        if (name.isBlank() || className.isBlank() || assemblyName.isBlank()) return null

        return UnityMonoScriptIdentity(name, className, namespace, assemblyName)
    }

    /** Reads one strict UTF-8 SerializedFile string and its TypeTree-required 4-byte alignment. */
    private fun readAlignedMonoScriptString(
        payload: ByteArray,
        offset: Int,
        order: ByteOrder,
        absoluteDataOffset: Long,
    ): Pair<String, Int>? {
        if (offset < 0 || offset > payload.size - 4) return null
        val length = ByteBuffer.wrap(payload, offset, 4).order(order).int
        if (length !in 0..MAX_MONO_SCRIPT_STRING_BYTES) return null
        val dataStart = offset + 4
        val dataEnd = dataStart.toLong() + length.toLong()
        if (dataEnd > payload.size.toLong()) return null
        val value = try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(payload, dataStart, length))
                .toString()
        } catch (_: Exception) {
            return null
        }
        if (value.any { Character.isISOControl(it) }) return null

        val absoluteEnd = try {
            Math.addExact(absoluteDataOffset, dataEnd)
        } catch (_: ArithmeticException) {
            return null
        }
        val alignedAbsolute = try {
            (Math.addExact(absoluteEnd, 3L) / 4L) * 4L
        } catch (_: ArithmeticException) {
            return null
        }
        val nextOffset = alignedAbsolute - absoluteDataOffset
        if (nextOffset < dataEnd || nextOffset > payload.size.toLong()) return null
        return value to nextOffset.toInt()
    }

    /**
     * Scans a MonoBehaviour payload for length-prefixed UTF-8 strings
     * (int32 byte length, bytes, 4-byte alignment). Conservative: printable
     * ASCII with at least one letter only; positions advance past accepted
     * strings, one dword otherwise.
     */
    internal fun scanLengthPrefixedStrings(
        payload: ByteArray,
        order: ByteOrder,
        minLength: Int,
        startOffset: Int = 0,
    ): List<Pair<Int, String>> {
        val out = mutableListOf<Pair<Int, String>>()
        if (startOffset !in 0..payload.size) return out
        var pos = startOffset
        while (pos + 4 <= payload.size) {
            val len = ByteBuffer.wrap(payload, pos, 4).order(order).int
            if (len in minLength..MAX_CANDIDATE_STRING_BYTES && pos + 4 + len <= payload.size) {
                val bytes = payload.copyOfRange(pos + 4, pos + 4 + len)
                if (len == 0) {
                    out.add(pos to "")
                    pos += 4
                    continue
                }
                if (bytes.all { it in 0x20.toByte()..0x7E.toByte() } &&
                    bytes.any { it in 'A'.code.toByte()..'z'.code.toByte() }
                ) {
                    out.add(pos to String(bytes, Charsets.UTF_8))
                    pos += 4 + len
                    continue
                }
            }
            pos += 4
        }
        return out
    }

    /** Skips one validated UTF-8 SerializedFile string and its absolute 4-byte alignment. */
    internal fun skipLengthPrefixedString(
        payload: ByteArray,
        offset: Int,
        order: ByteOrder,
        absoluteDataOffset: Long,
    ): Int? {
        if (offset < 0 || offset > payload.size - 4) return null
        val length = ByteBuffer.wrap(payload, offset, 4).order(order).int
        if (length !in 0..MAX_CANDIDATE_STRING_BYTES) return null
        val end = offset.toLong() + 4L + length.toLong()
        if (end > payload.size.toLong()) return null
        try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(payload, offset + 4, length))
        } catch (_: Exception) {
            return null
        }
        val absoluteEnd = try {
            Math.addExact(absoluteDataOffset, end)
        } catch (_: ArithmeticException) {
            return null
        }
        val alignedAbsolute = try {
            (Math.addExact(absoluteEnd, 3L) / 4L) * 4L
        } catch (_: ArithmeticException) {
            return null
        }
        val nextOffset = alignedAbsolute - absoluteDataOffset
        if (nextOffset !in 0L..payload.size.toLong()) return null
        return nextOffset.toInt()
    }

    internal fun hasEditorClassIdentifier(unityVersion: String): Boolean {
        val match = Regex("^(\\d+)\\.(\\d+)").find(unityVersion) ?: return false
        val major = match.groupValues[1].toIntOrNull() ?: return false
        val minor = match.groupValues[2].toIntOrNull() ?: return false
        return major > 2018 || (major == 2018 && minor >= 3)
    }

    internal fun readPayload(file: File, info: UnitySerializedObjectInfo): ByteArray? {
        if (info.byteSize !in 1..MAX_OBJECT_PAYLOAD_BYTES) return null
        // Catch Exception only: an OutOfMemoryError while sizing this buffer
        // must surface as the real cause, never read back as "no payload".
        return try {
            val data = ByteArray(info.byteSize.toInt())
            RandomAccessFile(file, "r").use { source ->
                source.seek(info.absoluteDataOffset)
                source.readFully(data)
            }
            data
        } catch (failure: Exception) {
            null
        }
    }

    internal fun byteOrderOf(header: UnitySerializedHeader): ByteOrder = when (header.endian) {
        "little" -> ByteOrder.LITTLE_ENDIAN
        else -> ByteOrder.BIG_ENDIAN
    }
}
