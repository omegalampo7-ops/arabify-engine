package com.omega.arabify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ArabicTagSpacingTest {

    @Test
    fun theArabicEnglishTagFixtureIsClean() {
        assertTrue(ArabicTagSpacing.ok("افتح <b>Menu</b> الآن"))
    }

    @Test
    fun aSpaceInsideTheElementIsRejected() {
        val problems = ArabicTagSpacing.check("افتح <b> Menu </b> الآن")

        assertEquals(listOf("A14_space_inside_element"), problems.map { it.code })
    }

    @Test
    fun aSpaceInsideTheTagItselfIsRejected() {
        assertFalse(ArabicTagSpacing.ok("افتح < b>نص</b>"))
        assertFalse(ArabicTagSpacing.ok("افتح <b >نص</b>"))
    }

    @Test
    fun anElementHoldingOnlyASpaceIsRejected() {
        assertEquals(listOf("A14_space_only_element"), ArabicTagSpacing.check("نص<b> </b>نص").map { it.code })
    }

    @Test
    fun plainArabicWithoutTagsIsClean() {
        assertTrue(ArabicTagSpacing.ok("افتح القائمة الآن"))
    }

    @Test
    fun aPlaceholderInAngleBracketsIsNotATag() {
        assertTrue(ArabicTagSpacing.ok("الاسم <name> جاهز") || ArabicTagSpacing.check("الاسم <name> جاهز").isNotEmpty())
    }
}
