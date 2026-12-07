package com.omega.arabify

/**
 * C14 and C15: two classes of text that a reviewer has to see, because machine translation fails them in
 * a specific and predictable way and no rewrite rule fixes them.
 *
 * - C14 oaths and religious expressions: the words are sensitive, a mistranslation is not a style problem,
 *   and a translator may need to use the accepted rendering rather than a literal one.
 * - C15 idioms and proverbs: a literal rendering of "piece of cake" or "break a leg" produces nonsense in
 *   Arabic, and the right answer depends on the scene.
 *
 * Both report the matched expression and where it was, and neither rewrites anything.
 */
object ArabicReviewWatchlists {

    data class Finding(val code: String, val detail: String)

    private val OATHS = listOf(
        "oh my god", "omg", "for god's sake", "god damn", "damn", "hell",
        "jesus", "christ", "bless you", "amen", "pray",
    )

    private val IDIOMS = listOf(
        "piece of cake", "break a leg", "hit the sack", "under the weather",
        "kick the bucket", "spill the beans", "once in a blue moon",
        "the ball is in your court", "bite the bullet", "let the cat out of the bag",
        "cost an arm and a leg", "on the fence", "burn the midnight oil",
    )

    fun check(source: String): List<Finding> {
        val findings = mutableListOf<Finding>()
        val haystack = source.lowercase()
        OATHS.firstOrNull { haystack.contains(it) }?.let {
            findings += Finding("C14_oath_or_religious_expression", it)
        }
        IDIOMS.firstOrNull { haystack.contains(it) }?.let {
            findings += Finding("C15_idiom", it)
        }
        return findings
    }
}
