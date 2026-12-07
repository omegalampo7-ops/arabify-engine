package com.omega.arabify

import com.omega.arabify.ArabicPluralRules.Category
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ArabicPluralGateTest {
    private fun forms(
        zero: String = "لا توجد عملات",
        one: String = "عملة واحدة",
        two: String = "عملتان",
        few: String = "عملات",
        many: String = "عملة",
        other: String = "عملة",
    ) = mapOf(
        Category.ZERO to zero,
        Category.ONE to one,
        Category.TWO to two,
        Category.FEW to few,
        Category.MANY to many,
        Category.OTHER to other,
    )

    @Test
    fun `a complete set with real morphology passes`() {
        assertTrue(ArabicPluralGate.findings(forms()).isEmpty())
        assertFalse(ArabicPluralGate.needsMorphology(forms()))
    }

    @Test
    fun `a blank category is rejected and named`() {
        val findings = ArabicPluralGate.findings(forms(two = " "))

        assertEquals(listOf("plural_incomplete"), findings.map { it.check })
        assertEquals(ArabicIntegrityGate.Severity.REJECT, findings.single().severity)
        assertEquals("two", findings.single().detail)
    }

    @Test
    fun `a zero form copied from the plural is flagged`() {
        val findings = ArabicPluralGate.findings(forms(zero = "عملات"))

        assertEquals(listOf("plural_zero_copies_few"), findings.map { it.check })
        assertEquals(ArabicIntegrityGate.Severity.FLAG, findings.single().severity)
        assertTrue(ArabicPluralGate.needsMorphology(forms(zero = "عملات")))
    }

    @Test
    fun `a dual copied from the plural is flagged separately`() {
        val findings = ArabicPluralGate.findings(forms(two = "عملات"))

        assertEquals(listOf("plural_two_copies_few"), findings.map { it.check })
    }

    @Test
    fun `both copies are reported when both are wrong`() {
        val findings = ArabicPluralGate.findings(forms(zero = "عملات", two = "عملات"))

        assertEquals(listOf("plural_zero_copies_few", "plural_two_copies_few"), findings.map { it.check })
    }

    @Test
    fun `many may match few without a finding because both take the plural`() {
        assertTrue(ArabicPluralGate.findings(forms(many = "عملات")).isEmpty())
    }

    @Test
    fun `zero takes the singular when the source has one`() {
        // «٠ عناصر» reads as a wrong count to an Arabic speaker; zero governs the singular.
        val (text, route) = ArabicPluralRules.pickTextWithRoute(ArabicPluralRules.Category.ZERO, "عملة واحدة", "عملات")
        assertEquals("عملة واحدة", text)
        assertEquals(ArabicPluralGate.ZeroRoute.FROM_SINGULAR, route)
    }

    @Test
    fun `zero is negated only for a sound feminine plural with no distinct singular`() {
        // «ات» is a sound feminine plural and always non-human, so «لا توجد» is right for it.
        val (text, route) = ArabicPluralGate.zeroForm("وحدات", "وحدات")
        assertEquals("لا توجد وحدات", text)
        assertEquals(ArabicPluralGate.ZeroRoute.NEGATION, route)
    }

    @Test
    fun `zero keeps the counted copy when neither route fits`() {
        // A broken or human plural whose agreement we cannot know is not negated, and a placeholder at the front
        // blocks the negation route outright: guessing would put wrong Arabic on screen.
        val (broken, brokenRoute) = ArabicPluralGate.zeroForm("لاعبون", "لاعبون")
        assertEquals("لاعبون", broken)
        assertEquals(ArabicPluralGate.ZeroRoute.COPIES_PLURAL, brokenRoute)
        val (token, tokenRoute) = ArabicPluralGate.zeroForm("%d وحدات", "%d وحدات")
        assertEquals("%d وحدات", token)
        assertEquals(ArabicPluralGate.ZeroRoute.COPIES_PLURAL, tokenRoute)
    }

    @Test
    fun `the negation route is forced for a sound feminine plural with no distinct singular`() {
        // No distinct singular, and «ات» is always non-human, so the gender is unambiguous and «لا توجد» is right.
        // The whole six-form set is asserted, because the route only matters if the other five are still right.
        val forms = ArabicPluralRules.Category.entries.associateWith {
            ArabicPluralRules.pickTextWithRoute(it, "وحدات", "وحدات").first
        }
        assertEquals("لا توجد وحدات", forms[ArabicPluralRules.Category.ZERO])
        assertEquals("وحدات", forms[ArabicPluralRules.Category.ONE])
        assertEquals("وحدات", forms[ArabicPluralRules.Category.TWO])
        assertEquals("وحدات", forms[ArabicPluralRules.Category.FEW])
        assertEquals("وحدات", forms[ArabicPluralRules.Category.MANY])
        assertEquals("وحدات", forms[ArabicPluralRules.Category.OTHER])
    }

    @Test
    fun `the copy route is forced for a human plural with no distinct singular`() {
        // A human plural: «لا يوجد» and «لا توجد» need agreement this app cannot know, so the copy stays and the gate
        // names it rather than guessing wrong Arabic.
        val forms = ArabicPluralRules.Category.entries.associateWith {
            ArabicPluralRules.pickTextWithRoute(it, "لاعبون", "لاعبون").first
        }
        assertEquals("لاعبون", forms[ArabicPluralRules.Category.ZERO])
        assertEquals(
            "the copy must be named, not silently shipped",
            true,
            ArabicPluralGate.findings(forms).any { it.check == "plural_zero_copies_few" },
        )
    }

    @Test
    fun aCatalogueMissingACategoryIsRejected() {
        assertEquals(listOf("two", "few"), ArabicPluralGate.missingQuantities(listOf("zero", "one", "many", "other")))
        assertTrue(ArabicPluralGate.missingQuantities(ArabicPluralGate.REQUIRED_QUANTITIES).isEmpty())
    }
}
