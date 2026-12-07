package com.omega.arabify

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ArabicMirroringTest {

    @Test
    fun pathsAndFileNamesAreData() {
        assertFalse(ArabicMirroring.shouldMirrorLayout("assets/game/level1.json"))
        assertFalse(ArabicMirroring.shouldMirrorLayout("level1.json"))
    }

    @Test
    fun keysAndPackageNamesAreData() {
        assertFalse(ArabicMirroring.shouldMirrorLayout("com.joeld.minesweeper"))
        assertFalse(ArabicMirroring.shouldMirrorLayout("ui.menu.start"))
    }

    @Test
    fun urlsAreData() {
        assertFalse(ArabicMirroring.shouldMirrorLayout("https://example.com/ar"))
    }

    @Test
    fun aBarePlaceholderIsNotTextToMirror() {
        assertFalse(ArabicMirroring.shouldMirrorLayout("{0}"))
    }

    @Test
    fun theWordsThePlayerReadsAreMirrored() {
        assertTrue(ArabicMirroring.shouldMirrorLayout("ابدأ اللعبة"))
        assertTrue(ArabicMirroring.shouldMirrorLayout("Hello world"))
    }
}
