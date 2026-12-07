package com.omega.arabify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TranslationQualityGateTest {
    @Test fun acceptsArabicSentence() {
        assertTrue(TranslationQualityGate.review("The door is locked.", "الباب مغلق.").accepted)
    }

    @Test fun rejectsEnglishOnlySentence() {
        assertEquals("no_arabic_output", TranslationQualityGate.review(
            "The ancient door is locked.", "The ancient door is locked."
        ).reason)
    }

    @Test fun rejectsLostPlaceholders() {
        assertEquals("placeholder_lost", TranslationQualityGate.review(
            "Hello {player}", "مرحبًا", listOf("{player}")
        ).reason)
    }

    @Test fun allowsShortProperNames() {
        assertTrue(TranslationQualityGate.review("Darkwood", "Darkwood").accepted)
    }

    @Test fun rejectsDuplicatedPlaceholders() {
        val token = "__ARABIFY_TOKEN_0__"
        assertEquals(
            "placeholder_duplicated",
            TranslationQualityGate.review("Hello {player}", "مرحبا " + token + " " + token, listOf(token)).reason
        )
    }

    @Test fun rejectsReorderedFormatPlaceholders() {
        val protected = PlaceholderProtector.protect("You found %s after %d tries")
        val translated = "وجدت " + protected.markers[1] + " بعد " + protected.markers[0] + " محاولة"
        assertEquals(
            "placeholder_order_changed",
            TranslationQualityGate.review("You found %s after %d tries", translated, protected.markers).reason
        )
    }

    @Test fun rejectsPlaceholderSyntaxIntroducedByTranslation() {
        assertEquals(
            "unexpected_placeholder",
            TranslationQualityGate.review("Welcome home", "مرحبًا {enemy}").reason
        )
    }

    @Test fun rejectsNewFormatSpecifierEvenWhenOriginalMarkerSurvives() {
        val protected = PlaceholderProtector.protect("Hello {player}")
        val translated = "مرحبًا " + protected.markers.single() + " %s"
        assertEquals(
            "unexpected_placeholder",
            TranslationQualityGate.review("Hello {player}", translated, protected.markers).reason
        )
    }

    @Test
    fun `an unbalanced isolate is rejected before the string is written`() {
        assertEquals(
            "bidi_unbalanced_isolate",
            TranslationQualityGate.review("You have 3 coins.", "لديك \u20683 عملات.").reason,
        )
    }

    @Test
    fun `pre-shaped arabic is rejected because the renderer shapes it`() {
        assertEquals(
            "pre_shaped_forms",
            TranslationQualityGate.review("No.", "\uFEFB.").reason,
        )
    }

    @Test
    fun `a suspected reversal is flagged but still accepted`() {
        val result = TranslationQualityGate.review("Do you want to quit?", "؟هل تريد الخروج")

        assertTrue(result.accepted)
        assertEquals(listOf("suspected_reversal"), result.flags)
    }

    @Test
    fun `clean arabic carries no flags`() {
        val result = TranslationQualityGate.review("The door is locked.", "الباب مغلق.")

        assertTrue(result.accepted)
        assertTrue(result.flags.isEmpty())
    }

    @Test
    fun `a short label that came back untranslated is flagged`() {
        val result = TranslationQualityGate.review("Loading", "Loading")

        assertTrue(result.accepted)
        assertTrue(result.flags.contains("a8_untranslated"))
    }

    @Test
    fun `a latin word left inside arabic is flagged for review`() {
        val result = TranslationQualityGate.review("Open the level", "افتح level الجديد")

        assertTrue(result.accepted)
        assertTrue(result.flags.contains("a9_latin_run"))
    }

    @Test
    fun `a placeholder is not a latin run`() {
        val result = TranslationQualityGate.review("Hello %1\$s", "مرحبا %1\$s")

        assertTrue(result.flags.none { it == "a9_latin_run" })
    }
}
