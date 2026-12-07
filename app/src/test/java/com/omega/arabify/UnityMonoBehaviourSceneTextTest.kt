package com.omega.arabify

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class UnityMonoBehaviourSceneTextTest {

    private data class Fixture(
        val file: File,
        val header: UnitySerializedHeader,
        val typeTable: UnitySerializedTypeTable,
        val objectTable: UnitySerializedObjectTable,
        val scriptIndex: Map<Long, UnityMonoScriptIdentity>,
        val entries: List<UnityMonoBehaviourSceneText.SceneTextEntry>,
    )

    private fun buildFixture(
        scripts: List<UnityTestFixtures.MonoScriptSpec> = listOf(
            UnityTestFixtures.MonoScriptSpec(100L, "Text"),
            UnityTestFixtures.MonoScriptSpec(101L, "AudioManager"),
        ),
        behaviours: List<UnityTestFixtures.MonoBehaviourSpec> = listOf(
            UnityTestFixtures.MonoBehaviourSpec(
                1L, 100L, "Game Over",
                objectName = "Overlay",
                editorClassIdentifier = "Assembly::Text",
            ),
            UnityTestFixtures.MonoBehaviourSpec(2L, 101L, "MainTheme"),
            UnityTestFixtures.MonoBehaviourSpec(3L, 100L, "Quit"),
        ),
    ): Fixture {
        val bytes = UnityTestFixtures.serializedSceneV17(scripts, behaviours)
        val file = File.createTempFile("arabify-scene-fixture", ".assets")
        file.writeBytes(bytes)
        val inspection = file.inputStream().use { UnitySerializedFileInspector.inspect(it, file.length()) }
        assertNotNull(inspection)
        assertNotNull(inspection!!.typeTable)
        assertNotNull(inspection.objectTable)
        val index = UnityMonoBehaviourSceneText.indexMonoScriptClasses(file, inspection)
        val entries = UnityMonoBehaviourSceneText.scanSceneText(file, inspection, index)
        return Fixture(file, inspection.header, inspection.typeTable!!, inspection.objectTable!!, index, entries)
    }

    private fun rescan(file: File): List<UnityMonoBehaviourSceneText.SceneTextEntry> {
        val inspection = file.inputStream().use { UnitySerializedFileInspector.inspect(it, file.length()) }!!
        val index = UnityMonoBehaviourSceneText.indexMonoScriptClasses(file, inspection)
        return UnityMonoBehaviourSceneText.scanSceneText(file, inspection, index)
    }

    /** Reads the length-prefixed string at [offset] inside one object's payload. */
    private fun readTextAt(file: File, pathId: Long, offset: Int): String {
        val inspection = file.inputStream().use { UnitySerializedFileInspector.inspect(it, file.length()) }!!
        val info = inspection.objectTable!!.objects.single { it.pathId == pathId }
        val payload = ByteArray(info.byteSize.toInt())
        java.io.RandomAccessFile(file, "r").use { source ->
            source.seek(info.absoluteDataOffset)
            source.readFully(payload)
        }
        val length = java.nio.ByteBuffer.wrap(payload, offset, 4)
            .order(java.nio.ByteOrder.LITTLE_ENDIAN).int
        return String(payload, offset + 4, length, Charsets.UTF_8)
    }

    @Test fun scanFindsUiTextAndSkipsNonUiScriptsAndEmptyText() {
        val fixture = buildFixture()
        assertEquals(
            mapOf(
                // Real MonoScript m_AssemblyName carries the .dll extension.
                100L to UnityMonoScriptIdentity("Text", "Text", "UnityEngine.UI", "UnityEngine.UI.dll"),
                101L to UnityMonoScriptIdentity("AudioManager", "AudioManager", "Game", "Assembly-CSharp.dll"),
            ),
            fixture.scriptIndex,
        )
        assertEquals(listOf("Game Over", "Quit"), fixture.entries.map { it.value })
        assertEquals(listOf(1L, 3L), fixture.entries.map { it.pathId })
        assertEquals("Text", fixture.entries.first().scriptClass)
        fixture.file.delete()
    }

    @Test fun resolvesScriptIdentityWithoutEmbeddedTypeTrees() {
        // Release games ship SerializedFiles with enableTypeTree=0 (the real
        // Car Runner game is Unity 2019.3.12f1 with no embedded TypeTrees);
        // the stable MonoScript layout must still yield the full identity.
        val bytes = UnityTestFixtures.serializedSceneV17(
            scripts = listOf(
                UnityTestFixtures.MonoScriptSpec(100L, "Text"),
                UnityTestFixtures.MonoScriptSpec(101L, "AudioManager"),
            ),
            behaviours = listOf(
                UnityTestFixtures.MonoBehaviourSpec(
                    1L, 100L, "Game Over",
                    objectName = "Overlay",
                    editorClassIdentifier = "Assembly::Text",
                ),
                UnityTestFixtures.MonoBehaviourSpec(2L, 101L, "MainTheme"),
            ),
            embedTypeTrees = false,
        )
        val file = File.createTempFile("arabify-scene-notree-fixture", ".assets")
        file.writeBytes(bytes)
        val inspection = file.inputStream().use { UnitySerializedFileInspector.inspect(it, file.length()) }
        assertNotNull(inspection)
        val index = UnityMonoBehaviourSceneText.indexMonoScriptClasses(file, inspection!!)
        assertEquals(
            mapOf(
                100L to UnityMonoScriptIdentity("Text", "Text", "UnityEngine.UI", "UnityEngine.UI.dll"),
                101L to UnityMonoScriptIdentity("AudioManager", "AudioManager", "Game", "Assembly-CSharp.dll"),
            ),
            index,
        )
        val entries = UnityMonoBehaviourSceneText.scanSceneText(file, inspection, index)
        assertEquals(listOf("Game Over"), entries.map { it.value })
        file.delete()
    }

    @Test fun classIdentityUsesMClassNameRatherThanMonoScriptAssetName() {
        val fixture = buildFixture(
            scripts = listOf(
                UnityTestFixtures.MonoScriptSpec(
                    100L,
                    className = "Text",
                    namespace = "UnityEngine.UI",
                    assemblyName = "UnityEngine.UI",
                    scriptName = "GameOverWidget",
                ),
            ),
            behaviours = listOf(UnityTestFixtures.MonoBehaviourSpec(1L, 100L, "Game Over")),
        )
        assertEquals(listOf("Game Over"), fixture.entries.map { it.value })
        assertEquals("GameOverWidget", fixture.scriptIndex.getValue(100L).name)
        assertEquals("Text", fixture.scriptIndex.getValue(100L).className)
        fixture.file.delete()
    }

    @Test fun rejectsLookalikeUiClassNamesFromOtherNamespacesOrAssemblies() {
        val fixture = buildFixture(
            scripts = listOf(
                UnityTestFixtures.MonoScriptSpec(
                    100L, "Text",
                    namespace = "Game.UI",
                    assemblyName = "Assembly-CSharp",
                    scriptName = "Text",
                ),
                UnityTestFixtures.MonoScriptSpec(
                    101L, "Text",
                    namespace = "UnityEngine.UI",
                    assemblyName = "Game.UI",
                    scriptName = "Text",
                ),
            ),
            behaviours = listOf(
                UnityTestFixtures.MonoBehaviourSpec(1L, 100L, "Game Over"),
                UnityTestFixtures.MonoBehaviourSpec(2L, 101L, "Quit"),
            ),
        )
        assertTrue(fixture.entries.isEmpty())
        fixture.file.delete()
    }

    @Test fun rejectsMonoScriptWhenTheAssetNameLooksSupportedButClassIdentityDoesNot() {
        val fixture = buildFixture(
            scripts = listOf(
                UnityTestFixtures.MonoScriptSpec(
                    100L,
                    className = "AudioManager",
                    namespace = "Game.Audio",
                    assemblyName = "Assembly-CSharp",
                    scriptName = "Text",
                ),
            ),
            behaviours = listOf(UnityTestFixtures.MonoBehaviourSpec(1L, 100L, "Game Over")),
        )
        assertTrue(fixture.entries.isEmpty())
        assertEquals("AudioManager", fixture.scriptIndex.getValue(100L).className)
        fixture.file.delete()
    }

    @Test fun scanFindsTmpUguiAnd3dTextComponents() {
        val fixture = buildFixture(
            scripts = listOf(
                UnityTestFixtures.MonoScriptSpec(100L, "Text"),
                UnityTestFixtures.MonoScriptSpec(102L, "TextMeshProUGUI"),
                UnityTestFixtures.MonoScriptSpec(103L, "TextMeshPro"),
            ),
            behaviours = listOf(
                UnityTestFixtures.MonoBehaviourSpec(1L, 100L, "Game Over"),
                UnityTestFixtures.MonoBehaviourSpec(4L, 102L, "Play"),
                UnityTestFixtures.MonoBehaviourSpec(5L, 103L, "Score"),
            ),
        )
        assertEquals(
            listOf("Text", "TextMeshProUGUI", "TextMeshPro"),
            fixture.entries.map { it.scriptClass },
        )
        assertEquals(listOf("Game Over", "Play", "Score"), fixture.entries.map { it.value })
        assertEquals(listOf(1L, 4L, 5L), fixture.entries.map { it.pathId })
        fixture.file.delete()
    }

    @Test fun scanSkipsTmpRichTextMarkupButKeepsLegacyAngleBrackets() {
        val fixture = buildFixture(
            scripts = listOf(
                UnityTestFixtures.MonoScriptSpec(100L, "Text"),
                UnityTestFixtures.MonoScriptSpec(102L, "TextMeshProUGUI"),
            ),
            behaviours = listOf(
                UnityTestFixtures.MonoBehaviourSpec(4L, 102L, "<b>Play</b>"),
                UnityTestFixtures.MonoBehaviourSpec(1L, 100L, "Score < 10"),
            ),
        )
        // The tagged TMP string is skipped honestly (tag-aware translation is
        // not implemented); the legacy Text value with '<' is literal text and
        // stays in scope.
        assertEquals(listOf("Score < 10"), fixture.entries.map { it.value })
        assertEquals(listOf("Text"), fixture.entries.map { it.scriptClass })
        fixture.file.delete()
    }

    @Test fun patchTmpComponentTextRoundTrips() {
        val fixture = buildFixture(
            scripts = listOf(
                UnityTestFixtures.MonoScriptSpec(102L, "TextMeshProUGUI"),
                UnityTestFixtures.MonoScriptSpec(100L, "Text"),
            ),
            behaviours = listOf(
                UnityTestFixtures.MonoBehaviourSpec(4L, 102L, "Play"),
                UnityTestFixtures.MonoBehaviourSpec(1L, 100L, "Quit"),
            ),
        )
        val output = File.createTempFile("arabify-scene-tmp-patched", ".assets")
        val target = fixture.entries.single { it.pathId == 4L }
        val replacement = "العب"
        UnityMonoBehaviourSceneTextWriter.patchText(
            fixture.file, output, fixture.header, fixture.typeTable, fixture.objectTable,
            target, replacement,
        )
        assertEquals(replacement, readTextAt(output, 4L, target.textFieldOffset))
        val patched = rescan(output)
        assertEquals(listOf("Quit"), patched.map { it.value })
        fixture.file.delete()
        output.delete()
    }

    @Test fun scannerSkipsBaseIdentityStringsAndWriterPreservesThem() {
        val fixture = buildFixture()
        val target = fixture.entries.single { it.pathId == 1L }
        assertEquals(64, target.textFieldOffset)

        val output = File.createTempFile("arabify-scene-base-fields", ".assets")
        UnityMonoBehaviourSceneTextWriter.patchText(
            fixture.file, output, fixture.header, fixture.typeTable, fixture.objectTable,
            target, "انتهت اللعبة",
        )

        // m_Name and m_EditorClassIdentifier are retained byte-for-byte; only m_Text changes.
        assertEquals("Overlay", readTextAt(fixture.file, 1L, 28))
        assertEquals("Assembly::Text", readTextAt(fixture.file, 1L, 40))
        assertEquals("Overlay", readTextAt(output, 1L, 28))
        assertEquals("Assembly::Text", readTextAt(output, 1L, 40))
        assertEquals("انتهت اللعبة", readTextAt(output, 1L, target.textFieldOffset))
        fixture.file.delete()
        output.delete()
    }

    @Test fun patchLongerTextShiftsFollowingObjectsAndVerifies() {
        val fixture = buildFixture()
        val output = File.createTempFile("arabify-scene-patched", ".assets")
        val target = fixture.entries.single { it.pathId == 1L }
        val replacement = "انتهت اللعبة"
        val report = UnityMonoBehaviourSceneTextWriter.patchText(
            fixture.file, output, fixture.header, fixture.typeTable, fixture.objectTable,
            target, replacement,
        )
        assertEquals(0L, report.deltaBytes % 4L)
        assertTrue(report.newObjectBytes > report.oldObjectBytes)

        val inspection = output.inputStream().use { UnitySerializedFileInspector.inspect(it, output.length()) }!!
        assertEquals(fixture.header.fileSize + report.deltaBytes, inspection.header.fileSize)
        // The scanner only accepts Latin source text, so the Arabic replacement is
        // verified by a direct payload read at the recorded field offset.
        assertEquals(replacement, readTextAt(output, 1L, target.textFieldOffset))
        val patched = rescan(output)
        assertEquals(listOf("Quit"), patched.map { it.value })
        fixture.file.delete()
        output.delete()
    }

    @Test fun patchShorterTextKeepsAlignmentAndContent() {
        val fixture = buildFixture()
        val output = File.createTempFile("arabify-scene-patched", ".assets")
        val target = fixture.entries.single { it.pathId == 1L }
        val report = UnityMonoBehaviourSceneTextWriter.patchText(
            fixture.file, output, fixture.header, fixture.typeTable, fixture.objectTable,
            target, "نهاية",
        )
        assertEquals(0L, report.deltaBytes % 4L)
        assertEquals("نهاية", readTextAt(output, 1L, target.textFieldOffset))
        val patched = rescan(output)
        assertEquals(listOf("Quit"), patched.map { it.value })
        fixture.file.delete()
        output.delete()
    }

    @Test fun patchLastObjectDoesNotShiftOthers() {
        val fixture = buildFixture()
        val output = File.createTempFile("arabify-scene-patched", ".assets")
        val last = fixture.entries.single { it.pathId == 3L }
        val report = UnityMonoBehaviourSceneTextWriter.patchText(
            fixture.file, output, fixture.header, fixture.typeTable, fixture.objectTable,
            last, "خروج",
        )
        // Objects after the target in the data region: the MonoScripts follow the
        // behaviours in this fixture, so only same-or-later objects shift.
        assertEquals("خروج", readTextAt(output, 3L, last.textFieldOffset))
        val patched = rescan(output)
        assertEquals(listOf("Game Over"), patched.map { it.value })
        fixture.file.delete()
        output.delete()
    }

    @Test fun rejectsEntryWhoseValueNoLongerMatchesOffset() {
        val fixture = buildFixture()
        val output = File.createTempFile("arabify-scene-patched", ".assets")
        val forged = fixture.entries.single { it.pathId == 1L }.copy(value = "Forged")
        assertThrows(IllegalArgumentException::class.java) {
            UnityMonoBehaviourSceneTextWriter.patchText(
                fixture.file, output, fixture.header, fixture.typeTable, fixture.objectTable,
                forged, "نص",
            )
        }
        assertEquals(0L, output.length())
        fixture.file.delete()
        output.delete()
    }

    @Test fun rejectsUnknownPathId() {
        val fixture = buildFixture()
        val output = File.createTempFile("arabify-scene-patched", ".assets")
        val forged = fixture.entries.single { it.pathId == 1L }.copy(pathId = 99L)
        assertThrows(IllegalStateException::class.java) {
            UnityMonoBehaviourSceneTextWriter.patchText(
                fixture.file, output, fixture.header, fixture.typeTable, fixture.objectTable,
                forged, "نص",
            )
        }
        assertEquals(0L, output.length())
        fixture.file.delete()
        output.delete()
    }

    @Test fun rejectsControlCharactersInReplacement() {
        val fixture = buildFixture()
        val output = File.createTempFile("arabify-scene-patched", ".assets")
        val target = fixture.entries.single { it.pathId == 1L }
        assertThrows(IllegalArgumentException::class.java) {
            UnityMonoBehaviourSceneTextWriter.patchText(
                fixture.file, output, fixture.header, fixture.typeTable, fixture.objectTable,
                target, "bad\u0007bell",
            )
        }
        assertEquals(0L, output.length())
        fixture.file.delete()
        output.delete()
    }

    @Test fun assembleSplitFileConcatenatesPartsInOrder() {
        val dir = createTempDir("arabify-split")
        val part1 = File(dir, "level0.split0").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val part2 = File(dir, "level0.split1").apply { writeBytes(byteArrayOf(4, 5)) }
        val target = File(dir, "level0")
        assertTrue(
            UnityMonoBehaviourSceneText.assembleSplitFile(
                listOf(part2, part1), target,
            )
        )
        assertTrue(target.readBytes().contentEquals(byteArrayOf(1, 2, 3, 4, 5)))
        assertFalse(UnityMonoBehaviourSceneText.assembleSplitFile(emptyList(), File(dir, "level1")))
        dir.deleteRecursively()
    }
}
