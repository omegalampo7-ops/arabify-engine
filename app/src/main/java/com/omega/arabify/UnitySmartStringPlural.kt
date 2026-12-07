package com.omega.arabify

/**
 * Unity Smart Strings plural expressions for Arabic.
 *
 * What Unity's own documentation says (Plural Localization Formatter, Localization 1.5.14): the formatter
 * follows the CLDR categories (zero, one, two, few, many, other), it takes the plural rules from the locale
 * of the String Table the smart string belongs to, and that locale can be overridden in the expression with
 * a Format Option, e.g. `{0:plural(en):is 1 item|are items}`.
 *
 * Two consequences for Arabic, which has all six categories:
 *  - a string written as `{0:plural:...}` silently depends on the String Table's locale being `ar`; if the
 *    table is `en`, the engine applies English's two-form rules to six Arabic forms, and the result is wrong
 *    in a way nobody sees. So the builder here always pins the locale: `{0:plural(ar):...}`.
 *  - the expression must carry all six forms, in CLDR order, because Arabic can select any of them.
 *
 * Deliberate limit: this file builds and inspects expressions. It cannot prove what a packaged Unity build
 * does at runtime with a given String Table, so [findings] reports which strings depend on the table locale
 * rather than asserting that any of them render correctly.
 */
internal object UnitySmartStringPlural {

    /** The CLDR order Arabic's six forms appear in inside a `plural(ar)` expression. */
    private val order = listOf(
        ArabicPluralCategory.Category.ZERO,
        ArabicPluralCategory.Category.ONE,
        ArabicPluralCategory.Category.TWO,
        ArabicPluralCategory.Category.FEW,
        ArabicPluralCategory.Category.MANY,
        ArabicPluralCategory.Category.OTHER,
    )

    val formCount: Int get() = order.size

    data class Build(
        val expression: String?,
        val missing: List<String>,
        val unusable: List<String>,
    ) {
        val ok: Boolean get() = expression != null
    }

    /**
     * Builds `{argument:plural(ar):zero|one|two|few|many|other}`.
     *
     * A missing form is reported, not filled in: a builder that invented a `many` form would produce a string
     * that renders and says the wrong thing. A form containing `|`, `{` or `}` would break the expression, so
     * it is reported as unusable instead of being escaped into something Unity would read differently.
     */
    fun build(argument: String, forms: Map<ArabicPluralCategory.Category, String>, locale: String = "ar"): Build {
        require(argument.isNotBlank()) { "a plural expression needs an argument" }
        require(locale.matches(Regex("[a-zA-Z-]{2,10}"))) { "not a locale tag: $locale" }
        val missing = order.filter { forms[it].isNullOrBlank() }.map { it.name.lowercase() }
        val unusable = order.filter { category ->
            val form = forms[category]
            !form.isNullOrBlank() && (form.contains('|') || form.contains('{') || form.contains('}'))
        }.map { it.name.lowercase() }
        if (missing.isNotEmpty() || unusable.isNotEmpty()) return Build(null, missing, unusable)
        val body = order.joinToString("|") { forms.getValue(it) }
        return Build("{$argument:plural($locale):$body}", emptyList(), emptyList())
    }

    /**
     * Inspects one string for the two ways a Unity plural expression can be less explicit than it looks.
     *
     * `unity_plural_locale_from_table` - the expression names no locale, so its forms depend on the String
     * Table's locale (documented Unity behaviour, not an inference).
     * `unity_plural_custom_rule` - the expression references a custom rule in brackets, which replaces the
     * CLDR table; that rule has to be checked on its own, so a CLDR check proves nothing about it.
     */
    fun findings(text: String): List<String> {
        if (!text.contains(":plural")) return emptyList()
        return buildList {
            if (Regex(":plural\\s*:").containsMatchIn(text)) add("unity_plural_locale_from_table")
            if (Regex(":plural\\s*\\[").containsMatchIn(text)) add("unity_plural_custom_rule")
        }
    }
}
