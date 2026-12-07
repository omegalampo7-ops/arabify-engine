package com.omega.arabify

import com.reandroid.apk.ApkModule
import com.reandroid.arsc.chunk.PackageBlock
import com.reandroid.arsc.chunk.TableBlock
import com.reandroid.arsc.value.ResConfig
import java.io.File
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive



/**
 * Run one recoverable resource-localization step without converting structured
 * coroutine cancellation into an ordinary skipped-string result.
 */
internal suspend fun runRecoverableLocalizationStep(
 onFailure: (Exception) -> Unit,
 block: suspend () -> Unit
) {
 try {
  block()
 } catch (cancelled: CancellationException) {
  throw cancelled
 } catch (error: Exception) {
  onFailure(error)
 }
}

internal data class AndroidLocalizationReport(
 val packageName: String,
 val discoveredStrings: Int,
 val translatedStrings: Int,
 val existingArabicStrings: Int,
 val skippedStrings: Int,
 val signedApk: File,
 /** Why a string was left in its source language, keyed by reason. Sums to [skippedStrings]. */
 val skipReasons: Map<String, Int> = emptyMap(),
 /** File-level review findings (glossary and register consistency). Reported, never blocking. */
 val reviewFindings: List<String> = emptyList(),
 /**
  * A7's documented limit, counted: plural bags whose zero/two form is a copy of the plural. Reported, never blocking,
  * because refusing the bag would leave the game with no string at all.
  */
 val pluralMorphologyCopied: Int = 0,
 /** How many plural bags took each zero route (`zero_from_singular`, `zero_negation`, `zero_copies_plural`). */
 val zeroRoutes: Map<String, Int> = emptyMap()
)

/**
 * One-line result summary that names what the remainder actually is, so a
 * partial run never reads as a full localization. [skippedStrings] keeps the
 * source text, [existingArabicStrings] already carried Arabic.
 */
internal fun AndroidLocalizationReport.summaryLine(): String {
    val parts = mutableListOf("${translatedStrings} نصًا من ${discoveredStrings}")
    if (existingArabicStrings > 0) parts += "$existingArabicStrings عربي أصلًا"
    if (skippedStrings > 0) parts += "$skippedStrings بقيت بلغتها الأصلية"
    zeroRoutes["zero_from_singular"]?.let { parts += "$it صيغة صفر من المفرد" }
    zeroRoutes["zero_negation"]?.let { parts += "$it صيغة صفر بالنفي" }
    if (pluralMorphologyCopied > 0) parts += "$pluralMorphologyCopied مجموعة جمع اتكتبت بصيغة الجمع للصفر والاثنين"
    return "اكتمل إنشاء الموارد العربية: " + parts.joinToString("، ")
}

private val skipReasonLabels = mapOf(
    "already_arabic_source" to "نص عربي أصلًا",
    "blank_source" to "نص فاضي",
    "translator_error" to "فشل المترجم",
    "empty_translation" to "ترجمة فاضية",
    "no_arabic_output" to "المترجم رجّع نفس النص",
    "placeholder_lost" to "متغيرات ضاعت",
    "placeholder_duplicated" to "متغيرات اتكررت",
    "placeholder_order_changed" to "ترتيب المتغيرات اتغير",
    "unexpected_placeholder" to "متغيرات غريبة",
    "unexpected_expansion" to "نص أطول من المسموح",
    "incomplete_bag" to "مجموعة ناقصة",
    "quality_gate" to "رفضت بوابة الجودة",
)

/** Why the remaining strings were left alone, largest group first. Null when nothing was skipped. */
internal fun AndroidLocalizationReport.summaryReasonsLine(): String? {
    if (skipReasons.isEmpty()) return null
    val parts = skipReasons.entries
        .sortedByDescending { it.value }
        .map { (reason, count) -> "${skipReasonLabel(reason)}: $count" }
    return "أسباب ترك النصوص: " + parts.joinToString("، ")
}

/** A token reason reads as its class, not as a bare code, in the Arabic summary line. */
private fun skipReasonLabel(reason: String): String =
    if (reason.startsWith("token:")) "مخالفة رموز (" + reason.removePrefix("token:") + ")" else skipReasonLabels[reason] ?: reason

internal data class FinishedArabicValue(val text: String? = null, val reason: String? = null)

/**
 * A1 and A11 on the resource lane: the value keeps the tags, placeholders, entities and escapes its source line
 * carries, or it does not ship. The check runs on the text that would be written into resources.arsc, after the
 * safe style rewrites, so the string a resource gets is the string that was checked. A moved `<b>` in a resource is
 * a visible break: the tag either formats the wrong half of the line or takes the rest of the screen with it.
 */
internal fun finishArabicValue(source: String, restored: String): FinishedArabicValue {
    val styled = ArabicStyleLint.lint(restored, AndroidResourceLocalizer.numerals).text
    val check = TokenIntegrityGate.checkAndWrap(
        source, styled, AndroidResourceLocalizer.tokenWrapMode, AndroidResourceLocalizer.bracketSyntax,
    )
    if (!check.ok) return FinishedArabicValue(null, "token:" + check.failures.first().code)
    return FinishedArabicValue(check.text)
}

internal object AndroidResourceLocalizer {
   /** Game-level digit family. Western by default per the standard; a game overrides it for its run. */
   var numerals: ArabicStyleLint.NumeralPolicy = ArabicStyleLint.PRODUCT_DEFAULT
   /** Isolate wrapping for this lane, from the engine that draws the string. Android resources are drawn by the
    *  platform text stack, which handles isolates; a lane writing for a pre-shaped path turns them off. */
   var tokenWrapMode: TokenIntegrityGate.WrapMode = TokenIntegrityGate.WrapMode.ISOLATED
   /** What a bracket means on this lane. Android resources carry no bracket syntax of their own, so the lane
    *  declares a binding and a game that uses brackets as markup declares it before the run. */
   var bracketSyntax: TokenIntegrityGate.BracketSyntax = TokenIntegrityGate.BracketSyntax.PLAIN_TEXT
   /** True when the game declared no bracket meaning and the lane fell back to plain text. */
   var bracketSyntaxUndeclared: Boolean = false
   /** The engine whose bracket meaning a caller declared for this run, if any. */
   var bracketSyntaxDeclaredBy: String? = null

   /** Declares the bracket meaning for a game's engine by name, falling back to plain text and a report flag. */
   fun declareBracketSyntax(engineName: String) {
       val declared = TokenIntegrityGate.bracketSyntaxFor(engineName)
       bracketSyntax = declared ?: TokenIntegrityGate.BracketSyntax.PLAIN_TEXT
       bracketSyntaxUndeclared = declared == null
       bracketSyntaxDeclaredBy = engineName
   }

   /** The lane's own default, used only when the game declared nothing: Android resources, where a bracket is a
    *  binding. A game that declared its engine keeps that declaration. */
   internal fun ensureDefaultBracketSyntax(engineName: String) {
       if (bracketSyntaxDeclaredBy == null) declareBracketSyntax(engineName)
   }
 suspend fun localizeEnglishStrings(
  inputApk: File,
  outputApk: File,
  unsignedApk: File,
  translator: OfflineArabicTranslator,
  context: android.content.Context,
  onProgress: (Int, Int) -> Unit = { _, _ -> }
 ): AndroidLocalizationReport = localizeEnglishStrings(
  inputApk, outputApk, unsignedApk,
  { text -> translator.translateEnglishToArabic(text) },
  context, onProgress
 )

 suspend fun localizeEnglishStrings(
  inputApk: File,
  outputApk: File,
  unsignedApk: File,
  translate: suspend (String) -> String,
  context: android.content.Context,
  onProgress: (Int, Int) -> Unit = { _, _ -> }
 ): AndroidLocalizationReport {
   AndroidResourceLocalizer.ensureDefaultBracketSyntax("android")
  val report = transformEnglishStringsToUnsigned(inputApk, unsignedApk, translate, onProgress)
  ApkSigningService.signAndVerify(context, unsignedApk, outputApk)
  return report.copy(signedApk = outputApk)
 }

 /**
  * JVM-pure core: rewrites the default string table into an -ar config and
  * writes the UNSIGNED APK. The host (MainActivity) owns the Context needed
  * for signing, so adapter wrappers can run this core without one. The
  * returned report's signedApk carries the unsigned artifact until the host
  * finalizes it.
  */
 internal suspend fun transformEnglishStringsToUnsigned(
  inputApk: File,
  unsignedApk: File,
  translate: suspend (String) -> String,
  onProgress: (Int, Int) -> Unit = { _, _ -> }
 ): AndroidLocalizationReport {
   AndroidResourceLocalizer.ensureDefaultBracketSyntax("android")
  require(inputApk.isFile) { "ملف اللعبة الأصلي غير موجود." }
  val module = ApkModule.loadApkFile(inputApk)
  try {
   module.setLoadDefaultFramework(false)
   val manifest = module.getAndroidManifest() ?: error("تعذر قراءة AndroidManifest.xml.")
   val packageName = manifest.getPackageName() ?: error("معرّف الحزمة غير موجود.")
   val table = module.getTableBlock() ?: error("لا يحتوي APK على جدول موارد Android.")
   val packageBlock = findPackage(table, packageName) ?: error("تعذر مطابقة موارد الحزمة مع $packageName.")
   val stringType = packageBlock.getSpecTypePair("string") ?: error("لم يتم العثور على موارد string داخل التطبيق.")
   val sources = mutableListOf<Pair<String, String>>()
   val typeBlocks = stringType.getTypeBlocks()
   while (typeBlocks.hasNext()) {
    val typeBlock = typeBlocks.next()
    if (!typeBlock.getResConfig().getQualifiers().isNullOrEmpty()) continue
    for (entry in typeBlock.listEntries(true)) {
     val name = entry.getName() ?: continue
     val value = entry.getValueAsString() ?: continue
     if (value.isNotBlank() && sources.none { it.first == name }) sources += name to value
    }
   }
   // Default-config plurals and string-array bags: (type, name, bag items as
   // (key, text)). Only bags whose items are ALL plain strings are picked up;
   // reference/typed bags are left untouched.
   data class BagSource(val typeName: String, val name: String, val items: List<Pair<Int, String>>)
   val bagSources = mutableListOf<BagSource>()
   for (bagType in listOf("plurals", "array")) {
    val pair = packageBlock.getSpecTypePair(bagType) ?: continue
    val bagTypeBlocks = pair.getTypeBlocks()
    while (bagTypeBlocks.hasNext()) {
     val bagBlock = bagTypeBlocks.next()
     if (!bagBlock.getResConfig().getQualifiers().isNullOrEmpty()) continue
     for (entry in bagBlock.listEntries(true)) {
      val name = entry.getName() ?: continue
      val mapArray = entry.getResValueMapArray() ?: continue
      val items = mutableListOf<Pair<Int, String>>()
      var allStrings = true
      for (bagIndex in 0 until mapArray.size()) {
       val bagItem = mapArray.get(bagIndex)
       val text = bagItem.getValueAsString()
       if (bagItem.getValueType() != com.reandroid.arsc.value.ValueType.STRING || text == null) {
        allStrings = false
        break
       }
       items += bagItem.getNameId() to text
      }
      if (allStrings && items.isNotEmpty() && bagSources.none { it.typeName == bagType && it.name == name }) {
       bagSources += BagSource(bagType, name, items)
      }
     }
    }
   }
   val bagItemCount = bagSources.sumOf { it.items.size }
   val totalUnits = sources.size + bagItemCount
   require(totalUnits > 0) { "لم يتم العثور على نصوص string افتراضية قابلة للترجمة." }

   var translated = 0
   var existingArabic = 0
   var skipped = 0
   val fileEntries = mutableListOf<ArabicFileReview.Entry>()
   val arabicConfig = ResConfig.parse("-ar")
   var lastSkipReason = "translator_error"
   val skipReasons = mutableMapOf<String, Int>()
   fun countSkip(reason: String, count: Int = 1) {
    skipReasons[reason] = (skipReasons[reason] ?: 0) + count
   }

   // Shared per-string pipeline: glossary hit or offline translator, then
   // placeholder restore. Returns null when the quality gate or the
   // translator rejected the value; cancellation escapes.
   suspend fun translateOrNull(source: String): String? {
    var rejected = false
    var restored: String? = null
    val protected = PlaceholderProtector.protect(source)
    runRecoverableLocalizationStep(onFailure = { rejected = true; lastSkipReason = "translator_error" }) {
     // The game's own name is put back before the quality gate looks at the sentence, so the gate judges the
     // Arabic that will ship. If the engine destroyed the marker, the sentence is translated again without it
     // rather than shipping the junk.
     val names = SentenceTermProtector.protect(protected.text, ArabicUiGlossary.sentenceTerms)
     val exact = ArabicUiGlossary.translateExact(source)
     var translatedText = exact
      ?: translate(names?.text ?: protected.text)
     if (exact == null && names != null) {
      translatedText = SentenceTermProtector.restore(translatedText, names.terms)
      if (SentenceTermProtector.hasResidue(translatedText)) translatedText = translate(protected.text)
     }
     val quality = TranslationQualityGate.review(source, translatedText, protected.markers)
     if (quality.accepted) {
      // Style rewrites, then A1/A11 on the value that would actually be written. A token mismatch keeps the source.
      val finished = finishArabicValue(source, PlaceholderProtector.restore(translatedText, protected, AndroidResourceLocalizer.tokenWrapMode.wraps))
      if (finished.reason != null) {
       rejected = true
       lastSkipReason = finished.reason!!
      } else restored = finished.text
     } else {
      rejected = true
      lastSkipReason = quality.reason ?: "quality_gate"
     }
    }
    if (rejected && lastSkipReason.startsWith("placeholder")) {
     // The offline translator dropped or moved a placeholder. Translate around the placeholders
     // instead of giving up, so the string is rescued with its placeholder intact.
     runRecoverableLocalizationStep(onFailure = { }) {
      val fallback = translateAroundPlaceholders(source) { part -> translate(part) }
      if (fallback != null) {
       restored = fallback
       rejected = false
      }
     }
    }
    return if (rejected) null else restored
   }

   sources.forEachIndexed { index, (name, source) ->
    // Some entries are glossary hits or already localized and may not suspend;
    // check cancellation on every iteration, not only inside the translator.
    currentCoroutineContext().ensureActive()
    val existing = packageBlock.getEntry(arabicConfig, "string", name)
    if (existing != null && !existing.isNull()) {
     existingArabic++
     onProgress(index + 1, totalUnits)
     return@forEachIndexed
    }
    if (source.any { it in '\u0600'..'\u06FF' }) {
     skipped++
     countSkip("already_arabic_source")
     onProgress(index + 1, totalUnits)
     return@forEachIndexed
    }
    val restored = translateOrNull(source)
    if (restored == null) {
     skipped++
     countSkip(lastSkipReason)
    } else {
     packageBlock.getOrCreate(arabicConfig, "string", name).setValueAsString(restored)
     fileEntries += ArabicFileReview.Entry(name, source, restored)
     translated++
    }
    onProgress(index + 1, totalUnits)
   }

   // Phase 2: plurals and string-array bags. Arabic plurals get ALL six CLDR
   // quantity keys filled from the translated singular/plural pair through
   // ArabicPluralRules.pickText: zero/two/few/many deliberately reuse the
   // plural translation (no fake dual/zero inflection), matching the gettext
   // path's documented policy.
   var bagItemsDone = 0
   // Bags whose zero/two form is a copy of the plural: the documented morphology limit, counted so the report says it.
   var copiedMorphologyBags = 0
   // Which route each zero form took: from the singular, by negation, or the counted copy.
   val zeroRoutes = LinkedHashMap<String, Int>()
   for (bag in bagSources) {
    currentCoroutineContext().ensureActive()
    val existing = packageBlock.getEntry(arabicConfig, bag.typeName, bag.name)
    if (existing != null && !existing.isNull()) {
     existingArabic += bag.items.size
     bagItemsDone += bag.items.size
     onProgress(sources.size + bagItemsDone, totalUnits)
     continue
    }
    val target = packageBlock.getOrCreate(arabicConfig, bag.typeName, bag.name)
    target.ensureComplex(true)
    val mapArray = target.getResValueMapArray()
    if (bag.typeName == "plurals") {
     val sourceByKey = bag.items.toMap()
     val singularSource = sourceByKey[ArabicPluralBagKeys.ONE] ?: sourceByKey[ArabicPluralBagKeys.OTHER]
     val pluralSource = sourceByKey[ArabicPluralBagKeys.OTHER] ?: singularSource
     if (singularSource == null || pluralSource == null) {
      skipped += bag.items.size
      countSkip("incomplete_bag", bag.items.size)
      bagItemsDone += bag.items.size
      onProgress(sources.size + bagItemsDone, totalUnits)
      continue
     }
     val singular = translateOrNull(singularSource)
     val plural = if (pluralSource == singularSource) singular else translateOrNull(pluralSource)
     if (singular == null || plural == null) {
      skipped += bag.items.size
      countSkip(lastSkipReason, bag.items.size)
      bagItemsDone += bag.items.size
      onProgress(sources.size + bagItemsDone, totalUnits)
      continue
     }
     // A7: the six CLDR forms are assembled first, checked, and only then written. A blank category would fall back
     // to `other` at runtime and read as the wrong count, so it is a rejection here rather than a bag with a hole in
     // it. The check is on the exact map that gets written, not on the pair it came from.
     val written = LinkedHashMap<ArabicPluralRules.Category, String>()
     for (category in ArabicPluralRules.Category.values()) {
      val (text, route) = ArabicPluralRules.pickTextWithRoute(category, singular, plural)
      written[category] = text
      if (route != null) zeroRoutes[route.id] = (zeroRoutes[route.id] ?: 0) + 1
     }
     val pluralFindings = ArabicPluralGate.findings(written)
     val incomplete = pluralFindings.firstOrNull { it.severity == ArabicIntegrityGate.Severity.REJECT }
     if (incomplete != null) {
      skipped += bag.items.size
      countSkip(incomplete.check, bag.items.size)
      bagItemsDone += bag.items.size
      onProgress(sources.size + bagItemsDone, totalUnits)
      continue
     }
     check(written.size == ArabicPluralGate.REQUIRED_QUANTITIES.size) {
      "plural bag '${bag.name}' assembled ${written.size} of ${ArabicPluralGate.REQUIRED_QUANTITIES.size} Arabic forms"
     }
     if (pluralFindings.any { it.severity == ArabicIntegrityGate.Severity.FLAG }) copiedMorphologyBags++
     translated += bag.items.size
     fileEntries += ArabicFileReview.Entry(bag.name, singularSource, singular)
     for ((category, text) in written) {
      val bagItem = mapArray.createNext()
      bagItem.setNameId(ArabicPluralBagKeys.keyFor(category))
      bagItem.setValueAsString(text)
     }
     bagItemsDone += bag.items.size
     onProgress(sources.size + bagItemsDone, totalUnits)
    } else {
     // string-array: every item keeps its source bag key so indices line up;
     // an item the quality gate rejects falls back to the source text (a bag
     // must stay complete) and counts as skipped.
     for ((key, sourceText) in bag.items) {
      currentCoroutineContext().ensureActive()
      val bagItem = mapArray.createNext()
      bagItem.setNameId(key)
      if (sourceText.isBlank() || sourceText.any { it in '\u0600'..'\u06FF' }) {
       bagItem.setValueAsString(sourceText)
       skipped++
       countSkip(if (sourceText.isBlank()) "blank_source" else "already_arabic_source")
      } else {
       val restored = translateOrNull(sourceText)
       if (restored == null) {
        bagItem.setValueAsString(sourceText)
        skipped++
        countSkip(lastSkipReason)
       } else {
        bagItem.setValueAsString(restored)
        fileEntries += ArabicFileReview.Entry("${bag.name}[$key]", sourceText, restored)
        translated++
       }
      }
      bagItemsDone++
      onProgress(sources.size + bagItemsDone, totalUnits)
     }
    }
   }
   require(translated > 0) { "لم تُترجم أي قيمة. راجع اللغة المصدر ونموذج الترجمة." }

   module.refreshTable()
   module.setApkSignatureBlock(null)
   val oldSignatureFiles = module.getInputSources().map { it.getAlias() }.filter { path ->
    path.startsWith("META-INF/", ignoreCase = true) &&
     listOf(".RSA", ".DSA", ".EC", ".SF", ".MF").any { path.endsWith(it, ignoreCase = true) }
   }
   oldSignatureFiles.forEach { module.removeInputSource(it) }
   unsignedApk.parentFile?.mkdirs()
   module.writeApk(unsignedApk)

   return AndroidLocalizationReport(
    packageName, totalUnits, translated, existingArabic, skipped, unsignedApk, skipReasons.toMap(),
    reviewFindings = ArabicFileReview.findings(fileEntries, ArabicFileReview.reviewedTerms(MindustryGlossary.instance)),
    pluralMorphologyCopied = copiedMorphologyBags,
    zeroRoutes = zeroRoutes.toMap(),
   )
  } finally {
   module.close()
  }
 }

 private fun findPackage(table: TableBlock, packageName: String): PackageBlock? {
  for (packageBlock in table) {
   if (packageBlock.getName() == packageName) return packageBlock
  }
  return null
 }
}


/**
 * High-confidence exact UI labels that should not depend on model wording.
 * This is deliberately exact-match only: sentences and game-specific prose
 * continue through the offline translator instead of receiving a bad substring
 * replacement.
 */
internal object ArabicUiGlossary {
    /**
     * What is known about review, stated instead of assumed.
     *
     * These entries are a bare English -> Arabic map: no definition, no context or attested use, no documented
     * source and no per-entry review is recorded for any of them. The only recorded provenance anywhere is the
     * coverage matrix's line that the Mindustry and Unciv runs had "glossary-reviewed menu labels", which names one
     * label (Play => العب) and does not cover the rest of the map.
     *
     * So this glossary cannot honestly be called reviewed, and it is not: `reviewedEntries` is zero. It is also not
     * silently switched off here, because phrase composition is what produced the verified menu labels in those two
     * runs, and turning it off is a behaviour change for the user to decide, not one to make in passing.
     */
    /**
     * The entries a verified run actually attests, with where each attestation comes from. Everything else in the
     * map is a candidate: it is listed, and it does not override machine translation.
     *
     * - play, quit, credits, mods, join game: the real-translation CI run on the Mindustry menu produced those
     *   labels wrong (Quit=>استقال, Credits=>الاعتمادات, Mods=>تعديل, Play=>لعب noun) and the curated overrides were
     *   verified against that menu, with a regression test (docs/agent-progress.md section 59).
     * - options: the Unciv menu screenshot was pixel-verified showing خيارات (docs/coverage-matrix.md).
     */
    // "Create" is attested by the real Minesweeper Android-resource run: the
    // game's create_mode button is asserted against the Arabic resource value
    // "إنشاء". The model returned "خلق" on the exact-head emulator run, so
    // keeping this short action label in the reviewed exact-match set avoids
    // shipping a contextually wrong noun without broad substring rewriting.
    //
    // "ng" and "nf" are the compact mode badges. Evidence, from the game's own
    // source at JoelDankert/Minesweeper-for-Android@115ee86a:
    // app/src/main/res/values/strings.xml:111-112 define no_guess_short="NG"
    // and no_flag_short="NF", and the same file's 87-88 define the forms they
    // abbreviate: no_guess_mode="No guess mode", no_flag_mode="No flag mode".
    // ModeTextFormatter.compact() puts those two labels in the mode line that
    // item_recent_game.xml renders as `modeText` (12sp, singleLine, the card's
    // full width, no ellipsize and no maxWidth), so the label is a word in a
    // line rather than a fixed-width chip. Measured at 12sp, the Arabic line
    // "8 x 8 · 8 8x8 · دون تخمين" is 141dp of the 278dp the column leaves it
    // (English: 105dp), so the label fits without truncation. Left as candidates
    // they stayed "NG"/"NF" on a phone whose whole UI was Arabic, which is what
    // the instrumented test caught.
    //
    // "easy", "medium" and "hard" are the difficulty cards. The fixture script
    // (prepare-minesweeper-fixture.sh) adds difficulty_easy/medium/hard to the
    // game's own strings.xml, HomeActivity renders them as the mode card's meta
    // line, and the instrumented test reads them back out of the translated ar
    // block. A difficulty label is one of the words a player expects in its
    // standard Arabic form - سهل، متوسط، صعب - and leaving it to the engine is
    // how "Hard" came back as something other than صعب on the 2026-12-06 run.
    private val reviewedKeys = setOf(
        // Menu and control labels whose standard Arabic form is the one a player expects and where there is no
        // register choice to argue about.
        "play", "quit", "credits", "mods", "join game", "options", "create", "exit", "about", "resume", "pause",
        "new game", "settings", "continue", "back", "save", "add", "edit", "delete", "cancel", "close", "open",
        "apply", "mode", "name", "width", "height", "mines",
        // The compact mode badges and the difficulty labels, with the game's own strings and layout behind them.
        "ng", "nf", "easy", "medium", "hard", "beginner", "intermediate", "expert",
        // Mode and support lines that restate the badges above, so they have to agree with them.
        "no guess mode", "no flag mode", "support minesweeper", "create anyway", "use existing",
        // The five that were left undecided, decided by the owner on 2026-12-06: the game's own name in its
        // standard spelling (and the support line with it, so the name is never half one way and half the other),
        // the shorter and more formal "معلومات إضافية", and وضع الإضافة / وضع التعديل to agree with الوضع for
        // "mode" instead of mixing وضع and نمط across one menu.
        "minesweeper", "more info", "more information", "add mode", "edit mode",
        // The donation subtitle, which sits on the main screen under the support card.
        "i could really use a coffee ;)",
    )


    val reviewedEntries: Int get() = reviewedKeys.size
    val entries: Int get() = exactTranslations.size
    val reviewSummary: String get() = "uiGlossaryEntries=$entries uiGlossaryReviewed=$reviewedEntries"

    /** Every entry, for reporting: which are reviewed and which are still candidates. */
    val reviewedTerms: Map<String, String> get() = exactTranslations.filterKeys { it in reviewedKeys }
    val candidateTerms: Map<String, String> get() = exactTranslations.filterKeys { it !in reviewedKeys }

    /** Term source for the phrase term base (full-coverage composition). Reviewed entries only. */
    val terms: Map<String, String> get() = reviewedTerms

    /**
     * Reviewed entries that may be substituted inside a sentence, not only as a whole value: names, where the Arabic
     * is the same wherever the word appears and the engine has no business choosing its own. The game's own name is
     * the case that matters - the 2026-12-06 run came back with «كسات الألغام» inside a sentence.
     */
    val sentenceTerms: Map<String, String> get() = reviewedTerms.filterKeys { it in sentenceTermKeys }
    private val sentenceTermKeys = setOf("minesweeper")

    private val exactTranslations = mapOf(
        "create" to "إنشاء",
        "play" to "العب",
        "quit" to "خروج",
        "exit" to "خروج",
        "options" to "خيارات",
        "about" to "حول",
        "resume" to "استئناف",
        "pause" to "إيقاف مؤقت",
        "credits" to "فريق العمل",
        "mods" to "إضافات",
        "join game" to "انضم للعبة",
        "new game" to "لعبة جديدة",
        "settings" to "الإعدادات",
        "easy" to "سهل",
        "medium" to "متوسط",
        "hard" to "صعب",
        "ng" to "دون تخمين",
        "nf" to "دون أعلام",
        "beginner" to "مبتدئ",
        "intermediate" to "متوسط",
        "expert" to "خبير",
        "more info" to "معلومات إضافية",
        "more information" to "معلومات إضافية",
        "support minesweeper" to "دعم كانسة الألغام",
        "minesweeper" to "كانسة الألغام",
        "add mode" to "وضع الإضافة",
        "edit mode" to "وضع التعديل",
        "create anyway" to "إنشاء على أي حال",
        "use existing" to "استخدام الموجود",
        "no guess mode" to "وضع دون تخمين",
        "no flag mode" to "وضع دون أعلام",
        "continue" to "متابعة",
        "back" to "رجوع",
        "save" to "حفظ",
        "add" to "إضافة",
        "edit" to "تعديل",
        "delete" to "حذف",
        "cancel" to "إلغاء",
        "close" to "إغلاق",
        "open" to "فتح",
        "apply" to "تطبيق",
        "mode" to "الوضع",
        "name" to "الاسم",
        "width" to "العرض",
        "height" to "الارتفاع",
        "mines" to "الألغام",
        // The donation card's one line of prose. The engine read it as «يمكنني حقا استخدام القهوة؛» - literal,
        // and it turned the winking smiley into an Arabic semicolon. A line of human warmth on a card the player
        // sees on the main screen is not a machine translation candidate.
        "i could really use a coffee ;)" to "فنجان قهوة سيساعدني حقا :)"
    )

    fun translateExact(source: String): String? = translateReviewed(source)

    private fun translateReviewed(source: String): String? =
        reviewedTerms[source.trim().lowercase(Locale.ROOT)]
}
