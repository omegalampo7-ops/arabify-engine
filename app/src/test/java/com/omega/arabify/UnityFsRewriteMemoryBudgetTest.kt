package com.omega.arabify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class UnityFsRewriteMemoryBudgetTest {
    private val mib = 1024L * 1024L

    @Test
    fun keepsCallerHardCeilingForTheFileBackedStream() {
        val result = UnityFsRewriteMemoryBudget.constrain(
            UnityFsDecodeLimits(),
            maxHeapBytes = 256L * mib
        )

        // File-backed stream: heap no longer caps the total decoded size.
        assertEquals(512L * mib, result.maxTotalDecodedBytes)
        // Per-block buffers stay heap-derived.
        assertEquals(32L * mib, result.maxDecodedBlockBytes)
        assertEquals(32L * mib, result.maxCompressedBlockBytes)
        assertEquals(16L * mib, result.maxBlockInfoBytes)
        assertEquals(32L * mib, result.maxLzmaMemoryBytes)
        assertEquals(64L * mib, result.maxWorkingSetBytes)
    }

    @Test
    fun keepsHardBlockBufferCeilingEvenOnLargeHeap() {
        val result = UnityFsRewriteMemoryBudget.constrain(
            UnityFsDecodeLimits(),
            maxHeapBytes = 2L * 1024L * mib
        )

        assertEquals(32L * mib, result.maxDecodedBlockBytes)
        assertEquals(32L * mib, result.maxCompressedBlockBytes)
        assertEquals(512L * mib, result.maxTotalDecodedBytes)
    }

    @Test
    fun derivesBlockBuffersFromHeapOnSmallHeaps() {
        val result = UnityFsRewriteMemoryBudget.constrain(
            UnityFsDecodeLimits(),
            maxHeapBytes = 64L * mib
        )

        assertEquals(8L * mib, result.maxDecodedBlockBytes)
        assertEquals(8L * mib, result.maxCompressedBlockBytes)
        assertEquals(512L * mib, result.maxTotalDecodedBytes)
    }

    @Test
    fun neverRaisesCallerProvidedBudgets() {
        val supplied = UnityFsDecodeLimits(
            maxCompressedBlockBytes = 2L * mib,
            maxDecodedBlockBytes = 3L * mib,
            maxTotalDecodedBytes = 4L * mib,
            maxBlockInfoBytes = 5L * mib,
            maxLzmaMemoryBytes = 6L * mib,
            maxWorkingSetBytes = 7L * mib
        )

        val result = UnityFsRewriteMemoryBudget.constrain(
            supplied,
            maxHeapBytes = 512L * mib
        )

        assertEquals(2L * mib, result.maxCompressedBlockBytes)
        assertEquals(3L * mib, result.maxDecodedBlockBytes)
        assertEquals(4L * mib, result.maxTotalDecodedBytes)
        assertEquals(7L * mib / 4L, result.maxBlockInfoBytes)
        assertEquals(7L * mib / 2L, result.maxLzmaMemoryBytes)
        assertEquals(7L * mib, result.maxWorkingSetBytes)
    }

    @Test
    fun rejectsHeapsBelowTheSupportedMinimum() {
        assertThrows(IllegalArgumentException::class.java) {
            UnityFsRewriteMemoryBudget.constrain(
                UnityFsDecodeLimits(),
                maxHeapBytes = 16L * mib
            )
        }
    }
}
