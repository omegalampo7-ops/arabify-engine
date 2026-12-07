package com.omega.arabify

import java.io.File
import java.io.FilterInputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Gettext tier (Pixel Wheels layout): games that ship gettext .po files plus a
 * languages.xml picker. Adds an ar.po translated from messages.pot, registers
 * an Arabic <Language> and FontSet in languages.xml, and merges Arabic glyphs
 * into COPIES of the referenced fonts (originals stay byte-identical) because
 * libGDX has no Arabic shaper or glyph fallback. msgstr values are pre-shaped
 * to visual-order Presentation Forms-B by ArabicShaper. The adapter refuses
 * to emit an ar.po unless a usable Arabic FontSet can be registered.
 *
 * Honest limits: plural entries emit all 6 Arabic plural forms, but the
 * plural translations reuse the singular/plural machine translations (no real
 * Arabic plural inflection); OTF/CFF fonts (Kwajong-Italic) cannot take a
 * glyph merge, so the Arabic FontSet falls back to a mergeable TTF and the
 * selection reason says so.
 */
internal object GettextPoLocalizer {

    private const val MAX_ARCHIVE_ENTRIES = 100_000
    private const val MAX_POT_BYTES = 4L * 1024L * 1024L
    private const val MAX_TOTAL_REBUILT_BYTES = 4L * 1024L * 1024L * 1024L
    private const val MAX_SINGLE_REBUILT_ENTRY_BYTES = 2L * 1024L * 1024L * 1024L

    private val potPattern = Regex("(^|/)po/messages\\.pot$")
    private val languagesXmlPattern = Regex("(^|/)ui/languages\\.xml$")

    data class PoReport(
        val addedEntry: String,
        val stringsTranslated: Int,
        val stringsSkipped: Int,
        val outputApk: File,
        val fontsMerged: List<String> = emptyList(),
        val fontReason: String? = null,
        val skipReasons: Map<String, Int> = emptyMap(),
        val stringsRepaired: Int = 0,
        val repairReasons: Map<String, Int> = emptyMap(),
        /** Translated strings holding at least one character the chosen Arabic font cannot draw. */
        val stringsWithMissingGlyphs: Int = 0,
        val missingGlyphs: List<Int> = emptyList(),
        /** Plural entries that read the same at 0 or 2 as at 3..10, because nothing inflects them yet. */
        val pluralsNeedingMorphology: Int = 0,
        /** Strings that shipped but need a human: a line Arabic cannot get right from one form. */
        val flagReasons: Map<String, Int> = emptyMap(),
        /** One or two real strings per zero route, so the route counts can be read against actual Arabic. */
        val zeroRouteSamples: Map<String, List<String>> = emptyMap(),
    )

    /** What the Arabic PO turned out to contain, including what the chosen font cannot draw. */
    internal data class ArPoResult(
        val text: String,
        val stringsWithMissingGlyphs: Int = 0,
        val missingGlyphs: List<Int> = emptyList(),
        /** Plural entries whose 0 or 2 wording is the same as the 3..10 wording: they need a morphological pass. */
        val pluralsNeedingMorphology: Int = 0,
        /** How many plural entries took each zero route, so the choice is reported rather than assumed. */
        val zeroRoutes: Map<String, Int> = emptyMap(),
        /** Plural entries refused because the assembled forms were incomplete. Refused, not counted as written. */
        val pluralsIncomplete: Int = 0,
        /** Up to two verbatim strings per zero route, so a count can be checked against real Arabic. */
        val zeroRouteSamples: Map<String, List<String>> = emptyMap(),
    )

    internal class FontInjection(
        /**
         * The licence text for a bundled font, or null when the build has none. A merge is a modification, so a font
         * may only be merged when its licence is in hand: the merged copy keeps the family name, and a Reserved Font
         * Name would then ship inside a modified font. Placed first so existing `FontInjection { ... }` call sites
         * keep binding their trailing lambda to [fontBytes].
         */
        val licenseText: (SelectableFont) -> String? = { null },
        val fontBytes: (SelectableFont) -> ByteArray,
    )

    internal data class PotEntry(
        val comments: List<String>,
        val msgctxt: String?,
        val msgid: String,
        val msgidPlural: String?,
    )

    /** Arabic CLDR plural rule, written into the ar.po header. */
    private const val ARABIC_PLURALS =
        "nplurals=6; plural=(n==0 ? 0 : n==1 ? 1 : n==2 ? 2 : n%100>=3 && n%100<=10 ? 3 : n%100>=11 && n%100<=99 ? 4 : 5);"

    suspend fun addArabicGettextSlot(
        inputApk: File,
        outputApk: File,
        fonts: FontInjection,
        tx: suspend (String) -> String,
    ): PoReport {
        require(inputApk.isFile) { "ملف APK الأصلي غير موجود." }
        require(inputApk.absoluteFile != outputApk.absoluteFile) { "لا يمكن الكتابة فوق ملف APK الأصلي." }
        val coroutineContext = currentCoroutineContext()
        coroutineContext.ensureActive()

        ZipFile(inputApk).use { zip ->
            val names = zip.entries().asSequence().filter { !it.isDirectory }.map { it.name }.toList()
            val potPath = names.firstOrNull { potPattern.containsMatchIn(it) }
                ?: throw IllegalArgumentException("لم يتم العثور على قالب gettext (po/messages.pot) داخل اللعبة.")
            val languagesPath = names.firstOrNull { languagesXmlPattern.containsMatchIn(it) }
                ?: throw IllegalArgumentException("لم يتم العثور على languages.xml داخل اللعبة.")
            val arPoPath = potPath.removeSuffix("messages.pot") + "ar.po"
            require(zip.getEntry(arPoPath) == null) { "اللعبة تحتوي بالفعل على ملف ترجمة عربية ($arPoPath)." }

            val pot = readEntry(zip, potPath, MAX_POT_BYTES).toString(Charsets.UTF_8)
            val entries = parsePot(pot)
            require(entries.isNotEmpty()) { "قالب gettext فارغ من النصوص." }

            // Resolve the Arabic language slot and its font before spending time translating.
            // A generated ar.po is useless if the game cannot register an Arabic FontSet.
            val languagesXml = readEntry(zip, languagesPath, MAX_POT_BYTES).toString(Charsets.UTF_8)
            val fontPlan = planFonts(zip, languagesXml, fonts)
            coroutineContext.ensureActive()
            if (fontPlan.fontSetId == null) {
                throw UnsupportedOperationException(
                    "تعذر إنشاء خانة عربية قابلة للاستخدام: ${fontPlan.reason ?: "تعذر توفير FontSet بخط عربي."}"
                )
            }

            // Translate everything only after the game can actually expose an Arabic locale.
            var translated = 0
            var skipped = 0
            var repaired = 0
            val skipReasons = mutableMapOf<String, Int>()
            val repairReasons = mutableMapOf<String, Int>()
            fun bump(map: MutableMap<String, Int>, reason: String?) {
                if (reason != null) map[reason] = (map[reason] ?: 0) + 1
            }
            val flagReasons = mutableMapOf<String, Int>()
            val arEntries = entries.map { entry ->
                coroutineContext.ensureActive()
                // msgid_plural is the game supplying the forms; without it one Arabic string has to cover every count.
                val formsAvailable = entry.msgidPlural != null
                val singularResult = translateValue(entry.msgid, tx, formsAvailable)
                singularResult.flags.forEach { bump(flagReasons, it) }
                val singular = singularResult.text.takeIf { singularResult.translated && it.isNotBlank() }
                if (singular != null) translated++ else { skipped++; bump(skipReasons, singularResult.reason) }
                if (singularResult.repair != null) { repaired++; bump(repairReasons, singularResult.repair) }
                val plural = entry.msgidPlural?.let { pluralId ->
                    val pluralResult = translateValue(pluralId, tx, formsAvailable)
                    pluralResult.flags.forEach { bump(flagReasons, it) }
                    if (pluralResult.repair != null) { repaired++; bump(repairReasons, pluralResult.repair) }
                    pluralResult.text.takeIf { pluralResult.translated && it.isNotBlank() }
                }
                entry to (singular to plural)
            }
            coroutineContext.ensureActive()

            // A registered Arabic FontSet is the gate: even an already-Arabic TTF
            // needs visual-order shaping because this gettext/libGDX path has no bidi engine.
            val newLanguagesXml = patchLanguagesXml(languagesXml, fontPlan)
            val arabicFont = arabicFontBytes(zip, newLanguagesXml, fontPlan)
            val arPo = buildArPo(
                arEntries,
                shaped = true,
                coveredGlyphs = arabicFont?.let { ArabicFontAnalyzer.coveredCodePoints(it) },
            )

            var outputStarted = false
            var outputComplete = false
            try {
                outputApk.parentFile?.mkdirs()
                val rawOutput = outputApk.outputStream()
                outputStarted = true
                val countingOutput = CountingOutputStream(rawOutput.buffered())
                ZipOutputStream(countingOutput).use { out ->
                    val all = zip.entries()
                    var written = 0
                    var copiedArchiveBytes = 0L
                    while (all.hasMoreElements()) {
                        coroutineContext.ensureActive()
                        val entry = all.nextElement()
                        written++
                        require(written <= MAX_ARCHIVE_ENTRIES) { "عدد عناصر APK يتجاوز حد إعادة البناء الآمن." }
                        if (AndroidAssetLocalizer.isOldSignature(entry.name)) continue
                        if (entry.name == languagesPath) {
                            val bytes = newLanguagesXml.toByteArray(Charsets.UTF_8)
                            out.putNextEntry(ApkZipEntryPolicy.create(entry, bytes, countingOutput.bytesWritten))
                            out.write(bytes)
                            out.closeEntry()
                            continue
                        }
                        val target = ApkZipEntryPolicy.create(entry, null, countingOutput.bytesWritten)
                        out.putNextEntry(target)
                        if (!entry.isDirectory) {
                            val remaining = MAX_TOTAL_REBUILT_BYTES - copiedArchiveBytes
                            require(remaining >= 0L) { "الحجم المفكوك للأرشيف تجاوز حد إعادة البناء الآمن." }
                            val entryBudget = minOf(MAX_SINGLE_REBUILT_ENTRY_BYTES, remaining)
                            val copied = zip.getInputStream(entry).use { input ->
                                val cancellableInput = object : FilterInputStream(input) {
                                    override fun read(): Int {
                                        coroutineContext.ensureActive()
                                        return super.read()
                                    }
                                    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                                        coroutineContext.ensureActive()
                                        return super.read(buffer, offset, length)
                                    }
                                }
                                BoundedArchiveInput.copy(cancellableInput, out, entryBudget)
                            }
                            require(entry.size < 0L || copied == entry.size) {
                                "حجم عنصر ZIP الفعلي لا يطابق بياناته: ${entry.name}"
                            }
                            copiedArchiveBytes += copied
                        }
                        out.closeEntry()
                    }
                    for ((name, bytes) in fontPlan.newFontEntries) {
                        coroutineContext.ensureActive()
                        require(bytes.size.toLong() <= MAX_SINGLE_REBUILT_ENTRY_BYTES) { "الخط المدمج تجاوز حد الحجم الآمن." }
                        out.putNextEntry(ZipEntry(name))
                        out.write(bytes)
                        out.closeEntry()
                    }
                    val arBytes = arPo.text.toByteArray(Charsets.UTF_8)
                    require(arBytes.size.toLong() <= MAX_SINGLE_REBUILT_ENTRY_BYTES) { "ملف ar.po تجاوز حد الحجم الآمن." }
                    out.putNextEntry(ZipEntry(arPoPath))
                    out.write(arBytes)
                    out.closeEntry()
                }
                coroutineContext.ensureActive()
                outputComplete = true
                if (arPo.pluralsIncomplete > 0) {
                    skipReasons["plural_incomplete"] = (skipReasons["plural_incomplete"] ?: 0) + arPo.pluralsIncomplete
                    skipped += arPo.pluralsIncomplete
                }
                arPo.zeroRoutes.forEach { (route, count) -> repairReasons[route] = (repairReasons[route] ?: 0) + count }
                return PoReport(
                    arPoPath, translated, skipped, outputApk, fontPlan.fontsMerged, fontPlan.reason,
                    skipReasons = skipReasons.toMap(), stringsRepaired = repaired, repairReasons = repairReasons.toMap(),
                    stringsWithMissingGlyphs = arPo.stringsWithMissingGlyphs,
                    missingGlyphs = arPo.missingGlyphs,
                    pluralsNeedingMorphology = arPo.pluralsNeedingMorphology,
                    flagReasons = flagReasons.toMap(),
                    zeroRouteSamples = arPo.zeroRouteSamples,
                )
            } finally {
                if (outputStarted && !outputComplete) outputApk.delete()
            }
        }
    }

    // ---- fonts ------------------------------------------------------------

    internal class FontPlan(
        val fontsMerged: List<String>,      // new asset paths written into the APK
        val newFontEntries: Map<String, ByteArray>,
        val fontSetId: String?,             // null when nothing could be merged
        val fontSetXml: String?,
        val reason: String?,
    )

    /**
     * Clones the FIRST FontSet in languages.xml (the default look) for Arabic:
     * every TTF font it names gets a merged "<name>-Ar.ttf" copy; unmergeable
     * fonts (OTF/CFF) fall back to the merged default and the reason says so.
     */
    internal fun planFonts(zip: ZipFile, languagesXml: String, fonts: FontInjection): FontPlan {
        val setMatch = Regex("<FontSet\\s+id=\"([^\"]+)\"([^>]*)>").find(languagesXml)
            ?: return FontPlan(emptyList(), emptyMap(), null, null, "لم يتم العثور على FontSet في languages.xml؛ النصوص بدون خط عربي.")
        val body = setMatch.groupValues[2]
        val fontDir = "assets/fonts/"
        val merged = LinkedHashMap<String, ByteArray>()
        val reasons = ArrayList<String>()

        // Select independently for each FontSet role; a UI font must not dictate the title font.
        fun mergedCopy(assetName: String, role: ArabicFontRole): String? {
            val mergedPath = fontDir + assetName.removeSuffix(".ttf") + "-Ar.ttf"
            if (merged.containsKey(mergedPath)) return mergedPath
            val entry = zip.getEntry(fontDir + assetName) ?: return null
            val bytes = zip.getInputStream(entry).use { BoundedArchiveInput.readAll(it, 16L * 1024L * 1024L) }
            val profile = try {
                FontAnalyzer.analyze(bytes)
            } catch (error: FontAnalyzer.FontParseException) {
                reasons.add("تعذر فحص $assetName (${error.message ?: "صيغة غير مدعومة"})")
                return null
            }
            if (profile.hasArabicCore && ArabicShaper.emittedCodepoints.all(profile::supports)) {
                return fontDir + assetName // already covers every glyph the pre-shaper can emit
            }
            val pick = try {
                FontSelector.selectForMerge(profile, role) { f -> FontAnalyzer.analyze(fonts.fontBytes(f)) }
            } catch (error: Exception) {
                reasons.add("لا يوجد خط عربي آمن لدور ${role.name.lowercase()} في $assetName (${error.message ?: "سبب غير معروف"})")
                return null
            }
            // Merging is a modification of two fonts: the game's own (its outline is the base of the merged copy) and
            // the Arabic one whose glyphs go in. Both licences have to be in hand. Each can come from the catalogue or
            // from a sidecar next to the game font; when one is missing the merge is blocked and the reason names the
            // font, which is a solvable state, unlike shipping an unlicensed modified font.
            val blocking = FontMergeLicence.blocking(
                gameLicence = FontMergeLicence.sidecar(zip, fontDir, assetName, profile.familyName),
                gameFamily = profile.familyName,
                sourceLicence = fonts.licenseText(pick.font),
                sourceFamily = pick.font.family,
                mergedFamily = profile.familyName,
                // Local, owner-run build: the result goes back to whoever owns the game.
                authority = FontMergeLicence.Authority.OWNER_LOCAL_BUILD,
            )
            if (blocking != null) {
                reasons.add("تم منع دمج ${pick.font.family} في ${profile.familyName} ($assetName): ${blocking.detail}")
                return null
            }
            return try {
                val result = FontMerger.mergeArabicInto(bytes, fonts.fontBytes(pick.font))
                val mergedName = assetName.removeSuffix(".ttf") + "-Ar.ttf"
                merged[fontDir + mergedName] = result.fontBytes
                reasons.add("تم دمج ${result.codepointsAdded} رمزاً عربياً من ${pick.font.family} لدور ${role.name.lowercase()} في نسخة من $assetName (${pick.font.licenseId}).")
                fontDir + mergedName
            } catch (error: FontMerger.FontMergeException) {
                reasons.add("تعذر دمج العربية في $assetName (${error.message ?: "صيغة غير مدعومة"})")
                null
            }
        }

        fun attr(name: String): String? = Regex("$name=\"([^\"]+)\"").find(body)?.groupValues?.get(1)

        val defaultFont = attr("defaultFontName")
        val boldFont = attr("defaultBoldFontName") ?: defaultFont
        val titleFont = attr("titleFontName") ?: boldFont
        val hudFont = attr("hudFontName") ?: defaultFont
        if (defaultFont == null) {
            return FontPlan(emptyList(), emptyMap(), null, null, "FontSet بلا defaultFontName؛ النصوص بدون خط عربي.")
        }

        val newDefault = defaultFont.takeIf { it.endsWith(".ttf") }?.let { mergedCopy(it, ArabicFontRole.UI) }
        if (newDefault == null) {
            return FontPlan(emptyList(), emptyMap(), null, null,
                "تعذر توفير خط عربي للعبة ($defaultFont غير قابل للدمج). " + reasons.joinToString(" "))
        }
        val newBold = boldFont?.takeIf { it.endsWith(".ttf") }?.let { mergedCopy(it, ArabicFontRole.UI) } ?: newDefault
        val titleCandidate = titleFont?.takeIf { it.endsWith(".ttf") }?.let { mergedCopy(it, ArabicFontRole.TITLE) }
        val newTitle = titleCandidate ?: newBold
        if (titleFont != null && !titleFont.endsWith(".ttf")) {
            reasons.add("خط العنوان $titleFont غير قابل للدمج (CFF/OTF)؛ استُخدم خط عريض مدمج بدلاً منه.")
        } else if (titleFont != null && titleCandidate == null) {
            reasons.add("لم يتوفر مرشح عربي آمن لدور العنوان في $titleFont؛ استُخدم الخط العريض المدمج بدلاً منه.")
        }
        val newHud = hudFont?.takeIf { it.endsWith(".ttf") }?.let { mergedCopy(it, ArabicFontRole.UI) } ?: newDefault

        val setId = "arabic"
        val fontSetXml = """
    <FontSet id="$setId"
        defaultFontName="${newDefault.removePrefix(fontDir)}"
        defaultBoldFontName="${newBold.removePrefix(fontDir)}"
        defaultFontSize="${attr("defaultFontSize") ?: "24"}"

        titleFontName="${newTitle.removePrefix(fontDir)}"
        titleFontSize="${attr("titleFontSize") ?: "32"}"

        hudFontName="${newHud.removePrefix(fontDir)}"
    />
"""
        return FontPlan(merged.keys.toList(), merged, setId, fontSetXml, reasons.joinToString(" "))
    }

    /**
     * The bytes of the font that will draw the Arabic UI, so a translated string can be checked
     * against the font that will actually render it rather than against Arabic coverage in general.
     * Null when the answer is not knowable from this archive, and then nothing is claimed.
     */
    private fun arabicFontBytes(zip: ZipFile, patchedXml: String, plan: FontPlan): ByteArray? {
        val name = Regex("defaultFontName=\"([^\"]+)\"").find(patchedXml)?.groupValues?.get(1) ?: return null
        val path = "assets/fonts/$name"
        plan.newFontEntries[path]?.let { return it }
        val entry = zip.getEntry(path) ?: return null
        return try {
            zip.getInputStream(entry).use { input ->
                val bytes = BoundedArchiveInput.readAll(input, 16L * 1024L * 1024L)
                if (bytes.size >= 16 * 1024 * 1024) null else bytes
            }
        } catch (error: Exception) {
            null
        }
    }

    private fun patchLanguagesXml(xml: String, plan: FontPlan): String {
        val setId = plan.fontSetId ?: return xml
        val languageLine = "    <Language id=\"ar\" name=\"العربية\" fontSet=\"$setId\"/>\n"
        val insert = languageLine + "\n" + (plan.fontSetXml ?: "")
        val closing = xml.lastIndexOf("</Languages>")
        require(closing >= 0) { "languages.xml بلا وسم إغلاق </Languages>." }
        return xml.substring(0, closing) + insert + xml.substring(closing)
    }

    // ---- .po ---------------------------------------------------------------

    internal fun parsePot(pot: String): List<PotEntry> {
        val entries = ArrayList<PotEntry>()
        var comments = ArrayList<String>()
        var msgctxt: String? = null
        var msgid: String? = null
        var msgidPlural: String? = null
        var field = ""

        fun flush() {
            val id = msgid
            if (id != null && id.isNotEmpty()) entries += PotEntry(comments, msgctxt, id, msgidPlural)
            comments = ArrayList(); msgctxt = null; msgid = null; msgidPlural = null; field = ""
        }

        for (line in pot.split("\n")) {
            when {
                line.startsWith("#") -> if (msgid == null) comments += line
                line.startsWith("msgctxt ") -> { flush(); msgctxt = unquote(line.removePrefix("msgctxt ")); field = "ctx" }
                line.startsWith("msgid_plural ") -> { msgidPlural = unquote(line.removePrefix("msgid_plural ")); field = "idp" }
                line.startsWith("msgid ") -> { msgid = unquote(line.removePrefix("msgid ")); field = "id" }
                line.startsWith("msgstr") -> field = "str"
                line.startsWith("\"") -> {
                    val text = unquote(line)
                    when (field) {
                        "ctx" -> msgctxt = (msgctxt ?: "") + text
                        "id" -> msgid = (msgid ?: "") + text
                        "idp" -> msgidPlural = (msgidPlural ?: "") + text
                    }
                }
                line.isBlank() -> flush()
            }
        }
        flush()
        return entries
    }

    internal suspend fun translateValue(
        text: String,
        tx: suspend (String) -> String,
        /** A PO entry with msgid_plural can carry the plural forms Arabic needs; a plain msgid cannot. */
        variantFormsAvailable: Boolean = false,
    ): AssetTextTransformer.SingleResult {
        if (text.isBlank()) return AssetTextTransformer.SingleResult(text, false, "not_translatable")
        // Keep gettext on the same reviewed path as loose assets: exact glossary,
        // placeholder/tag protection, and the conservative Arabic quality gate.
        return AssetTextTransformer.transformValue(text, variantFormsAvailable, false, tx)
    }

    internal fun buildArPo(
        entries: List<Pair<PotEntry, Pair<String?, String?>>>,
        shaped: Boolean,
        coveredGlyphs: Set<Int>? = null,
    ): ArPoResult {
        var missingStrings = 0
        var pluralsNeedingMorphology = 0
        val missingGlyphs = LinkedHashSet<Int>()
        val zeroRoutes = LinkedHashMap<String, Int>()
        val zeroRouteSamples = LinkedHashMap<String, MutableList<String>>()
        var pluralsIncomplete = 0
        fun note(text: String) {
            if (coveredGlyphs == null) return
            val findings = ArabicIntegrityGate.glyphFindings(text, coveredGlyphs)
            if (findings.isEmpty()) return
            missingStrings++
            findings.forEach { finding ->
                finding.detail.split(' ').mapNotNull { it.removePrefix("U+").toIntOrNull(16) }
                    .forEach { missingGlyphs += it }
            }
        }
        fun shape(text: String): String = (if (shaped) ArabicShaper.toVisual(text) else text).also { note(it) }
        val out = StringBuilder()
        out.append("msgid \"\"\nmsgstr \"\"\n")
        out.append("\"Content-Type: text/plain; charset=UTF-8\\n\"\n")
        out.append("\"Language: ar\\n\"\n")
        out.append("\"Plural-Forms: ").append(ARABIC_PLURALS.replace("\"", "\\\"")).append("\\n\"\n")
        for ((entry, texts) in entries) {
            val (singular, plural) = texts
            // The six forms are assembled and checked before a single line is written, so a writer regression is
            // refused here rather than counted. A blank category would fall back to `other` at runtime.
            var pluralForms: LinkedHashMap<ArabicPluralRules.Category, String>? = null
            if (entry.msgidPlural != null) {
                val one = shape(singular ?: entry.msgid)
                val many = shape(plural ?: singular ?: entry.msgidPlural)
                val written = LinkedHashMap<ArabicPluralRules.Category, String>()
                for (category in ArabicPluralRules.Category.entries) {
                    val (text, route) = ArabicPluralRules.pickTextWithRoute(category, one, many)
                    written[category] = text
                    if (route != null) {
                        zeroRoutes[route.id] = (zeroRoutes[route.id] ?: 0) + 1
                        val samples = zeroRouteSamples.getOrPut(route.id) { mutableListOf() }
                        if (samples.size < 2) samples += "${entry.msgid} => $text"
                    }
                }
                val findings = ArabicPluralGate.findings(written)
                if (findings.any { it.severity == ArabicIntegrityGate.Severity.REJECT }) {
                    pluralsIncomplete++
                    continue
                }
                if (findings.any { it.severity == ArabicIntegrityGate.Severity.FLAG }) pluralsNeedingMorphology++
                pluralForms = written
            }
            out.append("\n")
            for (comment in entry.comments) out.append(comment).append("\n")
            if (entry.msgctxt != null) out.append("msgctxt ").append(quote(entry.msgctxt)).append("\n")
            out.append("msgid ").append(quote(entry.msgid)).append("\n")
            val forms = pluralForms
            if (entry.msgidPlural != null && forms != null) {
                out.append("msgid_plural ").append(quote(entry.msgidPlural)).append("\n")
                for ((category, text) in forms) {
                    out.append("msgstr[").append(ArabicPluralRules.gettextIndex(category)).append("] ")
                        .append(quote(text)).append("\n")
                }
            } else {
                out.append("msgstr ").append(quote(shape(singular ?: entry.msgid))).append("\n")
            }
        }
        return ArPoResult(
            out.toString(), missingStrings, missingGlyphs.sorted(), pluralsNeedingMorphology, zeroRoutes.toMap(),
            pluralsIncomplete, zeroRouteSamples.mapValues { it.value.toList() },
        )
    }

    private fun quote(text: String): String = "\"" + text
        .replace("\\", "\\\\")
        .replace("\"", "\\\"")
        .replace("\n", "\\n") + "\""

    private fun unquote(token: String): String {
        val trimmed = token.trim()
        if (!trimmed.startsWith("\"") || !trimmed.endsWith("\"")) return trimmed
        val body = trimmed.substring(1, trimmed.length - 1)
        val out = StringBuilder()
        var i = 0
        while (i < body.length) {
            val c = body[i]
            if (c == '\\' && i + 1 < body.length) {
                when (body[i + 1]) {
                    'n' -> { out.append('\n'); i += 2 }
                    't' -> { out.append('\t'); i += 2 }
                    '\\' -> { out.append('\\'); i += 2 }
                    '"' -> { out.append('"'); i += 2 }
                    else -> { out.append(c); i += 1 }
                }
            } else {
                out.append(c); i += 1
            }
        }
        return out.toString()
    }

    private fun readEntry(zip: ZipFile, name: String, budget: Long): ByteArray {
        val entry = zip.getEntry(name) ?: throw IllegalArgumentException("عنصر مفقود داخل APK: $name")
        return zip.getInputStream(entry).use { BoundedArchiveInput.readAll(it, budget) }
    }
}
