package com.omega.arabify

/**
 * Reads the translation files Ren'Py itself generates and writes Arabic back into them.
 *
 * The format is not invented here. `renpy.sh <project> translate <language>` produces, per script
 * file, a file under `game/tl/<language>/` that already contains every translation unit Ren'Py will
 * look for: `translate <language> <id>:` blocks for dialogue and `translate <language> strings:`
 * blocks with `old`/`new` pairs for interface text. The unit identifiers are Ren'Py's own hashes,
 * which is why this never computes them: a hand-made identifier would simply never be found at
 * runtime. The job here is to replace the text inside those literals and nothing else, so the file
 * that comes back is byte-identical apart from the translated strings.
 *
 * Only what a translator may safely change is changed: the literal after the speaker (or after
 * `new`). Comments, blank lines, block headers, ordering and the UTF-8 BOM stay exactly as Ren'Py
 * wrote them.
 */
internal object RenpyTranslation {
    enum class Kind { DIALOGUE, STRING }

    /**
     * One translatable literal: the text between the quotes, where it sits, and what surrounds it.
     * [prefix] and [suffix] are everything on the line before and after the literal, so a rewrite
     * cannot disturb a speaker name, indentation or a trailing comment.
     */
    data class Entry(
        val kind: Kind,
        val original: String,
        val startLine: Int,
        val prefix: String,
        val suffix: String,
    )

    /** One unit left untranslated, with the line it sits on so a translator can find it. */
    data class Skip(val original: String, val reason: String, val line: Int = 0)

    data class FillResult(val text: String, val entries: Int, val filled: Int, val skipped: List<Skip>)

    private val TRANSLATE_HEADER = Regex("""^\s*translate\s+[A-Za-z_][A-Za-z0-9_]*\s+(.+?):\s*$""")
    private val OLD_LINE = Regex("""^\s*old\s+(".*)$""")
    private val NEW_LINE = Regex("""^\s*new\s+(".*)$""")
    private val DIALOGUE_LINE = Regex("""^(\s*(?:[A-Za-z_][A-Za-z0-9_]*\s+)?)(".*)$""")

    /** Every translatable literal in one generated file, in file order. */
    fun parse(text: String): List<Entry> {
        val entries = ArrayList<Entry>()
        val lines = text.split("\n")
        var mode: Kind? = null
        var pendingOriginal: String? = null
        var dialogueTaken = false
        for ((index, line) in lines.withIndex()) {
            val header = TRANSLATE_HEADER.matchEntire(line)
            if (header != null) {
                val target = header.groupValues[1].trim()
                mode = if (target == "strings") Kind.STRING else Kind.DIALOGUE
                pendingOriginal = null
                dialogueTaken = false
                continue
            }
            val trimmed = line.trimStart()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) continue
            when (mode) {
                Kind.STRING -> {
                    val old = OLD_LINE.matchEntire(line)
                    if (old != null) {
                        pendingOriginal = literalAt(old.groupValues[1])?.let { unescape(it.value) }
                        continue
                    }
                    val new = NEW_LINE.matchEntire(line)
                    if (new != null) {
                        val literal = literalAt(new.groupValues[1]) ?: continue
                        entries += Entry(
                            Kind.STRING,
                            pendingOriginal ?: unescape(literal.value),
                            index,
                            line.substring(0, line.length - new.groupValues[1].length),
                            line.substring(line.length - new.groupValues[1].length + literal.rawLength),
                        )
                        pendingOriginal = null
                    }
                }
                Kind.DIALOGUE -> {
                    if (dialogueTaken) continue
                    val say = DIALOGUE_LINE.matchEntire(line) ?: continue
                    val literal = literalAt(say.groupValues[2]) ?: continue
                    entries += Entry(
                        Kind.DIALOGUE,
                        commentedOriginal(lines, index) ?: unescape(literal.value),
                        index,
                        line.substring(0, say.groupValues[1].length),
                        line.substring(say.groupValues[1].length + literal.rawLength),
                    )
                    dialogueTaken = true
                }
                null -> Unit
            }
        }
        return entries
    }

    /**
     * Ren'Py writes the source line above each unit as a comment, and that comment is the original
     * text even after the unit below it has been translated. Reading it means a file can be filled
     * again without the tool mistaking its own Arabic for the source.
     */
    private fun commentedOriginal(lines: List<String>, sayLine: Int): String? {
        var index = sayLine - 1
        while (index >= 0) {
            val line = lines[index]
            val trimmed = line.trimStart()
            if (trimmed.isEmpty()) {
                index--
                continue
            }
            if (!trimmed.startsWith("#")) return null
            val body = trimmed.removePrefix("#").trimStart()
            val quote = body.indexOf('"')
            if (quote < 0) return null
            val literal = literalAt(body.substring(quote)) ?: return null
            return unescape(literal.value)
        }
        return null
    }

    /**
     * Rewrites every literal [translate] returns text for, and leaves the rest untouched. A null
     * answer, or one that fails [validationFailure], keeps Ren'Py's own line and is reported.
     */
    fun fill(text: String, translate: (String) -> String?): FillResult {
        val entries = parse(text)
        if (entries.isEmpty()) return FillResult(text, 0, 0, emptyList())
        val lines = text.split("\n").toMutableList()
        var filled = 0
        val skipped = ArrayList<Skip>()
        for (entry in entries) {
            val answer = runCatching { translate(entry.original) }.getOrNull()
            val reason = when {
                answer == null -> "لم يصل نص بديل"
                else -> validationFailure(entry.original, answer)
            }
            if (reason != null) {
                skipped += Skip(entry.original, reason, entry.startLine + 1)
                continue
            }
            lines[entry.startLine] = entry.prefix + "\"" + escape(answer!!) + "\"" + entry.suffix
            filled++
        }
        return FillResult(lines.joinToString("\n"), entries.size, filled, skipped)
    }

    /** Why this answer may not be written, or null when it may. */
    fun validationFailure(original: String, translation: String): String? {
        if (translation.isBlank()) return "النص فارغ"
        if (!translation.any { it in '\u0600'..'\u06FF' }) return "لا يحتوي نصًا عربيًا"
        val originalTags = tags(original)
        val translatedTags = tags(translation)
        if (originalTags != translatedTags) {
            val missing = originalTags - translatedTags.toSet()
            return if (missing.isNotEmpty()) {
                "وسوم أو متغيرات ناقصة: ${missing.joinToString(" ")}"
            } else {
                "وسوم أو متغيرات زائدة"
            }
        }
        return null
    }

    /** Ren'Py text tags `{b}` and interpolations `[name]`, which the translation must keep. */
    fun tags(text: String): List<String> {
        val found = ArrayList<String>()
        Regex("""\{[^}]*}""").findAll(text).forEach { found += it.value }
        Regex("""\[[^]]*]""").findAll(text).forEach { found += it.value }
        return found.sorted()
    }

    private data class Literal(val value: String, val rawLength: Int)

    /** The quoted literal at the start of [text], honouring backslash escapes, or null. */
    private fun literalAt(text: String): Literal? {
        if (!text.startsWith("\"")) return null
        val value = StringBuilder()
        var index = 1
        while (index < text.length) {
            val c = text[index]
            if (c == '\\' && index + 1 < text.length) {
                value.append(c).append(text[index + 1])
                index += 2
                continue
            }
            if (c == '"') return Literal(value.toString(), index + 1)
            value.append(c)
            index++
        }
        return null
    }

    /** The literal's content, unescaped, as a translator should see it. */
    fun unescape(literal: String): String {
        val out = StringBuilder(literal.length)
        var index = 0
        while (index < literal.length) {
            val c = literal[index]
            if (c != '\\' || index + 1 >= literal.length) {
                out.append(c)
                index++
                continue
            }
            when (val next = literal[index + 1]) {
                'n' -> out.append('\n')
                't' -> out.append('\t')
                '"' -> out.append('"')
                '\\' -> out.append('\\')
                else -> out.append('\\').append(next)
            }
            index += 2
        }
        return out.toString()
    }

    /** Text back into a Ren'Py literal body. [unescape] is its exact inverse. */
    fun escape(value: String): String {
        val out = StringBuilder(value.length)
        for (c in value) {
            when (c) {
                '\\' -> out.append("\\\\")
                '"' -> out.append("\\\"")
                '\n' -> out.append("\\n")
                '\t' -> out.append("\\t")
                else -> out.append(c)
            }
        }
        return out.toString()
    }
}
