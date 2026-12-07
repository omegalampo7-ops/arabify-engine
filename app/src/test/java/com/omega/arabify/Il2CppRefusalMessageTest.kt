package com.omega.arabify

import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Il2CppRefusalMessageTest {

    private fun privateWorkingDirectory(): File {
        val ownerOnly = PosixFilePermissions.asFileAttribute(
            PosixFilePermissions.fromString("rwx------")
        )
        return Files.createTempDirectory("il2cpp-refusal-work-", ownerOnly).toFile()
    }

    private fun refusalMessage(apk: File): String {
        val workingDir = privateWorkingDirectory()
        return try {
            il2cppRefusalMessage(apk, workingDir)
        } finally {
            workingDir.deleteRecursively()
        }
    }

    private fun minimalMetadata(): ByteArray {
        val literal = "Start Game".toByteArray(Charsets.US_ASCII)
        val tableOffset = 24
        val dataOffset = tableOffset + 8
        val buffer = ByteBuffer.allocate(dataOffset + literal.size).order(ByteOrder.LITTLE_ENDIAN)
        buffer.putInt(0, Il2CppGlobalMetadata.MAGIC.toInt())
        buffer.putInt(4, 29)
        buffer.putInt(8, tableOffset)
        buffer.putInt(12, 1)
        buffer.putInt(16, dataOffset)
        buffer.putInt(20, literal.size)
        buffer.putInt(tableOffset, literal.size)
        buffer.putInt(tableOffset + 4, 0)
        System.arraycopy(literal, 0, buffer.array(), dataOffset, literal.size)
        return buffer.array()
    }

    private fun apkWithMetadata(withMetadata: Boolean): File {
        val apk = File.createTempFile("il2cpp-refusal", ".apk")
        apk.deleteOnExit()
        ZipOutputStream(apk.outputStream()).use { zip ->
            if (withMetadata) {
                zip.putNextEntry(ZipEntry("assets/bin/Data/Managed/Metadata/global-metadata.dat"))
                zip.write(minimalMetadata())
                zip.closeEntry()
            }
        }
        return apk
    }

    @Test
    fun `refusal includes the read-only literal inventory when metadata parses`() {
        val message = refusalMessage(apkWithMetadata(withMetadata = true))
        assertTrue(message.contains("1"))
        assertTrue(message.length > "هذه اللعبة تستخدم Unity IL2CPP".length)
    }

    @Test
    fun `refusal stays plain when the metadata entry is absent`() {
        val message = refusalMessage(apkWithMetadata(withMetadata = false))
        assertFalse(message.contains("جدول النصوص"))
        assertFalse(message.contains("مشهدًا"))
    }

    @Test
    fun `refusal ignores metadata when inflated bytes disagree with the ZIP directory`() {
        val apk = apkWithMetadata(withMetadata = true)
        corruptCentralDirectoryUncompressedSize(
            apk,
            "assets/bin/Data/Managed/Metadata/global-metadata.dat"
        )

        val message = refusalMessage(apk)

        assertFalse(message.contains("جدول النصوص"))
    }

    private fun realUnity6SceneBytes(): ByteArray {
        val stream = javaClass.classLoader.getResourceAsStream(
            "unity6realgame/unity6_neondrop_level1.serializedfile"
        )
        return stream!!.use { it.readBytes() }
    }

    private fun apkWithLooseScene(withMetadata: Boolean): File {
        val apk = File.createTempFile("il2cpp-refusal-scene", ".apk")
        apk.deleteOnExit()
        ZipOutputStream(apk.outputStream()).use { zip ->
            if (withMetadata) {
                zip.putNextEntry(ZipEntry("assets/bin/Data/Managed/Metadata/global-metadata.dat"))
                zip.write(minimalMetadata())
                zip.closeEntry()
            }
            zip.putNextEntry(ZipEntry("assets/bin/Data/level0"))
            zip.write(realUnity6SceneBytes())
            zip.closeEntry()
        }
        return apk
    }

    @Test
    fun `refusal inventories a real Unity 6 loose scene read-only`() {
        val message = refusalMessage(apkWithLooseScene(withMetadata = true))
        // NeonDrop level1: 85 objects, 25 MonoBehaviours, Unity 6000.4.2f1.
        assertTrue(message.contains("6000.4.2f1"))
        assertTrue(message.contains("25"))
        assertTrue(message.contains("85"))
        assertTrue(message.contains("جدول النصوص"))
    }

    @Test
    fun `refusal reports scenes even when the metadata entry is absent`() {
        val message = refusalMessage(apkWithLooseScene(withMetadata = false))
        assertFalse(message.contains("جدول النصوص"))
        assertTrue(message.contains("مشهدًا"))
    }

    private val inventoryScripts = listOf(
        UnityTestFixtures.MonoScriptSpec(100L, "Text"),
        UnityTestFixtures.MonoScriptSpec(101L, "AudioManager"),
    )
    private val inventoryBehaviours = listOf(
        UnityTestFixtures.MonoBehaviourSpec(1L, 100L, "Game Over"),
        UnityTestFixtures.MonoBehaviourSpec(2L, 101L, "MainTheme"),
        UnityTestFixtures.MonoBehaviourSpec(3L, 100L, "Quit"),
    )

    private fun apkWithSceneAndManagers(includeManagers: Boolean): File {
        val apk = File.createTempFile("il2cpp-refusal-texts", ".apk")
        apk.deleteOnExit()
        ZipOutputStream(apk.outputStream()).use { zip ->
            if (includeManagers) {
                zip.putNextEntry(ZipEntry("assets/bin/Data/globalgamemanagers.assets"))
                zip.write(UnityTestFixtures.serializedSceneV17(inventoryScripts, emptyList()))
                zip.closeEntry()
            }
            zip.putNextEntry(ZipEntry("assets/bin/Data/level1"))
            zip.write(UnityTestFixtures.serializedSceneV17(inventoryScripts, inventoryBehaviours))
            zip.closeEntry()
        }
        return apk
    }

    @Test
    fun `refusal inventory removes its private scratch directory after scanning`() {
        val workingDir = privateWorkingDirectory()
        try {
            val message = il2cppRefusalMessage(
                apkWithSceneAndManagers(includeManagers = true), workingDir
            )
            assertTrue(message.contains("نص واجهة"))
            assertTrue("IL2CPP inventory left temporary files behind", workingDir.listFiles().orEmpty().isEmpty())
        } finally {
            workingDir.deleteRecursively()
        }
    }

    @Test
    fun `refusal counts resolved UI text entries when the managers file parses`() {
        val message = refusalMessage(apkWithSceneAndManagers(includeManagers = true))
        // "Game Over" and "Quit" belong to UnityEngine.UI.Text; "MainTheme"
        // belongs to AudioManager and is not UI text.
        assertTrue(message.contains("نص واجهة"))
        assertTrue(message.contains("2"))
    }

    @Test
    fun `refusal makes no text claim when the managers file is absent`() {
        val message = refusalMessage(apkWithSceneAndManagers(includeManagers = false))
        assertTrue(message.contains("مشهدًا"))
        assertFalse(message.contains("نص واجهة"))
    }

    @Test
    fun `refusal counts resolved UI text entries inside a packed bundle`() {
        val bundle = UnityTestFixtures.unityFs(
            listOf(
                UnityTestFixtures.NodeSpec(
                    "globalgamemanagers.assets", 0,
                    UnityTestFixtures.serializedSceneV17(inventoryScripts, emptyList())
                ),
                UnityTestFixtures.NodeSpec(
                    "level1", 0,
                    UnityTestFixtures.serializedSceneV17(inventoryScripts, inventoryBehaviours)
                ),
            )
        )
        val apk = File.createTempFile("il2cpp-refusal-packed", ".apk")
        apk.deleteOnExit()
        ZipOutputStream(apk.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("assets/bin/Data/data.unity3d"))
            zip.write(bundle)
            zip.closeEntry()
        }

        val message = refusalMessage(apk)

        assertTrue(message.contains("مشهدًا"))
        assertTrue(message.contains("نص واجهة"))
        assertTrue(message.contains("2"))
    }

    @Test
    fun `refusal ignores a scene when inflated bytes disagree with the ZIP directory`() {
        val apk = apkWithLooseScene(withMetadata = false)
        corruptCentralDirectoryUncompressedSize(apk, "assets/bin/Data/level0")

        val message = refusalMessage(apk)

        assertFalse(message.contains("مشهدًا"))
    }

    private fun corruptCentralDirectoryUncompressedSize(apk: File, entryName: String) {
        val bytes = apk.readBytes()
        var offset = 0
        while (offset <= bytes.size - 46) {
            if (readUnsignedInt(bytes, offset) == 0x02014B50L) {
                val nameLength = readUnsignedShort(bytes, offset + 28)
                val extraLength = readUnsignedShort(bytes, offset + 30)
                val commentLength = readUnsignedShort(bytes, offset + 32)
                val recordEnd = offset + 46 + nameLength + extraLength + commentLength
                if (recordEnd > bytes.size) break
                val name = String(bytes, offset + 46, nameLength, Charsets.UTF_8)
                if (name == entryName) {
                    RandomAccessFile(apk, "rw").use { file ->
                        file.seek((offset + 24).toLong())
                        file.write(byteArrayOf(1, 0, 0, 0))
                    }
                    return
                }
                offset = recordEnd
            } else {
                offset++
            }
        }
        throw AssertionError("ZIP central-directory entry not found: $entryName")
    }

    private fun readUnsignedShort(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or ((bytes[offset + 1].toInt() and 0xFF) shl 8)

    private fun readUnsignedInt(bytes: ByteArray, offset: Int): Long =
        (bytes[offset].toLong() and 0xFFL) or
            ((bytes[offset + 1].toLong() and 0xFFL) shl 8) or
            ((bytes[offset + 2].toLong() and 0xFFL) shl 16) or
            ((bytes[offset + 3].toLong() and 0xFFL) shl 24)
}
