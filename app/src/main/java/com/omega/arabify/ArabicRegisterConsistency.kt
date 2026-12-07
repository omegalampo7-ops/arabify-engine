package com.omega.arabify

/**
 * B14: one register per game, and one per character. A UI that says "ابدأ" in one line and "يلا ابدأ" in
 * the next reads as two different products, and a character who switches between MSA and dialect between
 * two lines reads as two different people.
 *
 * The check is file-level for the game and speaker-level for characters, because that is the unit the
 * decision is made in. It reports; the choice of register belongs to the game's style guide.
 */
object ArabicRegisterConsistency {

    data class Entry(val key: String, val text: String, val speaker: String? = null)

    data class Finding(val code: String, val detail: String)

    private val DIALECT_MARKERS = listOf(
        "مش", "عايز", "عاوز", "بقى", "كده", "عشان", "بتاع", "حاجة", "إيه", "لسه", "دلوقتي", "خالص", "يلا",
    )

    fun hasDialect(text: String): Boolean = DIALECT_MARKERS.any { containsWord(text, it) }

    fun checkFile(entries: List<Entry>): List<Finding> {
        val findings = mutableListOf<Finding>()

        val dialectKeys = entries.filter { hasDialect(it.text) }.map { it.key }
        if (dialectKeys.isNotEmpty() && dialectKeys.size < entries.size) {
            findings += Finding(
                "B14_mixed_register_in_file",
                "${dialectKeys.size} of ${entries.size} strings carry dialect: ${dialectKeys.joinToString(", ")}",
            )
        }

        for ((speaker, lines) in entries.filter { it.speaker != null }.groupBy { it.speaker!! }) {
            val dialectLines = lines.filter { hasDialect(it.text) }
            if (dialectLines.isNotEmpty() && dialectLines.size < lines.size) {
                findings += Finding(
                    "B14_mixed_register_for_speaker",
                    "$speaker: ${dialectLines.size} of ${lines.size} lines in dialect (${dialectLines.joinToString(", ") { it.key }})",
                )
            }
        }
        return findings
    }

    private fun containsWord(text: String, word: String): Boolean {
        var from = 0
        while (true) {
            val at = text.indexOf(word, from)
            if (at < 0) return false
            val before = at == 0 || !ArabicStyleLint.isArabicLetter(text[at - 1])
            val end = at + word.length
            val after = end >= text.length || !ArabicStyleLint.isArabicLetter(text[end])
            if (before && after) return true
            from = at + 1
        }
    }
}
