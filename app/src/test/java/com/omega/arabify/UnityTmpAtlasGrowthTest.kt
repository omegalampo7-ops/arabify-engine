package com.omega.arabify

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertEquals
import org.junit.Test

class UnityTmpAtlasGrowthTest {
    @Test
    fun alpha8GrowthKeepsOldRowsAsPrefix() {
        val old = ByteArray(8 * 4) { it.toByte() }
        val grown = UnityTmpAtlasGrowth.growAlpha8(old, 8, 4, 8)!!
        assertEquals(64, grown.size)
        assertArrayEquals(old, grown.copyOfRange(0, 32))
        assertEquals(0, grown.drop(32).count { it.toInt() != 0 })
        assertNull(UnityTmpAtlasGrowth.growAlpha8(old, 8, 5, 8))
        assertNull(UnityTmpAtlasGrowth.growAlpha8(old, 8, 4, 4))
    }
}
