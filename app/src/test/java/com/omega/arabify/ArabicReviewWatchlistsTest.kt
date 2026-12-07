package com.omega.arabify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ArabicReviewWatchlistsTest {

    @Test
    fun anOathIsFlaggedForReview() {
        assertEquals(
            listOf("C14_oath_or_religious_expression"),
            ArabicReviewWatchlists.check("Oh my god, look at that").map { it.code },
        )
    }

    @Test
    fun anIdiomIsFlaggedForReview() {
        assertEquals(listOf("C15_idiom"), ArabicReviewWatchlists.check("This is a piece of cake").map { it.code })
    }

    @Test
    fun plainTextIsSilent() {
        assertTrue(ArabicReviewWatchlists.check("Open the door and walk in").isEmpty())
    }
}
