package com.omega.arabify

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlaceholderFallbackTest {
    @Test
    fun rejoinsTheOriginalPlaceholderInOrder() = runBlocking {
        val result = translateAroundPlaceholders("Zorblax %1\$d units?") { part ->
            when (part) {
                "Zorblax " -> "زوربلاكس"
                " units?" -> "وحدة؟"
                else -> error("unexpected fragment: $part")
            }
        }
        assertEquals("زوربلاكس %1\$d وحدة؟", result)
    }

    @Test
    fun keepsTwoPlaceholdersInTheirOrder() = runBlocking {
        val result = translateAroundPlaceholders("%1\$s glorbed %2\$s") { part ->
            when (part) {
                " glorbed " -> "غلورب"
                else -> error("unexpected fragment: $part")
            }
        }
        assertEquals("%1\$s غلورب %2\$s", result)
    }

    @Test
    fun refusesWhenAPieceComesBackEmpty() = runBlocking {
        assertNull(translateAroundPlaceholders("Zorblax %1\$d units?") { "" })
    }

    @Test
    fun textWithoutPlaceholdersIsTranslatedWhole() = runBlocking {
        assertEquals("زورب", translateAroundPlaceholders("Zorb") { "زورب" })
    }
}
