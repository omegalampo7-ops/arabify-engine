package com.omega.arabify

import com.omega.arabify.ArabicPluralCategory.Category
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The numbers that matter are pinned by value, not derived from a library: a wrong table elsewhere in the
 * ecosystem is the reason this is computed here.
 */
class ArabicPluralCategoryTest {

    @Test
    fun theSixCategoriesComeOutAtTheNumbersTheStandardNames() {
        assertEquals(Category.ZERO, ArabicPluralCategory.of(0))
        assertEquals(Category.ONE, ArabicPluralCategory.of(1))
        assertEquals(Category.TWO, ArabicPluralCategory.of(2))
        assertEquals(Category.FEW, ArabicPluralCategory.of(3))
        assertEquals(Category.FEW, ArabicPluralCategory.of(10))
        assertEquals(Category.MANY, ArabicPluralCategory.of(11))
        assertEquals(Category.MANY, ArabicPluralCategory.of(99))
        assertEquals(Category.OTHER, ArabicPluralCategory.of(100))
        assertEquals(Category.OTHER, ArabicPluralCategory.of(101))
        // 103 is `few` again: the modulo is on the last two digits, not on the number.
        assertEquals(Category.FEW, ArabicPluralCategory.of(103))
        assertEquals(Category.MANY, ArabicPluralCategory.of(111))
    }

    @Test
    fun theGettextFormIndicesMatchThePluralFormsHeader() {
        // zero, one, two, few, many, other -> 0..5, with 11 in many (4) and 100/101 in other (5).
        assertEquals(0, ArabicPluralCategory.gettextIndex(0))
        assertEquals(1, ArabicPluralCategory.gettextIndex(1))
        assertEquals(2, ArabicPluralCategory.gettextIndex(2))
        assertEquals(3, ArabicPluralCategory.gettextIndex(7))
        assertEquals(4, ArabicPluralCategory.gettextIndex(11))
        assertEquals(5, ArabicPluralCategory.gettextIndex(100))
        assertEquals(5, ArabicPluralCategory.gettextIndex(101))
        assertEquals(6, ArabicPluralCategory.categoryCount)
    }

    @Test
    fun aNegativeCountIsRefusedRatherThanGuessed() {
        val error = runCatching { ArabicPluralCategory.of(-1) }.exceptionOrNull()
        assertEquals(IllegalArgumentException::class.java, error?.javaClass)
    }
}
