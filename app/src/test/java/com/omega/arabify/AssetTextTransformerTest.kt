package com.omega.arabify

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.Test

class AssetTextTransformerTest {

    // These tests assert the exact text a pipeline produces, so the default FSI/PDI isolation is off for
    // them; PlaceholderIsolationTest covers the default itself.
    @Before
    fun isolationOffForExactTextAssertions() { PlaceholderIsolation.enabled = false }

    @After
    fun isolationBackOn() { PlaceholderIsolation.enabled = true }
 @Test fun textFileTranslatesLinesAndKeepsCommentsAndPlaceholders()=runBlocking {
  val source="# dialogue\nThe door is open, {player}.\n"
  val result=AssetTextTransformer.transform("assets/dialogue.txt",source){ "الباب مفتوح، __ARABIFY_TOKEN_0__." }
  assertTrue(result.text.contains("# dialogue"))
  assertTrue(result.text.contains("الباب مفتوح، {player}."))
  assertEquals(1,result.translated)
 }

 @Test fun jsonTranslatesValuesKeepsKeysAndRestoresPlaceholders()=runBlocking {
  val source="""{"menu":"Start Game","dialogue":{"welcome":"Hello {player}","url":"https://example.com"}}"""
  val result=AssetTextTransformer.transform("assets/localization/en.json",source) {
   if(it=="Start Game") "ابدأ اللعبة" else "مرحباً __ARABIFY_TOKEN_0__"
  }
  assertTrue(result.text.contains("\"menu\": \"ابدأ اللعبة\""))
  assertTrue(result.text.contains("مرحباً {player}"))
  assertTrue(result.text.contains("https://example.com"))
  assertEquals(2,result.translated)
 }

 @Test fun propertiesKeepsKeysAndComments()=runBlocking {
  val source="# menu\nmenu.start=Start Game\nmenu.exit=Exit"
  val result=AssetTextTransformer.transform("assets/lang.properties",source){ "ابدأ" }
  assertTrue(result.text.contains("menu.start=ابدأ"))
  assertTrue(result.text.contains("# menu"))
  assertEquals(2,result.translated)
 }

 @Test fun appleStringsKeepsKeysAndSyntax()=runBlocking {
  val source="\"start_button\" = \"Start Game\";\n"
  val result=AssetTextTransformer.transform("assets/en.strings",source){ "ابدأ اللعبة" }
  assertEquals("\"start_button\" = \"ابدأ اللعبة\";",result.text.trim())
  assertEquals(1,result.translated)
 }

 @Test fun lostPlaceholderIsRepairedBySegmentedTranslation()=runBlocking {
  // The translator drops the marker on the whole string; the repair tier
  // translates the marker-free segments and reassembles with the placeholder
  // back in place instead of rejecting.
  val source="Hello {player}"
  val result=AssetTextTransformer.transform("assets/dialogue.txt",source){"مرحبا"}
  // Boundary whitespace around the placeholder is structural and survives.
  assertEquals("مرحبا {player}",result.text)
  assertEquals(1,result.translated)
  assertEquals(0,result.skipped)
  assertEquals(1,result.repaired)
 }

 @Test fun englishOnlyTranslationStillRejectedEvenAfterRepair()=runBlocking {
  val source="Hello {player}"
  val result=AssetTextTransformer.transform("assets/dialogue.txt",source){ "Hello there friend" }
  assertEquals(source,result.text)
  assertEquals(0,result.translated)
  assertEquals(1,result.skipped)
 }
 @Test fun duplicatedPlaceholderRejectsTranslation()=runBlocking {
  val source = "Hello {player}"
  val result = AssetTextTransformer.transform("assets/dialogue.txt",source) { protected ->
   // Echo the marker this string actually carries, twice: a translation that repeats a placeholder must be refused.
   val token = MarkerPattern.find(protected)!!.value
   "مرحبا $token $token"
  }
  assertEquals(source,result.text)
  assertEquals(0,result.translated)
  assertEquals(1,result.skipped)
 }


 @Test fun reorderedPrintfPlaceholdersLeaveOriginalTextUnchanged()=runBlocking {
  val source = "You have %s keys and %d lives"
  val result = AssetTextTransformer.transform("assets/dialogue.txt", source) { protected ->
   // A translator that reorders the two placeholders: each one moves to the other's slot, so the marker set no longer
   // matches the source order and the string has to stay English.
   val markers = MarkerPattern.findAll(protected).associateBy { it.groupValues[1].toInt() }
   "لديك ${markers.getValue(1).value} حياة و ${markers.getValue(0).value} مفاتيح"
  }
  assertEquals(source, result.text)
  assertEquals(0, result.translated)
  assertEquals(1, result.skipped)
 }

 @Test fun newlyIntroducedPlaceholderLeavesOriginalTextUnchanged()=runBlocking {
  val source = "Welcome home"
  val result = AssetTextTransformer.transform("assets/dialogue.txt", source) { "مرحبًا {enemy}" }
  assertEquals(source, result.text)
  assertEquals(0, result.translated)
  assertEquals(1, result.skipped)
 }

 @Test fun nulCharactersArePreservedAndNeverSentToTranslator()=runBlocking {
  val source="Start\u0000Game"
  var translatorCalled=false
  val result=AssetTextTransformer.transform("assets/dialogue.txt",source){
   translatorCalled=true
   "ابدأ اللعبة"
  }
  assertFalse(translatorCalled)
  assertEquals(source,result.text)
  assertEquals(0,result.translated)
  assertEquals(1,result.skipped)
 }


 @Test fun respectsTranslationCandidateLimitAndLeavesRemainingSourceUnchanged()=runBlocking {
  val source="First line\nSecond line"
  var calls=0
  val result=AssetTextTransformer.transform(
   path="assets/limited.txt",
   source=source,
   maxTranslationCandidates=1
  ) {
   calls++
   "سطر مترجم"
  }
  assertEquals(1,calls)
  assertEquals("سطر مترجم\nSecond line",result.text)
  assertEquals(1,result.translated)
  assertEquals(1,result.skipped)
 }

 @Test fun jsonTranslationPropagatesCoroutineCancellationInsteadOfSkippingIt() {
  val observed=runCatching {
   runBlocking {
    AssetTextTransformer.transform("assets/strings.json","""{"label":"Welcome to the castle"}""") {
     throw CancellationException("cancel translation")
    }
   }
  }.exceptionOrNull()
  assertTrue(observed is CancellationException)
 }

 @Test fun preservesLiteralLegacyMarkerTextWhenAnotherPlaceholderIsPresent()=runBlocking {
  val source = "Welcome __ARABIFY_TOKEN_0__ {player}"
  val result = AssetTextTransformer.transform("assets/dialogue.txt", source) { value ->
   value.replace("Welcome", "أهلًا")
  }
  assertEquals("أهلًا __ARABIFY_TOKEN_0__ {player}", result.text)
  assertEquals(1, result.translated)
  assertEquals(0, result.skipped)
 }


 @Test fun mangledMarkerIsRecoveredInsteadOfRejected()=runBlocking {
  val source="wave=Wave {0} incoming"
  val result=AssetTextTransformer.transform("assets/bundle.properties",source){
   "الموجة __arabify_token_0__ قادمة"
  }
  assertTrue(result.text.contains("الموجة {0} قادمة"))
  assertEquals(1,result.translated)
  assertEquals(0,result.skipped)
  assertEquals(1,result.repaired)
  assertEquals(1,result.repairReasons["marker_recovered"])
 }

 @Test fun droppedMarkerIsRepairedBySegmentedTranslation()=runBlocking {
  val source="wave=Wave {0} incoming now"
  val result=AssetTextTransformer.transform("assets/bundle.properties",source){ text ->
   if(text.contains("__ARABIFY_TOKEN_")) "ترجمة كاملة بدون العلامة" else "جزء:$text"
  }
  assertTrue(result.text.contains("{0}"))
  assertEquals(1,result.translated)
  assertEquals(0,result.skipped)
  assertEquals(1,result.repaired)
  assertEquals(1,result.repairReasons["segmented_placeholders"])
 }

 @Test fun transformValueReportsRepair()=runBlocking {
  val result=AssetTextTransformer.transformValue("Wave {0} incoming"){ text ->
   if(text.contains("__ARABIFY_TOKEN_")) "ترجمة بدون علامة" else "جزء:$text"
  }
  assertTrue(result.translated)
  assertEquals("segmented_placeholders",result.repair)
  assertTrue(result.text.contains("{0}"))
 }

 @Test fun transformValueSkipsAlreadyArabicSource()=runBlocking {
  // Arabic source never reaches the translator (re-run protection lives in
  // looksTranslatable, which rejects any Arabic-script value up front).
  val result=AssetTextTransformer.transformValue("لعبة جديدة"){ "SHOULD_NOT_BE_CALLED" }
  assertTrue(!result.translated)
  assertEquals("not_translatable",result.reason)
 }

 @Test fun transformValueSkipsNonEnglishSource()=runBlocking {
  val result=AssetTextTransformer.transformValue("Joueur contre environnement facile maintenant"){ "SHOULD_NOT_BE_CALLED" }
  assertTrue(!result.translated)
  assertEquals("source_language:not_english",result.reason)
 }

 @Test fun transformSkipsNonEnglishSourceInMainPath()=runBlocking {
  val source="greeting=Bonjour le monde entier maintenant\nstart=Start Game"
  val result=AssetTextTransformer.transform("assets/bundle.properties",source){ "مترجم:$it" }
  assertEquals(1,result.translated)
  assertEquals(1,result.skipped)
  assertEquals(1,result.skipReasons["source_language:not_english"])
  assertTrue(result.text.contains("greeting=Bonjour le monde entier maintenant"))
 }

 @Test fun transformReportsFitWarningsForLongArabic()=runBlocking {
  val result=AssetTextTransformer.transform("assets/bundle.properties","unit=Zephyr"){ "وحدة زفير المحمولة بعيدة المدى جداً" }
  assertEquals(1,result.translated)
  assertEquals(1,result.fitWarnings)
  assertTrue(result.fitWarningSamples.isNotEmpty())
 }

 @Test fun transformValueStillTranslatesShortEnglish()=runBlocking {
  val result=AssetTextTransformer.transformValue("Options"){ "خيارات" }
  assertTrue(result.translated)
  assertEquals("خيارات",result.text)
 }

 @Test fun reportCountsTheGatesThatOnlyFlag()=runBlocking {
  val result=AssetTextTransformer.transform("assets/dialogue.txt","You have 3 lives"){ "لديك أرواح" }
  assertEquals(1,result.flagReasons["A17_number_missing"])
 }

 @Test fun aCleanTranslationCarriesNoFlags()=runBlocking {
  // Not a second-person line and no count: "You have 3 lives" now carries gender_unresolved on purpose, because
  // Arabic has to pick an addressee gender the English source never gave.
  val result=AssetTextTransformer.transform("assets/dialogue.txt","The gate is open"){ "البوابة مفتوحة" }
  assertTrue(result.flagReasons.isEmpty())
 }
}
