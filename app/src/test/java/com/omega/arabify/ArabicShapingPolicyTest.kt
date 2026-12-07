package com.omega.arabify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ArabicShapingPolicyTest {

    @Test
    fun logicalTextForAShapingEngineIsCorrect() {
        assertTrue(ArabicShapingPolicy.check("مرحبا", engineShapesArabic = true).isEmpty())
    }

    @Test
    fun presentationFormsForAShapingEngineIsDoubleDistortion() {
        assertEquals(
            listOf("presentation_forms_wrong_for_engine"),
            ArabicShapingPolicy.check("ﻻ", engineShapesArabic = true).map { it.code },
        )
    }

    @Test
    fun presentationFormsAreTheOnlyCorrectCaseForANonShapingEngine() {
        assertTrue(ArabicShapingPolicy.check("ﻻ", engineShapesArabic = false).isEmpty())
    }

    @Test
    fun logicalTextForANonShapingEngineNeedsARenderStep() {
        assertEquals(
            listOf("presentation_forms_needed_at_render"),
            ArabicShapingPolicy.check("لا", engineShapesArabic = false).map { it.code },
        )
    }
}
