package com.omega.arabify

import android.content.Context
import android.content.pm.ApplicationInfo
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal data class AssetLocalizationReport(
 val packageName: String?,
 val filesDiscovered: Int,
 val filesTranslated: Int,
 val stringsTranslated: Int,
 val stringsSkipped: Int,
 val outputApk: File,
 val bundleFilesTranslated: Int? = null,
 val bundleStringsTranslated: Int? = null,
 val sceneFilesTranslated: Int? = null,
 val sceneStringsTranslated: Int? = null,
 val fontFilesPatched: Int? = null,
 val fontFontsPatched: Int? = null,
 val fontGlyphsAdded: Int? = null,
 val tmpFontAssetsDetected: Int? = null,
 val tmpFontAssetsStatic: Int? = null,
 val tmpFontAssetsDynamic: Int? = null,
 val tmpStaticAssetsPatched: Int? = null,
 val fitWarnings: Int = 0,
 val fitWarningSamples: List<String> = emptyList(),
 val stringsRepaired: Int = 0,
 val skipReasons: Map<String, Int> = emptyMap(),
 val repairReasons: Map<String, Int> = emptyMap(),
 /** Package-level verdicts that are neither a skip nor a repair, such as a licensing unknown. */
 val packageFlags: List<String> = emptyList()
)

internal object AssetTextTransformer {

 // Full-coverage phrase composition: strings built entirely from reviewed
 // glossary phrases never reach the MT engine.
 private val phraseTermBase by lazy { PhraseTermBase(ArabicUiGlossary.terms) }

 data class Result(val text:String,val translated:Int,val skipped:Int,val skipReasons:Map<String,Int> = emptyMap(),val repaired:Int = 0,val repairReasons:Map<String,Int> = emptyMap(),val fitWarnings:Int = 0,val fitWarningSamples:List<String> = emptyList(),val flagReasons:Map<String,Int> = emptyMap(),val wrapModes:Map<String,Int> = emptyMap(),val tokenRejectSamples:List<String> = emptyList())

 suspend fun transform(
  path:String,
  source:String,
  translate:suspend (String)->String
 ):Result = transform(path,source,Int.MAX_VALUE,translate)

  // ML Kit tends to lowercase the marker or inject spaces inside it; map any
  // marker-shaped remnant back to the exact marker the gate expects.
  fun startsWithTagsOnly(p:ProtectedText):Boolean{
   if(p.markers.isEmpty()) return false
   val m=Regex("^(?:\\s*"+Regex.escape(p.markerPrefix)+"\\d+__)+(?=\\s*[A-Za-z])").find(p.text) ?: return false
   return !p.text.substring(m.range.last+1).contains(p.markerPrefix)
  }
  fun hasRepeatedWord(text:String):Boolean{
   val t=text.replace(Regex("__ARABIFY_[A-Za-z0-9_]*__")," ").split(Regex("\\s+")).map{it.trim{c->!c.isLetterOrDigit()}}.filter{it.isNotEmpty()}
   for(i in 1 until t.size) if(t[i].length>=3&&t[i]==t[i-1]) return true
   return false
  }
  val mangledMarkerPattern=Regex("(?i)_+\\s*arabify\\s*_?\\s*token\\s*_?\\s*(\\d+)\\s*_+")
  fun recoverMangledMarkers(translated:String,protected:ProtectedText):String {
   var out=translated
   for(match in mangledMarkerPattern.findAll(translated)){
    val index=match.groupValues[1].toIntOrNull() ?: continue
    val marker=protected.markers.getOrNull(index) ?: continue
    out=out.replace(match.value,marker)
   }
   return out
  }

  // Translate the marker-free segments one by one and reassemble with the
  // markers in their original order. Returns null when a segment fails.
  suspend fun translateSegmented(protected:ProtectedText,translate:suspend (String)->String):String? {
   var remaining=protected.text
   val parts=mutableListOf<String>()
   for(marker in protected.markers){
    val at=remaining.indexOf(marker)
    if(at<0) return null
    parts+=remaining.substring(0,at)
    remaining=remaining.substring(at+marker.length)
   }
   parts+=remaining
   val out=StringBuilder()
   for(i in parts.indices){
    val segment=parts[i]
    // Keep the segment's boundary whitespace: translators often collapse it,
    // but it is structural ("Collect %s" must not become "اجمع%s").
    val translated=if(segment.isBlank()) segment else try{
     val core=translate(segment).trim()
     segment.takeWhile{it.isWhitespace()}+core+segment.takeLastWhile{it.isWhitespace()}
    }catch(cancelled:CancellationException){throw cancelled}catch(_:Exception){return null}
    out.append(translated)
    if(i<protected.markers.size) out.append(protected.markers[i])
   }
   return out.toString()
  }

 /**
  * Translate a single value through the standard pipeline (translatability
  * check, reviewed glossary, placeholder protection, quality gate) without
  * file-level bookkeeping. Used by game-native locale slot writers that
  * build new language files line by line.
  */
 suspend fun transformValue(
  value:String,
  /** True when the format carrying this value can hold the plural forms Arabic needs (a PO entry with msgid_plural). */
  pluralFormsAvailable:Boolean=false,
  /** True when the format can hold a gendered form per addressee; msgid_plural cannot. */
  genderFormsAvailable:Boolean=false,
  translate:suspend (String)->String
 ):SingleResult {
  val normalized=ArabicPresentationFormNormalizer.normalize(value)
  val raw=transformValueRaw(normalized.text,translate)
  val result=raw.copy(flags=raw.flags+ArabicVariantGate.findings(value,pluralFormsAvailable,genderFormsAvailable).map{it.code})
  return if(normalized.changed&&result.translated&&result.repair==null)result.copy(repair="presentation_forms_normalized")else result
 }

 private suspend fun transformValueRaw(
  value:String,
  translate:suspend (String)->String
 ):SingleResult {
  if(!looksTranslatable(value))return SingleResult(value,false,"not_translatable")
  val glossaryHit=ArabicUiGlossary.translateExact(value)
  if(glossaryHit!=null){
   val prefix=value.takeWhile{it.isWhitespace()}
   val suffix=value.takeLastWhile{it.isWhitespace()}
   return SingleResult(prefix+glossaryHit+suffix,true,fitWarning=fitWarningFor(value,glossaryHit))
  }
  val phraseHit=phraseTermBase.compose(value.trim())
  if(phraseHit!=null){
   val prefix=value.takeWhile{it.isWhitespace()}
   val suffix=value.takeLastWhile{it.isWhitespace()}
   return SingleResult(prefix+phraseHit.text+suffix,true,null,"phrase_term_base",fitWarningFor(value,phraseHit.text))
  }
  // Never feed non-English source to the EN->AR engine: a string that is
  // actually French/CJK/etc. would produce garbage attributed to us. Arabic
  // source is already rejected by looksTranslatable above; short English
  // strings (OK, No) still pass through.
  if(SourceLanguageGuard.classify(value)==SourceLanguageGuard.Verdict.NOT_ENGLISH){
   return SingleResult(value,false,"source_language:not_english")
  }
  val protected=PlaceholderProtector.protect(value)
  return try {
   var result=translate(protected.text)
   var quality=TranslationQualityGate.review(value,result,protected.markers)
   var repair:String?=null
   if(!quality.accepted && quality.reason=="placeholder_lost" && protected.markers.isNotEmpty()){
    val recovered=recoverMangledMarkers(result,protected)
    if(recovered!=result){
     result=recovered
     quality=TranslationQualityGate.review(value,result,protected.markers)
     if(quality.accepted)repair="marker_recovered"
    }
   }
   if(!quality.accepted && (quality.reason=="placeholder_lost" || quality.reason=="placeholder_order_changed") && protected.markers.isNotEmpty()){
    val rebuilt=translateSegmented(protected,translate)
    if(rebuilt!=null){
     val reQuality=TranslationQualityGate.review(value,rebuilt,protected.markers)
     if(reQuality.accepted){result=rebuilt;quality=reQuality;repair="segmented_placeholders"}
    }
   }
   if(!quality.accepted)SingleResult(value,false,"quality_gate:"+quality.reason)
   else {
    // The lane's declared wrap mode governs restore too. Restore inserts isolates by default, so a lane that
    // declared SKIP_PRESHAPING still got isolates here and the gate then rejected its own output: on Mindustry
    // that was 395 strings rejected as "an isolate around markup" the lane had promised never to write.
    val restored=PlaceholderProtector.restore(result,protected,tokenWrapMode.wraps)
    val styled=styleLint(restored)
    val tagGuard=ArabicTagGuard.check(value,styled)
    if(tagGuard.rejected)SingleResult(value,false,"tag:"+tagGuard.code)
    else if(styled.isBlank())SingleResult(value,false,"blank_after_restore")else SingleResult(styled,true,null,repair ?: if(styled!=restored)"style_fixed" else null,fitWarningFor(value,styled))
   }
  }catch(cancelled:CancellationException){throw cancelled}
  // The reason carries the first line of the exception, so a run that skips thousands of strings says why
  // instead of only that it did. Bounded to one line and 70 characters so the reason map stays readable.
  catch(e:Exception){SingleResult(value,false,translatorErrorReason(e))}
 }

 /** `translator_error: <first line of the message>` - enough to tell a missing model from a bad input. */
 internal fun translatorErrorReason(error:Exception):String{
  val text=(error.message ?: error.javaClass.simpleName).lineSequence().firstOrNull().orEmpty().trim()
  // Where it was thrown matters as much as what it said: the first frame inside our own code names the file and
  // line, so a run that skips thousands of strings points at the code instead of only at the message.
  val frame=error.stackTrace.firstOrNull{it.className.startsWith("com.omega")}
  val where=frame?.let{"@"+it.fileName+":"+it.lineNumber} ?: "@"+error.javaClass.simpleName
  return "translator_error: "+text.take(48)+" "+where.take(30)
 }

 data class SingleResult(val text:String,val translated:Boolean,val reason:String? = null,val repair:String? = null,val fitWarning:String? = null,
  /** Flags, not rejections: reasons a human should look at a string that still shipped. */
  val flags:List<String> = emptyList())

 // Layer B style lints from the Arabic standard: the safe rewrites only (Arabic punctuation next to
 // Arabic letters, no space before a percent sign, no soft hyphens, no trailing space). Digits are
 // never converted here: the digit-family policy belongs to the game, not to one string.
 // The digit family is a game-level setting, not a rule inside the conversion. The product default is
 // Western (standard 1.8); a game that ships Arabic-Indic digits sets [numerals] for the whole run.
 var numerals:ArabicStyleLint.NumeralPolicy = ArabicStyleLint.PRODUCT_DEFAULT
 /** Isolate wrapping for this lane, from the engine that draws the string. Android's text stack handles
  *  isolates; a lane writing for an engine that does its own bidi, or for a pre-shaped path, turns them off. */
 /** The asset lane writes text an engine draws itself, and the engines it targets pre-shape Arabic through
  *  [ArabicShaper]; an isolate there is a box on screen. So the lane writes no isolates unless the game declares
  *  that its engine does its own bidi. The resource lane keeps isolates, because Android views render them. */
 var tokenWrapMode:TokenIntegrityGate.WrapMode = TokenIntegrityGate.WrapMode.SKIP_PRESHAPING
 /** What a bracket means on the game this run localizes. The Android lane declares a binding, because a game's
  *  bracketed input binding is the documented A10 case; a game whose brackets are its own markup declares that. */
 var bracketSyntax:TokenIntegrityGate.BracketSyntax = TokenIntegrityGate.BracketSyntax.PLAIN_TEXT
 /** True when the last [declareBracketSyntax] call found no declaration for the engine and fell back to plain text. */
 var bracketSyntaxUndeclared:Boolean = false
 /** Declares the bracket meaning for an engine by name. An engine that declares nothing gets plain text and a
  *  flag in the report, because guessing in either direction is worse than saying the path is unknown. */
 fun declareBracketSyntax(engineName:String){
  val declared=TokenIntegrityGate.bracketSyntaxFor(engineName)
  bracketSyntax=declared ?: TokenIntegrityGate.BracketSyntax.PLAIN_TEXT
  bracketSyntaxUndeclared=declared==null
 }

 internal fun styleLintResult(text:String, policy:ArabicStyleLint.NumeralPolicy = numerals):ArabicStyleLint.Result =
  if(text.isBlank()) ArabicStyleLint.Result(text, emptyList()) else ArabicStyleLint.lint(text, policy)

 internal fun styleLint(text:String, policy:ArabicStyleLint.NumeralPolicy = numerals):String = styleLintResult(text, policy).text

 internal fun fitWarningFor(source:String,translation:String):String? {
  val est=TextFitEstimator.estimate(source.trim(),translation.trim())
  if(!est.overflowRisk)return null
  return source.trim().take(40)+" -> "+translation.trim().take(40)+" ("+"%.2f".format(est.widthRatio)+"x)"
 }

 suspend fun transform(
  path:String,
  source:String,
  maxTranslationCandidates:Int,
  translate:suspend (String)->String
 ):Result = transform(path,source,maxTranslationCandidates,null,false,translate)

 suspend fun transform(
  path:String,
  source:String,
  maxTranslationCandidates:Int,
  gq:GameQuality?,
  /**
   * True when the format the caller is writing can carry the forms Arabic needs (a PO entry with msgid_plural,
   * an Android <plurals>). When it cannot, a line that needs more than one form is flagged for review.
   */
  variantFormsAvailable:Boolean=false,
  translate:suspend (String)->String
 ):Result {
  require(maxTranslationCandidates>=0) { "حد الترجمات غير صالح." }
  currentCoroutineContext().ensureActive()
  var translated=0
  var skipped=0
  var translationCandidates=0
  val termForms=HashMap<String,String>()
  var repaired=0
  val skipReasons=mutableMapOf<String,Int>()
  val repairReasons=mutableMapOf<String,Int>()
  fun countSkip(reason:String){skipReasons[reason]=(skipReasons[reason] ?: 0)+1}
  fun countRepair(reason:String){repairReasons[reason]=(repairReasons[reason] ?: 0)+1}
  val flagReasons=mutableMapOf<String,Int>()
  fun countFlag(reason:String){flagReasons[reason]=(flagReasons[reason] ?: 0)+1}
  if(bracketSyntaxUndeclared)countFlag("bracket_syntax_undeclared")
  // Which wrapping each string was written in, so a wrong mode shows up in the report instead of on a screen.
  val wrapModes=mutableMapOf<String,Int>()
  fun countWrap(mode:TokenIntegrityGate.WrapMode){wrapModes[mode.id]=(wrapModes[mode.id] ?: 0)+1}
  val tokenRejectSamples=mutableListOf<String>()
  // A package pre-shaped by an earlier tool arrives in presentation forms. Normalise before anything reads the
  // text: glossary matching, placeholder protection, the quality gate and the shaper all expect base letters,
  // and a shaper handed presentation forms distorts them a second time.
  val presentationNormalized=ArabicPresentationFormNormalizer.normalize(source)
  if(presentationNormalized.changed)countFlag("presentation_forms_normalized")
  val body=presentationNormalized.text
  var fitWarnings=0
  val fitWarningSamples=mutableListOf<String>()
  var currentKey:String?=null
  fun countFit(source:String,out:String){
   val warning=fitWarningFor(source,out)
   if(warning!=null){fitWarnings++;if(fitWarningSamples.size<10)fitWarningSamples+=warning}
  }
  suspend fun tx(value:String):String {
   currentCoroutineContext().ensureActive()
   if(!looksTranslatable(value)){skipped++;countSkip("not_translatable");return value}
   // Flags, not rejections: one Arabic string cannot cover six plural categories or an unknown addressee gender,
   // so the line goes to review instead of silently committing to one form.
   ArabicVariantGate.findings(value,variantFormsAvailable,variantFormsAvailable).forEach{countFlag(it.code)}
   ArabicVariantGate.contextFinding(currentKey,value)?.let{countFlag(it.code)}
   if(SourceLanguageGuard.classify(value)==SourceLanguageGuard.Verdict.NOT_ENGLISH){skipped++;countSkip("source_language:not_english");return value}
   val context=gq?.tag(currentKey,value)
   // Context first: a button verb ("Launch") must not become the noun form.
   val overrideHit=gq?.glossary?.override(currentKey,value)
   if(overrideHit!=null){
    translated++
    gq.record(GameQuality.Provenance.GAME_OVERRIDE,value,overrideHit)
    countFit(value,overrideHit)
    return value.takeWhile{it.isWhitespace()}+overrideHit+value.takeLastWhile{it.isWhitespace()}
   }
   val gameHit=if(gq!=null&&context!=null)gq.glossary.exact(value,context) else null
   if(gameHit!=null&&context==StringContext.BUTTON_VERB){
    translated++
    gq!!.record(GameQuality.Provenance.GAME_EXACT,value,gameHit)
    countFit(value,gameHit)
    return value.takeWhile{it.isWhitespace()}+gameHit+value.takeLastWhile{it.isWhitespace()}
   }
   val glossaryHit=ArabicUiGlossary.translateExact(value)
   if(glossaryHit!=null){
    translated++
    gq?.record(GameQuality.Provenance.GLOSSARY_EXACT,value,glossaryHit)
    countFit(value,glossaryHit)
    val prefix=value.takeWhile{it.isWhitespace()}
    val suffix=value.takeLastWhile{it.isWhitespace()}
    return prefix+glossaryHit+suffix
   }
   if(gameHit!=null){
    translated++
    gq!!.record(GameQuality.Provenance.GAME_EXACT,value,gameHit)
    countFit(value,gameHit)
    return value.takeWhile{it.isWhitespace()}+gameHit+value.takeLastWhile{it.isWhitespace()}
   }
   val phraseHit=(gq?.phraseBase ?: phraseTermBase).compose(value.trim())
   if(phraseHit!=null){
    translated++
    countRepair("phrase_term_base")
    gq?.record(GameQuality.Provenance.PHRASE,value,phraseHit.text)
    countFit(value,phraseHit.text)
    val prefix=value.takeWhile{it.isWhitespace()}
    val suffix=value.takeLastWhile{it.isWhitespace()}
    return prefix+phraseHit.text+suffix
   }
   if(translationCandidates>=maxTranslationCandidates){skipped++;countSkip("candidate_cap");return value}
   translationCandidates++
   val protected=PlaceholderProtector.protect(value)
   // Glossary terms win inside sentences: swap them for markers the MT engine
   // leaves alone, restore the glossary Arabic afterwards.
   val termProtection=gq?.glossary?.protectTerms(protected.text,context=context)
   return try {
    val sendText=termProtection?.text ?: protected.text
    // Leading tags glued to a single phrase ("[accent]Closing server..."): the engine mangles the first word
    // ("closing", "WATING") or leaves it English. Translate the phrase on its own and put the tags back.
    var result=if(startsWithTagsOnly(protected)) (translateSegmented(protected.copy(text=sendText),translate) ?: translate(sendText)) else translate(sendText)
    var effectiveTerms=termProtection
    if(termProtection!=null){
     // If the engine mangled a term marker, never ship the junk: translate again without term protection.
     if(gq!!.glossary.hasMarkerResidue(result,termProtection)){result=translate(protected.text);effectiveTerms=null}
    }
    // Restore glossary terms BEFORE the quality gate: a string that is only a term
    // (marker alone in the engine output) has no Arabic until the term is back.
    var termsRestored=0
    if(effectiveTerms!=null){
     val r=gq!!.glossary.restoreTerms(result,effectiveTerms);result=r.first;termsRestored=r.second
     if(effectiveTerms.surrogateUses.isNotEmpty()){
      for((term,_) in effectiveTerms.surrogateUses){ val sur=term.surrogate ?: continue; if(!termForms.containsKey(sur)) termForms[sur]=try{translate(sur)}catch(c:CancellationException){throw c}catch(_:Exception){""} }
      val e=gq.glossary.postEdit(result,effectiveTerms.surrogateUses.map{(t,d)->t.copy(en=t.surrogate ?: t.en) to d}){t->termForms[t.en]}
      result=e.first;termsRestored+=e.second
     }
    }
    val expectedTokens=protected.markers
    // The engine rewrote the neighbourhood of a term marker and it did not come back: translate again without
    // markers and swap the engine's own word for the term with the glossary form (second pass on the finished Arabic).
    if(effectiveTerms!=null && termsRestored<effectiveTerms.expected){
     val alt=try{translate(protected.text)}catch(c:CancellationException){throw c}catch(_:Exception){null}
     if(alt!=null){
      val altText=recoverMangledMarkers(alt,protected)
      val occ=gq!!.glossary.termOccurrences(value,context=context)
      for((term,_) in occ){ if(!termForms.containsKey(term.en)) termForms[term.en]=try{translate(term.en)}catch(c:CancellationException){throw c}catch(_:Exception){""} }
      val edited=gq.glossary.postEdit(altText,occ){term->termForms[term.en]}
      if(edited.second>termsRestored && TranslationQualityGate.review(value,edited.first,expectedTokens).accepted){
       result=edited.first;termsRestored=edited.second;countRepair("terms_post_edited");repaired++
      }
     }
    }
    var quality=TranslationQualityGate.review(value,result,expectedTokens)
    // Repair instead of reject, tier 1: ML Kit often mangles the marker text
    // itself (lowercases it or inserts spaces). Recover mangled markers in
    // place before giving up on the translation.
    if(!quality.accepted && quality.reason=="placeholder_lost" && expectedTokens.isNotEmpty()){
     val recovered=recoverMangledMarkers(result,protected)
     if(recovered!=result){result=recovered;quality=TranslationQualityGate.review(value,result,expectedTokens)}
     if(quality.accepted){repaired++;countRepair("marker_recovered")}
    }
    // Tier 2: split the protected text at the markers, translate each segment
    // on its own, and reassemble with the markers back in their original
    // positions - placeholder preservation by construction.
    if(!quality.accepted && (quality.reason=="placeholder_lost" || quality.reason=="placeholder_order_changed") && expectedTokens.isNotEmpty()){
     val rebuilt=translateSegmented(protected,translate)
     if(rebuilt!=null){
      val reQuality=TranslationQualityGate.review(value,rebuilt,expectedTokens)
      if(reQuality.accepted){result=rebuilt;quality=reQuality;repaired++;countRepair("segmented_placeholders")}
     }
    }
    // Adjacent placeholders can make the engine echo a word ("المستوردة المستوردة"): re-translate by segments.
    if(quality.accepted && expectedTokens.size>=2 && hasRepeatedWord(result) && !hasRepeatedWord(value)){
     val rebuilt=translateSegmented(protected,translate)
     if(rebuilt!=null && !hasRepeatedWord(rebuilt) && TranslationQualityGate.review(value,rebuilt,expectedTokens).accepted){result=rebuilt;repaired++;countRepair("repeat_resegmented")}
    }
    if(!quality.accepted){skipped++;countSkip("quality_gate:"+quality.reason);gq?.recordSkip(quality.reason?:"?",value,result);value}
    else {
     val restored=PlaceholderProtector.restore(result,protected,tokenWrapMode.wraps)
     // A1 + A11: the tokens are a contract with the source line, so a string whose placeholders, tags, bindings,
     // entities or escapes do not match is rejected here and the source stays in the game.
     val tokens=TokenIntegrityGate.checkAndWrap(value,restored,tokenWrapMode,bracketSyntax)
     countWrap(tokens.wrapMode)
     if(!tokens.ok){
      val failure=tokens.failures.first()
      skipped++;countSkip("token:"+failure.code)
      if(tokenRejectSamples.size<10)tokenRejectSamples+=TokenIntegrityGate.describe(currentKey,failure)
      gq?.recordSkip("token:"+failure.code,value,result)
      return value
     }
     val style=styleLintResult(tokens.text)
     val styled=style.text
     // Compare against the text the gate handed over, not the pre-wrap restore: the isolates are not a style fix.
     if(styled!=tokens.text){repaired++;countRepair("style_fixed")}
     if(style.findings.any{it.code.startsWith("B2_digits")})countRepair("style_digits_converted")
     // A13: the translator handed back a string with both digit families in it. The policy conversion above normalises
     // the stored value, so this is counted rather than rejected - but a value that is still mixed after conversion is
     // a converter defect and must not ship.
     // The two origins are named separately, so the report says who mixed the digits without anyone reading the code:
     // the translator handed back a mix (a translation defect, normalised by the policy), or the value is still mixed
     // after the policy ran (a converter defect, which is ours and must not ship).
     if(style.findings.any{it.code=="B2_mixed_digits"})countFlag("B2_mixed_digits_from_translator")
     if(ArabicStyleLint.hasMixedDigitFamilies(styled)){
      countFlag("B2_mixed_digits_from_converter")
      skipped++;countSkip("digits:mixed_after_converter");return value
     }
     // Gates that report rather than rewrite: their findings are counted so the report shows them.
     ArabicContentCoverage.check(value,styled).forEach{countFlag(it.code)}
     ArabicReviewWatchlists.check(value).forEach{countFlag(it.code)}
     ArabicSpellingGate.check(styled).forEach{countFlag(it.code)}
     ArabicRuntimeSafety.checkTashkeel(value,styled).forEach{countFlag(it.code)}
     ArabicRuntimeSafety.check(styled).forEach{countFlag(it.code)}
     // Tags are a per-string contract with the source line: same names, same relative order, balanced.
     val tagGuard=ArabicTagGuard.check(value,styled)
     if(tagGuard.spacing.isNotEmpty())countFlag("A14_tag_spacing")
     if(tagGuard.rejected){skipped++;countSkip("tag:"+tagGuard.code);value}
     else if(styled.isBlank()){skipped++;countSkip("blank_after_restore");value}else{
      translated++;countFit(value,styled)
      gq?.record(if(effectiveTerms!=null&&termsRestored==effectiveTerms.expected)GameQuality.Provenance.MT_TERMS else GameQuality.Provenance.MT,value,styled)
      if(context==StringContext.LORE)gq?.flagCounts?.merge("lore_needs_human_review",1,Int::plus)
      // The style rewrites and the isolates were counted and reported, so this is the text that ships. Returning
      // the pre-lint restore claimed a repair the game never received.
      styled
     }
    }
   }catch(cancelled:CancellationException){throw cancelled}
   catch(e:Exception){skipped++;countSkip(translatorErrorReason(e));value}
  }

  return when(path.substringAfterLast('.',"").lowercase()) {
   "json" -> try {
    val root=body.trim()
    val output=when {
     root.startsWith("{") -> transformObject(JSONObject(root),::tx).toString(2)
     root.startsWith("[") -> transformArray(JSONArray(root),::tx).toString(2)
     else -> body.also{skipped++;countSkip("unsupported_json_root")}
    }
    Result(output,translated,skipped,skipReasons,repaired,repairReasons,fitWarnings,fitWarningSamples,flagReasons,wrapModes,tokenRejectSamples)
   }catch(cancelled:CancellationException){throw cancelled}
   catch(_:Exception){Result(body,0,1,mapOf("unparseable" to 1))}
   "properties" -> {
    val output=mutableListOf<String>()
    for(line in body.split("\n")) {
     val trimmed=line.trimStart()
     if(trimmed.isEmpty()||trimmed.startsWith("#")||trimmed.startsWith("!")) output+=line
     else {
      val index=line.indexOfFirst{it=='='||it==':'}
      if(index<0){skipped++;countSkip("malformed_line");output+=line}
      else {
       val prefix=line.substring(0,index+1)
       val value=line.substring(index+1)
       currentKey=line.substring(0,index).trim()
       output+=prefix+tx(value)
      }
     }
    }
    Result(output.joinToString("\n"),translated,skipped,skipReasons,repaired,repairReasons,fitWarnings,fitWarningSamples,flagReasons,wrapModes,tokenRejectSamples)
   }
   "csv" -> {
    val output=transformCsv(body,::tx){skipped++;countSkip("csv_structure")}
    Result(output,translated,skipped,skipReasons,repaired,repairReasons,fitWarnings,fitWarningSamples,flagReasons,wrapModes,tokenRejectSamples)
   }
   "strings" -> {
    val pattern=Regex("^(\\s*\"(?:\\\\.|[^\"])*\"\\s*=\\s*\")(.*?)(\"\\s*;\\s*)$")
    val output=mutableListOf<String>()
    for(line in body.split("\n")) {
     val match=pattern.matchEntire(line)
     if(match==null){if(line.trim().isNotEmpty()&&!line.trim().startsWith("//")){skipped++;countSkip("malformed_line")};output+=line}
     else output+=match.groupValues[1]+tx(match.groupValues[2])+match.groupValues[3]
    }
    Result(output.joinToString("\n"),translated,skipped,skipReasons,repaired,repairReasons,fitWarnings,fitWarningSamples,flagReasons,wrapModes,tokenRejectSamples)
   }
   "txt" -> {
    val output=mutableListOf<String>()
    for(line in body.split("\n")) {
     output+=if(line.isBlank()||line.trimStart().startsWith("#"))line else tx(line)
    }
    Result(output.joinToString("\n"),translated,skipped,skipReasons,repaired,repairReasons,fitWarnings,fitWarningSamples,flagReasons,wrapModes,tokenRejectSamples)
   }
   else -> Result(body,0,1,mapOf("unsupported_extension" to 1))
  }
 }

 private val csvHeaderNames=setOf(
  "key","id","keys","identifier","code","text","value","string","source","target",
  "translation","en","eng","english","ar","arabic","default","loc","localization"
 )
 private val csvKeyColumnNames=setOf("key","id","keys","identifier","code")
 private val csvHeaderCell=Regex("[A-Za-z][A-Za-z0-9_ ]{0,31}")
 private val csvSnakeIdentifier=Regex("[a-z0-9]+(?:_[a-z0-9]+)+")

 internal data class CsvCell(val start:Int,val end:Int,val quoted:Boolean,val value:String)

 /** RFC4180-style CSV reader that records source spans so untouched content is rebuilt byte-identically. */
 internal fun parseCsv(source:String):List<List<CsvCell>> {
  val rows=mutableListOf<MutableList<CsvCell>>()
  var row=mutableListOf<CsvCell>()
  var i=0
  val n=source.length
  while(i<n){
   val start=i
   var quoted=false
   val value:String
   if(source[i]=='"'){
    quoted=true
    i++
    val sb=StringBuilder()
    while(i<n){
     val c=source[i]
     if(c=='"'){
      if(i+1<n&&source[i+1]=='"'){sb.append('"');i+=2}
      else{i++;break}
     }else{sb.append(c);i++}
    }
    value=sb.toString()
   }else{
    val sb=StringBuilder()
    while(i<n&&source[i]!=','&&source[i]!='\n'&&source[i]!='\r'){sb.append(source[i]);i++}
    value=sb.toString()
   }
   row+=CsvCell(start,i,quoted,value)
   if(i<n&&source[i]==','){i++}
   else{
    if(i<n&&source[i]=='\r')i++
    if(i<n&&source[i]=='\n')i++
    rows+=row
    row=mutableListOf()
   }
  }
  if(row.isNotEmpty())rows+=row
  return rows
 }

 private fun encodeCsvCell(text:String,wasQuoted:Boolean):String {
  val needsQuote=text.any{it=='"'||it==','||it=='\n'||it=='\r'}
  return when {
   needsQuote->"\""+text.replace("\"","\"\"")+"\""
   wasQuoted->"\""+text+"\""
   else->text
  }
 }

 /**
  * Translates CSV cells in place. A first row that looks like a localization
  * header is preserved, key/identifier columns are never touched, and bare
  * snake_case identifiers stay as-is because they are usually keys, not prose.
  */
 private suspend fun transformCsv(
  source:String,
  tx:suspend(String)->String,
  markSkipped:()->Unit
 ):String {
  val rows=parseCsv(source)
  if(rows.isEmpty())return source
  val header:List<String>?=if(rows.size>=2){
   val first=rows[0].map{it.value.trim()}
   if(first.isNotEmpty()&&first.all{csvHeaderCell.matches(it)}&&first.any{it.lowercase(java.util.Locale.ROOT) in csvHeaderNames})first else null
  }else null
  val keyColumns:Set<Int> = header?.mapIndexedNotNull{index,name->if(name.lowercase(java.util.Locale.ROOT) in csvKeyColumnNames)index else null}?.toSet() ?: emptySet()
  val out=StringBuilder(source.length)
  var cursor=0
  rows.forEachIndexed{rowIndex,cells->
   currentCoroutineContext().ensureActive()
   val isHeaderRow=rowIndex==0&&header!=null
   cells.forEachIndexed{colIndex,cell->
    currentCoroutineContext().ensureActive()
    out.append(source,cursor,cell.start)
    val skip=isHeaderRow||colIndex in keyColumns||csvSnakeIdentifier.matches(cell.value.trim())
    if(skip){
     markSkipped()
     out.append(source,cell.start,cell.end)
    }else{
     val translated=tx(cell.value)
     if(translated==cell.value)out.append(source,cell.start,cell.end)
     else out.append(encodeCsvCell(translated,cell.quoted))
    }
    cursor=cell.end
   }
  }
  out.append(source,cursor,source.length)
  return out.toString()
 }

 private suspend fun transformObject(obj:JSONObject,tx:suspend(String)->String):JSONObject {
  val keys=obj.keys()
  val all=mutableListOf<String>()
  while(keys.hasNext())all+=keys.next()
  for(key in all){
   currentCoroutineContext().ensureActive()
   when(val value=obj.opt(key)){
    is String -> obj.put(key,tx(value))
    is JSONObject -> obj.put(key,transformObject(value,tx))
    is JSONArray -> obj.put(key,transformArray(value,tx))
   }
  }
  return obj
 }

 private suspend fun transformArray(array:JSONArray,tx:suspend(String)->String):JSONArray {
  for(i in 0 until array.length()){
   currentCoroutineContext().ensureActive()
   when(val value=array.opt(i)){
    is String -> array.put(i,tx(value))
    is JSONObject -> array.put(i,transformObject(value,tx))
    is JSONArray -> array.put(i,transformArray(value,tx))
   }
  }
  return array
 }

 private fun looksTranslatable(value:String):Boolean {
  val text=value.trim()
  if(text.length<3||text.length>1200)return false
  if(text.any{it in '\u0600'..'\u06FF'})return false
  if(text.startsWith("http://")||text.startsWith("https://")||text.contains("@@"))return false
  if(text.matches(Regex("[0-9\\s.,+\\-/%:]+")))return false
  if(text.matches(Regex("[A-Z0-9_./:-]{3,}")))return false
  if(text.contains('\u0000'))return false
  return text.any{it.isLetter()} && (text.contains(' ')||text.length>=3)
 }
}

internal class ArchiveEntryNameGuard {
 private val entryNames = HashSet<String>()
 private val normalizedCandidatePaths = HashSet<String>()

 fun register(name: String, normalizedCandidatePath: String? = null): Boolean {
  if (name.isEmpty() || name.indexOf(0.toChar()) >= 0 || !entryNames.add(name)) return false
  return normalizedCandidatePath == null || normalizedCandidatePaths.add(normalizedCandidatePath)
 }
}

internal object AndroidAssetLocalizer {
 private const val MAX_FILE_BYTES=512L*1024L
 private const val MAX_TOTAL_TRANSLATION_BYTES=4L*1024L*1024L
 private const val MAX_CANDIDATE_FILES=2048
 private const val MAX_ARCHIVE_ENTRIES=100_000
 private const val MAX_SINGLE_REBUILT_ENTRY_BYTES=2L*1024L*1024L*1024L
 private const val MAX_TOTAL_REBUILT_BYTES=4L*1024L*1024L*1024L
 private val supported=setOf("json","csv","txt","properties","strings")
 private val allowedRoots=listOf("assets/","res/raw/","localization/","strings/")

 internal fun isSupportedTextAsset(
  path:String,
  size:Long,
  allowedPathPrefixes:List<String> = allowedRoots
 ):Boolean {
  val safePath = normalizeArchivePath(path) ?: return false
  val safeRoots = allowedPathPrefixes.mapNotNull(::normalizeAllowedRoot)
  val extension=safePath.substringAfterLast('.', "").lowercase()
  return supported.contains(extension) &&
   safeRoots.any { safePath.startsWith(it) } &&
   size in 1..MAX_FILE_BYTES
 }

 /**
  * ZIP entry names must remain relative and may not contain traversal or
  * ambiguous empty path segments. Backslashes are normalized before checking
  * because archives from third-party tooling are not always consistent.
  */
 private fun normalizeArchivePath(path:String):String? {
  if(path.isBlank() || path.startsWith('/') || path.startsWith('\\')) return null
  if(path.contains('\u0000')) return null
  val normalized=path.replace('\\','/')
  val segments=normalized.split('/')
  if(segments.any { it.isEmpty() || it=="." || it==".." }) return null
  if(segments.first().contains(':')) return null
  return segments.joinToString("/")
 }

 private fun normalizeAllowedRoot(root:String):String? {
  if(root.isBlank() || root.startsWith('/') || root.startsWith('\\')) return null
  val normalized=root.replace('\\','/').trimEnd('/')
  val segments=normalized.split('/')
  if(segments.any { it.isEmpty() || it=="." || it==".." }) return null
  if(segments.first().contains(':')) return null
  return "$normalized/"
 }

 suspend fun localize(
  context:Context,inputApk:File,unsignedApk:File,signedApk:File,
  translator:OfflineArabicTranslator,onProgress:(Int,Int)->Unit={_,_->},
  allowedPathPrefixes:List<String> = allowedRoots
 ):AssetLocalizationReport {
  currentCoroutineContext().ensureActive()
  val archiveInfo=try{
   @Suppress("DEPRECATION")
   context.packageManager.getPackageArchiveInfo(inputApk.absolutePath,0)
  }catch(_:Exception){null}
  val packageName=archiveInfo?.packageName
  val report=transformToUnsignedApk(inputApk,unsignedApk,allowedPathPrefixes,onProgress,requireTranslations=true){value->
   translator.translateEnglishToArabic(value)
  }
  ApkSigningService.signAndVerify(context,unsignedApk,signedApk)
  return report.copy(packageName=packageName,outputApk=signedApk)
 }

 internal suspend fun transformToUnsignedApk(
  inputApk:File,unsignedApk:File,
  allowedPathPrefixes:List<String> = allowedRoots,onProgress:(Int,Int)->Unit={_,_->},
  requireTranslations:Boolean=true,
  tx:suspend (String)->String
 ):AssetLocalizationReport {
  require(inputApk.isFile){"ملف APK الأصلي غير موجود."}
  val operationContext=currentCoroutineContext()
  operationContext.ensureActive()
  var discovered=0
  var translatedFiles=0
  var translatedStrings=0
  var skippedStrings=0
  var totalBytes=0L
  val transformed=mutableMapOf<String,ByteArray>()

  ZipFile(inputApk).use { zip ->
   val entries=zip.entries()
   val candidates=mutableListOf<ZipEntry>()
   val archiveEntryNames=ArchiveEntryNameGuard()
   var archiveEntryCount=0
   while(entries.hasMoreElements()){
    operationContext.ensureActive()
    val entry=entries.nextElement()
    archiveEntryCount++
    require(archiveEntryCount<=MAX_ARCHIVE_ENTRIES){"عدد عناصر APK يتجاوز حد إعادة البناء الآمن (100,000)."}
    val supportedTextEntry=!entry.isDirectory&&isSupportedTextAsset(entry.name,entry.size,allowedPathPrefixes)
    val normalizedCandidatePath=if(supportedTextEntry) normalizeArchivePath(entry.name) else null
    require(archiveEntryNames.register(entry.name,normalizedCandidatePath)){
     "ملف APK يحتوي على اسم ZIP فارغ أو مكرر، أو مسارين نصيين متطابقين بعد تطبيع الفواصل؛ أوقفنا إعادة البناء لتجنب استبدال محتوى غير محدد."
    }
    if(supportedTextEntry){
     candidates+=entry
     require(candidates.size<=MAX_CANDIDATE_FILES){"عدد ملفات النصوص المرشحة يتجاوز حد المعالجة الآمن (2,048)."}
    }
   }
   // Native libraries need no blanket refusal: DEFLATED .so entries keep
   // their compression and install-time extraction semantics, and STORED
   // .so entries keep their method and are re-aligned by ApkZipEntryPolicy
   // (0xD935 alignment extra preserved or recreated), so the rebuilt APK
   // installs exactly like the original. The old extractNativeLibs guard
   // also mis-fired on legacy APKs (e.g. Unity Mono players) whose flag is
   // unset although their deflated libs extract at install. The only truly
   // broken shape (deflated .so with explicit extractNativeLibs=false) is an
   // uninstallable input, which ApkZipEntryPolicy's alignment bounds reject.
   discovered=candidates.size
   candidates.forEachIndexed { index,entry ->
    operationContext.ensureActive()
    val remaining=MAX_TOTAL_TRANSLATION_BYTES-totalBytes
    if(remaining<=0L || entry.size>minOf(MAX_FILE_BYTES,remaining)){
     skippedStrings++
     onProgress(index+1,candidates.size)
     return@forEachIndexed
    }
    val bytes=zip.getInputStream(entry).use{
     BoundedArchiveInput.readAll(it,minOf(MAX_FILE_BYTES,remaining))
    }
    require(entry.size==bytes.size.toLong()){
     "حجم الملف الفعلي لا يطابق بيانات ZIP: ${entry.name}"
    }
    totalBytes+=bytes.size
    val original=bytes.toString(Charsets.UTF_8)
    val result=AssetTextTransformer.transform(entry.name,original){value->tx(value)}
    if(result.translated>0){
     transformed[entry.name]=result.text.toByteArray(Charsets.UTF_8)
     translatedFiles++
    }
    translatedStrings+=result.translated
    skippedStrings+=result.skipped
    onProgress(index+1,candidates.size)
   }

   if(requireTranslations) require(translatedStrings>0){"لم يتم العثور على نصوص قابلة للترجمة في ملفات JSON/CSV/TXT/Properties/Strings المدعومة."}
   unsignedApk.parentFile?.mkdirs()
   val countingOutput = CountingOutputStream(unsignedApk.outputStream().buffered())
   ZipOutputStream(countingOutput).use { out ->
    val all=zip.entries()
    var copiedArchiveBytes=0L
    var writtenEntries=0
    while(all.hasMoreElements()){
     operationContext.ensureActive()
     val entry=all.nextElement()
     writtenEntries++
     require(writtenEntries<=MAX_ARCHIVE_ENTRIES){"عدد عناصر APK تغير أثناء إعادة البناء."}
     if(isOldSignature(entry.name))continue
     val replacement=transformed[entry.name]
     val target=ApkZipEntryPolicy.create(entry,replacement,countingOutput.bytesWritten)
     out.putNextEntry(target)
     if(!entry.isDirectory){
      val remaining=MAX_TOTAL_REBUILT_BYTES-copiedArchiveBytes
      require(remaining>=0L){"الحجم المفكوك للأرشيف تجاوز حد إعادة البناء الآمن."}
      val entryBudget=minOf(MAX_SINGLE_REBUILT_ENTRY_BYTES,remaining)
      if(replacement!=null){
       require(replacement.size.toLong()<=entryBudget){"النص المعرب تجاوز حد حجم الملف الآمن."}
       out.write(replacement)
       copiedArchiveBytes=Math.addExact(copiedArchiveBytes,replacement.size.toLong())
      } else {
       val copied=zip.getInputStream(entry).use{BoundedArchiveInput.copy(it,out,entryBudget)}
       require(entry.size<0L || copied==entry.size){
        "حجم عنصر ZIP الفعلي لا يطابق بياناته: ${entry.name}"
       }
       copiedArchiveBytes=Math.addExact(copiedArchiveBytes,copied)
      }
     }
     out.closeEntry()
    }
   }
  }
  return AssetLocalizationReport(null,discovered,translatedFiles,translatedStrings,skippedStrings,unsignedApk)
 }

 internal fun isOldSignature(path:String):Boolean {
  if(!path.startsWith("META-INF/",true))return false
  val name=path.substringAfterLast('/').uppercase()
  return name.endsWith(".RSA")||name.endsWith(".DSA")||name.endsWith(".EC")||
   name.endsWith(".SF")||name=="MANIFEST.MF"
 }
}
