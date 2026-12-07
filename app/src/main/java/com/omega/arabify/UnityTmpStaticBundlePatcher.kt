package com.omega.arabify

import java.io.File
import java.io.RandomAccessFile

/**
 * Applies the static-atlas Arabic build to a UnityFS bundle: for each target
 * TMP font asset it patches the asset object, its Texture2D and the materials
 * sharing that atlas inside the SerializedFile member, appends the taller
 * atlas to the matching .resS member and rebuilds the bundle once with
 * UnityFsBundleRewriter. A target that cannot be built is skipped with its
 * reason; the others still apply.
 */
internal object UnityTmpStaticBundlePatcher {
    data class Target(val serializedMemberName: String, val tmpPathId: Long)

    data class TargetReport(
        val target: Target,
        val addedUnicodes: List<Int>,
        val skipped: List<Int>,
        val newAtlasHeight: Int,
        val materialsPatched: Int,
    )

    data class Report(val patched: List<TargetReport>, val refused: List<Pair<Target, String>>, val outputBytes: Long)

    /** Single-target convenience used by the earlier tests. */
    fun patch(
        bundle: File,
        output: File,
        serializedMemberName: String,
        tmpPathId: Long,
        fontBytes: ByteArray,
        codepoints: Collection<Int>,
        workDir: File,
    ): TargetReport? = patchAll(
        bundle, output, listOf(Target(serializedMemberName, tmpPathId)), fontBytes, codepoints, workDir
    )?.patched?.singleOrNull()

    fun patchAll(
        bundle: File,
        output: File,
        targets: List<Target>,
        fontBytes: ByteArray,
        codepoints: Collection<Int>,
        workDir: File,
    ): Report? {
        workDir.mkdirs()
        val stream = File(workDir, "bundle.stream")
        val decoded = stream.outputStream().use { UnityFsBundleDecoder.decode(bundle, it) } ?: return null
        fun nodeFor(name: String) = decoded.blockInfo.nodes.firstOrNull {
            it.size > 0 && it.path.substringAfterLast('/').equals(name, ignoreCase = true)
        }
        val serializedFiles = HashMap<String, File>() // node path -> current version
        val resSFiles = HashMap<String, File>()
        val patched = ArrayList<TargetReport>()
        val refused = ArrayList<Pair<Target, String>>()
        var counter = 0

        fun currentSerialized(node: UnityBundleNode): File = serializedFiles.getOrPut(node.path) {
            File(workDir, "ser-${counter++}.assets").also {
                UnitySceneTextApkLocalizer.extractStreamRange(stream, node.offset, node.size, it)
            }
        }

        fun currentResS(node: UnityBundleNode): File = resSFiles.getOrPut(node.path) {
            File(workDir, "ress-${counter++}.resS").also {
                UnitySceneTextApkLocalizer.extractStreamRange(stream, node.offset, node.size, it)
            }
        }

        targets.forEach targetLoop@{ target ->
            fun refuse(reason: String) { refused += target to reason }
            val serializedNode = nodeFor(target.serializedMemberName) ?: return@targetLoop refuse("member missing")
            val serialized = currentSerialized(serializedNode)
            val inspection = serialized.inputStream().use {
                UnitySerializedFileInspector.inspect(it, serialized.length())
            } ?: return@targetLoop refuse("member not inspectable")
            val typeTable = inspection.typeTable ?: return@targetLoop refuse("no type table")
            val table = inspection.objectTable ?: return@targetLoop refuse("no object table")
            val tmpObject = table.objects.firstOrNull { it.pathId == target.tmpPathId }
                ?: return@targetLoop refuse("object missing")
            val tmpPayload = UnityMonoBehaviourSceneText.readPayload(serialized, tmpObject)
                ?: return@targetLoop refuse("payload unreadable")
            val modeOffset = (0..600).firstOrNull { UnityTmpStaticFontTables.parse(tmpPayload, it, true) != null }
                ?: return@targetLoop refuse("not a readable static TMP asset")
            val tables = UnityTmpStaticFontTables.parse(tmpPayload, modeOffset, true)!!
            val atlasRef = tables.atlasTextures.singleOrNull()?.takeIf { it.fileId == 0 }
                ?: return@targetLoop refuse("atlas is not a single local texture")
            val texObject = table.objects.firstOrNull { it.pathId == atlasRef.pathId }
                ?: return@targetLoop refuse("atlas texture missing")
            val texPayload = UnityMonoBehaviourSceneText.readPayload(serialized, texObject)
                ?: return@targetLoop refuse("texture unreadable")
            val texInfo = UnityTexture2DStreamed.parse(texPayload)
                ?: return@targetLoop refuse("texture is not a streamed Alpha8 atlas")
            if (texInfo.width != tables.atlasWidth || texInfo.height != tables.atlasHeight) {
                return@targetLoop refuse("atlas size differs from its texture (shared or already grown)")
            }
            val resSNode = nodeFor(texInfo.streamPath) ?: return@targetLoop refuse("resS member missing")
            val resS = currentResS(resSNode)
            if (texInfo.streamOffset < 0 || texInfo.streamOffset + texInfo.streamSize > resS.length()) {
                return@targetLoop refuse("stream range outside resS")
            }
            val oldAtlas = ByteArray(texInfo.streamSize)
            RandomAccessFile(resS, "r").use { it.seek(texInfo.streamOffset); it.readFully(oldAtlas) }

            val newHeight = tables.atlasHeight * 2
            val built = UnityTmpStaticAtlasBuilder.build(
                tmpPayload, true, oldAtlas, fontBytes, codepoints, newHeight
            ) ?: return@targetLoop refuse("nothing to add or builder refused")

            val newResS = File(workDir, "ress-${counter++}.resS")
            val newOffset = (resS.length() + 15L) / 16L * 16L
            resS.inputStream().buffered().use { input ->
                newResS.outputStream().buffered().use { out ->
                    input.copyTo(out)
                    out.write(ByteArray((newOffset - resS.length()).toInt()))
                    out.write(built.atlas)
                }
            }
            val newTex = UnityTexture2DStreamed.withHeight(texPayload, texInfo, newHeight, newOffset)
                ?: return@targetLoop refuse("texture resize refused")

            var current = serialized
            fun replace(pathId: Long, payload: ByteArray): Boolean {
                val insp = current.inputStream().use { UnitySerializedFileInspector.inspect(it, current.length()) }
                    ?: return false
                val next = File(workDir, "ser-${counter++}.assets")
                val ok = UnitySerializedObjectReplacer.replacePayload(
                    current, next, insp.header, insp.typeTable ?: return false,
                    insp.objectTable ?: return false, pathId, payload
                )
                if (ok) current = next
                return ok
            }
            if (!replace(target.tmpPathId, built.tmpPayload)) return@targetLoop refuse("tmp object replace failed")
            if (!replace(atlasRef.pathId, newTex)) return@targetLoop refuse("texture object replace failed")
            var materials = 0
            val afterObjects = current.inputStream().use { UnitySerializedFileInspector.inspect(it, current.length()) }
                ?: return@targetLoop refuse("reinspect failed")
            for (o in afterObjects.objectTable!!.objects.filter { it.byteSize < 4096 }) {
                val payload = UnityMonoBehaviourSceneText.readPayload(current, o) ?: continue
                val updated = UnityMaterialTextureSize.growHeight(payload, atlasRef.pathId, texInfo.height, newHeight)
                    ?: return@targetLoop refuse("material layout surprise")
                if (updated === payload) continue
                if (!replace(o.pathId, updated)) return@targetLoop refuse("material replace failed")
                materials++
            }
            serializedFiles[serializedNode.path] = current
            resSFiles[resSNode.path] = newResS
            patched += TargetReport(target, built.addedUnicodes, built.skipped, newHeight, materials)
        }

        if (patched.isEmpty()) return Report(patched, refused, 0L)
        val replacements = LinkedHashMap<String, File>()
        serializedFiles.forEach { (path, file) -> replacements[path] = file }
        resSFiles.forEach { (path, file) -> replacements[path] = file }
        // only members that really changed
        val changedPaths = patched.flatMap { listOfNotNull(nodeFor(it.target.serializedMemberName)?.path) }.toSet() +
            resSFiles.keys.filter { resSFiles[it]!!.name.startsWith("ress-") && patchedResS(it, resSFiles, stream, decoded) }
        replacements.keys.retainAll(changedPaths)
        UnityFsBundleRewriter.rewriteNodes(bundle, output, replacements)
        return Report(patched, refused, output.length())
    }

    private fun patchedResS(
        path: String, files: Map<String, File>, stream: File, decoded: UnityFsDecodeResult
    ): Boolean {
        val node = decoded.blockInfo.nodes.first { it.path == path }
        return files.getValue(path).length() != node.size
    }
}
