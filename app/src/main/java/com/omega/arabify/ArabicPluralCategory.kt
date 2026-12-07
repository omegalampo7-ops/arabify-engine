package com.omega.arabify

/**
 * Arabic's six plural categories, computed here rather than read from a library table.
 *
 * The reason this is not delegated: a widely used library's Arabic plural table has been wrong in the
 * `many`/`other` columns, so a gate that trusted it would clear the exact lines it exists to catch. The rules
 * below are the CLDR ones for `ar`, written out and pinned by number in the tests at 11, 100 and 101.
 *
 *   zero   n = 0
 *   one    n = 1
 *   two    n = 2
 *   few    n % 100 in 3..10
 *   many   n % 100 in 11..99
 *   other  everything else (100, 101, 102, ...)
 */
internal object ArabicPluralCategory {

    enum class Category { ZERO, ONE, TWO, FEW, MANY, OTHER }

    /** The order gettext's Arabic Plural-Forms header uses: 0 zero, 1 one, 2 two, 3 few, 4 many, 5 other. */
    private val gettextOrder = listOf(
        Category.ZERO, Category.ONE, Category.TWO, Category.FEW, Category.MANY, Category.OTHER,
    )

    fun of(n: Long): Category {
        require(n >= 0) { "a plural count cannot be negative: $n" }
        return when {
            n == 0L -> Category.ZERO
            n == 1L -> Category.ONE
            n == 2L -> Category.TWO
            n % 100 in 3L..10L -> Category.FEW
            n % 100 in 11L..99L -> Category.MANY
            else -> Category.OTHER
        }
    }

    /** The gettext form index for [n], so a line can be checked against the form it would actually select. */
    fun gettextIndex(n: Long): Int = gettextOrder.indexOf(of(n))

    /** How many categories a value can select; a single Arabic string covers exactly one. */
    val categoryCount: Int get() = gettextOrder.size
}
