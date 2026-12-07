package com.omega.arabify

/**
 * Translates English prose string constants inside Godot 3 GDSC v13 scripts.
 * Rules are structural: a constant is touched only when every token use is a value
 * (never a dictionary key followed by a colon), and the text itself is multi-word
 * English prose that is not a path, identifier or already-Arabic. Godot 3 has no text
 * shaping, so the result goes through [shape] (visual-order presentation forms).
 */
internal object GdscLocalizer {
    data class Result(val bytes: ByteArray, val translated: Int, val skipped: Int)

    private fun looksLikeProse(text: String): Boolean {
        val t = text.trim()
        if (t.length < 4 || !t.any { it.isWhitespace() }) return false
        if (t.contains("res://") || t.contains("user://") || t.contains("://")) return false
        if (t.matches(Regex("[A-Za-z0-9_./:#-]+"))) return false
        return SourceLanguageGuard.isSafeToTranslate(t)
    }

    data class Rules(val literalId: Int, val colonId: Int, val badPrev: Set<Int>, val badNext: Set<Int>)

    val V13 = Rules(GdscV13.TK_CONSTANT, GdscV13.TK_COLON, setOf(6, 7, 8, GdscV13.TK_BRACKET_OPEN), setOf(7, 8, GdscV13.TK_BRACKET_CLOSE))
    val V101 = Rules(GdscV101.TK_LITERAL, GdscV101.TK_COLON, setOf(8, 9, 73), setOf(8, 9, 74))

    /** Outside text folders only sentences count: ALL CAPS names and short labels are usually lookup keys. */
    private fun looksLikeSentence(text: String): Boolean {
        val t = text.trim()
        if (t.none { it.isLowerCase() }) return false
        val words = t.split(Regex("\\s+")).size
        return words >= 4 || t.endsWith(".") || t.endsWith("!") || t.endsWith("?")
    }

    private val markerPattern = Regex("%[-+ 0#]*[0-9]*(?:\\.[0-9]+)?[sdifxXcoeEgG%]|\\{[^{}]*\\}|\\[/?[A-Za-z][^\\[\\]]*\\]|\\\\[nt]")

    /** Format specifiers and markup must survive translation unchanged (as a multiset). */
    internal fun sameMarkers(a: String, b: String): Boolean =
        markerPattern.findAll(a).map { it.value }.sorted().toList() == markerPattern.findAll(b).map { it.value }.sorted().toList()

    data class Constants(val constants: List<GdscV13.Constant>, val translated: Int, val skipped: Int)

    /** Shared rule set: tokens say which constants are only ever used as values, never as dictionary keys. */
    suspend fun localizeConstants(
        constants: List<GdscV13.Constant>,
        tokens: List<GdscV13.Token>,
        rules: Rules,
        strict: Boolean,
        translate: suspend (String) -> String,
        shape: (String) -> String,
    ): Constants {
        val keyUse = HashSet<Int>()
        val valueUse = HashSet<Int>()
        for (i in tokens.indices) {
            val t = tokens[i]
            if (t.id != rules.literalId) continue
            val prev = tokens.getOrNull(i - 1)?.id
            val next = tokens.getOrNull(i + 1)?.id
            // A string compared, indexed or used as a dictionary key is program logic, not display text.
            if (next == rules.colonId || next in rules.badNext || prev in rules.badPrev) keyUse += t.payload else valueUse += t.payload
        }
        var translated = 0
        var skipped = 0
        val out = ArrayList<GdscV13.Constant>(constants.size)
        for ((index, c) in constants.withIndex()) {
            if (c is GdscV13.Constant.Text && index in valueUse && index !in keyUse && looksLikeProse(c.value) && (!strict || looksLikeSentence(c.value))) {
                val result = try {
                    translate(c.value)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    ""
                }
                if (result.isBlank() || SourceLanguageGuard.classify(result) == SourceLanguageGuard.Verdict.ENGLISH ||
                    !sameMarkers(c.value, result)) {
                    skipped++
                    out += c
                } else {
                    translated++
                    out += GdscV13.Constant.Text(shape(result))
                }
            } else {
                if (c is GdscV13.Constant.Text) skipped++
                out += c
            }
        }
        return Constants(out, translated, skipped)
    }

    /** Godot 4.5 (GDSC 101). Godot 4 shapes Arabic itself, so the text stays in logical order. Null when refused. */
    suspend fun localizeV101(input: ByteArray, strict: Boolean, translate: suspend (String) -> String): Result? {
        val outcome = GdscV101.parse(input) as? GdscV101.Outcome.Ok ?: return null
        val s = outcome.script
        val r = localizeConstants(s.constants, s.tokens, V101, strict, translate) { it }
        if (r.translated == 0) return Result(input, 0, r.skipped)
        return Result(GdscV101.serializeFile(s, r.constants), r.translated, r.skipped)
    }

    suspend fun localize(
        input: ByteArray,
        translate: suspend (String) -> String,
        shape: (String) -> String,
    ): Result? {
        val script = GdscV13.parse(input) ?: return null
        val r = localizeConstants(script.constants, script.tokens, V13, false, translate, shape)
        val translated = r.translated
        val skipped = r.skipped
        val out = r.constants
        if (translated == 0) return Result(input, 0, skipped)
        return Result(GdscV13.serialize(script, out), translated, skipped)
    }
}
