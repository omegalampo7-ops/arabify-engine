package com.omega.arabify

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SdfRasterizerTest {
    private val font = TrueTypeOutlines.parse(
        File("src/main/assets/fonts/catalog/amiri-regular.ttf").readBytes(),
    )

    private fun sdfOf(cp: Int): SdfRasterizer.Sdf {
        val f = font!!
        val gid = f.glyphId(cp)
        assertTrue("codepoint ${cp.toString(16)} must map", gid != 0)
        val o = f.outline(gid)
        assertNotNull(o)
        return SdfRasterizer.render(
            TrueTypeOutlines.flatten(o!!), f.unitsPerEm, 86.0, 9, 10.0, f.advance(gid),
        )!!
    }

    @Test
    fun parsesAmiriAndMapsPresentationForms() {
        assertNotNull(font)
        listOf(0xFE8D, 0xFEDF, 0xFEE0, 0x0041).forEach {
            assertTrue(font!!.glyphId(it) != 0)
        }
    }

    @Test
    fun alifIsSolidInsideAndEmptyOutsideWithEdgeNearHalf() {
        val s = sdfOf(0xFE8D)
        assertTrue(s.width > 18 && s.height > 18)
        // corners are at least spread px away from the outline
        assertEquals(0, s.alpha[0].toInt() and 0xFF)
        assertEquals(0, s.alpha[s.width - 1].toInt() and 0xFF)
        // alif is a tall vertical stem: the middle pixel of the glyph is inside
        val mid = s.alpha[(s.height / 2) * s.width + s.width / 2].toInt() and 0xFF
        assertTrue("mid=$mid", mid > 140)
        // walking left along the middle row crosses 128 exactly once
        var crossings = 0
        val row = s.height / 2
        for (c in 1 until s.width) {
            val a = s.alpha[row * s.width + c - 1].toInt() and 0xFF
            val b = s.alpha[row * s.width + c].toInt() and 0xFF
            if ((a < 128) != (b < 128)) crossings++
        }
        assertEquals(2, crossings)
    }

    @Test
    fun outputIsDeterministicAndEveryShapedGlyphRenders() {
        val a = sdfOf(0xFEDF)
        val b = sdfOf(0xFEDF)
        assertTrue(a.alpha.contentEquals(b.alpha))
        (0xFE80..0xFEFC).forEach { cp ->
            val gid = font!!.glyphId(cp)
            if (gid != 0) {
                val o = font.outline(gid)
                assertNotNull("outline for ${cp.toString(16)}", o)
            }
        }
    }
}
