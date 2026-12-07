package com.omega.arabify

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

internal data class UnityFsRewriteReport(
    val nodePath: String,
    val oldNodeBytes: Long,
    val newNodeBytes: Long,
    val deltaBytes: Long,
    val shiftedNodeCount: Int,
    val blockCount: Int,
    val newFileBytes: Long
)

/**
 * Bounded, file-backed UnityFS writer: replaces exactly one directory node
 * (for example a patched SerializedFile) inside a UnityFS bundle and rebuilds
 * the container.
 *
 * Safety properties:
 * - The decompressed block stream is rebuilt with only the target node's byte
 *   range changed; every other node's bytes are re-compared after writing.
 * - Storage blocks are re-chunked and compressed with the same LZ4 block format
 *   the decoder reads (raw lz4-java blocks); blocks that do not compress are
 *   stored uncompressed, which Unity accepts.
 * - The block info keeps its original codec: NONE and LZ4 pass through, and
 *   LZMA block info is recompressed as Unity's raw LZMA1 layout (verified
 *   through the strict decoder round-trip).
 * - The rebuilt bundle is written to a sibling temporary file, decoded and
 *   byte-verified there, then atomically published. A failed write/verification
 *   never deletes or truncates an existing destination.
 *
 * Memory profile: decoded streams, the rebuilt stream and the compressed data
 * region all live in temporary files next to the output, so heap use stays at
 * one compression chunk (a few MiB) plus the directory tables, whatever the
 * bundle size. Before rebuilding, the disk-space gate accounts for the actual
 * decoded size and the four concurrent file-backed stream copies used by
 * rebuild and verification, plus bounded block-info/header overhead.
 *
 * The 16-byte block-info hash slot is written as truncated SHA-256 of the
 * decompressed stream. Unity uses this field as a cache hint; neither the
 * engine loader nor our own parser validates it, and no engine-side
 * integrity check depends on it.
 */
internal object UnityFsBundleRewriter {
    private const val BLOCK_CHUNK_BYTES = 4 * 1024 * 1024
    private const val COPY_BUFFER_BYTES = 1024 * 1024
    private const val MAX_NODE_BYTES = 256L * 1024L * 1024L

    /** One member replacement: heap bytes or a backing file (never both). */
    internal class NodeReplacement private constructor(
        val path: String,
        val size: Long,
        val bytes: ByteArray?,
        val file: File?,
        private val expectedSha256: ByteArray?
    ) {
        fun writeTo(out: java.io.OutputStream) {
            val data = bytes
            if (data != null) {
                out.write(data)
                return
            }

            val source = requireNotNull(file) { "مصدر بيانات العقدة البديلة غير موجود." }
            val expectedDigest = requireNotNull(expectedSha256) {
                "بصمة مصدر العقدة البديلة غير موجودة."
            }
            val digest = MessageDigest.getInstance("SHA-256")
            var copied = 0L
            source.inputStream().buffered().use { input ->
                val buffer = ByteArray(COPY_BUFFER_BYTES)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    copied = Math.addExact(copied, read.toLong())
                    require(copied <= size) {
                        "تغير حجم مصدر العقدة البديلة أثناء القراءة: $path"
                    }
                    digest.update(buffer, 0, read)
                    out.write(buffer, 0, read)
                }
            }
            require(copied == size && MessageDigest.isEqual(digest.digest(), expectedDigest)) {
                "تغير محتوى مصدر العقدة البديلة منذ تسجيله: $path"
            }
        }

        companion object {
            fun ofBytes(path: String, bytes: ByteArray) =
                NodeReplacement(path, bytes.size.toLong(), bytes, null, null)

            fun ofFile(path: String, file: File): NodeReplacement {
                val size = file.length()
                val digest = sha256OfFile(file)
                return NodeReplacement(path, size, null, file, digest)
            }
        }
    }

    fun rewriteNode(
        input: File,
        output: File,
        nodePath: String,
        replacement: ByteArray,
        limits: UnityFsDecodeLimits = UnityFsDecodeLimits(),
        maxHeapBytes: Long = Runtime.getRuntime().maxMemory(),
        availableDiskBytes: Long? = null
    ): UnityFsRewriteReport = rewriteNodesInternal(
        input, output, listOf(NodeReplacement.ofBytes(nodePath, replacement)),
        limits, maxHeapBytes, availableDiskBytes
    ).single()

    /**
     * Replaces several members in one pass: the bundle is decoded, rebuilt
     * and verified once no matter how many members change, so N scene
     * patches cost one bundle rebuild instead of N. Replacements are
     * file-backed, so patched members never sit in the heap.
     */
    fun rewriteNodes(
        input: File,
        output: File,
        replacements: Map<String, File>,
        limits: UnityFsDecodeLimits = UnityFsDecodeLimits(),
        maxHeapBytes: Long = Runtime.getRuntime().maxMemory(),
        availableDiskBytes: Long? = null
    ): List<UnityFsRewriteReport> {
        val inputCanonical = input.canonicalFile
        val outputCanonical = output.canonicalFile
        val list = replacements.map { (path, file) ->
            require(!Files.isSymbolicLink(file.toPath())) {
                "لا يجوز استخدام رابط رمزي كملف عقدة بديلة: $path"
            }
            require(file.isFile) { "ملف العقدة البديلة غير موجود: $path" }
            val canonicalFile = file.canonicalFile
            require(canonicalFile != inputCanonical) {
                "لا يجوز استخدام حزمة UnityFS الأصلية نفسها كبيانات عقدة بديلة: $path"
            }
            require(canonicalFile != outputCanonical) {
                "لا يجوز استخدام ملف الناتج نفسه كمصدر لعقدة بديلة: $path"
            }
            if (input.isFile) {
                require(!Files.isSameFile(file.toPath(), input.toPath())) {
                    "ملف العقدة البديلة يشير إلى حزمة UnityFS الأصلية نفسها: $path"
                }
            }
            if (output.exists()) {
                require(!Files.isSameFile(file.toPath(), output.toPath())) {
                    "ملف العقدة البديلة يشير إلى وجهة الناتج نفسها: $path"
                }
            }
            NodeReplacement.ofFile(path, file)
        }
        return rewriteNodesInternal(input, output, list, limits, maxHeapBytes, availableDiskBytes)
    }

    private fun rewriteNodesInternal(
        input: File,
        output: File,
        replacements: List<NodeReplacement>,
        limits: UnityFsDecodeLimits,
        maxHeapBytes: Long,
        availableDiskBytes: Long?
    ): List<UnityFsRewriteReport> {
        require(input.isFile) { "ملف UnityFS الأصلي غير موجود." }
        require(input.canonicalFile != output.canonicalFile) {
            "لا يمكن الكتابة فوق حزمة UnityFS الأصلية نفسها، حتى عبر مسار بديل."
        }
        require(replacements.isNotEmpty()) { "لا توجد عقد بديلة." }
        val replacementByPath = HashMap<String, NodeReplacement>(replacements.size)
        replacements.forEach { repl ->
            require(repl.size > 0) { "بيانات العقدة البديلة فارغة." }
            require(repl.size <= MAX_NODE_BYTES) { "بيانات العقدة البديلة تتجاوز الحد الآمن." }
            require(repl.path.isNotBlank() && repl.path.length <= 4096 && repl.path.none { it.isISOControl() }) {
                "مسار العقدة داخل الحزمة غير صالح."
            }
            require(replacementByPath.put(repl.path, repl) == null) { "مسار عقدة بديلة مكرر: " + repl.path }
        }

        val rewriteLimits = UnityFsRewriteMemoryBudget.constrain(limits, maxHeapBytes)

        val outputParent = output.absoluteFile.parentFile
            ?: error("مجلد الملف الناتج غير صالح.")
        require(outputParent.isDirectory || outputParent.mkdirs()) {
            "تعذر تجهيز مجلد الملف الناتج."
        }
        // availableDiskBytes is a test seam representing free space at entry.
        // The exact decoded working set is not known until UnityFS block info is
        // parsed, so the definitive preflight runs after originalStream is built.
        require((availableDiskBytes ?: outputParent.usableSpace) > 0L) {
            "مساحة التخزين المتاحة غير كافية لإعادة بناء الحزمة بأمان."
        }

        val workDir = Files.createTempDirectory(outputParent.toPath(), ".arabify-unityfs-").toFile()
        var temporaryOutput: File? = null
        try {
            // Parse header and block info exactly like the decoder does, and
            // stream the decoded blocks into a temp file (never the heap).
            val (header, rawHeader) = readBundleHeader(input)
            val blockInfo: UnityBlockInfo
            val originalStream = File(workDir, "original.stream")
            originalStream.outputStream().buffered().use { streamOut ->
                val result = UnityFsBundleDecoder.decode(input, streamOut, rewriteLimits)
                    ?: error("تعذر فك ترميز حزمة UnityFS الأصلية؛ لن نعيد بناء ما لا نستطيع قراءته.")
                blockInfo = result.blockInfo
            }
            val originalStreamSize = originalStream.length()

            val targets = replacements.map { repl ->
                repl to (blockInfo.nodes.singleOrNull { it.path == repl.path }
                    ?: error("لم يتم العثور على العقدة المطلوبة داخل الحزمة: " + repl.path))
            }.sortedBy { it.second.offset }
            val newStreamSize = targets.fold(originalStreamSize) { acc, (repl, target) ->
                Math.addExact(acc, repl.size - target.size)
            }
            require(newStreamSize in 1L..rewriteLimits.maxTotalDecodedBytes) {
                "حجم البيانات المفكوكة بعد إعادة البناء يتجاوز الحد الآمن."
            }

            // Calculate the rewritten directory before creating more files.
            // Its encoded size is deterministic from the block count and paths.
            val newNodeByPath = HashMap<String, UnityBundleNode>(blockInfo.nodes.size)
            run {
                var delta = 0L
                blockInfo.nodes.sortedBy { it.offset }.forEach { node ->
                    val shifted = node.copy(offset = node.offset + delta)
                    val repl = replacementByPath[node.path]
                    val updated = if (repl != null) {
                        delta += repl.size - node.size
                        shifted.copy(size = repl.size)
                    } else {
                        shifted
                    }
                    newNodeByPath[node.path] = updated
                }
            }
            val newNodes = blockInfo.nodes.map { newNodeByPath.getValue(it.path) }
            require(UnityBundleNodeSafety.validateNodeLayout(newNodes, newStreamSize)) {
                "تخطيط العقد الجديد داخل الحزمة غير آمن."
            }

            val infoCodec = unityCompressionCodecFromFlags(header.flags)
                ?: error("ترميز بيانات الحزمة غير مدعوم.")
            val newBlockCount = 1L + (newStreamSize - 1L) / BLOCK_CHUNK_BYTES
            val estimatedInfoBytes = estimateBlockInfoBytes(newBlockCount, newNodes)
            require(estimatedInfoBytes in 1L..rewriteLimits.maxBlockInfoBytes) {
                "جدول فهرس الحزمة المعاد بناؤه يتجاوز الحد الآمن."
            }
            val compressedInfoUpperBound = estimateCompressedBlockInfoBytes(estimatedInfoBytes, infoCodec)
            val requiredRemainingDiskBytes = Math.addExact(
                Math.multiplyExact(newStreamSize, 4L),
                Math.addExact(compressedInfoUpperBound, header.headerSize.toLong() + 32L)
            )
            val availableAfterOriginal = availableDiskBytes?.let {
                (it - originalStreamSize).coerceAtLeast(0L)
            } ?: outputParent.usableSpace
            require(availableAfterOriginal >= requiredRemainingDiskBytes) {
                "مساحة التخزين المتاحة لا تكفي لملفات إعادة البناء والتحقق المؤقتة."
            }

            // Rebuild the decompressed stream as a file with only the target
            // range replaced.
            val newStream = File(workDir, "new.stream")
            newStream.outputStream().buffered().use { streamOut ->
                var cursor = 0L
                targets.forEach { (repl, target) ->
                    require(target.offset >= cursor) { "ترتيب العقد داخل الحزمة الأصلية غير آمن." }
                    copyFileRange(originalStream, cursor, target.offset - cursor, streamOut)
                    repl.writeTo(streamOut)
                    cursor = target.offset + target.size
                }
                copyFileRange(originalStream, cursor, originalStreamSize - cursor, streamOut)
            }
            require(newStream.length() == newStreamSize) { "حجم التدفق المعاد بناؤه غير متوقع." }

            // Re-chunk and compress storage blocks into a temp data file,
            // keeping only the small block table in heap.
            val lz4Factory = net.jpountz.lz4.LZ4Factory.fastestInstance()
            val compressor = lz4Factory.fastCompressor()
            val newBlocks = mutableListOf<UnityStorageBlock>()
            val dataRegion = File(workDir, "blocks.data")
            RandomAccessFile(newStream, "r").use { streamIn ->
                dataRegion.outputStream().buffered().use { dataOut ->
                    var cursor = 0L
                    while (cursor < newStreamSize) {
                        val chunkSize = minOf(BLOCK_CHUNK_BYTES.toLong(), newStreamSize - cursor).toInt()
                        val chunk = ByteArray(chunkSize)
                        streamIn.seek(cursor)
                        streamIn.readFully(chunk)
                        val maxCompressed = compressor.maxCompressedLength(chunkSize)
                        val compressed = ByteArray(maxCompressed)
                        val written = compressor.compress(chunk, 0, chunkSize, compressed, 0, maxCompressed)
                        if (written >= chunkSize) {
                            newBlocks += UnityStorageBlock(chunkSize.toLong(), chunkSize.toLong(), 0)
                            dataOut.write(chunk)
                        } else {
                            newBlocks += UnityStorageBlock(chunkSize.toLong(), written.toLong(), 2)
                            dataOut.write(compressed, 0, written)
                        }
                        cursor += chunkSize
                    }
                }
            }

            // Rebuild the block-info buffer (big-endian, same layout the parser
            // reads). The 16-byte hash slot is a Unity cache hint: the engine
            // loader does not validate it and neither does our strict parser.
            // SHA-256 truncated to the field width keeps it deterministic.
            val hash = sha256OfFile(newStream).copyOf(16)
            val infoBytes = buildBlockInfo(hash, newBlocks, newNodes)
            require(infoBytes.size.toLong() == estimatedInfoBytes) {
                "حجم جدول فهرس الحزمة لا يطابق تقدير مساحة التخزين."
            }
            require(infoBytes.size.toLong() <= rewriteLimits.maxBlockInfoBytes) {
                "جدول فهرس الحزمة المعاد بناؤه يتجاوز الحد الآمن."
            }

            // Compress the block info with the original codec where we support
            // writing it.
            val compressedInfo = when (infoCodec) {
                UnityCompressionCodec.NONE -> infoBytes
                UnityCompressionCodec.LZ4_BLOCK -> {
                    val max = compressor.maxCompressedLength(infoBytes.size)
                    val buffer = ByteArray(max)
                    val written = compressor.compress(infoBytes, 0, infoBytes.size, buffer, 0, max)
                    buffer.copyOf(written)
                }
                UnityCompressionCodec.LZMA_ALONE ->
                    lzmaCompressUnityBlockInfo(infoBytes, rewriteLimits.maxLzmaMemoryBytes)
            }
            require(compressedInfo.size.toLong() <= compressedInfoUpperBound) {
                "حجم فهرس UnityFS المضغوط تجاوز حد مساحة التخزين المتوقع."
            }

            // File layout (block info at start or at end), computed before
            // writing so the declared size is known up front.
            val alignedHeaderEnd = if (UnityFsBundleDecoder.unityFsNeedsHeaderAlignment(header)) {
                UnityFsBundleDecoder.unityFsAlign16(header.headerSize.toLong())
            } else {
                header.headerSize.toLong()
            }
            val padDataStart = (header.flags and UnityFsBundleDecoder.FLAG_BLOCK_INFO_NEEDS_PADDING_AT_START) != 0L
            fun pad16(position: Long): Long = (16L - (position % 16L)) % 16L
            val dataLength = dataRegion.length()
            val declaredSize: Long
            val infoFirst = !header.blocksInfoAtEnd
            if (infoFirst) {
                val afterInfo = alignedHeaderEnd + compressedInfo.size
                declaredSize = afterInfo + (if (padDataStart) pad16(afterInfo) else 0L) + dataLength
            } else {
                val dataStart = alignedHeaderEnd + (if (padDataStart) pad16(alignedHeaderEnd) else 0L)
                declaredSize = dataStart + dataLength + compressedInfo.size
            }

            // Patch declaredSize / info sizes into the header copy (last 20
            // bytes) before writing it once.
            val patchedHeader = rawHeader.copyOf()
            val headerBuffer = ByteBuffer.wrap(patchedHeader).order(ByteOrder.BIG_ENDIAN)
            headerBuffer.putLong(header.headerSize - 20, declaredSize)
            headerBuffer.putInt(header.headerSize - 12, compressedInfo.size)
            headerBuffer.putInt(header.headerSize - 8, infoBytes.size)

            temporaryOutput = Files.createTempFile(
                outputParent.toPath(), ".arabify-unityfs-", ".tmp"
            ).toFile()
            temporaryOutput.outputStream().buffered().use { fileOut ->
                fileOut.write(patchedHeader)
                repeat((alignedHeaderEnd - header.headerSize).toInt()) { fileOut.write(0) }
                if (infoFirst) {
                    fileOut.write(compressedInfo)
                    if (padDataStart) {
                        val position = alignedHeaderEnd + compressedInfo.size
                        repeat(pad16(position).toInt()) { fileOut.write(0) }
                    }
                    copyFileRange(dataRegion, 0L, dataLength, fileOut)
                } else {
                    if (padDataStart) {
                        repeat(pad16(alignedHeaderEnd).toInt()) { fileOut.write(0) }
                    }
                    copyFileRange(dataRegion, 0L, dataLength, fileOut)
                    fileOut.write(compressedInfo)
                }
            }
            require(temporaryOutput.length() == declaredSize) {
                "حجم الحزمة المعاد بناؤها لا يطابق الحجم المعلن."
            }

            val reports = targets.map { (repl, target) ->
                UnityFsRewriteReport(
                    nodePath = repl.path,
                    oldNodeBytes = target.size,
                    newNodeBytes = repl.size,
                    deltaBytes = repl.size - target.size,
                    shiftedNodeCount = blockInfo.nodes.count { it.offset > target.offset },
                    blockCount = newBlocks.size,
                    newFileBytes = declaredSize
                )
            }
            verifyRewrittenBundle(
                temporaryOutput, rewriteLimits, blockInfo, originalStream,
                replacements, newStream, workDir
            )
            Files.move(
                temporaryOutput.toPath(),
                output.absoluteFile.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING
            )
            temporaryOutput = null
            return reports
        } finally {
            temporaryOutput?.delete()
            workDir.deleteRecursively()
        }
    }

    /**
     * Compresses block info the way Unity writes it: a raw LZMA1 stream
     * prefixed with only the 5-byte properties/dictionary header. XZ for Java
     * emits the LZMA-alone container (which adds an 8-byte uncompressed-size
     * field after the properties), so the size field is stripped back out;
     * the block metadata already carries the size. The preset is the highest
     * whose encoder fits the LZMA memory budget. Output round-trips through
     * the same strict decoder path that reads Unity-produced bundles.
     */
    private fun lzmaCompressUnityBlockInfo(data: ByteArray, memoryBudgetBytes: Long): ByteArray {
        var options: org.tukaani.xz.LZMA2Options? = null
        for (preset in 9 downTo 0) {
            val candidate = org.tukaani.xz.LZMA2Options(preset)
            val encoderBytes = 2L * candidate.dictSize + 2L * 1024L * 1024L
            if (encoderBytes <= memoryBudgetBytes) {
                options = candidate
                break
            }
        }
        requireNotNull(options) { "ميزانية الذاكرة لا تسمح بضغط فهرس الحزمة بترميز LZMA بأمان." }
        val alone = ByteArrayOutputStream()
        val lzmaOut = org.tukaani.xz.LZMAOutputStream(alone, options, data.size.toLong())
        lzmaOut.write(data)
        lzmaOut.finish()
        val bytes = alone.toByteArray()
        require(bytes.size >= 13) { "ناتج ترميز LZMA أقصر من ترويسته." }
        val stripped = ByteArray(bytes.size - 8)
        System.arraycopy(bytes, 0, stripped, 0, 5)
        System.arraycopy(bytes, 13, stripped, 5, bytes.size - 13)
        return stripped
    }

    private fun readBundleHeader(input: File): Pair<UnityArchiveHeader, ByteArray> {
        val prefix = ByteArray(minOf(input.length(), 1024L).toInt())
        RandomAccessFile(input, "r").use { it.seek(0L); it.readFully(prefix) }
        val header = UnityArchiveHeaderParser.parse(prefix, input.length())
            ?: error("ترويسة UnityFS غير صالحة.")
        require(header.signature == "UnityFS") { "إعادة البناء مدعومة لحزم UnityFS فقط." }
        return header to prefix.copyOf(header.headerSize)
    }

    private fun estimateBlockInfoBytes(
        blockCount: Long,
        nodes: List<UnityBundleNode>
    ): Long {
        require(blockCount > 0L)
        var size = Math.addExact(24L, Math.multiplyExact(blockCount, 10L))
        nodes.forEach { node ->
            val pathBytes = node.path.toByteArray(Charsets.UTF_8).size.toLong()
            size = Math.addExact(size, Math.addExact(21L, pathBytes))
        }
        return size
    }

    private fun estimateCompressedBlockInfoBytes(
        infoBytes: Long,
        codec: UnityCompressionCodec
    ): Long = when (codec) {
        UnityCompressionCodec.NONE -> infoBytes
        UnityCompressionCodec.LZ4_BLOCK ->
            Math.addExact(infoBytes, Math.addExact(infoBytes / 255L, 16L))
        // Conservative bound for the raw LZMA1 block-info encoder output.
        UnityCompressionCodec.LZMA_ALONE ->
            Math.addExact(Math.multiplyExact(infoBytes, 2L), 64L)
    }

    private fun buildBlockInfo(
        hash: ByteArray,
        blocks: List<UnityStorageBlock>,
        nodes: List<UnityBundleNode>
    ): ByteArray {
        val infoRaw = ByteArrayOutputStream()
        fun be32(value: Long) {
            require(value in 1..0xffffffffL)
            infoRaw.write(ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(value.toInt()).array())
        }
        infoRaw.write(hash)
        be32(blocks.size.toLong())
        blocks.forEach { block ->
            be32(block.uncompressedSize)
            be32(block.compressedSize)
            infoRaw.write(ByteBuffer.allocate(2).order(ByteOrder.BIG_ENDIAN).putShort(block.flags.toShort()).array())
        }
        be32(nodes.size.toLong())
        nodes.forEach { node ->
            infoRaw.write(ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN).putLong(node.offset).array())
            infoRaw.write(ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN).putLong(node.size).array())
            infoRaw.write(ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(node.flags.toInt()).array())
            infoRaw.write(node.path.toByteArray(Charsets.UTF_8))
            infoRaw.write(0)
        }
        return infoRaw.toByteArray()
    }

    private fun sha256OfFile(file: File): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(COPY_BUFFER_BYTES)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest()
    }

    private fun copyFileRange(source: File, offset: Long, length: Long, out: java.io.OutputStream) {
        if (length == 0L) return
        require(offset >= 0L && length > 0L && offset <= source.length() - length) {
            "نطاق النسخ خارج حدود ملف التدفق."
        }
        RandomAccessFile(source, "r").use { input ->
            input.seek(offset)
            val buffer = ByteArray(minOf(COPY_BUFFER_BYTES.toLong(), length).toInt())
            var remaining = length
            while (remaining > 0L) {
                val read = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                if (read < 0) error("نهاية ملف التدفق قبل اكتمال النسخ.")
                out.write(buffer, 0, read)
                remaining -= read
            }
        }
    }

    private fun verifyRewrittenBundle(
        output: File,
        limits: UnityFsDecodeLimits,
        originalInfo: UnityBlockInfo,
        originalStream: File,
        replacements: List<NodeReplacement>,
        expectedStream: File,
        workDir: File
    ) {
        val actualStream = File(workDir, "verify.stream")
        val decoded = actualStream.outputStream().buffered().use { streamOut ->
            UnityFsBundleDecoder.decode(output, streamOut, limits)
        } ?: error("فشل التحقق: الحزمة الناتجة لا تُفك بفكّاك UnityFS.")
        require(actualStream.length() == expectedStream.length()) {
            "فشل التحقق: حجم البيانات المفكوكة من الحزمة الناتجة لا يطابق المتوقع."
        }
        require(fileContentsEqual(actualStream, expectedStream)) {
            "فشل التحقق: البيانات المفكوكة من الحزمة الناتجة لا تطابق المتوقع."
        }
        require(decoded.blockInfo.nodes.size == originalInfo.nodes.size) {
            "فشل التحقق: عدد العقد تغيّر."
        }
        require(UnityBundleNodeSafety.validateNodeLayout(decoded.blockInfo.nodes, actualStream.length())) {
            "فشل التحقق: تخطيط العقد الناتج غير آمن."
        }
        // Index once: repeatedly calling single { path == ... } for every original
        // node made verification quadratic on bundles with large directory tables.
        val newNodesByPath = HashMap<String, UnityBundleNode>(decoded.blockInfo.nodes.size)
        decoded.blockInfo.nodes.forEach { node ->
            require(newNodesByPath.put(node.path, node) == null) {
                "فشل التحقق: مسار عقدة مكرر في الحزمة الناتجة."
            }
        }
        require(newNodesByPath.size == originalInfo.nodes.size) {
            "فشل التحقق: عدد مسارات العقد الناتجة لا يطابق الأصل."
        }

        replacements.forEach { repl ->
            val target = newNodesByPath[repl.path]
                ?: error("فشل التحقق: العقدة الهدف غابت من الحزمة الناتجة.")
            require(target.size == repl.size) {
                "فشل التحقق: حجم العقدة الهدف غير صحيح."
            }
            val data = repl.bytes
            if (data != null) {
                require(fileRangeEqualsArray(actualStream, target.offset, data)) {
                    "فشل التحقق: محتوى العقدة الهدف لا يطابق البيانات البديلة."
                }
            } else {
                val source = requireNotNull(repl.file) { "فشل التحقق: مصدر بيانات العقدة البديلة غير موجود." }
                require(fileRangesEqual(actualStream, target.offset, source, 0L, repl.size)) {
                    "فشل التحقق: محتوى العقدة الهدف لا يطابق البيانات البديلة."
                }
            }
        }
        val replacedPaths = replacements.mapTo(HashSet()) { it.path }
        originalInfo.nodes.forEach { oldNode ->
            if (oldNode.path in replacedPaths) return@forEach
            val newNode = newNodesByPath[oldNode.path]
                ?: error("فشل التحقق: عقدة أصلية غابت من الحزمة الناتجة (" + oldNode.path + ").")
            require(newNode.size == oldNode.size) { "فشل التحقق: حجم عقدة غير مستهدفة تغيّر." }
            require(
                fileRangesEqual(
                    originalStream, oldNode.offset, actualStream, newNode.offset, oldNode.size
                )
            ) { "فشل التحقق: محتوى عقدة غير مستهدفة تغيّر (" + oldNode.path + ")." }
        }
        actualStream.delete()
    }

    /** Chunked whole-file comparison; no per-node slices, no heap copies. */
    private fun fileContentsEqual(left: File, right: File): Boolean {
        if (left.length() != right.length()) return false
        left.inputStream().buffered().use { leftIn ->
            right.inputStream().buffered().use { rightIn ->
                val leftBuffer = ByteArray(COPY_BUFFER_BYTES)
                val rightBuffer = ByteArray(COPY_BUFFER_BYTES)
                while (true) {
                    val leftRead = leftIn.read(leftBuffer)
                    val rightRead = rightIn.read(rightBuffer)
                    if (leftRead != rightRead) return false
                    if (leftRead < 0) return true
                    for (index in 0 until leftRead) {
                        if (leftBuffer[index] != rightBuffer[index]) return false
                    }
                }
            }
        }
    }

    /** Compares a file range against an in-memory array, chunked. */
    private fun fileRangeEqualsArray(file: File, offset: Long, expected: ByteArray): Boolean {
        if (offset < 0L || offset > file.length() - expected.size) return false
        RandomAccessFile(file, "r").use { input ->
            input.seek(offset)
            val buffer = ByteArray(minOf(COPY_BUFFER_BYTES, expected.size))
            var position = 0
            while (position < expected.size) {
                val read = input.read(buffer, 0, minOf(buffer.size, expected.size - position))
                if (read < 0) return false
                for (index in 0 until read) {
                    if (buffer[index] != expected[position + index]) return false
                }
                position += read
            }
        }
        return true
    }

    /** Compares two validated file ranges, chunked. */
    private fun fileRangesEqual(
        left: File,
        leftOffset: Long,
        right: File,
        rightOffset: Long,
        length: Long
    ): Boolean {
        if (leftOffset < 0L || rightOffset < 0L || length < 0L) return false
        if (length > left.length() || length > right.length()) return false
        if (leftOffset > left.length() - length || rightOffset > right.length() - length) return false
        if (length == 0L) return true
        RandomAccessFile(left, "r").use { leftIn ->
            RandomAccessFile(right, "r").use { rightIn ->
                leftIn.seek(leftOffset)
                rightIn.seek(rightOffset)
                val leftBuffer = ByteArray(minOf(COPY_BUFFER_BYTES.toLong(), length).toInt())
                val rightBuffer = ByteArray(leftBuffer.size)
                var remaining = length
                while (remaining > 0L) {
                    val want = minOf(leftBuffer.size.toLong(), remaining).toInt()
                    val leftRead = leftIn.read(leftBuffer, 0, want)
                    val rightRead = rightIn.read(rightBuffer, 0, want)
                    if (leftRead != rightRead || leftRead < 0) return false
                    for (index in 0 until leftRead) {
                        if (leftBuffer[index] != rightBuffer[index]) return false
                    }
                    remaining -= leftRead
                }
            }
        }
        return true
    }
}
