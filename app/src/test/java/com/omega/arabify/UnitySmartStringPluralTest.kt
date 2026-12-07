package com.omega.arabify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class UnitySmartStringPluralTest {

    private val six = mapOf(
        ArabicPluralCategory.Category.ZERO to "لا أرواح",
        ArabicPluralCategory.Category.ONE to "روح واحدة",
        ArabicPluralCategory.Category.TWO to "روحان",
        ArabicPluralCategory.Category.FEW to "أرواح",
        ArabicPluralCategory.Category.MANY to "روحًا",
        ArabicPluralCategory.Category.OTHER to "روح",
    )

    @Test
    fun buildsSixFormsPinnedToArabicInCldrOrder() {
        val built = UnitySmartStringPlural.build("0", six)

        println("UNITY-PLURAL-LINE ${built.expression}")
        File("build/licence-lines.txt").appendText("UNITY-PLURAL-LINE ${built.expression}\n", Charsets.UTF_8)
        assertTrue(built.ok)
        assertEquals(
            "{0:plural(ar):لا أرواح|روح واحدة|روحان|أرواح|روحًا|روح}",
            built.expression,
        )
    }

    @Test
    fun aMissingFormIsReportedRatherThanInvented() {
        val built = UnitySmartStringPlural.build("0", six - ArabicPluralCategory.Category.MANY)

        assertNull(built.expression)
        assertEquals(listOf("many"), built.missing)
    }

    @Test
    fun aFormThatWouldBreakTheExpressionIsReported() {
        val built = UnitySmartStringPlural.build("0", six + (ArabicPluralCategory.Category.FEW to "أرواح|كثيرة"))

        assertNull(built.expression)
        assertEquals(listOf("few"), built.unusable)
    }

    @Test
    fun anExpressionWithoutALocaleIsFlaggedAsDependingOnTheStringTable() {
        assertEquals(
            listOf("unity_plural_locale_from_table"),
            UnitySmartStringPlural.findings("You have {0:plural:one life|{} lives}"),
        )
        assertEquals(emptyList<String>(), UnitySmartStringPlural.findings("You have {0:plural(ar):حياة|حياتان}"))
        assertEquals(emptyList<String>(), UnitySmartStringPlural.findings("No plural here at all"))
    }

    @Test
    fun aCustomRuleIsFlaggedBecauseCldrDoesNotGovernIt() {
        assertEquals(
            listOf("unity_plural_custom_rule"),
            UnitySmartStringPlural.findings("{0:plural[ru-custom]:a|b|c}"),
        )
    }
}
