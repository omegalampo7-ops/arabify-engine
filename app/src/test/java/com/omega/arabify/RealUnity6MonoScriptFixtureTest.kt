package com.omega.arabify

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Exercises the production SerializedFile parser, MonoScript indexer and
 * Unity 6 cross-file script-reference resolver against real release assets.
 *
 * The two source games are MIT-licensed Unity 6 IL2CPP builds. They are used
 * only as format fixtures: passing this test does NOT enable or claim IL2CPP
 * localization or rewriting.
 *
 * The dedicated unity6-monoscript-fixtures workflow downloads the pinned
 * release APKs and extracts globalgamemanagers.assets into this test resource
 * directory before running this class. Ordinary JVM runs skip these tests
 * when those generated binary fixtures are absent.
 */
class RealUnity6MonoScriptFixtureTest {

    private data class Game(
        val name: String,
        val unityVersion: String,
        val sceneFixture: String,
        val managersFixture: String,
        val expectedMonoScriptObjects: Int? = null,
        val expectedTextPathId: Long? = null,
    )

    private fun fixture(name: String): File {
        val stream = javaClass.classLoader.getResourceAsStream("unity6realgame/$name")
        if (stream == null) {
            if (System.getenv("ARABIFY_REQUIRE_UNITY6_FIXTURES") == "true") {
                throw AssertionError("Required generated Unity 6 fixture is missing: $name")
            }
            assumeTrue("Generated Unity 6 MonoScript fixture is available only in its dedicated CI workflow", false)
            throw AssertionError("unreachable")
        }

        val file = File.createTempFile("arabify-unity6-real-", ".assets")
        file.deleteOnExit()
        stream.use { input ->
            file.outputStream().use { output ->
                val buffer = ByteArray(64 * 1024)
                var total = 0L
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    total += count
                    require(total <= 64L * 1024L * 1024L) {
                        "Unity 6 fixture exceeds the 64 MiB test budget: $name"
                    }
                    output.write(buffer, 0, count)
                }
            }
        }
        return file
    }

    private fun inspect(file: File): UnitySerializedFileInspection {
        val result = file.inputStream().use {
            UnitySerializedFileInspector.inspect(it, file.length())
        }
        assertNotNull("Production SerializedFile parser rejected " + file.name, result)
        return result!!
    }

    private fun check(game: Game) {
        val managers = fixture(game.managersFixture)
        val scene = fixture(game.sceneFixture)
        try {
            val managersInspection = inspect(managers)
            assertEquals(22, managersInspection.header.formatVersion)
            assertEquals(game.unityVersion, managersInspection.metadataPrefix?.unityVersion)
            assertNotNull(managersInspection.typeTable)
            assertNotNull(managersInspection.objectTable)

            val managersObjects = managersInspection.objectTable!!.objects
            val monoScriptPathIds = managersObjects.filter { info ->
                val type = UnityTextAssetReader.findTypeRecord(
                    managersInspection.header, managersInspection.typeTable!!, info
                )
                (type?.classId ?: info.classId) == 115
            }.map { it.pathId }.toHashSet()
            assertTrue(
                game.name + ": expected real MonoScript (class 115) objects in globalgamemanagers.assets",
                monoScriptPathIds.isNotEmpty(),
            )
            game.expectedMonoScriptObjects?.let {
                assertEquals(game.name + ": unexpected MonoScript object count", it, monoScriptPathIds.size)
            }

            val index = UnityMonoBehaviourSceneText.indexMonoScriptClasses(managers, managersInspection)
            assertTrue(game.name + ": production MonoScript index must not be empty", index.isNotEmpty())
            assertTrue(
                game.name + ": indexed identities must be backed by class 115 object IDs",
                index.keys.all(monoScriptPathIds::contains),
            )
            // Empty namespace is valid for C# scripts declared in the global namespace.
            assertTrue(
                game.name + ": indexed identities must retain class and assembly identity",
                index.values.all {
                    it.name.isNotBlank() && it.className.isNotBlank() && it.assemblyName.isNotBlank()
                },
            )
            assertTrue(
                game.name + ": index cannot contain more identities than source MonoScript objects",
                index.size <= monoScriptPathIds.size,
            )

            game.expectedTextPathId?.let { pathId ->
                val textIdentity = index[pathId]
                assertNotNull(
                    game.name + ": expected UnityEngine.UI.Text at MonoScript PathID " + pathId,
                    textIdentity,
                )
                assertEquals("Text", textIdentity!!.className)
                assertEquals("UnityEngine.UI", textIdentity.namespace)
                assertEquals(
                    "UnityEngine.UI",
                    UnityMonoBehaviourSceneText.normalizeAssemblyName(textIdentity.assemblyName),
                )
            }

            val sceneInspection = inspect(scene)
            assertEquals(22, sceneInspection.header.formatVersion)
            assertEquals(game.unityVersion, sceneInspection.metadataPrefix?.unityVersion)
            val trailing = sceneInspection.trailingMetadata
            assertNotNull(game.name + ": scene script-reference metadata must parse", trailing)
            assertTrue(trailing!!.scriptReferences.isNotEmpty())
            assertTrue(
                game.name + ": scene must reference globalgamemanagers.assets",
                trailing.externals.any {
                    UnityMonoScriptReferenceResolver.isGlobalManagersAssetPath(it.path)
                },
            )

            val resolved = UnityMonoScriptReferenceResolver.resolveForScene(
                scene, sceneInspection, index
            )
            assertNotNull(game.name + ": scene MonoScript references must resolve without guessing", resolved)
            assertTrue(game.name + ": at least one scene MonoScript reference must resolve", resolved!!.isNotEmpty())
            assertTrue(
                game.name + ": every resolved identity must match the indexed global manager",
                resolved.all { (pathId, identity) -> index[pathId] == identity },
            )

            val textEntries = UnityMonoBehaviourSceneText.scanSceneText(scene, sceneInspection, resolved)
            assertTrue(
                game.name + ": scanner output cannot exceed the scene object count",
                textEntries.size <= sceneInspection.objectTable!!.objects.size,
            )
            assertTrue(
                game.name + ": scanner must not return blank text values",
                textEntries.none { it.value.isBlank() },
            )
        } finally {
            managers.delete()
            scene.delete()
        }
    }

    @Test
    fun neonDropUnity6GlobalManagersIndexResolvesRealSceneReferences() {
        check(
            Game(
                name = "NeonDrop",
                unityVersion = "6000.4.2f1",
                sceneFixture = "unity6_neondrop_level1.serializedfile",
                managersFixture = "unity6_neondrop_globalgamemanagers.assets",
                expectedMonoScriptObjects = 2146,
                expectedTextPathId = 863L,
            )
        )
    }

    @Test
    fun flappyBappyUnity6GlobalManagersIndexResolvesRealSceneReferences() {
        check(
            Game(
                name = "Flappy Bappy",
                unityVersion = "6000.0.38f1",
                sceneFixture = "unity6_flappybappy_level1.serializedfile",
                managersFixture = "unity6_flappybappy_globalgamemanagers.assets",
            )
        )
    }
}
