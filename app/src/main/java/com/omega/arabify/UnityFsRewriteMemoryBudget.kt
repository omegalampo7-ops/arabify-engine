package com.omega.arabify

/**
 * Applies conservative heap-derived limits to the UnityFS write path.
 *
 * UnityFsBundleRewriter is file-backed: decoded streams, the rebuilt stream
 * and the compressed data region live in temporary files, so the total
 * decoded size is bounded by the caller's hard ceiling (512 MiB by default)
 * and by a free disk-space gate in the writer, no longer by the app heap.
 * Heap-derived caps remain for what still touches the heap: per-block
 * compression buffers and the directory/block tables. A caller's smaller
 * budgets are never raised.
 */
internal object UnityFsRewriteMemoryBudget {
    private const val MIN_SUPPORTED_HEAP_BYTES = 32L * 1024L * 1024L
    private const val MAX_BLOCK_BUFFER_BYTES = 32L * 1024L * 1024L
    private const val MIN_BLOCK_BUFFER_BYTES = 4L * 1024L * 1024L
    private const val HEAP_BLOCK_DIVISOR = 8L

    fun constrain(
        limits: UnityFsDecodeLimits,
        maxHeapBytes: Long = Runtime.getRuntime().maxMemory()
    ): UnityFsDecodeLimits {
        require(maxHeapBytes >= MIN_SUPPORTED_HEAP_BYTES) {
            "ذاكرة التطبيق المتاحة صغيرة جدًا لإعادة كتابة حزم UnityFS بأمان."
        }

        val workingSetBytes = minOf(limits.maxWorkingSetBytes, maxHeapBytes / 4L)
        require(workingSetBytes >= 4L * 1024L * 1024L) {
            "ميزانية الذاكرة لا تسمح بإعادة كتابة حزمة UnityFS بأمان."
        }
        // One decoded block and one compressed block may be live at once.
        val blockBytes = minOf(
            limits.maxDecodedBlockBytes,
            MAX_BLOCK_BUFFER_BYTES,
            maxOf(MIN_BLOCK_BUFFER_BYTES, maxHeapBytes / HEAP_BLOCK_DIVISOR)
        )

        return limits.copy(
            maxCompressedBlockBytes = minOf(limits.maxCompressedBlockBytes, blockBytes),
            maxDecodedBlockBytes = blockBytes,
            // File-backed: the heap no longer caps the total decoded stream.
            // The caller's ceiling (default 512 MiB) is preserved, never raised.
            maxTotalDecodedBytes = limits.maxTotalDecodedBytes,
            maxBlockInfoBytes = minOf(limits.maxBlockInfoBytes, workingSetBytes / 4L),
            maxLzmaMemoryBytes = minOf(limits.maxLzmaMemoryBytes, workingSetBytes / 2L),
            maxWorkingSetBytes = workingSetBytes
        )
    }
}
