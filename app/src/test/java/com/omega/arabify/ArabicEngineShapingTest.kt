package com.omega.arabify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ArabicEngineShapingTest {

    @Test
    fun unityDoesNotShapeWithoutAPlugin() {
        val capability = ArabicEngineShaping.capability(GameEngine.UNITY)

        assertEquals(ArabicEngineShaping.Shaping.PLUGIN_REQUIRED, capability.shaping)
        assertFalse(capability.shapesArabic)
    }

    @Test
    fun anUnidentifiedEngineIsNeverAssumedToShape() {
        val capability = ArabicEngineShaping.capability(GameEngine.UNKNOWN)

        assertEquals(ArabicEngineShaping.Shaping.NONE, capability.shaping)
        assertTrue(capability.assumed)
        assertFalse(capability.shapesArabic)
    }

    @Test
    fun theEnginesTheRadarNamedAreAnswered() {
        assertEquals(ArabicEngineShaping.Shaping.NONE, ArabicEngineShaping.capability("MonoGame SpriteFont").shaping)
        assertEquals(ArabicEngineShaping.Shaping.PLUGIN_REQUIRED, ArabicEngineShaping.capability("FontStashSharp").shaping)
        assertEquals(ArabicEngineShaping.Shaping.NONE, ArabicEngineShaping.capability("Cocos Creator").shaping)
    }

    @Test
    fun anUnknownNameFallsBackToTheSafeAnswer() {
        val capability = ArabicEngineShaping.capability("SomeEngine 2")

        assertEquals(ArabicEngineShaping.Shaping.NONE, capability.shaping)
        assertTrue(capability.assumed)
    }

    @Test
    fun thePolicyTakesTheCapabilityInsteadOfAHandPickedBoolean() {
        assertEquals(
            listOf("presentation_forms_needed_at_render"),
            ArabicShapingPolicy.check("مرحبا", ArabicEngineShaping.capability(GameEngine.UNITY)).map { it.code },
        )
        assertEquals(
            listOf("presentation_forms_wrong_for_engine"),
            ArabicShapingPolicy.check("\uFEFB", ArabicEngineShaping.capability(GameEngine.ANDROID)).map { it.code },
        )
    }
}
