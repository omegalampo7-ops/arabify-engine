package com.omega.arabify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

class StoragePreflightTest {
    private val mib = 1024L * 1024L

    @Test
    fun smallWritesKeepTheFixedReserve() {
        assertEquals(32L * mib, StoragePreflight.reserveFor(1L))
        assertEquals(32L * mib, StoragePreflight.reserveFor(500L * mib))
    }

    @Test
    fun largeWritesKeepOnePercentInstead() {
        // 4 GiB is past the point where 32 MiB stops being meaningful headroom.
        val required = 4096L * mib
        assertEquals(required / 100L, StoragePreflight.reserveFor(required))
    }

    @Test
    fun totalNeededIsTheWritePlusItsReserve() {
        assertEquals(500L * mib + 32L * mib, StoragePreflight.totalNeeded(500L * mib))
        assertEquals(0L + 32L * mib, StoragePreflight.totalNeeded(0L))
    }

    @Test
    fun totalNeededRefusesToWrapAround() {
        assertNull(StoragePreflight.totalNeeded(Long.MAX_VALUE))
        assertNull(StoragePreflight.totalNeeded(-1L))
    }

    @Test
    fun roomIsDecidedAtTheExactBoundary() {
        val required = 100L * mib
        val needed = required + 32L * mib

        assertTrue(StoragePreflight.hasRoom(required, needed))
        assertFalse(StoragePreflight.hasRoom(required, needed - 1L))
        assertFalse(StoragePreflight.hasRoom(required, required))
        assertFalse(StoragePreflight.hasRoom(required, 0L))
    }

    @Test
    fun negativeFiguresAreNeverRoom() {
        assertFalse(StoragePreflight.hasRoom(-1L, Long.MAX_VALUE))
        assertFalse(StoragePreflight.hasRoom(1L, -1L))
    }

    @Test
    fun platformSilenceLeavesUsableSpaceInCharge() {
        assertEquals(900L, StoragePreflight.decide(900L, null))
    }

    @Test
    fun evictionIsNeverCountedAsHeadroom() {
        // getAllocatableBytes can be larger because the system may evict caches. The input this
        // app reads sits in that same cache, so the larger figure is not trusted.
        assertEquals(900L, StoragePreflight.decide(900L, 5_000L))
    }

    @Test
    fun aStricterPlatformFigureWins() {
        // A volume quota the app cannot see: usableSpace overstates what can be written.
        assertEquals(120L, StoragePreflight.decide(900L, 120L))
    }

    @Test
    fun unusablePlatformFiguresFallBackToUsableSpace() {
        assertEquals(900L, StoragePreflight.decide(900L, -1L))
        assertEquals(-1L, StoragePreflight.decide(-1L, 500L))
    }

    @Test
    fun shortageMessageCarriesBothFiguresInMib() {
        val message = StoragePreflight.shortageMessage(100L * mib, 50L * mib)
        assertTrue(message, message.contains("132 MiB"))
        assertTrue(message, message.contains("50 MiB"))
    }

    @Test
    fun shortageMessageSaysSoWhenTheNumberCannotBeKnown() {
        val message = StoragePreflight.shortageMessage(Long.MAX_VALUE, -1L)
        assertTrue(message, message.contains("غير معروف"))
    }

    @Test
    fun refusalHappensBeforeAnyFileIsCreated() {
        val directory = createTempDir(prefix = "arabify-preflight")
        try {
            val before = directory.listFiles()?.size ?: 0
            try {
                StoragePreflight.requireRoom(null, directory, Long.MAX_VALUE)
                fail("Expected a refusal")
            } catch (expected: IllegalArgumentException) {
                assertTrue(expected.message.orEmpty().contains("المساحة"))
            }
            assertEquals("a refused preflight must not create files", before, directory.listFiles()?.size ?: 0)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun aWriteThatFitsIsAccepted() {
        val directory = createTempDir(prefix = "arabify-preflight-ok")
        try {
            val available = StoragePreflight.availableBytes(null, directory)
            if (available < 32L * mib) return // too little scratch space here to test acceptance
            StoragePreflight.requireRoom(null, directory, 1L)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun availableBytesWithoutAContextIsTheDirectoryFigure() {
        val directory = File(System.getProperty("java.io.tmpdir"))
        val available = StoragePreflight.availableBytes(null, directory)
        assertTrue("expected the directory figure $available to be $directory.usableSpace", available == directory.usableSpace)
    }
}
