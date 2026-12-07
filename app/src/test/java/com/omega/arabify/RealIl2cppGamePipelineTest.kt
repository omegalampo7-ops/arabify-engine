package com.omega.arabify

import java.io.File
import java.util.zip.ZipFile
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * End-to-end regression for the IL2CPP pipeline on real MIT-licensed Unity 6
 * games, downloaded and pinned by SHA-256 in the dedicated CI workflow.
 * Ordinary JVM runs skip these tests when an APK is absent. Nothing from
 * the games is committed to the repository.
 *
 * Coverage is deliberately spread across layouts:
 * - NeonDrop (Unity 6000.4.2f1, metadata v39, packed data.unity3d).
 * - Flappy Bappy (Unity 6, metadata v31 classic geometry, packed
 *   data.unity3d plus loose sharedassets .resource files).
 */
class RealIl2cppGamePipelineTest {

    private fun fixtureApk(envVar: String, defaultPath: String): File {
        val path = System.getenv(envVar) ?: defaultPath
        val file = File(path)
        if (!file.isFile) {
            if (System.getenv("ARABIFY_REQUIRE_IL2CPP_FIXTURES") == "true") {
                throw AssertionError("Required IL2CPP fixture APK is missing: $path")
            }
            assumeTrue("Real-game fixture APK is available only in its dedicated CI workflow", false)
        }
        return file
    }

    private fun catalog(id: String): ByteArray =
        File("src/main/assets", FontSelector.catalog.first { it.id == id }.assetPath).readBytes()

    /**
     * The catalogue font's own licence, read from the asset that ships with it. The merge refuses to run without
     * it: the glyph source's licence is the one we can always read, so it is required before anything merges.
     * Supplying the real file is what the gate asks for; it is not the same as relaxing the gate.
     */
    private fun catalogLicence(id: String): String =
        File("src/main/assets", FontSelector.catalog.first { it.id == id }.licenseAssetPath).readText()

    private fun metadataInventory(apk: File): Il2CppGlobalMetadata.Inventory =
        ZipFile(apk).use { zip ->
            zip.getInputStream(
                zip.getEntry("assets/bin/Data/Managed/Metadata/global-metadata.dat")
            ).use { Il2CppGlobalMetadata.inspect(it.readBytes()) }
        }

    /**
     * Runs the scene stage with the given translator, then the font stage on
     * the scene stage's output, and asserts both reports plus the shaped
     * Arabic readback in the patched bundle's level members.
     */
    private fun assertSceneAndFontPipeline(
        apk: File,
        workName: String,
        expectedScenes: Int,
        expectedEntries: Int,
        originalText: String,
        arabicText: String,
        expectedFonts: Int,
    ) {
        val dir = createTempDir(workName)
        try {
            val sceneOut = File(dir, "scenes.apk")
            val sceneReport = runBlocking {
                UnitySceneTextApkLocalizer.tryLocalizeScenesInApk(
                    apk, sceneOut, File(dir, "scene-work")
                ) { value -> if (value == originalText) arabicText else "نص: $value" }
            }
            assertNotNull(sceneReport)
            sceneReport!!
            assertEquals(expectedScenes, sceneReport.scenesProcessed)
            assertEquals(expectedEntries, sceneReport.entriesTranslated)
            assertEquals(setOf("assets/bin/Data/data.unity3d"), sceneReport.rewrittenEntries)

            // The patched bundle decodes and a patched scene carries the
            // shaped Arabic as raw UTF-8 bytes. (scanSceneText intentionally
            // returns only Latin-containing values, so a byte search is the
            // honest readback for an Arabic replacement.)
            val shaped = ArabicShaper.toVisual(arabicText).toByteArray(Charsets.UTF_8)
            var foundShaped = false
            forEachBundleMember(sceneOut) { name, bytes ->
                if (name.matches(Regex("(^|/)level[0-9]+$")) && containsSubsequence(bytes, shaped)) {
                    foundShaped = true
                }
            }
            assertTrue("patched scenes must carry the shaped Arabic translation", foundShaped)

            val fontOut = File(dir, "fonts.apk")
            val fontReport = UnityFontCoverageApkLocalizer.tryMergeFontsInApk(
                sceneOut, fontOut, File(dir, "font-work"), catalog("amiri-regular"),
                catalogLicenseText = catalogLicence("amiri-regular"),
            )
            assertNotNull(fontReport)
            fontReport!!
            assertEquals(expectedFonts, fontReport.fontsFound)
            assertEquals(expectedFonts, fontReport.fontsPatched)
            assertTrue(fontReport.glyphsAdded > 0)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun neonDropSceneAndFontPipeline() {
        assertSceneAndFontPipeline(
            apk = fixtureApk("ARABIFY_NEONDROP_APK", "../build/unity6-game-inputs/NeonDrop.apk"),
            workName = "neondrop-pipeline",
            expectedScenes = 2,
            expectedEntries = 6,
            originalText = "Neon Drop",
            arabicText = "نيون دروب",
            expectedFonts = 2,
        )
    }

    @Test
    fun neonDropMetadataV39Inventory() {
        val inventory = metadataInventory(
            fixtureApk("ARABIFY_NEONDROP_APK", "../build/unity6-game-inputs/NeonDrop.apk")
        )
        assertEquals(39, inventory.metadataVersion)
        assertEquals(10422, inventory.literalCount)
        // The heuristic is an upper bound over a table dominated by error
        // strings, identifiers and paths (see the metadata design doc); only
        // assert a wide sanity band so the regression signal is the geometry.
        assertTrue(
            "English-UI candidate count out of sane band: ${inventory.translatableEnglishCount}",
            inventory.translatableEnglishCount in 1000..9000
        )
    }

    @Test
    fun flappyBappySceneAndFontPipeline() {
        assertSceneAndFontPipeline(
            apk = fixtureApk(
                "ARABIFY_FLAPPYBAPPY_APK",
                "../build/unity6-game-inputs/Flappy.Bappy.arm64-v8a.apk"
            ),
            workName = "flappybappy-pipeline",
            expectedScenes = 1,
            expectedEntries = 3,
            originalText = "Play Again",
            arabicText = "العب مجددا",
            expectedFonts = 2,
        )
    }

    @Test
    fun tmpFontAssetScanReadsPackedContainersOnBothGames() {
        // Read-only advisory scan, measured on the pinned APKs. Both games
        // carry TMP_FontAsset objects in the ugui 2.0 (Unity 6) layout, which
        // the inspector classifies: NeonDrop ships 5 static atlases plus one
        // dynamic fallback, Flappy Bappy one static plus one dynamic fallback.
        // Static atlases stay honestly unsupported (no atlas regeneration);
        // the dynamic fallbacks are reachable through the font merge.
        val neonDrop = tmpScan(
            fixtureApk("ARABIFY_NEONDROP_APK", "../build/unity6-game-inputs/NeonDrop.apk"),
            "neondrop-tmpscan"
        )
        assertEquals(5, neonDrop.filesScanned)
        assertEquals(6, neonDrop.assetsDetected)
        assertEquals(0, neonDrop.unknownLayoutCount)
        assertEquals(5, neonDrop.staticCount)
        assertEquals(1, neonDrop.dynamicCount)
        val flappyBappy = tmpScan(
            fixtureApk(
                "ARABIFY_FLAPPYBAPPY_APK",
                "../build/unity6-game-inputs/Flappy.Bappy.arm64-v8a.apk"
            ),
            "flappybappy-tmpscan"
        )
        assertEquals(5, flappyBappy.filesScanned)
        assertEquals(2, flappyBappy.assetsDetected)
        assertEquals(0, flappyBappy.unknownLayoutCount)
        assertEquals(1, flappyBappy.staticCount)
        assertEquals(1, flappyBappy.dynamicCount)
    }

    @Test
    fun staticTmpTablesParseByteExactOnBothGames() {
        // Slice 4 foundation: the static SDF atlas tables must be readable
        // byte-exactly before anything can regenerate them. Every pinned
        // static asset parses to an exact payload end with the measured
        // geometry (250 glyphs/characters, 1024x1024 atlas, SDFAA render
        // mode, 235 used + 143 free rects, 104 kerning pairs, the dynamic
        // fallback referenced from the fallback list).
        val neonDrop = tmpPayloads(
            fixtureApk("ARABIFY_NEONDROP_APK", "../build/unity6-game-inputs/NeonDrop.apk")
        )
        val flappyBappy = tmpPayloads(
            fixtureApk(
                "ARABIFY_FLAPPYBAPPY_APK",
                "../build/unity6-game-inputs/Flappy.Bappy.arm64-v8a.apk"
            )
        )
        assertEquals(6, neonDrop.size)
        assertEquals(2, flappyBappy.size)
        val all = neonDrop + flappyBappy
        assertEquals(6, all.count { it.first.population == UnityTmpFontAssetInspector.AtlasPopulation.STATIC })
        assertEquals(2, all.count { it.first.population == UnityTmpFontAssetInspector.AtlasPopulation.DYNAMIC })

        all.forEach { (info, payload) ->
            val tables = UnityTmpStaticFontTables.parse(payload, info.modeOffset, true)
            assertNotNull("static tables must parse for ${info.name}", tables)
            tables!!
            assertEquals(
                "walk must land exactly on the payload end for ${info.name}",
                payload.size, tables.endOffset
            )
            if (info.population == UnityTmpFontAssetInspector.AtlasPopulation.STATIC) {
                assertEquals("${info.name} glyphs", 250, tables.glyphs.size)
                assertEquals("${info.name} characters", 250, tables.characters.size)
                assertEquals("${info.name} atlas width", 1024, tables.atlasWidth)
                assertEquals("${info.name} atlas height", 1024, tables.atlasHeight)
                assertEquals("${info.name} padding", 9, tables.atlasPadding)
                assertEquals("${info.name} render mode", 4169, tables.atlasRenderMode)
                assertEquals("${info.name} used rects", 235, tables.usedGlyphRects.size)
                assertEquals("${info.name} free rects", 143, tables.freeGlyphRects.size)
                assertEquals("${info.name} kerning pairs", 104, tables.glyphPairAdjustmentRecords)
                assertEquals("${info.name} fallbacks", 1, tables.fallbackFontAssets.size)
                assertEquals("${info.name} weight table", 10, tables.fontWeightTableCount)
                assertEquals("${info.name} legacy name", "Liberation Sans", tables.legacyFaceInfoName)
                assertEquals("${info.name} legacy point size", 86f, tables.legacyPointSize)
                assertEquals("${info.name} legacy character count", 250, tables.legacyCharacterCount)
                // Every character maps onto a glyph record the table carries.
                val glyphIndexes = tables.glyphs.map { it.index }.toSet()
                assertTrue(
                    "${info.name}: character glyph indices must resolve in the glyph table",
                    tables.characters.all { it.glyphIndex in glyphIndexes }
                )
                // Character table covers ASCII printable plus Latin-1 letters.
                val unicodes = tables.characters.map { it.unicode }.toSet()
                assertTrue("${info.name}: must cover 'A'", 'A'.code in unicodes)
                assertTrue("${info.name}: must cover Arabic-shaped slot absent", 0xFE80 !in unicodes)
            } else {
                assertEquals("${info.name} dynamic glyphs", 0, tables.glyphs.size)
                assertEquals("${info.name} dynamic atlas width", 512, tables.atlasWidth)
                assertEquals("${info.name} dynamic free rects", 1, tables.freeGlyphRects.size)
                assertEquals(UnityTmpStaticFontTables.Rect(0, 0, 511, 511), tables.freeGlyphRects[0])
            }
        }
    }

    @Test
    fun staticTmpWriterRoundTripsAndAppendsOnRealAssets() {
        // Slice 4b: the splice writer must reproduce a real static payload
        // byte for byte when nothing is appended, and must produce a payload
        // the reader accepts with the two tables grown when Arabic glyphs and
        // characters are appended. Everything else in the payload stays
        // untouched until the atlas stage owns it.
        val payloads = tmpPayloads(
            fixtureApk("ARABIFY_NEONDROP_APK", "../build/unity6-game-inputs/NeonDrop.apk")
        ).filter { it.first.population == UnityTmpFontAssetInspector.AtlasPopulation.STATIC }
        assertEquals(5, payloads.size)

        payloads.forEach { (info, payload) ->
            val tables = UnityTmpStaticFontTables.parse(payload, info.modeOffset, true)
            assertNotNull("tables must parse for ${info.name}", tables)
            tables!!

            val unchanged = UnityTmpStaticFontTableWriter.appendGlyphsAndCharacters(
                payload, tables, true, emptyList(), emptyList()
            )
            assertNotNull(unchanged)
            assertArrayEquals(
                "empty append must reproduce the payload byte for byte",
                payload, unchanged
            )

            val newGlyphIndexes = tables.glyphs.map { it.index }.toSet()
            val firstIndex = newGlyphIndexes.max() + 1
            val newGlyphs = listOf(
                UnityTmpStaticFontTables.Glyph(
                    index = firstIndex, width = 12f, height = 20f, bearingX = 1f,
                    bearingY = 18f, advance = 14f, rectX = 0, rectY = 0,
                    rectWidth = 12, rectHeight = 20, scale = 1f, atlasIndex = 0,
                    classDefinitionType = 0,
                ),
                UnityTmpStaticFontTables.Glyph(
                    index = firstIndex + 1, width = 10f, height = 20f, bearingX = 1f,
                    bearingY = 18f, advance = 12f, rectX = 0, rectY = 0,
                    rectWidth = 10, rectHeight = 20, scale = 1f, atlasIndex = 0,
                    classDefinitionType = 0,
                ),
            )
            val newCharacters = listOf(
                UnityTmpStaticFontTables.Character(1, 0xFE8E, firstIndex, 1f),
                UnityTmpStaticFontTables.Character(1, 0xFE8F, firstIndex + 1, 1f),
            )
            val grown = UnityTmpStaticFontTableWriter.appendGlyphsAndCharacters(
                payload, tables, true, newGlyphs, newCharacters
            )
            assertNotNull("append must succeed for ${info.name}", grown)
            grown!!
            assertEquals(
                payload.size + newGlyphs.size * UnityTmpStaticFontTables.GLYPH_RECORD_BYTES +
                    newCharacters.size * UnityTmpStaticFontTables.CHARACTER_RECORD_BYTES,
                grown.size
            )
            val reread = UnityTmpStaticFontTables.parse(grown, info.modeOffset, true)
            assertNotNull("grown payload must read back", reread)
            reread!!
            assertEquals(252, reread.glyphs.size)
            assertEquals(252, reread.characters.size)
            assertEquals(grown.size, reread.endOffset)
            assertEquals(
                "appended glyphs keep their metrics",
                newGlyphs[0].advance, reread.glyphs[reread.glyphs.size - 2].advance, 0.0001f
            )
            assertEquals(newGlyphs[1].index, reread.glyphs.last().index)
            assertEquals(
                "appended characters keep their unicode",
                0xFE8F, reread.characters.last().unicode
            )
            assertEquals(tables.atlasWidth, reread.atlasWidth)
            assertEquals(tables.usedGlyphRects, reread.usedGlyphRects)
            assertEquals(tables.freeGlyphRects, reread.freeGlyphRects)
            assertEquals(tables.glyphPairAdjustmentRecords, reread.glyphPairAdjustmentRecords)
            assertEquals(tables.legacyFaceInfoName, reread.legacyFaceInfoName)

            assertNull(
                UnityTmpStaticFontTableWriter.appendGlyphsAndCharacters(
                    payload, tables, true,
                    listOf(newGlyphs[0].copy(index = tables.glyphs[0].index)), emptyList()
                )
            )
            assertNull(
                UnityTmpStaticFontTableWriter.appendGlyphsAndCharacters(
                    payload, tables, true, emptyList(),
                    listOf(
                        UnityTmpStaticFontTables.Character(
                            1, tables.characters[0].unicode, 1L, 1f
                        )
                    )
                )
            )
        }
    }

    @Test
    fun staticAtlasPackerFitsArabicSizedGlyphsIntoRealFreeRectsOnBothGames() {
        val apks = listOf("ARABIFY_NEONDROP_APK", "ARABIFY_FLAPPYBAPPY_APK")
            .mapNotNull { System.getenv(it) }.map { File(it) }
        assumeTrue("pinned APKs not provided", apks.isNotEmpty())
        apks.forEach { apk ->
            val statics = tmpPayloads(apk).filter {
                it.first.population == UnityTmpFontAssetInspector.AtlasPopulation.STATIC
            }
            assertTrue("${apk.name}: static TMP assets expected", statics.isNotEmpty())
            statics.forEach { (info, payload) ->
                val t = UnityTmpStaticFontTables.parse(payload, info.modeOffset, true)!!
                val pad = t.atlasPadding
                val requests = (0 until 60).map {
                    UnityTmpAtlasPacker.Request(it, 30 + it % 9 + 2 * pad, 40 + it % 11 + 2 * pad)
                }
                val out = UnityTmpAtlasPacker.pack(
                    t.atlasWidth, t.atlasHeight, t.usedGlyphRects, t.freeGlyphRects, requests
                )
                assertNotNull("${apk.name} ${info.name}: real pools must be consistent", out)
                out!!
                val ps = out.placements.map { UnityTmpStaticFontTables.Rect(it.x, it.y, it.width, it.height) }
                ps.forEach { p ->
                    t.usedGlyphRects.forEach { u ->
                        assertTrue("${info.name} hits a used rect", !UnityTmpAtlasPacker.overlaps(p, u))
                    }
                }
                for (i in ps.indices) for (j in i + 1 until ps.size) {
                    assertTrue(!UnityTmpAtlasPacker.overlaps(ps[i], ps[j]))
                }
                println("PACKER ${apk.name} ${info.name}: placed ${out.placements.size}/60, free ${t.freeGlyphRects.size}->${out.freeRects.size}")
            }
        }
    }

    @Test
    fun grownStaticAtlasKeepsEverythingAndLetsArabicSizedGlyphsFitOnBothGames() {
        val apks = listOf("ARABIFY_NEONDROP_APK", "ARABIFY_FLAPPYBAPPY_APK")
            .mapNotNull { System.getenv(it) }.map { File(it) }
        assumeTrue("pinned APKs not provided", apks.isNotEmpty())
        apks.forEach { apk ->
            tmpPayloads(apk).filter {
                it.first.population == UnityTmpFontAssetInspector.AtlasPopulation.STATIC
            }.forEach { (info, payload) ->
                val t = UnityTmpStaticFontTables.parse(payload, info.modeOffset, true)!!
                val grown = UnityTmpAtlasGrowth.growHeight(payload, t, true, t.atlasHeight * 2)
                assertNotNull("${apk.name} ${info.name}: growth", grown)
                val g = UnityTmpStaticFontTables.parse(grown!!, info.modeOffset, true)!!
                assertEquals(payload.size + 16, grown.size)
                val pad = g.atlasPadding
                val requests = (0 until 150).map {
                    UnityTmpAtlasPacker.Request(it, 30 + it % 9 + 2 * pad, 40 + it % 11 + 2 * pad)
                }
                val out = UnityTmpAtlasPacker.pack(
                    g.atlasWidth, g.atlasHeight, g.usedGlyphRects, g.freeGlyphRects, requests
                )!!
                assertEquals("${apk.name} ${info.name}: all 150 fit after growth", 0, out.unplaced.size)
                assertNull(UnityTmpAtlasGrowth.growHeight(payload, t, true, t.atlasHeight))
                println("GROWTH ${apk.name} ${info.name}: ${t.atlasWidth}x${t.atlasHeight} -> ${g.atlasWidth}x${g.atlasHeight}, placed ${out.placements.size}/150")
            }
        }
    }

    private fun tmpPayloads(apk: File): List<Pair<UnityTmpFontAssetInspector.TmpFontAssetInfo, ByteArray>> {
        val dir = createTempDir("tmp-payloads")
        try {
            val bundle = File(dir, "data.unity3d")
            ZipFile(apk).use { zip ->
                val entry = zip.getEntry("assets/bin/Data/data.unity3d")
                    ?: error("no data.unity3d in ${apk.name}")
                zip.getInputStream(entry).use { input ->
                    bundle.outputStream().use { input.copyTo(it) }
                }
            }
            val streamFile = File(dir, "bundle.stream")
            val decoded = streamFile.outputStream().use { out ->
                UnityFsBundleDecoder.decode(bundle, out)
            } ?: error("bundle decode failed for ${apk.name}")
            val membersDir = File(dir, "members").apply { mkdirs() }
            val members = decoded.blockInfo.nodes.mapIndexedNotNull { index, node ->
                if (node.size <= 0) return@mapIndexedNotNull null
                val file = File(membersDir, "member-$index")
                UnitySceneTextApkLocalizer.extractStreamRange(
                    streamFile, node.offset, node.size, file
                )
                node.path.substringAfterLast('/').lowercase() to file
            }
            val managers = members.firstOrNull { it.first == "globalgamemanagers.assets" }
                ?: error("no globalgamemanagers.assets in ${apk.name}")
            val managersInspection = managers.second.inputStream().use {
                UnitySerializedFileInspector.inspect(it, managers.second.length())
            } ?: error("managers not inspectable in ${apk.name}")
            val monoScriptClasses = UnityMonoBehaviourSceneText.indexMonoScriptClasses(
                managers.second, managersInspection
            )
            val containerName = Regex(
                "^(resources\\.assets|sharedassets\\d+\\.assets|level\\d+)(\\.split\\d+)?$"
            )
            val out = mutableListOf<Pair<UnityTmpFontAssetInspector.TmpFontAssetInfo, ByteArray>>()
            members.filter { containerName.matches(it.first) }.forEach { (_, file) ->
                val inspection = file.inputStream().use {
                    UnitySerializedFileInspector.inspect(it, file.length())
                } ?: return@forEach
                UnityTmpFontAssetInspector.inspectTmpFontAssets(file, inspection, monoScriptClasses)
                    .forEach { info ->
                        val obj = inspection.objectTable?.objects?.firstOrNull {
                            it.pathId == info.pathId
                        } ?: return@forEach
                        val payload = UnityMonoBehaviourSceneText.readPayload(file, obj)
                            ?: return@forEach
                        out += info to payload
                    }
            }
            return out
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun dynamicTmpFallbackSourceFontsCoverShapedFormsAfterMergeOnBothGames() {
        // Dynamic TMP font assets rasterize glyphs from their
        // m_SourceFontFile at runtime, so the Arabic font merge can serve
        // them only if the merged source font carries the pre-shaped
        // codepoints ArabicShaper emits (U+FE80-FEFC). This is the
        // end-to-end check for the dynamic path on the pinned games: run
        // the real merge, then resolve every dynamic asset's source font in
        // the rewritten bundle and require full shaped-forms coverage.
        // Static atlases stay honestly unsupported (no atlas regeneration).
        assertDynamicTmpFontsCoverShapedForms(
            fixtureApk("ARABIFY_NEONDROP_APK", "../build/unity6-game-inputs/NeonDrop.apk"),
            "neondrop-tmpdynamic"
        )
        assertDynamicTmpFontsCoverShapedForms(
            fixtureApk(
                "ARABIFY_FLAPPYBAPPY_APK",
                "../build/unity6-game-inputs/Flappy.Bappy.arm64-v8a.apk"
            ),
            "flappybappy-tmpdynamic"
        )
    }

    private fun assertDynamicTmpFontsCoverShapedForms(apk: File, workName: String) {
        val dir = createTempDir(workName)
        try {
            val fontOut = File(dir, "fonts.apk")
            val report = UnityFontCoverageApkLocalizer.tryMergeFontsInApk(
                apk, fontOut, File(dir, "font-work"), catalog("amiri-regular"),
                catalogLicenseText = catalogLicence("amiri-regular"),
            )
            assertNotNull("font merge must run on ${apk.name}", report)
            report!!
            assertTrue("expected at least one patched font", report.fontsPatched > 0)

            val bundle = File(dir, "data.unity3d")
            ZipFile(fontOut).use { zip ->
                val entry = zip.getEntry("assets/bin/Data/data.unity3d")
                    ?: error("merged APK lost data.unity3d")
                zip.getInputStream(entry).use { input ->
                    bundle.outputStream().use { input.copyTo(it) }
                }
            }
            val streamFile = File(dir, "bundle.stream")
            val decoded = streamFile.outputStream().use { out ->
                UnityFsBundleDecoder.decode(bundle, out)
            } ?: error("merged data.unity3d no longer decodes")
            val membersDir = File(dir, "members").apply { mkdirs() }
            val members = decoded.blockInfo.nodes.mapIndexedNotNull { index, node ->
                if (node.size <= 0) return@mapIndexedNotNull null
                val file = File(membersDir, "member-$index")
                UnitySceneTextApkLocalizer.extractStreamRange(
                    streamFile, node.offset, node.size, file
                )
                node.path.substringAfterLast('/').lowercase() to file
            }
            val managers = members.firstOrNull { it.first == "globalgamemanagers.assets" }
                ?: error("merged bundle lost globalgamemanagers.assets")
            val managersInspection = managers.second.inputStream().use {
                UnitySerializedFileInspector.inspect(it, managers.second.length())
            } ?: error("globalgamemanagers.assets no longer inspectable after merge")
            val monoScriptClasses = UnityMonoBehaviourSceneText.indexMonoScriptClasses(
                managers.second, managersInspection
            )

            val containerName = Regex(
                "^(resources\\.assets|sharedassets\\d+\\.assets|level\\d+)(\\.split\\d+)?$"
            )
            val dynamicAssets = mutableListOf<Triple<String, String, Long>>()
            val fontsByContainer = LinkedHashMap<String, Map<Long, UnityEmbeddedFont>>()
            members.filter { containerName.matches(it.first) }.forEach { (name, file) ->
                val inspection = file.inputStream().use {
                    UnitySerializedFileInspector.inspect(it, file.length())
                } ?: return@forEach
                if (inspection.typeTable == null || inspection.objectTable == null) {
                    return@forEach
                }
                UnityTmpFontAssetInspector.inspectTmpFontAssets(
                    file, inspection, monoScriptClasses
                ).filter {
                    it.population == UnityTmpFontAssetInspector.AtlasPopulation.DYNAMIC
                }.forEach { dynamicAssets += Triple(name, it.name, it.sourceFontPathId) }
                fontsByContainer[name] = UnitySerializedFontPatcher.scanEmbeddedFonts(
                    file, inspection.header, inspection.typeTable, inspection.objectTable
                ).associateBy { it.pathId }
            }

            assertTrue(
                "${apk.name}: expected at least one dynamic TMP asset after merge",
                dynamicAssets.isNotEmpty()
            )
            dynamicAssets.forEach { (container, name, sourcePathId) ->
                assertTrue(
                    "dynamic TMP asset $name in $container has no source font reference",
                    sourcePathId != 0L
                )
                val candidates = fontsByContainer.entries.mapNotNull { (where, fonts) ->
                    fonts[sourcePathId]?.let { where to it }
                }
                assertEquals(
                    "source font resolution for $name must be unambiguous",
                    1, candidates.size
                )
                val (where, font) = candidates.single()
                val missing = ArabicShaper.emittedCodepoints.count { cp ->
                    !font.profile.supports(cp)
                }
                assertEquals(
                    "dynamic TMP source font ${font.name} ($where) for $name must " +
                        "cover every pre-shaped codepoint after the merge",
                    0, missing
                )
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun tmpScan(
        apk: File,
        workName: String
    ): UnityTmpFontAssetInspector.TmpFontAssetApkScan {
        val dir = createTempDir(workName)
        try {
            return UnityTmpFontAssetInspector.inspectApkForTmpFontAssets(apk, dir)
                ?: error("TMP font asset scan returned no data for ${apk.name}")
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun flappyBappyMetadataV31Inventory() {
        val inventory = metadataInventory(
            fixtureApk(
                "ARABIFY_FLAPPYBAPPY_APK",
                "../build/unity6-game-inputs/Flappy.Bappy.arm64-v8a.apk"
            )
        )
        assertEquals(31, inventory.metadataVersion)
        assertEquals(9808, inventory.literalCount)
        assertTrue(
            "English-UI candidate count out of sane band: ${inventory.translatableEnglishCount}",
            inventory.translatableEnglishCount in 1000..9000
        )
    }

    private fun containsSubsequence(haystack: ByteArray, needle: ByteArray): Boolean {
        if (needle.isEmpty() || haystack.size < needle.size) return false
        outer@ for (i in 0..haystack.size - needle.size) {
            for (j in needle.indices) {
                if (haystack[i + j] != needle[j]) continue@outer
            }
            return true
        }
        return false
    }

    private fun forEachBundleMember(apk: File, visit: (String, ByteArray) -> Unit) {
        val dir = createTempDir("il2cpp-bundle")
        try {
            val bundle = File(dir, "data.unity3d")
            ZipFile(apk).use { zip ->
                val entry = zip.getEntry("assets/bin/Data/data.unity3d") ?: return
                zip.getInputStream(entry).use { input ->
                    bundle.outputStream().use { input.copyTo(it) }
                }
            }
            val stream = java.io.ByteArrayOutputStream()
            val decoded = UnityFsBundleDecoder.decode(bundle, stream) ?: return
            val blob = stream.toByteArray()
            decoded.blockInfo.nodes.forEach { node ->
                if (node.size <= 0 || node.offset < 0 ||
                    node.offset + node.size > blob.size
                ) return@forEach
                visit(node.path, blob.copyOfRange(node.offset.toInt(), (node.offset + node.size).toInt()))
            }
        } finally {
            dir.deleteRecursively()
        }
    }
}
