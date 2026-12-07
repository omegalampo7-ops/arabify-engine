package com.omega.arabify

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class UnityMonoScriptReferenceResolverTest {

    private fun le(value: Int) =
        ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(value).array()

    private fun leShort(value: Int) =
        ByteBuffer.allocate(2).order(ByteOrder.LITTLE_ENDIAN).putShort(value.toShort()).array()

    private fun leLong(value: Long) =
        ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(value).array()

    private fun be32(value: Long) =
        ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(value.toInt()).array()

    private fun be64(value: Long) =
        ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN).putLong(value).array()

    private fun padTo4(out: ByteArrayOutputStream, absolutePosition: Int) {
        repeat((4 - (absolutePosition % 4)) % 4) { out.write(0) }
    }

    private fun monoBehaviourPayload(
        pointerFileId: Int,
        pointerPathId: Long,
        absoluteStart: Long,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(le(0)) // m_GameObject fileID
        out.write(leLong(1)) // m_GameObject pathID
        out.write(1) // m_Enabled
        out.write(ByteArray(3))
        out.write(le(pointerFileId)) // m_Script fileID
        out.write(leLong(pointerPathId)) // m_Script pathID

        fun writeString(value: String) {
            val bytes = value.toByteArray(Charsets.UTF_8)
            out.write(le(bytes.size))
            out.write(bytes)
            padTo4(out, (absoluteStart + out.size()).toInt())
        }

        writeString("Overlay")
        writeString("Assembly::Text")
        require(out.size() <= 64)
        repeat(64 - out.size()) { out.write(0) } // m_Text begins at a stable offset
        writeString("Game Over")
        out.write(ByteArray(16))
        return out.toByteArray()
    }

    /**
     * Minimal real-layout SerializedFile v22 scene with one MonoBehaviour,
     * one m_ScriptTypes row, and one external reference.
     */
    private fun serializedSceneV22(
        scriptTypeIndex: Int = 0,
        scriptReferenceFileId: Int = 1,
        scriptReferencePathId: Long = 100L,
        pointerFileId: Int = 1,
        pointerPathId: Long = 100L,
        externalPath: String = "globalgamemanagers.assets",
    ): ByteArray {
        val headerSize = 48
        val prefix = ByteArrayOutputStream().apply {
            write("6000.4.2f1".toByteArray(Charsets.US_ASCII))
            write(0)
            write(le(13)) // target platform
            write(0) // TypeTree disabled
            write(le(1)) // one SerializedType
            write(le(114)) // MonoBehaviour
            write(0) // isStrippedType
            write(leShort(scriptTypeIndex))
            write(ByteArray(16)) // scriptID
            write(ByteArray(16)) // oldTypeHash; no inline TypeTree or dependencies
        }.toByteArray()

        val provisionalPayload = monoBehaviourPayload(pointerFileId, pointerPathId, 0L)
        val objectTable = ByteArrayOutputStream().apply {
            write(le(1)) // object count
            padTo4(this, headerSize + prefix.size + size())
            write(leLong(7L)) // object PathID
            write(leLong(0L)) // byteStart
            write(le(provisionalPayload.size))
            write(le(0)) // typeId
        }.toByteArray()

        val trailing = ByteArrayOutputStream().apply {
            write(le(1)) // m_ScriptTypes count
            write(le(scriptReferenceFileId))
            padTo4(this, headerSize + prefix.size + objectTable.size + size())
            write(leLong(scriptReferencePathId))

            write(le(1)) // external references count
            write(0) // temporary empty string
            write(ByteArray(16)) // GUID
            write(le(0)) // external reference type
            write(externalPath.toByteArray(Charsets.UTF_8))
            write(0)
            write(le(0)) // v20+ reference type count
            write(0) // userInformation: empty string
        }.toByteArray()

        val rawDataOffset = headerSize + prefix.size + objectTable.size + trailing.size
        val dataOffset = (rawDataOffset + 3) / 4 * 4
        val payload = monoBehaviourPayload(pointerFileId, pointerPathId, dataOffset.toLong())
        require(payload.size == provisionalPayload.size)

        val metadata = ByteArrayOutputStream().apply {
            write(prefix)
            write(objectTable)
            write(trailing)
            repeat(dataOffset - headerSize - size()) { write(0) }
        }.toByteArray()
        val fileSize = dataOffset.toLong() + payload.size

        return ByteArrayOutputStream().apply {
            write(be32(0))
            write(be32(0))
            write(be32(22))
            write(be32(0))
            write(0) // little-endian marker
            write(byteArrayOf(0, 0, 0))
            write(be32(metadata.size.toLong()))
            write(be64(fileSize))
            write(be64(dataOffset.toLong()))
            write(be64(0))
            write(metadata)
            write(payload)
        }.toByteArray()
    }

    private fun inspect(file: File): UnitySerializedFileInspection {
        val result = file.inputStream().use {
            UnitySerializedFileInspector.inspect(it, file.length())
        }
        assertNotNull("SerializedFile fixture must parse", result)
        return result!!
    }

    private fun managerScripts(pathId: Long = 100L): Pair<File, Map<Long, UnityMonoScriptIdentity>> {
        val file = File.createTempFile("arabify-ggm-script-", ".assets")
        file.writeBytes(
            UnityTestFixtures.serializedSceneV17(
                scripts = listOf(UnityTestFixtures.MonoScriptSpec(pathId, "Text")),
                behaviours = emptyList(),
            )
        )
        val inspection = inspect(file)
        val index = UnityMonoBehaviourSceneText.indexMonoScriptClasses(file, inspection)
        return file to index
    }

    @Test
    fun unity6ScriptTypeIndexResolvesExternalGlobalManagersMonoScript() {
        val (managerFile, managerIndex) = managerScripts()
        val sceneFile = File.createTempFile("arabify-unity6-scene-", ".assets")
        try {
            sceneFile.writeBytes(serializedSceneV22())
            val inspection = inspect(sceneFile)
            assertEquals(22, inspection.header.formatVersion)
            assertEquals(1, inspection.trailingMetadata!!.scriptReferences.size)

            val resolved = UnityMonoScriptReferenceResolver.resolveForScene(
                sceneFile, inspection, managerIndex
            )
            assertNotNull(resolved)
            assertEquals(managerIndex, resolved)
            assertEquals(
                listOf("Game Over"),
                UnityMonoBehaviourSceneText.scanSceneText(sceneFile, inspection, resolved!!).map { it.value },
            )
        } finally {
            sceneFile.delete()
            managerFile.delete()
        }
    }

    @Test
    fun rejectsUnity6WhenScriptTypeTableDisagreesWithMonoBehaviourPointer() {
        val (managerFile, managerIndex) = managerScripts()
        val sceneFile = File.createTempFile("arabify-unity6-mismatch-", ".assets")
        try {
            sceneFile.writeBytes(
                serializedSceneV22(
                    scriptReferencePathId = 100L,
                    pointerPathId = 101L,
                )
            )
            val inspection = inspect(sceneFile)
            assertNull(
                UnityMonoScriptReferenceResolver.resolveForScene(
                    sceneFile, inspection, managerIndex
                )
            )
        } finally {
            sceneFile.delete()
            managerFile.delete()
        }
    }

    @Test
    fun rejectsUnity6WhenScriptTypeIndexIsOutsideTheReferenceTable() {
        val (managerFile, managerIndex) = managerScripts()
        val sceneFile = File.createTempFile("arabify-unity6-index-", ".assets")
        try {
            sceneFile.writeBytes(serializedSceneV22(scriptTypeIndex = 1))
            val inspection = inspect(sceneFile)
            assertNull(
                UnityMonoScriptReferenceResolver.resolveForScene(
                    sceneFile, inspection, managerIndex
                )
            )
        } finally {
            sceneFile.delete()
            managerFile.delete()
        }
    }

    @Test
    fun doesNotBorrowGlobalManagersPathIdForAPathTraversalExternalReference() {
        val (managerFile, managerIndex) = managerScripts()
        val sceneFile = File.createTempFile("arabify-unity6-traversal-", ".assets")
        try {
            sceneFile.writeBytes(serializedSceneV22(externalPath = "../globalgamemanagers.assets"))
            val inspection = inspect(sceneFile)
            val resolved = UnityMonoScriptReferenceResolver.resolveForScene(
                sceneFile, inspection, managerIndex
            )
            assertNotNull(resolved)
            assertEquals(emptyMap<Long, UnityMonoScriptIdentity>(), resolved)
            assertEquals(
                emptyList<String>(),
                UnityMonoBehaviourSceneText.scanSceneText(sceneFile, inspection, resolved!!).map { it.value },
            )
        } finally {
            sceneFile.delete()
            managerFile.delete()
        }
    }

    @Test
    fun localFileIdUsesTheSceneMonoScriptRatherThanTheManagerPathId() {
        val sceneFile = File.createTempFile("arabify-local-script-", ".assets")
        try {
            sceneFile.writeBytes(
                UnityTestFixtures.serializedSceneV17(
                    scripts = listOf(
                        UnityTestFixtures.MonoScriptSpec(100L, "Text"),
                    ),
                    behaviours = listOf(
                        UnityTestFixtures.MonoBehaviourSpec(7L, 100L, "Local text"),
                    ),
                )
            )
            val inspection = inspect(sceneFile)
            val managerLookalike = mapOf(
                100L to UnityMonoScriptIdentity(
                    "AudioManager", "AudioManager", "Game", "Assembly-CSharp.dll"
                )
            )
            val resolved = UnityMonoScriptReferenceResolver.resolveForScene(
                sceneFile, inspection, managerLookalike
            )
            assertNotNull(resolved)
            assertEquals(
                UnityMonoScriptIdentity("Text", "Text", "UnityEngine.UI", "UnityEngine.UI.dll"),
                resolved!![100L],
            )
            assertEquals(
                listOf("Local text"),
                UnityMonoBehaviourSceneText.scanSceneText(sceneFile, inspection, resolved).map { it.value },
            )
        } finally {
            sceneFile.delete()
        }
    }
}
