package com.omega.arabify

/**
 * Arabic spelling classes that machine translation gets wrong, and that a reader notices immediately:
 * the hamza (ء/أ/إ/ا), the final ya versus alef maqsura (ي/ى), and the ta marbuta versus ha (ة/ه).
 *
 * The lists are curated from the common wrong forms, so this is a watchlist, not a spell checker: it
 * reports a word it knows is wrong, and it stays silent about the rest. Every entry is a pair, so the
 * report can name both the wrong form and the right one.
 */
object ArabicSpellingGate {

    data class Finding(val code: String, val wrong: String, val right: String)

    private val HAMZA = listOf(
        "إسم" to "اسم", "إبن" to "ابن", "إبنة" to "ابنة",
        "إستخدام" to "استخدام", "إستقبال" to "استقبال", "إجتماع" to "اجتماع",
        "إنتظار" to "انتظار", "إنتباه" to "انتباه", "إحترام" to "احترام",
        "إشتراك" to "اشتراك", "إختيار" to "اختيار", "إستمرار" to "استمرار",
    )

    private val ALEF_MAQSURA = listOf(
        "علي" to "على", "الي" to "إلى", "هدي" to "هدى", "معني" to "معنى",
        "مبني" to "مبنى", "مستوي" to "مستوى", "مستشفي" to "مستشفى",
        "مقهي" to "مقهى", "أخري" to "أخرى", "كبري" to "كبرى", "دنيا" to "دنيا",
    )

    private val TA_MARBUTA = listOf(
        "مدرسه" to "مدرسة", "كليه" to "كلية", "جامعه" to "جامعة",
        "شركه" to "شركة", "غرفه" to "غرفة", "مرحله" to "مرحلة",
        "درجه" to "درجة", "صفحه" to "صفحة", "لعبه" to "لعبة",
    )

    fun check(text: String): List<Finding> {
        val findings = mutableListOf<Finding>()
        findings += match(text, HAMZA, "spelling_hamza")
        findings += match(text, ALEF_MAQSURA, "spelling_alef_maqsura")
        findings += match(text, TA_MARBUTA, "spelling_ta_marbuta")
        return findings
    }

    private fun match(text: String, table: List<Pair<String, String>>, code: String): List<Finding> =
        table.filter { (wrong, right) -> wrong != right && containsWord(text, wrong) }
            .map { (wrong, right) -> Finding(code, wrong, right) }

    /** Prefixes that attach to a word without changing its spelling: the article and the connectors. */
    private val ATTACHED_PREFIXES = listOf("ال", "و", "ف", "ب", "ل", "ك")

    private fun containsWord(text: String, word: String): Boolean {
        var from = 0
        while (true) {
            val at = text.indexOf(word, from)
            if (at < 0) return false
            val before = at == 0 || !ArabicStyleLint.isArabicLetter(text[at - 1]) || hasAttachedPrefix(text, at)
            val end = at + word.length
            val after = end >= text.length || !ArabicStyleLint.isArabicLetter(text[end])
            if (before && after) return true
            from = at + 1
        }
    }

    private fun hasAttachedPrefix(text: String, at: Int): Boolean {
        for (prefix in ATTACHED_PREFIXES) {
            val start = at - prefix.length
            if (start < 0) continue
            if (text.substring(start, at) != prefix) continue
            if (start == 0 || !ArabicStyleLint.isArabicLetter(text[start - 1])) return true
        }
        return false
    }
}
