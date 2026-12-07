package com.omega.arabify

/**
 * CLDR Arabic plural categories (CLDR 44+): zero, one, two, few, many, other.
 * This is the selection algorithm - which category a count falls in - used
 * whenever the app picks a plural form at runtime or writes gettext msgstr
 * slots. It does NOT inflect nouns: real dual/zero-form morphology needs a
 * morphological engine, which the honest coverage matrix lists as out of
 * scope; callers map categories onto the translated texts they have.
 */
internal object ArabicPluralRules {

    enum class Category { ZERO, ONE, TWO, FEW, MANY, OTHER }

    /**
     * CLDR rule using the absolute numeric value: 0 -> zero; 1 -> one;
     * 2 -> two; n%100 in 3..10 -> few; 11..99 -> many; otherwise other.
     * Avoid abs(n), which overflows for Long.MIN_VALUE.
     */
    fun category(n: Long): Category {
        val mod = Math.floorMod(n, 100L)
        val magnitudeMod = if (n < 0L && mod != 0L) 100L - mod else mod
        return when {
            n == 0L -> Category.ZERO
            n == 1L || n == -1L -> Category.ONE
            n == 2L || n == -2L -> Category.TWO
            magnitudeMod in 3..10 -> Category.FEW
            magnitudeMod in 11..99 -> Category.MANY
            else -> Category.OTHER
        }
    }

    /**
     * Gettext msgstr index for a category under
     * "nplurals=6; plural=(n==0 ? 0 : n==1 ? 1 : n==2 ? 2 : n%100>=3 && n%100<=10 ? 3 : n%100>=11 && n%100<=99 ? 4 : 5)".
     */
    fun gettextIndex(category: Category): Int = when (category) {
        Category.ZERO -> 0
        Category.ONE -> 1
        Category.TWO -> 2
        Category.FEW -> 3
        Category.MANY -> 4
        Category.OTHER -> 5
    }

    /**
     * Which available text a slot gets when we have only singular and plural
     * translations (no inflection): ONE takes the singular; every other
     * category takes the plural. ZERO/TWO would ideally get "لا + اسم" / dual
     * forms - flagged in the report as a known limit, never silently faked.
     */
    fun pickText(category: Category, singular: String, plural: String): String =
        pickTextWithRoute(category, singular, plural).first

    /**
     * The same pick, plus which route the ZERO slot took. Zero is the one category where the plural is the wrong
     * answer in Arabic; TWO is left alone, because the dual needs morphology this app does not have.
     */
    fun pickTextWithRoute(
        category: Category,
        singular: String,
        plural: String,
    ): Pair<String, ArabicPluralGate.ZeroRoute?> = when (category) {
        Category.ONE -> singular to null
        Category.ZERO -> ArabicPluralGate.zeroForm(singular, plural)
        else -> plural to null
    }
}

/**
 * AOSP bag keys for <plurals> quantity items inside a compiled resources.arsc
 * (BAG_KEY_PLURALS_START family). other is the base and zero..many follow.
 * Verified against aapt2 output for a real compiled plurals resource.
 */
internal object ArabicPluralBagKeys {
    const val OTHER = 0x01000004
    const val ZERO = 0x01000005
    const val ONE = 0x01000006
    const val TWO = 0x01000007
    const val FEW = 0x01000008
    const val MANY = 0x01000009

    fun keyFor(category: ArabicPluralRules.Category): Int = when (category) {
        ArabicPluralRules.Category.ZERO -> ZERO
        ArabicPluralRules.Category.ONE -> ONE
        ArabicPluralRules.Category.TWO -> TWO
        ArabicPluralRules.Category.FEW -> FEW
        ArabicPluralRules.Category.MANY -> MANY
        ArabicPluralRules.Category.OTHER -> OTHER
    }
}
