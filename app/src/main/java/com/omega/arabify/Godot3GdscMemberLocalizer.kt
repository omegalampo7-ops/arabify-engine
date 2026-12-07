package com.omega.arabify

import java.io.File
import java.util.zip.ZipFile

/**
 * Tolerant stage for Godot 3 games that keep their text in tokenized GDScript (.gdc):
 * translates prose string constants in text-folder scripts, pre-shapes the Arabic
 * (Godot 3 has no shaping) and merges Arabic glyphs into bundled TTF fonts that lack them.
 * Returns null when the member holds nothing it can translate, so the caller falls back
 * to the generic text rebuild. It never claims on-device rendering: that is unverified.
 */
internal object Godot3GdscMemberLocalizer {
    private val textFolder = Regex("(^|/)(localization|localisation|locale|locales|translations?|lang|languages|conversations?|dialogs?|dialogues?|story|stories|scenarios?|strings|text)(/|$)", RegexOption.IGNORE_CASE)
    private const val MAX_FILE = 16L * 1024 * 1024
    private const val MAX_FILES = 5000

    data class Stats(
        val gdcFound: Int, val gdcTranslated: Int, val strings: Int, val skipped: Int, val fontsMerged: Int, val fontNotes: List<String>,
        val godot3Scripts: Int = 0, val godot4Scripts: Int = 0, val godot4Refused: Int = 0,
    )

    suspend fun transform(
        inputApk: File,
        outputApk: File,
        fontBytes: ((SelectableFont) -> ByteArray)?,
        /** The catalogue licence text for a bundled font; without it a merge is refused rather than assumed. */
        fontLicenseText: ((SelectableFont) -> String?)? = null,
        spaceProbe: (File) -> Long = { it.usableSpace },
        tx: suspend (String) -> String,
    ): Pair<AssetLocalizationReport, Stats>? {
        val temp = File(outputApk.absoluteFile.parentFile, ".${outputApk.name}.gdsc-tmp").also { it.mkdirs() }
        try {
            ZipFile(inputApk).use { zip ->
                val entries = zip.entries().asSequence().filter { !it.isDirectory }.toList()
                val gdc = entries.filter { it.name.endsWith(".gdc", true) && it.size in 16..MAX_FILE }.take(MAX_FILES)
                if (gdc.isEmpty()) return null
                val replacements = HashMap<String, File>()
                var translatedFiles = 0
                var strings = 0
                var skipped = 0
                var n = 0
                var v3 = 0; var v4 = 0; var v4Refused = 0; var v3Translated = 0
                for (e in gdc) {
                    val bytes = zip.getInputStream(e).use { BoundedArchiveInput.readAll(it, MAX_FILE) }
                    val inText = textFolder.containsMatchIn(e.name)
                    val r = when {
                        GdscV13.isGdsc(bytes) -> {
                            v3++
                            if (!inText) continue
                            GdscLocalizer.localize(bytes, tx) { ArabicShaper.toVisual(it) }
                        }
                        // Godot 4 shapes Arabic itself: logical order, no pre-shaping.
                        GdscV101.isGdsc101(bytes) -> {
                            v4++
                            if (GdscV101.parse(bytes) !is GdscV101.Outcome.Ok) { v4Refused++; null } else GdscLocalizer.localizeV101(bytes, !inText, tx)
                        }
                        else -> null
                    } ?: continue
                    if (r.translated > 0 && GdscV13.isGdsc(bytes)) v3Translated++
                    skipped += r.skipped
                    if (r.translated == 0) continue
                    val f = File(temp, "g${n++}.gdc").also { it.writeBytes(r.bytes) }
                    replacements[e.name] = f
                    translatedFiles++
                    strings += r.translated
                }
                if (strings == 0) return null
                var fonts = 0
                val notes = ArrayList<String>()
                if (fontBytes != null && v3Translated > 0) {
                    for (e in entries.filter { it.name.endsWith(".ttf", true) && it.size in 1..MAX_FILE }) {
                        try {
                            val game = zip.getInputStream(e).use { BoundedArchiveInput.readAll(it, MAX_FILE) }
                            val profile = FontAnalyzer.analyze(game)
                            if (profile.hasArabicCore) continue
                            val role = FontSelector.inferRole(profile, e.name)
                            val choice = FontSelector.selectForMerge(profile, role) { f -> FontAnalyzer.analyze(fontBytes(f)) }
                            // A merge modifies both fonts, so both licences have to be in hand. The game font's may
                            // sit next to it inside the game; the catalogue font's comes from the catalogue.
                            val blocking = FontMergeLicence.blocking(
                                gameLicence = FontMergeLicence.sidecar(
                                    zip, e.name.substringBeforeLast('/', "") + "/", e.name.substringAfterLast('/'),
                                ),
                                gameFamily = profile.familyName,
                                sourceLicence = fontLicenseText?.invoke(choice.font),
                                sourceFamily = choice.font.family,
                                mergedFamily = profile.familyName,
                                authority = FontMergeLicence.Authority.OWNER_LOCAL_BUILD,
                            )
                            if (blocking != null) {
                                notes += "تم منع دمج ${choice.font.family} في ${profile.familyName} (${e.name}): ${blocking.detail}"
                            } else {
                                val merged = FontMerger.mergeArabicInto(game, fontBytes(choice.font))
                                replacements[e.name] = File(temp, "f${fonts++}.ttf").also { it.writeBytes(merged.fontBytes) }
                            }
                        } catch (ex: Exception) {
                            notes += "تعذر دمج الحروف العربية في ${e.name}: ${ex.message ?: "سبب غير معروف"}"
                        }
                    }
                    entries.filter { it.name.endsWith(".otf", true) }.forEach {
                        notes += "خط OTF لم يُعدَّل (غير مدعوم): ${it.name}"
                    }
                }
                UnityTmpStaticApkLocalizer.rebuildApk(
                    zip, inputApk, outputApk, replacements, spaceProbe = spaceProbe
                )
                val report = AssetLocalizationReport(
                    packageName = null,
                    filesDiscovered = gdc.size,
                    filesTranslated = translatedFiles,
                    stringsTranslated = strings,
                    stringsSkipped = skipped,
                    outputApk = outputApk,
                    fontFilesPatched = fonts,
                )
                return report to Stats(gdc.size, translatedFiles, strings, skipped, fonts, notes, v3, v4, v4Refused)
            }
        } finally {
            temp.deleteRecursively()
        }
    }
}
