package com.omega.arabify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaceholderProtectorTest {
 @Test fun protectsAndRestoresGameTokens() {
  val source = "Hello {player}, score %1\$d and \${coins} <b>now</b>\\n"
  val protected = PlaceholderProtector.protect(source)
  assertEquals(source, PlaceholderProtector.restore(protected.text, protected))
  assertEquals(6, protected.tokens.size)
 }
 @Test fun protectsSquareBracketMarkup() {
  val source = "[red]Warning:[] core [#ff8800]under attack[] {0}"
  val protected = PlaceholderProtector.protect(source)
  assertEquals(source, PlaceholderProtector.restore(protected.text, protected))
  assertEquals(5, protected.tokens.size)
  assertFalse(protected.text.contains("[red]"))
 }
 @Test fun leavesNormalTextAlone() {
  val source = "Welcome to the island"
  val protected = PlaceholderProtector.protect(source)
  assertEquals(source, protected.text)
  assertEquals(emptyList<String>(), protected.tokens)
 }

 @Test fun protectsPrintfWidthPrecisionAndLiteralPercent() {
  val dollar = 36.toChar()
  val source = "Score %1" + dollar + "02d, accuracy %.2f, player %1" + dollar + "s, 100% complete, %% ready"
  val protected = PlaceholderProtector.protect(source)
  val expected = listOf("%1" + dollar + "02d", "%.2f", "%1" + dollar + "s", "%%")
  assertEquals(expected, protected.tokens)
  assertEquals(source, PlaceholderProtector.restore(protected.text, protected))
 }
 @Test fun everyOccurrenceCarriesItsOwnMarker() {
  val protected = PlaceholderProtector.protect("You have %s keys and %d lives")
  assertEquals(2, protected.markers.size)
  assertEquals(protected.markers.size, protected.markers.toSet().size)
  protected.markers.forEach { assertFalse(it == "__ARABIFY_TOKEN_0__" || it == "__ARABIFY_TOKEN_1__") }
 }
 @Test fun twoPlaceholdersComeBackInTheirOwnSlots() {
  // The translator keeps both placeholders but swaps their positions. Each one has to return to the slot the
  // translation put it in, carrying its own token, or a player reads the count where the name should be.
  val source = "You have %s keys and %d lives"
  val protected = PlaceholderProtector.protect(source)
  val byIndex = MarkerPattern.findAll(protected.text).associateBy { it.groupValues[1].toInt() }
  val translated = "لديك ${byIndex.getValue(1).value} حياة و ${byIndex.getValue(0).value} مفاتيح"
  val restored = PlaceholderProtector.restore(translated, protected, isolateInArabic = false)
  assertEquals("لديك %d حياة و %s مفاتيح", restored)
 }
 @Test fun theMarkerIsNotASequenceRealTextCanHold() {
  // A game whose own text contains the legacy literal must not have it eaten, and the marker we hand the engine
  // must be one no real string carries: same source twice gives two different markers.
  val source = "Literal __ARABIFY_TOKEN_0__ and {player}"
  val first = PlaceholderProtector.protect(source)
  val second = PlaceholderProtector.protect(source)
  assertFalse(first.markers.single() == second.markers.single())
  assertTrue(first.text.contains("__ARABIFY_TOKEN_0__"))
  assertEquals(source, PlaceholderProtector.restore(first.text, first))
 }
 @Test fun avoidsCollisionsWithLiteralLegacyMarkerText() {
  val source = "Literal __ARABIFY_TOKEN_0__ and {player}"
  val protected = PlaceholderProtector.protect(source)
  assertTrue(protected.text.contains("__ARABIFY_TOKEN_0__"))
  assertEquals(1, protected.markers.size)
  assertFalse(source.contains(protected.markers.single()))
  assertEquals(source, PlaceholderProtector.restore(protected.text, protected))
 }


    @Test
    fun protectsGettextPercentHashPlaceholder() {
        val source = "Hit %# vehicles"
        val protected = PlaceholderProtector.protect(source)
        assertEquals(listOf("%#"), protected.tokens)
        assertEquals(source, PlaceholderProtector.restore(protected.text, protected))
    }


    @Test
    fun isolationIsOnByDefaultAndCanBeTurnedOff() {
        val source = "Hello %1\$s"
        val protected = PlaceholderProtector.protect(source)
        val translated = protected.text.replace("Hello", "مرحبا")

        PlaceholderIsolation.enabled = true
        val isolated = PlaceholderProtector.restore(translated, protected)
        assertTrue(isolated.contains("\u2068%1\$s\u2069"))

        PlaceholderIsolation.enabled = false
        val plain = PlaceholderProtector.restore(translated, protected)
        assertTrue(plain.contains("%1\$s"))
        assertTrue(!plain.contains("\u2068"))

        PlaceholderIsolation.enabled = true
    }

    @Test
    fun presentationFormsAreNotCountedAsArabicLetters() {
        assertEquals(0, ArabicStyleLint.isArabicLetter('\uFEFB').compareTo(false).let { if (ArabicStyleLint.isArabicLetter('\uFEFB')) 1 else 0 })
        assertEquals(1, ArabicCoverageGate.presentationForms("\uFEFB"))
        assertEquals(0, ArabicCoverageGate.presentationForms("لا"))
    }
}
