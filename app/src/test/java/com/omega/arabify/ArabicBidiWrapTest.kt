package com.omega.arabify

import org.junit.Assert.assertEquals
import org.junit.Test

class ArabicBidiWrapTest {

    @Test
    fun aLatinValueInsideArabicIsIsolated() {
        assertEquals("\u2068Arabify\u2069", ArabicBidiWrap.unicodeWrap("Arabify"))
    }

    @Test
    fun aNumberIsIsolated() {
        assertEquals("\u20683\u2069", ArabicBidiWrap.unicodeWrap("3"))
    }

    @Test
    fun arabicTextNeedsNoIsolate() {
        assertEquals("مرحبا", ArabicBidiWrap.unicodeWrap("مرحبا"))
    }

    @Test
    fun anEmptyValueIsLeftAlone() {
        assertEquals("", ArabicBidiWrap.unicodeWrap(""))
    }
}
