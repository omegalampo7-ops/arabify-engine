package com.omega.arabify

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UnitySceneTextApkLocalizerTest {

    private val scripts = listOf(
        UnityTestFixtures.MonoScriptSpec(100L, "Text"),
        UnityTestFixtures.MonoScriptSpec(101L, "AudioManager"),
    )
    private val behaviours = listOf(
        UnityTestFixtures.MonoBehaviourSpec(1L, 100L, "Game Over"),
        UnityTestFixtures.MonoBehaviourSpec(2L, 101L, "MainTheme"),
        UnityTestFixtures.MonoBehaviourSpec(3L, 100L, "Quit"),
    )

    private fun buildApk(
        dir: File,
        sceneEntries: Map<String, ByteArray>,
        includeManagers: Boolean = true,
    ): File {
        val apk = File(dir, "game.apk")
        ZipOutputStream(apk.outputStream().buffered()).use { out ->
            fun put(name: String, bytes: ByteArray) {
                out.putNextEntry(ZipEntry(name))
                out.write(bytes)
                out.closeEntry()
            }
            if (includeManagers) {
                put(
                    "assets/bin/Data/globalgamemanagers.assets",
                    UnityTestFixtures.serializedSceneV17(scripts, emptyList()),
                )
            }
            sceneEntries.forEach { (name, bytes) -> put(name, bytes) }
            put("assets/bin/Data/Managed/Assembly-CSharp.dll", byteArrayOf(1, 2, 3, 4))
        }
        return apk
    }

    private fun sceneBytes(): ByteArray = UnityTestFixtures.serializedSceneV17(scripts, behaviours)

    private fun readTextAt(sceneFile: File, pathId: Long, offset: Int): String {
        val inspection = sceneFile.inputStream().use {
            UnitySerializedFileInspector.inspect(it, sceneFile.length())
        }!!
        val info = inspection.objectTable!!.objects.single { it.pathId == pathId }
        java.io.RandomAccessFile(sceneFile, "r").use { source ->
            source.seek(info.absoluteDataOffset + offset)
            val lengthBytes = ByteArray(4)
            source.readFully(lengthBytes)
            val length = ByteBuffer.wrap(lengthBytes).order(ByteOrder.LITTLE_ENDIAN).int
            val bytes = ByteArray(length)
            source.readFully(bytes)
            return String(bytes, Charsets.UTF_8)
        }
    }

    private fun extractEntry(apk: File, name: String, dir: File): File {
        dir.mkdirs()
        val out = File(dir, name.substringAfterLast('/'))
        ZipFile(apk).use { zip ->
            zip.getInputStream(zip.getEntry(name)).use { input ->
                out.outputStream().use { input.copyTo(it) }
            }
        }
        return out
    }

    private val translate: suspend (String) -> String = { value ->
        when (value) {
            "Game Over" -> "انتهت اللعبة"
            "Quit" -> "خروج"
            else -> value
        }
    }

    @Test fun localizesScenesPackedInsideDataUnity3d() {
        val dir = createTempDir("arabify-scene-stage")
        val managersBytes = UnityTestFixtures.serializedSceneV17(scripts, emptyList())
        val bundleBytes = UnityTestFixtures.unityFs(
            listOf(
                UnityTestFixtures.NodeSpec("globalgamemanagers.assets", 0, managersBytes),
                UnityTestFixtures.NodeSpec("level1", 0, sceneBytes()),
            )
        )
        val apk = buildApk(
            dir,
            mapOf("assets/bin/Data/data.unity3d" to bundleBytes),
            includeManagers = false,
        )
        val output = File(dir, "out.apk")

        val report = runBlocking {
            UnitySceneTextApkLocalizer.tryLocalizeScenesInApk(apk, output, File(dir, "work"), translate)
        }

        assertNotNull(report)
        assertEquals(1, report!!.scenesProcessed)
        assertEquals(2, report.entriesTranslated)
        assertEquals(setOf("assets/bin/Data/data.unity3d"), report.rewrittenEntries)

        // The rebuilt bundle decodes: the patched scene carries the shaped
        // Arabic, and the managers member stayed byte-identical.
        val outBundle = extractEntry(output, "assets/bin/Data/data.unity3d", File(dir, "out"))
        val stream = java.io.ByteArrayOutputStream()
        val decoded = UnityFsBundleDecoder.decode(outBundle, stream)
        assertNotNull(decoded)
        val blob = stream.toByteArray()
        val nodes = decoded!!.blockInfo.nodes.associateBy { it.path }
        val sceneNode = nodes.getValue("level1")
        val patchedScene = File(dir, "patched-scene")
        patchedScene.writeBytes(
            blob.copyOfRange(sceneNode.offset.toInt(), (sceneNode.offset + sceneNode.size).toInt())
        )
        val arabicGameOver = ArabicShaper.toVisual("انتهت اللعبة")
        assertEquals(arabicGameOver, readTextAt(patchedScene, 1L, textFieldOffsetOf(1L)))
        val managersNode = nodes.getValue("globalgamemanagers.assets")
        assertArrayEquals(
            managersBytes,
            blob.copyOfRange(managersNode.offset.toInt(), (managersNode.offset + managersNode.size).toInt())
        )
        dir.deleteRecursively()
    }

    private fun textFieldOffsetOf(pathId: Long): Int {
        val sceneFile = File.createTempFile("arabify-scene-offset", ".assets")
        try {
            sceneFile.writeBytes(sceneBytes())
            val inspection = sceneFile.inputStream().use {
                UnitySerializedFileInspector.inspect(it, sceneFile.length())
            }!!
            val resolved = UnityMonoScriptReferenceResolver.resolveForScene(
                sceneFile, inspection,
                run {
                    val managersFile = File.createTempFile("arabify-gga-offset", ".assets")
                    try {
                        managersFile.writeBytes(UnityTestFixtures.serializedSceneV17(scripts, emptyList()))
                        val managersInspection = managersFile.inputStream().use {
                            UnitySerializedFileInspector.inspect(it, managersFile.length())
                        }!!
                        UnityMonoBehaviourSceneText.indexMonoScriptClasses(managersFile, managersInspection)
                    } finally {
                        managersFile.delete()
                    }
                }
            )!!
            val entries = UnityMonoBehaviourSceneText.scanSceneText(sceneFile, inspection, resolved)
            return entries.single { it.pathId == pathId }.textFieldOffset
        } finally {
            sceneFile.delete()
        }
    }

    @Test fun packedBundleWithoutManagersSkipsTheStage() {
        val dir = createTempDir("arabify-scene-stage")
        val bundleBytes = UnityTestFixtures.unityFs(
            listOf(UnityTestFixtures.NodeSpec("level1", 0, sceneBytes()))
        )
        val apk = buildApk(
            dir,
            mapOf("assets/bin/Data/data.unity3d" to bundleBytes),
            includeManagers = false,
        )
        val output = File(dir, "out.apk")

        val report = runBlocking {
            UnitySceneTextApkLocalizer.tryLocalizeScenesInApk(apk, output, File(dir, "work"), translate)
        }

        assertNull(report)
        dir.deleteRecursively()
    }

    @Test fun refusesToOverwriteTheOriginalApkEvenWhenItContainsTranslatableScenes() {
        val dir = createTempDir("arabify-scene-stage")
        val apk = buildApk(dir, mapOf("assets/bin/Data/level1" to sceneBytes()))
        val originalBytes = apk.readBytes()

        try {
            runBlocking {
                UnitySceneTextApkLocalizer.tryLocalizeScenesInApk(apk, apk, File(dir, "work"), translate)
            }
            throw AssertionError("The localizer must refuse to overwrite its source APK")
        } catch (_: IllegalArgumentException) {
            // Expected: canonical source and destination paths are identical.
        }

        assertArrayEquals(originalBytes, apk.readBytes())
        dir.deleteRecursively()
    }

    @Test fun boundedAssemblyRejectsOversizedCombinedSplitBeforeWriting() {
        val dir = createTempDir("arabify-scene-stage")
        val first = ByteArray(300) { 1 }
        val second = ByteArray(300) { 2 }
        val apk = buildApk(
            dir,
            mapOf(
                "assets/bin/Data/level1.split0" to first,
                "assets/bin/Data/level1.split1" to second,
            ),
        )
        val target = File(dir, "assembled-scene")

        try {
            ZipFile(apk).use { zip ->
                try {
                    UnitySceneTextApkLocalizer.assembleEntryBounded(
                        zip,
                        listOf("assets/bin/Data/level1.split0", "assets/bin/Data/level1.split1"),
                        target,
                        512L,
                    )
                    throw AssertionError("Combined scene size must be rejected above the configured limit")
                } catch (_: IllegalArgumentException) {
                    // Expected: the declared split sizes already exceed the budget.
                }
            }
            assertFalse("An over-budget scene must not leave a partial file", target.exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun translatesUiTextInSceneAndSkipsNonUiScripts() {
        val dir = createTempDir("arabify-scene-stage")
        val apk = buildApk(dir, mapOf("assets/bin/Data/level1" to sceneBytes()))
        val output = File(dir, "out.apk")
        val report = runBlocking {
            UnitySceneTextApkLocalizer.tryLocalizeScenesInApk(apk, output, File(dir, "work"), translate)
        }
        assertNotNull(report)
        assertEquals(1, report!!.scenesProcessed)
        assertEquals(2, report.entriesTranslated)
        assertEquals(setOf("assets/bin/Data/level1"), report.rewrittenEntries)

        val scene = extractEntry(output, "assets/bin/Data/level1", dir)
        assertEquals(ArabicShaper.toVisual("انتهت اللعبة"), readTextAt(scene, 1L, 64))
        assertEquals(ArabicShaper.toVisual("خروج"), readTextAt(scene, 3L, 64))
        // The AudioManager behaviour keeps its original payload: the writer
        // byte-compares every non-target object on every patch.
        val original = extractEntry(apk, "assets/bin/Data/level1", File(dir, "orig"))
        val originalInspection = original.inputStream().use {
            UnitySerializedFileInspector.inspect(it, original.length())
        }!!
        val originalInfo = originalInspection.objectTable!!.objects.single { it.pathId == 2L }
        val patchedInspection = scene.inputStream().use {
            UnitySerializedFileInspector.inspect(it, scene.length())
        }!!
        val patchedInfo = patchedInspection.objectTable!!.objects.single { it.pathId == 2L }
        assertEquals(originalInfo.byteSize, patchedInfo.byteSize)
        // gga and the DLL are untouched entries.
        ZipFile(output).use { zip ->
            assertEquals(4, zip.getEntry("assets/bin/Data/Managed/Assembly-CSharp.dll").size)
        }
        dir.deleteRecursively()
    }

    @Test fun returnsNullWhenNoScenesExist() {
        val dir = createTempDir("arabify-scene-stage")
        val apk = buildApk(dir, emptyMap())
        val output = File(dir, "out.apk")
        val report = runBlocking {
            UnitySceneTextApkLocalizer.tryLocalizeScenesInApk(apk, output, File(dir, "work"), translate)
        }
        assertNull(report)
        assertEquals(0L, output.length())
        dir.deleteRecursively()
    }

    @Test fun returnsNullWhenNoUiTextEntriesExist() {
        val dir = createTempDir("arabify-scene-stage")
        val audioOnly = UnityTestFixtures.serializedSceneV17(
            scripts, listOf(UnityTestFixtures.MonoBehaviourSpec(7L, 101L, "MainTheme")),
        )
        val apk = buildApk(dir, mapOf("assets/bin/Data/level1" to audioOnly))
        val output = File(dir, "out.apk")
        val report = runBlocking {
            UnitySceneTextApkLocalizer.tryLocalizeScenesInApk(apk, output, File(dir, "work"), translate)
        }
        assertNull(report)
        dir.deleteRecursively()
    }

    @Test fun returnsNullWhenTranslatorKeepsEveryValue() {
        val dir = createTempDir("arabify-scene-stage")
        val apk = buildApk(dir, mapOf("assets/bin/Data/level1" to sceneBytes()))
        val output = File(dir, "out.apk")
        val report = runBlocking {
            UnitySceneTextApkLocalizer.tryLocalizeScenesInApk(apk, output, File(dir, "work")) { it }
        }
        assertNull(report)
        dir.deleteRecursively()
    }

    @Test fun splitSceneKeepsHeadPartSizesAndGrowsLastPart() {
        val dir = createTempDir("arabify-scene-stage")
        val scene = sceneBytes()
        val splitAt = 512
        val apk = buildApk(
            dir,
            mapOf(
                "assets/bin/Data/level0.split0" to scene.copyOfRange(0, splitAt),
                "assets/bin/Data/level0.split1" to scene.copyOfRange(splitAt, scene.size),
            ),
        )
        val output = File(dir, "out.apk")
        val report = runBlocking {
            UnitySceneTextApkLocalizer.tryLocalizeScenesInApk(apk, output, File(dir, "work"), translate)
        }
        assertNotNull(report)
        assertEquals(
            setOf("assets/bin/Data/level0.split0", "assets/bin/Data/level0.split1"),
            report!!.rewrittenEntries,
        )
        ZipFile(output).use { zip ->
            assertEquals(splitAt.toLong(), zip.getEntry("assets/bin/Data/level0.split0").size)
            assertTrue(zip.getEntry("assets/bin/Data/level0.split1").size > scene.size - splitAt)
        }
        // Reassembled patched parts still parse and carry the replacements.
        val part0 = extractEntry(output, "assets/bin/Data/level0.split0", dir)
        val part1 = extractEntry(output, "assets/bin/Data/level0.split1", dir)
        val assembled = File(dir, "assembled")
        assembled.outputStream().use { out ->
            part0.inputStream().use { it.copyTo(out) }
            part1.inputStream().use { it.copyTo(out) }
        }
        assertEquals(ArabicShaper.toVisual("انتهت اللعبة"), readTextAt(assembled, 1L, 64))
        dir.deleteRecursively()
    }

    @Test fun rejectsMixedUnsplitAndSplitSceneLayout() {
        val dir = createTempDir("arabify-scene-stage")
        val apk = buildApk(
            dir,
            mapOf(
                "assets/bin/Data/level0" to sceneBytes(),
                "assets/bin/Data/level0.split0" to ByteArray(16) { 3 },
            ),
        )
        val output = File(dir, "out.apk")
        try {
            runBlocking {
                UnitySceneTextApkLocalizer.tryLocalizeScenesInApk(apk, output, File(dir, "work"), translate)
            }
            throw AssertionError("A scene present both whole and split must be rejected")
        } catch (_: IllegalArgumentException) {
            // Expected: mixed layout makes assembly order unprovable.
        }
        dir.deleteRecursively()
    }

    @Test fun rejectsGappedSplitIndices() {
        val dir = createTempDir("arabify-scene-stage")
        val apk = buildApk(
            dir,
            mapOf(
                "assets/bin/Data/level0.split0" to ByteArray(16) { 3 },
                "assets/bin/Data/level0.split2" to ByteArray(16) { 4 },
            ),
        )
        val output = File(dir, "out.apk")
        try {
            runBlocking {
                UnitySceneTextApkLocalizer.tryLocalizeScenesInApk(apk, output, File(dir, "work"), translate)
            }
            throw AssertionError("Non-contiguous split indices must be rejected")
        } catch (_: IllegalArgumentException) {
            // Expected: split1 is missing, so part order cannot be proven.
        }
        dir.deleteRecursively()
    }

    @Test fun rejectsDuplicateZipEntryNames() {
        val dir = createTempDir("arabify-scene-stage")
        val apk = buildDuplicateEntryApk(dir)
        val output = File(dir, "out.apk")
        try {
            runBlocking {
                UnitySceneTextApkLocalizer.tryLocalizeScenesInApk(apk, output, File(dir, "work"), translate)
            }
            throw AssertionError("Duplicate ZIP entry names must be rejected")
        } catch (_: IllegalArgumentException) {
            // Expected: the same entry name appears twice in the archive.
        }
        dir.deleteRecursively()
    }

    /** Hand-builds a minimal stored ZIP whose single name appears twice;
     * ZipOutputStream refuses duplicates, so the bytes are written manually. */
    private fun buildDuplicateEntryApk(dir: File): File {
        fun le16(v: Int) = byteArrayOf((v and 0xFF).toByte(), ((v ushr 8) and 0xFF).toByte())
        fun le32(v: Long) = byteArrayOf(
            (v and 0xFF).toByte(), ((v ushr 8) and 0xFF).toByte(),
            ((v ushr 16) and 0xFF).toByte(), ((v ushr 24) and 0xFF).toByte(),
        )
        val name = "assets/bin/Data/level0".toByteArray(Charsets.UTF_8)
        val data = byteArrayOf(9, 9, 9, 9)
        val crc = java.util.zip.CRC32().apply { update(data) }.value
        val body = java.io.ByteArrayOutputStream()
        val central = java.io.ByteArrayOutputStream()
        var offset = 0
        repeat(2) {
            body.write(le32(0x04034b50L)); body.write(le16(20)); body.write(le16(0))
            body.write(le16(0)); body.write(le16(0)); body.write(le16(0))
            body.write(le32(crc)); body.write(le32(data.size.toLong()))
            body.write(le32(data.size.toLong())); body.write(le16(name.size)); body.write(le16(0))
            body.write(name); body.write(data)
            central.write(le32(0x02014b50L)); central.write(le16(20)); central.write(le16(20))
            central.write(le16(0)); central.write(le16(0)); central.write(le16(0))
            central.write(le16(0)); central.write(le32(crc))
            central.write(le32(data.size.toLong())); central.write(le32(data.size.toLong()))
            central.write(le16(name.size)); central.write(le16(0)); central.write(le16(0))
            central.write(le16(0)); central.write(le16(0)); central.write(le32(0))
            central.write(le32(offset.toLong())); central.write(name)
            offset = body.size()
        }
        val centralBytes = central.toByteArray()
        body.write(centralBytes)
        val centralOffset = body.size() - centralBytes.size
        body.write(le32(0x06054b50L)); body.write(le16(0)); body.write(le16(0))
        body.write(le16(2)); body.write(le16(2))
        body.write(le32(centralBytes.size.toLong()))
        body.write(le32(centralOffset.toLong())); body.write(le16(0))
        val apk = File(dir, "dup.apk")
        apk.writeBytes(body.toByteArray())
        return apk
    }
}
