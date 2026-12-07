package com.omega.arabify

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class OriginalCopyKeeperTest {
    private fun tmp(): File = kotlin.io.path.createTempDirectory("keeper").toFile()

    @Test fun savesAnExactCopyAndReportsItExists() {
        val dir = tmp(); val src = File(dir, "base.apk").apply { writeBytes(ByteArray(5000) { (it % 251).toByte() }) }
        assertFalse(OriginalCopyKeeper.exists(dir, "com.x.game"))
        val copy = OriginalCopyKeeper.save(src, dir, "com.x.game")
        assertTrue(OriginalCopyKeeper.exists(dir, "com.x.game"))
        assertEquals(src.length(), copy.length())
        assertTrue(src.readBytes().contentEquals(copy.readBytes()))
        assertFalse(File(copy.parentFile, "com.x.game.apk.part").exists())
    }

    @Test fun refusesToSaveAMissingOrEmptySourceSoNothingGetsDeleted() {
        val dir = tmp()
        assertThrows(IllegalArgumentException::class.java) { OriginalCopyKeeper.save(File(dir, "nope.apk"), dir, "com.x.game") }
        val empty = File(dir, "empty.apk").apply { writeBytes(ByteArray(0)) }
        assertThrows(IllegalArgumentException::class.java) { OriginalCopyKeeper.save(empty, dir, "com.x.game") }
        assertFalse(OriginalCopyKeeper.exists(dir, "com.x.game"))
    }

    @Test fun savingAgainReplacesTheOldCopyAndClearRemovesIt() {
        val dir = tmp(); val src = File(dir, "base.apk").apply { writeBytes(ByteArray(10) { 1 }) }
        OriginalCopyKeeper.save(src, dir, "com.x.game")
        src.writeBytes(ByteArray(20) { 2 })
        assertEquals(20L, OriginalCopyKeeper.save(src, dir, "com.x.game").length())
        OriginalCopyKeeper.clear(dir, "com.x.game")
        assertFalse(OriginalCopyKeeper.exists(dir, "com.x.game"))
    }

    @Test fun copyWordingSaysSavesAreNotKept() {
        assertTrue(HonestyCopy.COPY_KEPT.contains("لا يشمل تقدمك"))
        assertTrue(HonestyCopy.RESTORE_ORIGINAL_NOTE.contains("لا تعود"))
    }
}
