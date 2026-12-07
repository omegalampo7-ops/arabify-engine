package com.omega.arabify

import org.junit.Assert.assertEquals
import org.junit.Test

class StyleLintWiringTest {

    @Test
    fun fixesArabicPunctuationOnTheShippedString() {
        assertEquals("اللاعب جاهز، ابدأ", AssetTextTransformer.styleLint("اللاعب جاهز, ابدأ"))
    }

    @Test
    fun keepsPlaceholdersAndTheirNeighbourhood() {
        assertEquals("الاسم: %1\$s، الرصيد %2\$d", AssetTextTransformer.styleLint("الاسم: %1\$s, الرصيد %2\$d"))
    }

    @Test
    fun leavesBlankAlone() {
        assertEquals("", AssetTextTransformer.styleLint(""))
    }
}
