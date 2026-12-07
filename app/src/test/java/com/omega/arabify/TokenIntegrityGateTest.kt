package com.omega.arabify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * D7 bug-seeded self-test for A1 + A11. Known-good strings (P) must pass untouched, known-broken ones (F) must be
 * rejected, and the rejection has to name the class that was broken. The bar is every F rejected and no P rejected;
 * the per-class table is printed so the gate's precision and recall are a number in the report, not a claim.
 */
class TokenIntegrityGateTest {
 @Test fun theBracketMeaningComesFromTheConfigFile() {
  // One file declares the meaning per engine. Mindustry's colour markup is markup, an Android resource bracket is a
  // binding, and an engine nobody listed is not declared at all.
  assertTrue(TokenIntegrityGate.bracketDeclarations.isNotEmpty())
  assertEquals(TokenIntegrityGate.BracketSyntax.ENGINE_MARKUP, TokenIntegrityGate.bracketSyntaxFor("mindustry"))
  assertEquals(TokenIntegrityGate.BracketSyntax.ENGINE_MARKUP, TokenIntegrityGate.bracketSyntaxFor("Mindustry 1115"))
  assertEquals(TokenIntegrityGate.BracketSyntax.BINDING, TokenIntegrityGate.bracketSyntaxFor("android"))
  assertEquals(TokenIntegrityGate.BracketSyntax.BINDING, TokenIntegrityGate.bracketSyntaxFor("libGDX 1.12"))
  assertEquals(null, TokenIntegrityGate.bracketSyntaxFor("an-engine-nobody-listed"))
 }
 @Test fun anUndeclaredEngineGetsPlainTextAndAFlag() {
  AndroidResourceLocalizer.declareBracketSyntax("an-engine-nobody-listed")
  assertEquals(TokenIntegrityGate.BracketSyntax.PLAIN_TEXT, AndroidResourceLocalizer.bracketSyntax)
  assertTrue(AndroidResourceLocalizer.bracketSyntaxUndeclared)
  // The Android resource lane declares itself, so it keeps the binding rule and clears the flag.
  AndroidResourceLocalizer.ensureDefaultBracketSyntax("android")
  AndroidResourceLocalizer.declareBracketSyntax("android")
  assertEquals(TokenIntegrityGate.BracketSyntax.BINDING, AndroidResourceLocalizer.bracketSyntax)
  assertFalse(AndroidResourceLocalizer.bracketSyntaxUndeclared)
 }


    private data class PassSeed(val name: String, val source: String, val translated: String)

    private data class FailSeed(val name: String, val cls: TokenIntegrityGate.TokenClass, val source: String, val translated: String)

    private val passes = listOf(
        PassSeed("P1 tag payload translated, tags kept", "Use <color=#F2E6BD>gold</color> now.", "استخدم <color=#F2E6BD>الذهب</color> الآن."),
        PassSeed("P2 numbered printf may reorder", "%1\$s has %2\$d coins", "%2\$d عملة لدى %1\$s"),
        PassSeed("P3 un-numbered printf keeps its order", "%s of %s", "%s من %s"),
        PassSeed("P4 brace group kept", "{0} new messages", "{0} رسالة جديدة"),
        PassSeed("P5 input binding stays English", "Press [interact] to open", "اضغط [interact] للفتح"),
        PassSeed("P6 html entity kept", "Tom &amp; Jerry", "توم &amp; جيري"),
        PassSeed("P7 literal percent stays doubled", "100%% done", "اكتمل 100%%"),
        PassSeed("P8 escape and newline kept", "Line one\\nLine two\\t!", "سطر أول\\nسطر ثان\\t!"),
    )

    private val fails = listOf(
        FailSeed("F1 tag dropped", TokenIntegrityGate.TokenClass.TAG, "<b>Gold</b> here", "الذهب هنا"),
        FailSeed("F2 tag renamed", TokenIntegrityGate.TokenClass.TAG, "<color=#F2E6BD>x</color>", "<color=#F2E6BC>س</color>"),
        FailSeed("F3 tag nesting broken", TokenIntegrityGate.TokenClass.TAG, "<b><i>x</i></b>", "<b><i>س</b></i>"),
        FailSeed("F4 space moved inside a tag", TokenIntegrityGate.TokenClass.TAG, "<color=#FFF>x</color>", "<color=#FFF >س</color>"),
        FailSeed("F5 Arabic inside a tag", TokenIntegrityGate.TokenClass.TAG, "<color=#FFF>x</color>", "<color=أحمر>س</color>"),
        FailSeed("F6 binding translated", TokenIntegrityGate.TokenClass.BINDING, "Press [interact]", "اضغط [تفاعل]"),
        FailSeed("F7 printf lost", TokenIntegrityGate.TokenClass.PRINTF, "You have %d coins", "لديك عملات"),
        FailSeed("F8 printf duplicated", TokenIntegrityGate.TokenClass.PRINTF, "You have %d coins", "لديك %d %d عملة"),
        FailSeed("F9 un-numbered printf reordered", TokenIntegrityGate.TokenClass.PRINTF, "%s x %d", "%d x %s"),
        FailSeed("F10 brace group lost", TokenIntegrityGate.TokenClass.BRACE, "{0} new messages", "رسائل جديدة"),
        FailSeed("F11 html entity dropped", TokenIntegrityGate.TokenClass.ENTITY, "Tom &amp; Jerry", "توم & جيري"),
        FailSeed("F12 escape replaced by a real newline", TokenIntegrityGate.TokenClass.ESCAPE, "Line\\nBreak", "سطر\nفاصل"),
    )

    private val extraFails = listOf(
        FailSeed("X1 real newline dropped", TokenIntegrityGate.TokenClass.NEWLINE, "one\ntwo", "واحد اثنان"),
        FailSeed("X2 Arabic-Indic digit inside a token", TokenIntegrityGate.TokenClass.PRINTF, "%1\$d coins", "%١\$d عملة"),
        FailSeed("X3 tag left unclosed", TokenIntegrityGate.TokenClass.TAG, "<b>x</b>", "<b>س"),
        FailSeed("X4 dollar variable translated", TokenIntegrityGate.TokenClass.DOLLAR, "Hello \${name}", "مرحبا \${اسم}"),
    )

    @Test
    fun everyBrokenSeedIsRejectedAndNamesItsClass() {
        for (seed in fails + extraFails) {
            val failures = TokenIntegrityGate.check(seed.source, seed.translated)
            assertTrue("${seed.name} was not rejected at all", failures.isNotEmpty())
            assertTrue(
                "${seed.name} was rejected but not as ${seed.cls.id}: ${failures.map { it.code }}",
                failures.any { it.cls == seed.cls },
            )
        }
    }

    @Test
    fun noGoodSeedIsRejected() {
        for (seed in passes) {
            val failures = TokenIntegrityGate.check(seed.source, seed.translated)
            assertTrue("${seed.name} was rejected: ${failures.map { it.code }}", failures.isEmpty())
        }
    }

    @Test
    fun perClassPrecisionAndRecall() {
        val seeded = fails + extraFails
        val rows = TokenIntegrityGate.TokenClass.entries.mapNotNull { cls ->
            val own = seeded.filter { it.cls == cls }
            if (own.isEmpty()) return@mapNotNull null
            val truePositives = own.count { seed -> TokenIntegrityGate.check(seed.source, seed.translated).any { it.cls == cls } }
            val falseNegatives = own.size - truePositives
            val falsePositives = passes.count { seed -> TokenIntegrityGate.check(seed.source, seed.translated).any { it.cls == cls } }
            val precision = if (truePositives + falsePositives == 0) 1.0 else truePositives.toDouble() / (truePositives + falsePositives)
            val recall = if (truePositives + falseNegatives == 0) 1.0 else truePositives.toDouble() / (truePositives + falseNegatives)
            "class=${cls.id} ${cls.label} seeds=${own.size} tp=$truePositives fn=$falseNegatives fp=$falsePositives " +
                "precision=$precision recall=$recall" to (precision to recall)
        }
        val table = rows.joinToString("\n") { it.first }
        println("A1+A11 per-class precision and recall:\n$table")
        assertEquals("a class scored precision below 1.0", 0, rows.count { it.second.first < 1.0 })
        assertEquals("a class scored recall below 1.0", 0, rows.count { it.second.second < 1.0 })
    }

    @Test
    fun rejectsTheFirstClassItFindsAndSaysWhatWasExpected() {
        val result = TokenIntegrityGate.checkAndWrap("<b>Gold</b>", "الذهب")
        assertFalse(result.ok)
        assertEquals("b_missing", result.firstCode)
        assertEquals("الذهب", result.text)
        val line = TokenIntegrityGate.describe("item_gold", result.failures.first())
        assertTrue(line, line.contains("key=item_gold"))
        assertTrue(line, line.contains("class=b markup tag"))
        assertTrue(line, line.contains("expected=<b> </b>"))
    }

    // ---- wrapping: four cases, one per decision the mode encodes ----

    @Test
    fun isolatesWrapValuesInsideArabic() {
        val wrapped = TokenIntegrityGate.wrap("لديك %d عملة في {0}", TokenIntegrityGate.WrapMode.ISOLATED)
        assertTrue(wrapped, wrapped.contains("\u2068%d\u2069"))
        assertTrue(wrapped, wrapped.contains("\u2068{0}\u2069"))
    }

    @Test
    fun tagsEscapesAndNewlinesAreNeverWrapped() {
        val wrapped = TokenIntegrityGate.wrap("سطر\\n<b>ذهب</b> %s", TokenIntegrityGate.WrapMode.ISOLATED)
        assertTrue(wrapped, wrapped.contains("\\n"))
        assertFalse(wrapped, wrapped.contains("\u2068\\n\u2069"))
        assertFalse(wrapped, wrapped.contains("\u2068<b>"))
        assertTrue(wrapped, wrapped.contains("\u2068%s\u2069"))
    }

    @Test
    fun enginesThatDoTheirOwnBidiGetNoIsolates() {
        assertEquals(TokenIntegrityGate.WrapMode.SKIP_ENGINE_NATIVE, TokenIntegrityGate.modeFor("renpy"))
        assertEquals(TokenIntegrityGate.WrapMode.SKIP_ENGINE_NATIVE, TokenIntegrityGate.modeFor(GameEngine.GODOT))
        assertEquals(TokenIntegrityGate.WrapMode.SKIP_PRESHAPING, TokenIntegrityGate.modeFor(GameEngine.UNITY))
        assertEquals(TokenIntegrityGate.WrapMode.ISOLATED, TokenIntegrityGate.modeFor(GameEngine.ANDROID))
        val text = "لديك %d عملة"
        assertEquals(text, TokenIntegrityGate.wrap(text, TokenIntegrityGate.WrapMode.SKIP_ENGINE_NATIVE))
        assertEquals(text, TokenIntegrityGate.wrap(text, TokenIntegrityGate.WrapMode.SKIP_PRESHAPING))
    }

    @Test
    fun isolatesAreStrippedBeforeComparison() {
        val source = "You have %d coins"
        val alreadyWrapped = "لديك \u2068%d\u2069 عملة"
        assertTrue(TokenIntegrityGate.check(source, alreadyWrapped).isEmpty())
        val result = TokenIntegrityGate.checkAndWrap(source, alreadyWrapped)
        assertTrue(result.ok)
        assertEquals(1, result.text.count { it == '\u2068' })
    }

    // ---- the resource lane: a rich-text tag moved in resources.arsc ----

    @Test
    fun aBrokenTagInAResourceValueIsRejected() {
        val source = "<b>Level %1\$d</b> &amp; more"
        val renamed = TokenIntegrityGate.check(source, "<b>المستوى %1\$d<//b> &amp; أكثر")
        assertTrue(renamed.map { it.code }.toString(), renamed.any { it.cls == TokenIntegrityGate.TokenClass.TAG })
        val swapped = TokenIntegrityGate.check("<b>a</b><i>b</i>", "<i>ب</i><b>أ</b>")
        assertTrue(swapped.map { it.code }.toString(), swapped.any { it.code == "b_tag_order" })
        val kept = TokenIntegrityGate.check(source, "<b>المستوى %1\$d</b> &amp; أكثر")
        assertTrue("kept=" + kept.map { it.code }, kept.isEmpty())
    }

    /**
     * The honest limit, asserted so the report cannot overstate A11: a tag pair that keeps its order, spelling and
     * balance but wraps different words is not a token failure. The payload is content coverage (A17), which the
     * asset lane runs separately.
     */
    @Test
    fun aTagPairThatWrapsTheWrongWordsIsNotATokenFailure() {
        assertTrue(TokenIntegrityGate.check("<b>Level %1\$d</b>", "<b>المستوى %1\$d</b>").isEmpty())
        assertTrue(TokenIntegrityGate.check("<b>Level</b> %1\$d", "<b>المستوى %1\$d</b>").isEmpty())
    }

    // ---- the resource lane uses the same gate on the value it writes ----

    @Test
    fun theResourceLaneRejectsADroppedCloseTagAndKeepsTheSource() {
        val dropped = finishArabicValue("<b>Level %1\$d</b>", "<b>المستوى %1\$d")
        assertEquals("token:b_missing", dropped.reason)
        assertEquals(null, dropped.text)

        val kept = finishArabicValue("<b>Level %1\$d</b> &amp; more", "<b>المستوى %1\$d</b> &amp; أكثر")
        assertEquals("reason=" + kept.reason, null, kept.reason)
        assertTrue(kept.text!!, kept.text!!.contains("<b>") && kept.text!!.contains("</b>") && kept.text!!.contains("&amp;"))
    }

    @Test
    fun theResourceLaneWrapsInItsOwnMode() {
        assertEquals(TokenIntegrityGate.WrapMode.ISOLATED, AndroidResourceLocalizer.tokenWrapMode)
        // The asset lane writes text an engine draws itself and pre-shapes, so it writes no isolates by default;
        // an isolate there is a box on screen. The resource lane keeps them, because Android views render them.
        assertEquals(TokenIntegrityGate.WrapMode.SKIP_PRESHAPING, AssetTextTransformer.tokenWrapMode)
        val written = finishArabicValue("You have %d coins", "لديك %d عملة")
        assertTrue(written.text!!, written.text!!.contains("\u2068%d\u2069"))
    }

    // ---- bracket meaning is declared per engine, never guessed ----

    @Test
    fun anEngineThatDeclaresMarkupNeverGetsItsBracketsIsolated() {
        val markup = TokenIntegrityGate.BracketSyntax.ENGINE_MARKUP
        assertEquals(markup, TokenIntegrityGate.bracketSyntaxFor("mindustry"))
        val source = "[accent]Server closed"
        val translated = "[accent]إغلاق الخادم"
        assertTrue(TokenIntegrityGate.check(source, translated, markup).isEmpty())
        val wrapped = TokenIntegrityGate.wrap(translated, TokenIntegrityGate.WrapMode.ISOLATED, markup)
        assertEquals(translated, wrapped)
    }

    @Test
    fun anIsolateAroundMarkupFailsInsteadOfShipping() {
        val markup = TokenIntegrityGate.BracketSyntax.ENGINE_MARKUP
        val isolated = "\u2068[accent]\u2069إغلاق الخادم"
        val failures = TokenIntegrityGate.check("[accent]Server closed", isolated, markup)
        assertTrue(failures.map { it.code }.toString(), failures.any { it.code == "b_markup_isolated" })
    }

    @Test
    fun anUndeclaredEngineGetsPlainTextAndSaysSo() {
        assertEquals(null, TokenIntegrityGate.bracketSyntaxFor("some-new-engine"))
        assertEquals(null, TokenIntegrityGate.bracketSyntaxFor(GameEngine.UNKNOWN))
        assertEquals(TokenIntegrityGate.BracketSyntax.ENGINE_MARKUP, TokenIntegrityGate.bracketSyntaxFor("mindustry"))
        val plain = TokenIntegrityGate.BracketSyntax.PLAIN_TEXT
        assertTrue(TokenIntegrityGate.check("Press [interact]", "اضغط [تفاعل]", plain).isEmpty())
        AssetTextTransformer.declareBracketSyntax("some-new-engine")
        assertEquals(TokenIntegrityGate.BracketSyntax.PLAIN_TEXT, AssetTextTransformer.bracketSyntax)
        assertTrue(AssetTextTransformer.bracketSyntaxUndeclared)
        AssetTextTransformer.declareBracketSyntax("mindustry")
        assertEquals(TokenIntegrityGate.BracketSyntax.ENGINE_MARKUP, AssetTextTransformer.bracketSyntax)
        assertFalse(AssetTextTransformer.bracketSyntaxUndeclared)
        AssetTextTransformer.declareBracketSyntax("android")
        assertEquals(TokenIntegrityGate.BracketSyntax.BINDING, AssetTextTransformer.bracketSyntax)
    }
}
