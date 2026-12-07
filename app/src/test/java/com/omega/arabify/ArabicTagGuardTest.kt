package com.omega.arabify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ArabicTagGuardTest {

    @Test
    fun matchingTagsInOrderPass() {
        val result = ArabicTagGuard.check("Open <b>Menu</b> now", "افتح <b>القائمة</b> الآن")

        assertFalse(result.rejected)
    }

    @Test
    fun anInventedTagIsRefused() {
        val result = ArabicTagGuard.check("Open the menu", "افتح <b>القائمة</b>")

        assertTrue(result.rejected)
        assertEquals("tag_unexpected", result.code)
    }

    @Test
    fun anUnbalancedTagIsRefused() {
        val result = ArabicTagGuard.check("Open <b>Menu</b> now", "افتح <b>القائمة الآن")

        assertEquals("tag_unbalanced", result.code)
    }

    @Test
    fun aMisnestedTagIsRefused() {
        val result = ArabicTagGuard.check("Open <b><i>Menu</i></b>", "افتح <b><i>القائمة</b></i>")

        assertTrue(result.rejected)
        assertEquals("tag_misnested", result.code)
    }

    @Test
    fun aDroppedTagIsRefused() {
        val result = ArabicTagGuard.check("Open <b>Menu</b> now", "افتح القائمة الآن")

        assertEquals("tag_order_changed", result.code)
    }

    @Test
    fun aReorderedTagPairIsRefused() {
        val result = ArabicTagGuard.check("<b>A</b> <i>B</i>", "<i>ب</i> <b>أ</b>")

        assertEquals("tag_order_changed", result.code)
    }

    @Test
    fun aSpaceInsideTheElementIsReportedNotRefused() {
        val result = ArabicTagGuard.check("Open <b>Menu</b>", "افتح <b> القائمة </b>")

        assertFalse(result.rejected)
        assertTrue(result.spacing.any { it.code == "A14_space_inside_element" })
    }

    @Test
    fun aVoidTagIsAllowedWhenTheSourceHasIt() {
        val result = ArabicTagGuard.check("Line one<br>Line two", "السطر الأول<br>السطر الثاني")

        assertFalse(result.rejected)
    }
}
