package com.omega.arabify

import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * Game-native language slot tier: instead of overwriting a game's English
 * text, add a NEW locale file the engine picks up itself, leaving every
 * existing entry byte-identical. Two engine layouts are detected:
 *
 *  - libGDX bundles (assets/bundles/bundle.properties + per-locale
 *    siblings such as bundle_de.properties): writes bundle_ar.properties.
 *  - Translation folders (assets/jsons/translations/English.properties +
 *    one <Language>.properties per language, as in Unciv): writes
 *    العربية.properties (the autonym these registries key on); the game
 *    builds its language list from the folder.
 *
 * The game then lists Arabic in its own language settings or resolves it
 * from the device locale - the preferred "add Arabic to the game's
 * language list" outcome.
 *
 * Refuses honestly when the game matches neither layout or already
 * ships an Arabic slot.
 */
internal object LocaleSlotLocalizer {

    private const val MAX_ARCHIVE_ENTRIES = 100_000
    private const val MAX_BASE_BUNDLE_BYTES = 4L * 1024L * 1024L
    private const val MAX_TOTAL_REBUILT_BYTES = 4L * 1024L * 1024L * 1024L
    private const val MAX_SINGLE_REBUILT_ENTRY_BYTES = 2L * 1024L * 1024L * 1024L

    private val baseBundlePattern = Regex("(^|/)bundle\\.properties$")
    // libGDX I18NBundle convention: <dir>/<name>.properties is the default
    // bundle and <dir>/<name>_<lang>.properties are its locale siblings.
    private val localeSuffixPattern = Regex("_[a-z]{2,3}(_[A-Za-z]{2,4})?$")

    /** Default bundles that have at least one locale sibling, e.g. i18n/strings.properties. */
    internal fun siblingBaseBundles(names: List<String>): List<String> {
        val set = names.toHashSet()
        return names.filter { n ->
            n.endsWith(".properties") && !n.endsWith("/bundle.properties") && n != "bundle.properties" && run {
                val stem = n.removeSuffix(".properties")
                !localeSuffixPattern.containsMatchIn(stem.substringAfterLast('/')) &&
                    set.any { o -> o != n && o.startsWith(stem + "_") && o.endsWith(".properties") &&
                        localeSuffixPattern.matches("_" + o.removeSuffix(".properties").removePrefix(stem + "_")) }
            }
        }.sorted()
    }

    private val translationFolderPattern = Regex("(^|/)translations/English\\.properties$")

    /** Supplies the bytes of a catalog font (app assets on device, files in tests). */
    internal class FontInjection(
        /**
         * The catalogue licence text for a bundled font, or null when the build has none. Placed first so an
         * existing `FontInjection { ... }` call site keeps binding its trailing lambda to [fontBytes].
         */
        val licenseText: (SelectableFont) -> String? = { null },
        val fontBytes: (SelectableFont) -> ByteArray,
    )

    data class SlotReport(
        val baseEntry: String,
        val addedEntry: String,
        val stringsTranslated: Int,
        val stringsSkipped: Int,
        val outputApk: File,
        val fontReplaced: String? = null,
        val fontReason: String? = null,
        val skipReasons: Map<String, Int> = emptyMap(),
        val stringsRepaired: Int = 0,
        val repairReasons: Map<String, Int> = emptyMap(),
        val fitWarnings: Int = 0,
        val fitWarningSamples: List<String> = emptyList(),
        val quality: GameQuality? = null,
        /**
         * Set when the package's Arabic will render as boxes: the font that stayed in the game draws none of the
         * Arabic the package needs. A fontReason note is not enough for that, because the result looks localised
         * and reads as nothing.
         */
        val unreadableArabic: String? = null,
        /** What the merge rested on: the game font's licence status and the authority it was merged under. */
        val fontLicenceStatus: String? = null,
        /** How many strings each wrap mode produced, so a lane's isolate policy is visible in the report. */
        val wrapModes: Map<String, Int> = emptyMap(),
        /** What a bracket meant on this game, as declared for its engine. */
        val bracketSyntax: String? = null,
        /** Set when the game's engine declares nothing: the lane used plain text and the run says so. */
        val bracketSyntaxWarning: String? = null,
        /** Up to ten token-gate rejections, one line each, so a per-class count can be read against real strings. */
        val tokenRejectSamples: List<String> = emptyList(),
    )

    private val charactersFieldPattern = Regex("(characters:\\s*\")((?:[^\"\\\\]|\\\\.)*)(\")")
    private val ttfFieldPattern = Regex("font:\\s*\"?([^\\s\"]+\\.(?:ttf|otf))")

    /**
     * libGDX skins can bake FreeType fonts from a FIXED `characters` list
     * (Feudal Tactics: Latin + umlauts only). A font swap alone then draws no
     * Arabic. Returns the patched skin JSON with every Arabic character the
     * slot actually uses appended to each `characters` field, or null when
     * the JSON has no FreeTypeFontGenerator or nothing to add.
     */
    internal fun patchSkinCharacters(json: String, slotText: String): String? {
        if (!json.contains("FreeTypeFontGenerator") || !charactersFieldPattern.containsMatchIn(json)) return null
        val arabic = slotText.filter { c ->
            c.code in 0x0600..0x06FF || c.code in 0xFB50..0xFDFF || c.code in 0xFE70..0xFEFF
        }.toSet()
        if (arabic.isEmpty()) return null
        return charactersFieldPattern.replace(json) { m ->
            val have = m.groupValues[2].toSet()
            val add = arabic.filter { it !in have }.sorted().joinToString("")
            m.groupValues[1] + m.groupValues[2] + add + m.groupValues[3]
        }
    }

    internal fun skinFontNames(json: String): Set<String> =
        if (!json.contains("FreeTypeFontGenerator")) emptySet()
        else ttfFieldPattern.findAll(json).map { it.groupValues[1] }.toSet()

    private val mainFontPattern = Regex("(^|/)fonts/font\\.(woff|ttf|otf)$")

    // Folder-convention games key translation files by their language DISPLAY
    // name (English.properties, French.properties, ...). Arabic's display name
    // in the language registries these games use (Unciv's LocaleCode, CLDR) is
    // the autonym العربية, and the reader looks up
    // "<folder>/<display name>.properties" directly - an English-keyed
    // "Arabic.properties" is never read by such a game.
    fun arabicSlotPathFor(basePath: String): String =
        if (translationFolderPattern.containsMatchIn(basePath)) {
            basePath.removeSuffix("English.properties") + "العربية.properties"
        } else {
            basePath.removeSuffix(".properties") + "_ar.properties"
        }

    // Alternate slot names a game might already ship under (English-keyed
    // registries). Existence of any of them means the game has Arabic already.
    private fun existingArabicSlotPathsFor(basePath: String): List<String> =
        if (translationFolderPattern.containsMatchIn(basePath)) {
            listOf(
                basePath.removeSuffix("English.properties") + "العربية.properties",
                basePath.removeSuffix("English.properties") + "Arabic.properties"
            )
        } else {
            listOf(basePath.removeSuffix(".properties") + "_ar.properties")
        }

    suspend fun addArabicLocaleSlot(
        inputApk: File,
        outputApk: File,
        tx: suspend (String) -> String
    ): SlotReport = build(inputApk, outputApk, null, tx)

    /**
     * Same slot, plus the automatic font tier for libGDX bundles: when the
     * game's main font (fonts/font.*) cannot render Arabic, FontSelector picks
     * a catalog font and it replaces that asset; slot values are pre-shaped to
     * visual-order Presentation Forms-B because libGDX has no shaper. Games
     * whose main font already covers Arabic, or that use the translation-folder
     * layout, are left font-untouched. The report records the choice and reason.
     */
    internal suspend fun addArabicLocaleSlotWithFont(
        inputApk: File,
        outputApk: File,
        fonts: FontInjection,
        tx: suspend (String) -> String
    ): SlotReport = build(inputApk, outputApk, fonts, tx, null)

    /** Same as [addArabicLocaleSlotWithFont] plus per-game glossary, context tags and the review pass. */
    internal suspend fun addArabicLocaleSlotWithQuality(
        inputApk: File,
        outputApk: File,
        fonts: FontInjection,
        quality: GameQuality,
        tx: suspend (String) -> String
    ): SlotReport = build(inputApk, outputApk, fonts, tx, quality)

    private suspend fun build(
        inputApk: File,
        outputApk: File,
        fonts: FontInjection?,
        txIn: suspend (String) -> String,
        quality: GameQuality? = null
    ): SlotReport {
        require(inputApk.isFile) { "ملف APK الأصلي غير موجود." }
        require(inputApk.absoluteFile != outputApk.absoluteFile) { "لا يمكن الكتابة فوق ملف APK الأصلي." }

        ZipFile(inputApk).use { zip ->
            val candidates = zip.entries().asSequence()
                .filter { !it.isDirectory && it.size in 1..MAX_BASE_BUNDLE_BYTES }
                .map { it.name }
                .toList()
            val bases = candidates.filter { baseBundlePattern.containsMatchIn(it) }.sorted() +
                candidates.filter { translationFolderPattern.containsMatchIn(it) }.sorted() +
                siblingBaseBundles(candidates)
            require(bases.isNotEmpty()) {
                "لم يتم العثور على ملفات لغة معروفة داخل اللعبة (لا bundle.properties بصيغة libGDX ولا مجلد ترجمات English.properties)."
            }
            val base = bases.first()
            val slotPath = arabicSlotPathFor(base)
            val shipped = existingArabicSlotPathsFor(base).firstOrNull { zip.getEntry(it) != null }
            require(shipped == null) {
                "اللعبة تحتوي بالفعل على ملف لغة عربية ($shipped)."
            }

            val isGdx = !translationFolderPattern.containsMatchIn(base)
            var fontEntryName: String? = null
            var fontBytes: ByteArray? = null
            var fontReason: String? = null
            var fontLicenceStatus: String? = null
            // These two bundle conventions are read by libGDX-family text
            // stacks that have NO bidi algorithm: logical-order Arabic renders
            // reversed on screen (Unciv rendered خيارات as تارايخ even though
            // the glyphs themselves were shaped, because it draws via Android
            // system fonts at runtime, not a bundled TTF). So the slot values
            // are ALWAYS pre-shaped to visual-order Presentation Forms-B,
            // whether or not a static font asset exists to inject. Verified on
            // device: logical content renders reversed, PFB content renders
            // correctly through the same stack.
            var shapeArabicSlot = fonts != null
            // The icon font that stayed because the merge was refused, and the family name to blame in the report.
            var keptUnlicensedFont: ByteArray? = null
            var keptUnlicensedFamily: String? = null
            var unreadableArabic: String? = null
            if (fonts != null) {
                val fe = candidates.firstOrNull { mainFontPattern.containsMatchIn(it) }
                if (fe == null) {
                    // Some libGDX games (Unciv) bundle no TTF at all - they build
                    // fonts at runtime from Android system fonts. Nothing static
                    // to replace; the PFB-shaped slot renders through the system
                    // Arabic font, which carries presentation forms.
                    fontReason = "لا يوجد خط ثابت داخل اللعبة لاستبداله (تبني خطوطها من خطوط النظام وقت التشغيل)؛ اعتمدنا تشكيل الحروف مسبقاً مع خط النظام العربي."
                } else {
                    val gameFont = zip.getInputStream(zip.getEntry(fe)).use {
                        BoundedArchiveInput.readAll(it, 16L * 1024L * 1024L)
                    }
                    val profile = try {
                        FontAnalyzer.analyze(gameFont)
                    } catch (error: FontAnalyzer.FontParseException) {
                        fontReason = "تم الحفاظ على الخط الأصلي؛ تعذر فحصه بأمان (${error.message ?: "صيغة غير مدعومة"})."
                        null
                    }
                    if (profile != null && !profile.hasArabicCore) {
                        val role = FontSelector.inferRole(profile, fe)
                        if (profile.isIconFont) {
                            // Icon-merged font: never replace (icons would break). Instead merge
                            // Arabic glyphs from a catalog font into a copy, keeping every
                            // original glyph byte-identical, and shape the slot values.
                            try {
                                val choice = FontSelector.selectForMerge(profile, role) { f -> FontAnalyzer.analyze(fonts.fontBytes(f)) }
                                // A merge modifies both fonts, so both licences must be in hand. The game font's may
                                // sit next to it inside the game; the catalogue font's comes from the catalogue.
                                val gameLicence = FontMergeLicence.sidecar(
                                    zip, fe.substringBeforeLast('/', "") + "/", fe.substringAfterLast('/'), profile.familyName,
                                )
                                val blocking = FontMergeLicence.blocking(
                                    gameLicence = gameLicence,
                                    gameFamily = profile.familyName,
                                    sourceLicence = fonts.licenseText(choice.font),
                                    sourceFamily = choice.font.family,
                                    mergedFamily = profile.familyName,
                                    // ARABIFY runs on the owner's device against the owner's own APK and hands the
                                    // result back to them; nothing is published by us.
                                    authority = FontMergeLicence.Authority.OWNER_LOCAL_BUILD,
                                )
                                fontLicenceStatus = FontMergeLicence.status(
                                    gameLicence, profile.familyName, FontMergeLicence.Authority.OWNER_LOCAL_BUILD,
                                )
                                if (blocking != null) {
                                    fontReason = "تم الحفاظ على خط الأيقونات الأصلي '${profile.familyName}'؛ تم منع دمج ${choice.font.family} فيه: ${blocking.detail}"
                                    shapeArabicSlot = true
                                    keptUnlicensedFont = gameFont
                                    keptUnlicensedFamily = profile.familyName
                                } else {
                                val merged = FontMerger.mergeArabicInto(gameFont, fonts.fontBytes(choice.font))
                                fontEntryName = fe
                                fontBytes = merged.fontBytes
                                fontReason = "تم دمج الحروف العربية من ${choice.font.family} داخل خط الأيقونات '${profile.familyName}' مع الحفاظ على كل أيقوناته (${merged.codepointsAdded} رمزاً عربياً، ${merged.glyphsAdded} شكلاً). " + choice.reason
                                shapeArabicSlot = true
                                }
                            } catch (error: Exception) {
                                fontReason = "تم الحفاظ على خط الأيقونات الأصلي '${profile.familyName}'؛ تعذر دمج الحروف العربية فيه (${error.message ?: "سبب غير معروف"}). عرض العربية بهذا الخط غير مدعوم حتى الآن."
                            }
                        } else {
                            try {
                                val choice = FontSelector.select(profile, role) { f -> FontAnalyzer.analyze(fonts.fontBytes(f)) }
                                val replacement = fonts.fontBytes(choice.font)
                                fontEntryName = fe
                                fontBytes = replacement
                                fontReason = choice.reason
                                shapeArabicSlot = true
                            } catch (error: Exception) {
                                fontReason = "تم الحفاظ على الخط الأصلي؛ لم يتم اختيار بديل عربي آمن (${error.message ?: "سبب غير معروف"})."
                            }
                        }
                    }
                }
            }
            val tx = txIn

            val baseEntry = zip.getEntry(base)!!
            val baseBytes = zip.getInputStream(baseEntry).use {
                BoundedArchiveInput.readAll(it, MAX_BASE_BUNDLE_BYTES)
            }
            require(baseBytes.size.toLong() == baseEntry.size) {
                "حجم حزمة اللغة الفعلي لا يطابق بيانات ZIP: $base"
            }
            val source = baseBytes.toString(Charsets.UTF_8)
            val result = if (translationFolderPattern.containsMatchIn(base)) {
                transformTranslationFolder(source, tx)
            } else {
                AssetTextTransformer.transform(slotPath, source, Int.MAX_VALUE, quality) { value -> tx(value) }
            }
            val slotText = if (shapeArabicSlot) shapeProperties(result.text) else result.text
            // A kept font is only a good outcome if it can draw the Arabic the package now carries. When it draws
            // none of it the text is boxes, so the package is flagged instead of being reported as localised.
            val keptFont = keptUnlicensedFont
            if (keptFont != null) {
                val assessment = ArabicFontTextCoverage.assess(keptFont, listOf(slotText))
                val needed = assessment?.required.orEmpty().filter { cp ->
                    cp in 0x0600..0x06FF || cp in 0xFB50..0xFDFF || cp in 0xFE70..0xFEFF
                }
                if (assessment != null && needed.isNotEmpty() && needed.all { it in assessment.missing }) {
                    unreadableArabic = "خط اللعبة '${keptUnlicensedFamily}' لا يرسم أياً من ${needed.size} حرفاً عربياً تحتاجها الحزمة؛ النص العربي سيظهر مربعات."
                }
            }
            require(result.translated > 0) { "لم يتم العثور على نصوص قابلة للترجمة في حزمة اللغة." }

            // Skin-baked FreeType fonts (patched-file only, not device verified).
            val skinPatches = mutableMapOf<String, ByteArray>()
            var skinNote: String? = null
            if (fonts != null && isGdx && slotText != result.text) {
                val skinJsons = candidates.filter { it.endsWith(".json") }
                for (jn in skinJsons) {
                    val jsonText = zip.getInputStream(zip.getEntry(jn)).use {
                        BoundedArchiveInput.readAll(it, MAX_BASE_BUNDLE_BYTES)
                    }.toString(Charsets.UTF_8)
                    val ttfs = skinFontNames(jsonText)
                    val patchedJson = patchSkinCharacters(jsonText, slotText) ?: continue
                    var swapped = 0
                    for (tn in ttfs) {
                        val te = candidates.firstOrNull { it.endsWith("/$tn") || it == tn } ?: continue
                        if (te == fontEntryName || skinPatches.containsKey(te)) continue
                        val ttfBytes = zip.getInputStream(zip.getEntry(te)).use { BoundedArchiveInput.readAll(it, 16L * 1024L * 1024L) }
                        try {
                            val prof = FontAnalyzer.analyze(ttfBytes)
                            if (prof.hasArabicCore) continue
                            val role = FontSelector.inferRole(prof, te)
                            val choice = FontSelector.select(prof, role) { f -> FontAnalyzer.analyze(fonts.fontBytes(f)) }
                            skinPatches[te] = fonts.fontBytes(choice.font)
                            swapped++
                        } catch (error: Exception) {
                            // keep the original font; the characters patch alone cannot draw Arabic
                        }
                    }
                    if (swapped > 0) {
                        skinPatches[jn] = patchedJson.toByteArray(Charsets.UTF_8)
                        skinNote = "تم تحديث قائمة الأحرف في $jn واستبدال $swapped خط/خطوط لا تحتوي حروفاً عربية (مستوى الملف فقط، لم يُجرَّب على جهاز)."
                    }
                }
            }

            outputApk.parentFile?.mkdirs()
            val countingOutput = CountingOutputStream(outputApk.outputStream().buffered())
            ZipOutputStream(countingOutput).use { out ->
                val all = zip.entries()
                var written = 0
                var copiedArchiveBytes = 0L
                while (all.hasMoreElements()) {
                    val entry = all.nextElement()
                    written++
                    require(written <= MAX_ARCHIVE_ENTRIES) { "عدد عناصر APK يتجاوز حد إعادة البناء الآمن." }
                    if (AndroidAssetLocalizer.isOldSignature(entry.name)) continue
                    if (fontBytes != null && entry.name == fontEntryName) {
                        val ft = ApkZipEntryPolicy.create(entry, fontBytes, countingOutput.bytesWritten)
                        out.putNextEntry(ft)
                        out.write(fontBytes)
                        out.closeEntry()
                        continue
                    }
                    val patch = skinPatches[entry.name]
                    if (patch != null) {
                        out.putNextEntry(ApkZipEntryPolicy.create(entry, patch, countingOutput.bytesWritten))
                        out.write(patch)
                        out.closeEntry()
                        continue
                    }
                    val target = ApkZipEntryPolicy.create(entry, null, countingOutput.bytesWritten)
                    out.putNextEntry(target)
                    if (!entry.isDirectory) {
                        val remaining = MAX_TOTAL_REBUILT_BYTES - copiedArchiveBytes
                        require(remaining >= 0L) { "الحجم المفكوك للأرشيف تجاوز حد إعادة البناء الآمن." }
                        val entryBudget = minOf(MAX_SINGLE_REBUILT_ENTRY_BYTES, remaining)
                        val copied = zip.getInputStream(entry).use { BoundedArchiveInput.copy(it, out, entryBudget) }
                        require(entry.size < 0L || copied == entry.size) {
                            "حجم عنصر ZIP الفعلي لا يطابق بياناته: ${entry.name}"
                        }
                        copiedArchiveBytes += copied
                    }
                    out.closeEntry()
                }
                val slotBytes = slotText.toByteArray(Charsets.UTF_8)
                require(slotBytes.size.toLong() <= MAX_SINGLE_REBUILT_ENTRY_BYTES) {
                    "حزمة اللغة العربية تجاوزت حد الحجم الآمن."
                }
                out.putNextEntry(ZipEntry(slotPath))
                out.write(slotBytes)
                out.closeEntry()
            }
            return SlotReport(
                base, slotPath, result.translated, result.skipped, outputApk, fontEntryName,
                listOfNotNull(fontReason, skinNote).joinToString(" ").ifEmpty { null },
                result.skipReasons, result.repaired, result.repairReasons, result.fitWarnings,
                result.fitWarningSamples, quality, unreadableArabic, fontLicenceStatus,
                result.wrapModes, AssetTextTransformer.bracketSyntax.id,
                if (AssetTextTransformer.bracketSyntaxUndeclared) {
                    "لم تعلن اللعبة معنى الأقواس في محركها؛ عاملنا الأقواس كنص عادي. أضف المحرك إلى engine-brackets.properties."
                } else null,
                result.tokenRejectSamples
            )
        }
    }

    /**
     * Shapes every value of a .properties text to visual-order presentation
     * forms. Done AFTER translation because glossary hits bypass the translate
     * callback; keys, comments and non-Arabic values are left untouched.
     */
    internal fun shapeProperties(text: String): String = text.split("\n").joinToString("\n") { line ->
        val trimmed = line.trimStart()
        if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith("!")) return@joinToString line
        // Split at '=' only, exactly like the writers: keys may legally
        // contain ':' (Unciv: "Leads to: = "), and treating ':' as a
        // separator pulled the '=' into the shaped value and corrupted the
        // line (caught by the Unciv instrumented key-preservation check).
        val index = line.indexOf('=')
        if (index < 0) return@joinToString line
        val value = line.substring(index + 1).trim()
        if (!ArabicShaper.containsArabic(value)) line
        else line.substring(0, index + 1) + " " + ArabicShaper.toVisual(value)
    }

    /**
     * Translation-folder language files (Unciv layout): each line is
     * "English source = translation". The English template leaves most
     * values empty (the key is the display text), so the Arabic file
     * translates the KEY when the value is empty or identical to it.
     * Header directives configure the language's rules and get fixed
     * Arabic values: Arabic uses spaces, has no letter case, keeps the
     * default effect-before-cause order and places conditionals after
     * the body ("+20% قوة <للوحدات>"). Diacritic entries stay empty.
     * Lines whose value is already filled keep their line shape; the
     * separator is always '=' so keys containing ':' stay intact.
     */
    private val folderDirectives = mapOf(
        "\" \"" to "\" \"",
        "StartWithCapitalLetter" to "false",
        "EffectBeforeCause" to "true",
        "ConditionalsPlacement" to "after",
        "ConditionalsOrder" to "",
        "diacritics_support" to "",
        "unicode_block_start_character" to "",
        "unicode_block_end_character" to "",
        "left_joining_diacritics" to "",
        "right_joining_diacritics" to "",
        "left_and_right_joiners" to ""
    )

    private suspend fun transformTranslationFolder(
        source: String,
        tx: suspend (String) -> String
    ): AssetTextTransformer.Result {
        val output = mutableListOf<String>()
        var translated = 0
        var skipped = 0
        var repaired = 0
        val skipReasons = mutableMapOf<String, Int>()
        val repairReasons = mutableMapOf<String, Int>()
        val flagReasons = mutableMapOf<String, Int>()
        var fitWarnings = 0
        val fitWarningSamples = mutableListOf<String>()
        fun countSkip(reason: String) {
            skipReasons[reason] = (skipReasons[reason] ?: 0) + 1
        }
        fun countRepair(reason: String) {
            repairReasons[reason] = (repairReasons[reason] ?: 0) + 1
        }
        for (line in source.split("\n")) {
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith("!")) {
                output += line
                continue
            }
            val separator = line.indexOf('=')
            if (separator < 0) {
                skipped++
                countSkip("malformed_line")
                output += line
                continue
            }
            val key = line.substring(0, separator).trim()
            val directive = folderDirectives[key]
            if (directive != null) {
                output += if (directive.isEmpty()) "$key = " else "$key = $directive"
                continue
            }
            val value = line.substring(separator + 1).trim()
            val sourceText = if (value.isEmpty() || value == key) key else value
            // A .properties value is one string with no plural or gendered variant beside it.
            val result = AssetTextTransformer.transformValue(sourceText, translate = tx)
            result.flags.forEach { flagReasons[it] = (flagReasons[it] ?: 0) + 1 }
            if (result.translated) {
                translated++
                result.repair?.let { repaired++; countRepair(it) }
                result.fitWarning?.let { fitWarnings++; if (fitWarningSamples.size < 10) fitWarningSamples += it }
                output += "$key = ${result.text}"
            } else {
                skipped++
                countSkip(result.reason ?: "unknown")
                output += if (value.isEmpty()) "$key = " else line
            }
        }
        return AssetTextTransformer.Result(output.joinToString("\n"), translated, skipped, skipReasons, repaired, repairReasons, fitWarnings, fitWarningSamples, flagReasons)
    }
}
