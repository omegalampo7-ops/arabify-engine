package com.omega.arabify

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The wrap mode has to govern restore as well as the write. Restore inserts isolates by default, so a lane that
 * declared it writes none still had them inserted, and the gate then rejected the lane's own output as "an isolate
 * around markup". On the Mindustry bundle that was 395 of 413 token rejects, every one of them self-inflicted.
 */
class WrapModeRestoreTest {

    private val source = "[accent]Waiting for next map..."

    @Test
    fun aLaneThatDeclaresNoIsolatesGetsNoneFromRestore() {
        val protected = PlaceholderProtector.protect(source)
        val translated = "في انتظار الخريطة ${protected.markers.single()}"

        val isolated = PlaceholderProtector.restore(translated, protected, isolateInArabic = true)
        assertTrue("the default restore does isolate, which is why the lane had to say so", isolated.contains('\u2068'))
        val refused = TokenIntegrityGate.checkAndWrap(
            source, isolated, TokenIntegrityGate.WrapMode.SKIP_PRESHAPING, TokenIntegrityGate.BracketSyntax.ENGINE_MARKUP,
        )
        assertFalse("an isolate around markup must fail the gate", refused.ok)
        assertEquals("b_markup_isolated", refused.failures.first().code)

        val plain = PlaceholderProtector.restore(translated, protected, isolateInArabic = false)
        assertFalse(plain.contains('\u2068'))
        assertFalse(plain.contains('\u2069'))
        assertTrue(plain.contains("[accent]"))
        val accepted = TokenIntegrityGate.checkAndWrap(
            source, plain, TokenIntegrityGate.WrapMode.SKIP_PRESHAPING, TokenIntegrityGate.BracketSyntax.ENGINE_MARKUP,
        )
        assertTrue(accepted.failures.toString(), accepted.ok)
    }

    @Test
    fun theAssetLaneWritesNoIsolateWhenItDeclaresNone() = runBlocking {
        val wrap = AssetTextTransformer.tokenWrapMode
        val brackets = AssetTextTransformer.bracketSyntax
        val undeclared = AssetTextTransformer.bracketSyntaxUndeclared
        try {
            AssetTextTransformer.tokenWrapMode = TokenIntegrityGate.WrapMode.SKIP_PRESHAPING
            AssetTextTransformer.bracketSyntax = TokenIntegrityGate.BracketSyntax.ENGINE_MARKUP
            val result = AssetTextTransformer.transformValue(source) { protected ->
                "في انتظار الخريطة ${MarkerPattern.find(protected)?.value ?: ""}"
            }
            assertTrue("the lane rejected its own output: ${result.reason}", result.translated)
            assertFalse("a pre-shaping lane wrote an isolate: ${result.text}", result.text.contains('\u2068'))
            assertTrue("the markup tag must survive: ${result.text}", result.text.contains("[accent]"))
        } finally {
            AssetTextTransformer.tokenWrapMode = wrap
            AssetTextTransformer.bracketSyntax = brackets
            AssetTextTransformer.bracketSyntaxUndeclared = undeclared
        }
    }
}
