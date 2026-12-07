package com.omega.arabify

import java.io.File
import java.nio.ByteBuffer

/**
 * Resolves MonoBehaviour script identities without confusing equal PathIDs from
 * different SerializedFiles.
 *
 * Unity 6 (SerializedFile v22) stores a MonoScript reference index on each
 * MonoBehaviour type record. That index selects an entry in the file's
 * m_ScriptTypes table ([UnitySerializedTrailingMetadata.scriptReferences]),
 * whose fileID/pathID pair must agree with the MonoBehaviour's serialized
 * m_Script PPtr. The fileID then selects the corresponding external reference.
 *
 * Only references to the scene itself or to globalgamemanagers.assets are
 * eligible for the current Unity Mono text adapter. Unknown external files,
 * missing scripts, and malformed mappings are not guessed.
 */
internal object UnityMonoScriptReferenceResolver {
    private const val MONO_BEHAVIOUR_CLASS_ID = 114
    private const val MAX_MONO_BEHAVIOUR_BYTES = 4L * 1024L * 1024L

    /**
     * Returns a PathID-to-identity map suitable for [UnityMonoBehaviourSceneText.scanSceneText].
     * Returns null when the scene's script-reference metadata is structurally
     * inconsistent. A valid but unsupported external reference is simply omitted.
     */
    fun resolveForScene(
        sceneFile: File,
        inspection: UnitySerializedFileInspection,
        globalManagersMonoScripts: Map<Long, UnityMonoScriptIdentity>,
    ): Map<Long, UnityMonoScriptIdentity>? {
        if (!sceneFile.isFile || sceneFile.length() != inspection.header.fileSize) return null

        val objectTable = inspection.objectTable ?: return null
        val typeTable = inspection.typeTable ?: return null
        val monoBehaviourObjects = objectTable.objects.mapNotNull { info ->
            val type = UnityTextAssetReader.findTypeRecord(inspection.header, typeTable, info)
            val classId = type?.classId ?: info.classId
            if (classId == MONO_BEHAVIOUR_CLASS_ID) info to type else null
        }
        if (monoBehaviourObjects.isEmpty()) return emptyMap()

        val trailing = inspection.trailingMetadata ?: return null
        val localMonoScripts = UnityMonoBehaviourSceneText.indexMonoScriptClasses(sceneFile, inspection)
        val longPathIds = inspection.header.formatVersion >= 14
        val minimumPointerBytes = if (longPathIds) 28L else 24L
        val order = UnityMonoBehaviourSceneText.byteOrderOf(inspection.header)
        val resolved = linkedMapOf<Long, UnityMonoScriptIdentity>()
        val resolvedFileIds = mutableMapOf<Long, Int>()

        for ((info, typeRecord) in monoBehaviourObjects) {
            if (typeRecord == null) return null
            if (info.byteSize < minimumPointerBytes) return null
            if (info.byteSize > MAX_MONO_BEHAVIOUR_BYTES) continue

            val payload = UnityMonoBehaviourSceneText.readPayload(sceneFile, info) ?: continue
            if (payload.size.toLong() < minimumPointerBytes) return null
            val pointer = ByteBuffer.wrap(payload).order(order)
            val pointerFileId = pointer.getInt(16)
            val pointerPathId = if (longPathIds) pointer.getLong(20) else pointer.getInt(20).toLong()
            if (pointerFileId < 0) return null

            val scriptTypeIndex = typeRecord.scriptTypeIndex
            if (scriptTypeIndex >= 0) {
                val scriptType = trailing.scriptReferences.getOrNull(scriptTypeIndex) ?: return null
                if (scriptType.localSerializedFileIndex != pointerFileId ||
                    scriptType.localIdentifierInFile != pointerPathId
                ) {
                    return null
                }
            } else if (inspection.header.formatVersion >= 22) {
                // Modern MonoBehaviour type records must identify their script
                // through m_ScriptTypes. Falling back to a coincidental PPtr
                // PathID would make an ambiguous scene look supported.
                return null
            }

            val identity = when {
                pointerFileId == 0 -> localMonoScripts[pointerPathId]
                pointerFileId - 1 in trailing.externals.indices &&
                    isGlobalManagersAssetPath(trailing.externals[pointerFileId - 1].path) ->
                    globalManagersMonoScripts[pointerPathId]
                else -> null
            } ?: continue

            val priorFileId = resolvedFileIds.putIfAbsent(pointerPathId, pointerFileId)
            if (priorFileId != null && priorFileId != pointerFileId) {
                // The existing scanner is intentionally keyed by PathID. Do
                // not merge two files that happen to reuse the same PathID.
                return null
            }
            val priorIdentity = resolved.putIfAbsent(pointerPathId, identity)
            if (priorIdentity != null && priorIdentity != identity) return null
        }

        return resolved.toMap()
    }

    internal fun isGlobalManagersAssetPath(path: String): Boolean {
        val normalized = path.trim().replace('\\', '/')
        if (normalized.isEmpty()) return false
        val segments = normalized.split('/').filter { it.isNotEmpty() }
        if (segments.any { it == "." || it == ".." }) return false
        return segments.lastOrNull()?.equals("globalgamemanagers.assets", ignoreCase = true) == true
    }
}
