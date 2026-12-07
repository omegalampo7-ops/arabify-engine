package com.omega.arabify

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UnityTmpFontAssetInspectorTest {

    private fun inspect(
        scripts: List<UnityTestFixtures.MonoScriptSpec>,
        assets: List<UnityTestFixtures.TmpFontAssetSpec>,
        unityVersion: String = "2019.4.40f1",
    ): List<UnityTmpFontAssetInspector.TmpFontAssetInfo> {
        val bytes = UnityTestFixtures.serializedSceneV17(
            scripts, emptyList(), assets, unityVersion = unityVersion
        )
        val file = File.createTempFile("arabify-tmp-font-asset", ".assets")
        file.writeBytes(bytes)
        val inspection = file.inputStream().use { UnitySerializedFileInspector.inspect(it, file.length()) }!!
        val index = UnityMonoBehaviourSceneText.indexMonoScriptClasses(file, inspection)
        val result = UnityTmpFontAssetInspector.inspectTmpFontAssets(file, inspection, index)
        file.delete()
        return result
    }

    private val scripts = listOf(
        UnityTestFixtures.MonoScriptSpec(200L, "TMP_FontAsset"),
        UnityTestFixtures.MonoScriptSpec(100L, "Text"),
    )

    @Test fun detectsStaticAndDynamicFontAssets() {
        val result = inspect(
            scripts,
            listOf(
                UnityTestFixtures.TmpFontAssetSpec(
                    10L, 200L, "LiberationSans SDF",
                    sourceFontPathId = 0L, atlasPopulationMode = 0,
                ),
                UnityTestFixtures.TmpFontAssetSpec(
                    11L, 200L, "Dynamic SDF",
                    sourceFontPathId = 9001L, atlasPopulationMode = 1,
                ),
            ),
        )
        assertEquals(2, result.size)
        val static = result.single { it.pathId == 10L }
        assertEquals("LiberationSans SDF", static.name)
        assertEquals(UnityTmpFontAssetInspector.AtlasPopulation.STATIC, static.population)
        assertEquals(0L, static.sourceFontPathId)
        val dynamic = result.single { it.pathId == 11L }
        assertEquals("Dynamic SDF", dynamic.name)
        assertEquals(UnityTmpFontAssetInspector.AtlasPopulation.DYNAMIC, dynamic.population)
        assertEquals(9001L, dynamic.sourceFontPathId)
    }

    @Test fun unknownTmpVersionYieldsHonestUnknownLayout() {
        val result = inspect(
            scripts,
            listOf(
                UnityTestFixtures.TmpFontAssetSpec(
                    10L, 200L, "Old SDF", version = "0.9.9", atlasPopulationMode = 1,
                ),
            ),
        )
        assertEquals(1, result.size)
        assertEquals(UnityTmpFontAssetInspector.AtlasPopulation.UNKNOWN_LAYOUT, result[0].population)
        assertEquals("Old SDF", result[0].name)
    }

    @Test fun unrecognizedEnumValueYieldsHonestUnknownLayout() {
        val result = inspect(
            scripts,
            listOf(
                UnityTestFixtures.TmpFontAssetSpec(10L, 200L, "Future SDF", atlasPopulationMode = 7),
            ),
        )
        assertEquals(1, result.size)
        assertEquals(UnityTmpFontAssetInspector.AtlasPopulation.UNKNOWN_LAYOUT, result[0].population)
    }

    @Test fun ignoresLookalikeTmpFontAssetFromAnotherNamespaceOrAssembly() {
        val result = inspect(
            listOf(
                UnityTestFixtures.MonoScriptSpec(
                    200L,
                    className = "TMP_FontAsset",
                    namespace = "TMPro",
                    assemblyName = "Game.UI",
                ),
            ),
            listOf(
                UnityTestFixtures.TmpFontAssetSpec(10L, 200L, "Spoofed SDF", atlasPopulationMode = 1),
            ),
        )
        assertTrue(result.isEmpty())
    }

    @Test fun ignoresNonTmpFontAssetObjects() {
        val result = inspect(
            scripts,
            listOf(
                UnityTestFixtures.TmpFontAssetSpec(10L, 100L, "Not A Font Asset"),
            ),
        )
        assertTrue(result.isEmpty())
    }

    private val unity6 = "6000.0.38f1"

    @Test fun detectsUnity6StaticAndDynamicFontAssets() {
        val result = inspect(
            scripts,
            listOf(
                UnityTestFixtures.TmpFontAssetSpec(
                    10L, 200L, "LiberationSans SDF",
                    sourceFontFileGuid = "e3265ab4bf004d28a9537516768c1c75",
                    sourceFontPathId = 0L, atlasPopulationMode = 0,
                    unity6Layout = true,
                ),
                UnityTestFixtures.TmpFontAssetSpec(
                    11L, 200L, "LiberationSans SDF - Fallback",
                    sourceFontFileGuid = "e3265ab4bf004d28a9537516768c1c75",
                    sourceFontPathId = 15L, atlasPopulationMode = 1,
                    unity6Layout = true,
                ),
            ),
            unityVersion = unity6,
        )
        assertEquals(2, result.size)
        val static = result.single { it.pathId == 10L }
        assertEquals(UnityTmpFontAssetInspector.AtlasPopulation.STATIC, static.population)
        assertEquals(0L, static.sourceFontPathId)
        val dynamic = result.single { it.pathId == 11L }
        assertEquals(UnityTmpFontAssetInspector.AtlasPopulation.DYNAMIC, dynamic.population)
        assertEquals(15L, dynamic.sourceFontPathId)
    }

    @Test fun unity6DynamicOsCountsAsDynamic() {
        val result = inspect(
            scripts,
            listOf(
                UnityTestFixtures.TmpFontAssetSpec(
                    10L, 200L, "OS SDF",
                    sourceFontFileGuid = "e3265ab4bf004d28a9537516768c1c75",
                    atlasPopulationMode = 2, unity6Layout = true,
                ),
            ),
            unityVersion = unity6,
        )
        assertEquals(UnityTmpFontAssetInspector.AtlasPopulation.DYNAMIC, result[0].population)
    }

    @Test fun unity6UnknownVersionYieldsHonestUnknownLayout() {
        val result = inspect(
            scripts,
            listOf(
                UnityTestFixtures.TmpFontAssetSpec(
                    10L, 200L, "Future SDF", version = "1.2.0",
                    sourceFontFileGuid = "e3265ab4bf004d28a9537516768c1c75",
                    unity6Layout = true,
                ),
            ),
            unityVersion = unity6,
        )
        assertEquals(UnityTmpFontAssetInspector.AtlasPopulation.UNKNOWN_LAYOUT, result[0].population)
        assertEquals("Future SDF", result[0].name)
    }

    @Test fun unity6MalformedGuidYieldsHonestUnknownLayout() {
        val result = inspect(
            scripts,
            listOf(
                UnityTestFixtures.TmpFontAssetSpec(
                    10L, 200L, "Bad Guid SDF", sourceFontFileGuid = "not-a-guid",
                    unity6Layout = true,
                ),
            ),
            unityVersion = unity6,
        )
        assertEquals(UnityTmpFontAssetInspector.AtlasPopulation.UNKNOWN_LAYOUT, result[0].population)
    }

    @Test fun unity6UnrecognizedModeYieldsHonestUnknownLayout() {
        val result = inspect(
            scripts,
            listOf(
                UnityTestFixtures.TmpFontAssetSpec(
                    10L, 200L, "Mode Seven SDF",
                    sourceFontFileGuid = "e3265ab4bf004d28a9537516768c1c75",
                    atlasPopulationMode = 7, unity6Layout = true,
                ),
            ),
            unityVersion = unity6,
        )
        assertEquals(UnityTmpFontAssetInspector.AtlasPopulation.UNKNOWN_LAYOUT, result[0].population)
    }

    private fun buildApk(entries: Map<String, ByteArray>): File {
        val apk = File.createTempFile("arabify-tmp-scan", ".apk")
        java.util.zip.ZipOutputStream(apk.outputStream().buffered()).use { out ->
            entries.forEach { (name, bytes) ->
                out.putNextEntry(java.util.zip.ZipEntry(name))
                out.write(bytes)
                out.closeEntry()
            }
        }
        return apk
    }

    private fun scanApk(entries: Map<String, ByteArray>): UnityTmpFontAssetInspector.TmpFontAssetApkScan? {
        val apk = buildApk(entries)
        val workDir = File.createTempFile("arabify-tmp-scan-work", "")
        workDir.delete()
        workDir.mkdirs()
        val result = UnityTmpFontAssetInspector.inspectApkForTmpFontAssets(apk, workDir)
        apk.delete()
        workDir.deleteRecursively()
        return result
    }

    @Test fun apkPassCountsStaticAndDynamicAssetsAcrossContainers() {
        val gga = UnityTestFixtures.serializedSceneV17(scripts, emptyList())
        val shared = UnityTestFixtures.serializedSceneV17(
            emptyList(), emptyList(),
            listOf(
                UnityTestFixtures.TmpFontAssetSpec(10L, 200L, "Static SDF", atlasPopulationMode = 0),
                UnityTestFixtures.TmpFontAssetSpec(11L, 200L, "Dynamic SDF", sourceFontPathId = 42L, atlasPopulationMode = 1),
            ),
        )
        // A scene holding only legacy UI text: scanned, no TMP font assets.
        val level = UnityTestFixtures.serializedSceneV17(
            emptyList(),
            listOf(UnityTestFixtures.MonoBehaviourSpec(1L, 100L, "Play")),
        )
        val splitPoint = shared.size / 2
        val result = scanApk(
            mapOf(
                "assets/bin/Data/globalgamemanagers.assets" to gga,
                // Split container exercises the bounded assembly path.
                "assets/bin/Data/sharedassets0.assets.split0" to shared.copyOfRange(0, splitPoint),
                "assets/bin/Data/sharedassets0.assets.split1" to shared.copyOfRange(splitPoint, shared.size),
                "assets/bin/Data/level0" to level,
                "res/raw/data.bin" to byteArrayOf(1, 2, 3),
            ),
        )!!
        assertEquals(2, result.filesScanned)
        assertEquals(2, result.assetsDetected)
        assertEquals(1, result.staticCount)
        assertEquals(1, result.dynamicCount)
        assertEquals(0, result.unknownLayoutCount)
    }

    @Test fun apkPassReadsTmpAssetsPackedInsideDataUnity3d() {
        val gga = UnityTestFixtures.serializedSceneV17(scripts, emptyList())
        val shared = UnityTestFixtures.serializedSceneV17(
            emptyList(), emptyList(),
            listOf(
                UnityTestFixtures.TmpFontAssetSpec(10L, 200L, "Static SDF", atlasPopulationMode = 0),
                UnityTestFixtures.TmpFontAssetSpec(11L, 200L, "Dynamic SDF", sourceFontPathId = 42L, atlasPopulationMode = 1),
            ),
        )
        val level = UnityTestFixtures.serializedSceneV17(
            emptyList(),
            listOf(UnityTestFixtures.MonoBehaviourSpec(1L, 100L, "Play")),
        )
        val bundle = UnityTestFixtures.unityFs(
            listOf(
                UnityTestFixtures.NodeSpec("globalgamemanagers.assets", 0, gga),
                UnityTestFixtures.NodeSpec("sharedassets0.assets", 0, shared),
                UnityTestFixtures.NodeSpec("level0", 0, level),
            )
        )
        val result = scanApk(
            mapOf("assets/bin/Data/data.unity3d" to bundle),
        )!!
        assertEquals(2, result.filesScanned)
        assertEquals(2, result.assetsDetected)
        assertEquals(1, result.staticCount)
        assertEquals(1, result.dynamicCount)
        assertEquals(0, result.unknownLayoutCount)
    }

    @Test fun packedBundleWithoutMonoScriptIndexReturnsNull() {
        val shared = UnityTestFixtures.serializedSceneV17(
            emptyList(), emptyList(),
            listOf(UnityTestFixtures.TmpFontAssetSpec(10L, 200L, "Orphan SDF")),
        )
        val bundle = UnityTestFixtures.unityFs(
            listOf(UnityTestFixtures.NodeSpec("sharedassets0.assets", 0, shared))
        )
        val result = scanApk(
            mapOf("assets/bin/Data/data.unity3d" to bundle),
        )
        assertEquals(null, result)
    }

    @Test fun apkPassReturnsNullWithoutMonoScriptIndex() {
        val result = scanApk(
            mapOf(
                "assets/bin/Data/sharedassets0.assets" to UnityTestFixtures.serializedSceneV17(
                    emptyList(), emptyList(),
                    listOf(UnityTestFixtures.TmpFontAssetSpec(10L, 200L, "Orphan SDF")),
                ),
            ),
        )
        assertEquals(null, result)
    }
}
