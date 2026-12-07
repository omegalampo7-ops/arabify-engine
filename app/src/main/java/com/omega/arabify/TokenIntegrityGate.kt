package com.omega.arabify

/**
 * A1 and A11 as one gate: the tokens a string carries are a contract with its source, and a translation that
 * changes any of them is rejected instead of repaired.
 *
 * Why one gate and not two. A lost `%s` and a renamed `<color=#F2E6BD>` fail the same way: the string renders, and
 * it renders wrong. The player sees a sentence with the number missing, or a line that lost its colour and its
 * close tag and took the rest of the screen with it. Neither failure can be repaired by guessing, because the
 * source is the only thing that says what the token should be. So both classes are extracted with the same
 * machinery, compared with the same rule (multiset equality per class, spelled identically), and rejected with the
 * same action: keep the source or the last approved translation, and write one line saying what was expected and
 * what was found.
 *
 * Eight classes, each compared against its own kind, because a `%s` turning into a `{0}` is not a translation of
 * anything:
 *
 * - **a input binding**: `[interact]`, `[attack]`. The engine swaps these for a button image; translating one
 *   leaves a literal `[تفاعل]` on a button.
 * - **b markup tag**: `<color=#F2E6BD>`, `</b>`, `<size=40>`. Never translated, never moved inside its own
 *   payload, balanced and nested.
 * - **c printf**: `%s`, `%d`, `%1$s`, `%.2f`, and the literal `%%`. Numbered and named tokens may reorder, because
 *   Arabic swaps verb and object; un-numbered ones may not, because their order *is* their meaning.
 * - **d brace or ICU group**: `{0}`, `{player}`, `{count, plural, ...}`.
 * - **e dollar or handlebars**: `${name}`, `$count`, `{{name}}`.
 * - **f html entity**: `&amp;`, `&#39;`, `&nbsp;`.
 * - **g escape**: `\n`, `\t`, `\\`, `\'`.
 * - **h real newline**: a literal line break in the source has to still be one in the target, and an escape is not
 *   a substitute for it.
 *
 * What this gate does not catch, said here so the report does not overstate it: ICU groups are compared by their
 * innermost brace groups, so a mangled `plural` keyword inside a group is invisible to it; Ren'Py's `[name]`
 * interpolation and RPG Maker's `\V[1]` codes are not classes yet (Ren'Py's bracket syntax is the same shape as a
 * binding, so the class list has to be split per engine path before that lane is gated).
 *
 * Isolate wrapping happens only after the check passes, never around tags or escapes, and only on the engine paths
 * that need it. [WrapMode] records the decision per string, so a run that wrote a string without isolates says so
 * instead of leaving it to be discovered on a screen.
 */
internal object TokenIntegrityGate {

    enum class TokenClass(val id: String, val label: String) {
        BINDING("a", "input binding"),
        TAG("b", "markup tag"),
        PRINTF("c", "printf"),
        BRACE("d", "brace or ICU group"),
        DOLLAR("e", "dollar or handlebars"),
        ENTITY("f", "html entity"),
        ESCAPE("g", "escape"),
        NEWLINE("h", "newline"),
    }

    /**
     * Whether this string was written with isolates, and why not when it was not. The mode is per engine path:
     * an engine that does its own bidi (Ren'Py, Godot) must not receive isolates, and a path that pre-shapes text
     * for an engine with no bidi at all renders an isolate as a box.
     */
    enum class WrapMode(val id: String, val wraps: Boolean) {
        ISOLATED("isolated", true),
        SKIP_PRESHAPING("skip:preshaping", false),
        SKIP_ENGINE_NATIVE("skip:engine_native", false),
        SKIP_NO_BIDI("skip:no_bidi", false),
    }

    /**
     * What a bracket means on this engine path. A button binding and engine markup look identical in a string and
     * behave in opposite ways: the binding must stay English and be isolated so it cannot drag punctuation, while
     * markup must never be isolated, because an isolate around a tag renders as boxes or eats the tag. So the path
     * declares which one it is, and a path that declares nothing gets [PLAIN_TEXT] and says so in its report.
     */
    enum class BracketSyntax(val id: String) {
        /** `[interact]`, `[attack]`: stays English, is a value, gets isolated. */
        BINDING("binding"),

        /** Mindustry's `[accent]`: markup. Never translated, never isolated, and an isolate around it is a failure. */
        ENGINE_MARKUP("engine_markup"),

        /** Brackets are ordinary text on this path: no token, no rule, and no guess. */
        PLAIN_TEXT("plain_text"),
    }

    data class Token(val cls: TokenClass, val text: String, val start: Int, val numbered: Boolean = false)

    data class Failure(val cls: TokenClass, val code: String, val expected: List<String>, val found: List<String>)

    data class Result(val ok: Boolean, val failures: List<Failure>, val text: String, val wrapMode: WrapMode) {
        val firstCode: String? get() = failures.firstOrNull()?.code
    }

    /** Wrappable classes: everything except tags (b), escapes (g) and real newlines (h). */
    private val wrappable = setOf(
        TokenClass.BINDING, TokenClass.PRINTF, TokenClass.BRACE, TokenClass.DOLLAR, TokenClass.ENTITY,
    )

    private val arabicRange = '\u0600'..'\u06FF'
    private val indicDigits = listOf('\u0660'..'\u0669', '\u06F0'..'\u06F9')
    private val bidiControls = listOf('\u2066'..'\u2069', '\u202A'..'\u202E')

    /**
     * One pass, ordered alternation. Order matters: escapes before tags so `\n` is never read as text, entities
     * before tags, handlebars before plain braces, and `%%` before the printf body.
     */
    private val tokenPattern = Regex(
        "(?<esc>\\\\[ntr\\\\'\"0]|\\\\u[0-9A-Fa-f]{4})" +
            "|(?<ent>&(?:#\\d{1,7}|#[xX][0-9A-Fa-f]{1,6}|[A-Za-z][A-Za-z0-9]{1,31});)" +
            "|(?<tag></?[A-Za-z][A-Za-z0-9-]*(?:(?:\\s|=)[^<>\\n]{0,48})?/?>)" +
            "|(?<bind>\\[[A-Za-z][A-Za-z0-9_]{0,30}\\])" +
            "|(?<printf>%%|%(?:[0-9\u0660-\u0669\u06F0-\u06F9]+\\\$)?[-+ 0#]*[0-9\u0660-\u0669\u06F0-\u06F9]*(?:\\.[0-9]+)?[sdfxXeEgGcob])" +
            "|(?<dollar>\\{\\{[^{}]{0,40}\\}\\}|\\\$\\{[A-Za-z_][A-Za-z0-9_.]{0,40}\\}|\\\$[A-Za-z_][A-Za-z0-9_]{0,30})" +
            "|(?<brace>\\{[^{}]{0,80}\\})" +
            "|(?<nl>\\n)",
    )

    private val numberedPrintf = Regex("%[0-9\u0660-\u0669\u06F0-\u06F9]+\\\$")
    private val voidTags = setOf("br", "img", "hr", "wbr", "input", "meta", "link")

    fun extract(text: String, brackets: BracketSyntax = BracketSyntax.BINDING): List<Token> =
        tokenPattern.findAll(text).mapNotNull { match ->
        val cls = when {
            match.groups["esc"] != null -> TokenClass.ESCAPE
            match.groups["ent"] != null -> TokenClass.ENTITY
            match.groups["tag"] != null -> TokenClass.TAG
            match.groups["bind"] != null -> when (brackets) {
                BracketSyntax.BINDING -> TokenClass.BINDING
                BracketSyntax.ENGINE_MARKUP -> TokenClass.TAG
                BracketSyntax.PLAIN_TEXT -> return@mapNotNull null
            }
            match.groups["printf"] != null -> TokenClass.PRINTF
            match.groups["dollar"] != null -> TokenClass.DOLLAR
            match.groups["brace"] != null -> TokenClass.BRACE
            else -> TokenClass.NEWLINE
        }
            Token(cls, match.value, match.range.first, cls == TokenClass.PRINTF && numberedPrintf.containsMatchIn(match.value))
        }.toList()

    /** Isolates and embeddings are added by us, so they are not part of what the source and the target have to agree on. */
    fun stripControls(text: String): String = text.filterNot { char -> bidiControls.any { char in it } }

    /** A1 + A11: multiset equality per class, spelling identical, plus the rules that only apply inside a class. */
    fun check(source: String, translated: String, brackets: BracketSyntax = BracketSyntax.BINDING): List<Failure> {
        val sourceTokens = extract(stripControls(source), brackets)
        val targetTokens = extract(stripControls(translated), brackets)
        val failures = ArrayList<Failure>()

        for (cls in TokenClass.entries) {
            val expected = sourceTokens.filter { it.cls == cls }.map { it.text }
            val found = targetTokens.filter { it.cls == cls }.map { it.text }
            if (expected.sorted() == found.sorted()) continue
            val missing = expected.toMutableList().apply { found.forEach { remove(it) } }
            val extra = found.toMutableList().apply { expected.forEach { remove(it) } }
            val code = when {
                missing.isNotEmpty() && extra.isEmpty() -> "${cls.id}_missing"
                extra.isNotEmpty() && missing.isEmpty() -> "${cls.id}_extra"
                else -> "${cls.id}_mismatch"
            }
            failures += Failure(cls, code, expected, found)
        }

        // Un-numbered printf keeps its conversion order. Numbered and named ones may reorder; that is the point of
        // numbering them.
        val sourceOrder = sourceTokens.filter { it.cls == TokenClass.PRINTF && !it.numbered && it.text != "%%" }.map { it.text }
        val targetOrder = targetTokens.filter { it.cls == TokenClass.PRINTF && !it.numbered && it.text != "%%" }.map { it.text }
        if (sourceOrder.size > 1 && sourceOrder != targetOrder) {
            failures += Failure(TokenClass.PRINTF, "c_printf_order", sourceOrder, targetOrder)
        }

        // Tag order is part of the contract too: a swapped open and close tag formats the wrong half of the line.
        val sourceTagOrder = sourceTokens.filter { it.cls == TokenClass.TAG }.map { it.text }
        val targetTagOrder = targetTokens.filter { it.cls == TokenClass.TAG }.map { it.text }
        if (sourceTagOrder.size == targetTagOrder.size && sourceTagOrder != targetTagOrder &&
            sourceTagOrder.sorted() == targetTagOrder.sorted()
        ) {
            failures += Failure(TokenClass.TAG, "b_tag_order", sourceTagOrder, targetTagOrder)
        }

        val tags = targetTokens.filter { it.cls == TokenClass.TAG }
        failures += tagRuleFailures(tags)

        // An isolate that lands around markup is a failure, not something to write and hope for. When the path
        // declares brackets as markup, a bracket token wrapped in FSI..PDI is the exact mistake a wrapping rule
        // makes on the wrong engine, and it reaches the player as boxes or as a tag that stopped working.
        if (brackets == BracketSyntax.ENGINE_MARKUP) {
            // Read the raw text here: stripping the isolates first would erase the very thing this rule looks for.
            val isolated = extract(translated, brackets).filter { token ->
                token.text.startsWith("[") && token.start > 0 &&
                    translated[token.start - 1] in listOf('\u2066', '\u2067', '\u2068') &&
                    token.start + token.text.length < translated.length &&
                    translated[token.start + token.text.length] == ArabicIntegrityGate.PDI
            }
            if (isolated.isNotEmpty()) {
                failures += Failure(TokenClass.TAG, "b_markup_isolated", emptyList(), isolated.map { it.text })
            }
        }

        for (token in targetTokens) {
            if (indicDigits.any { range -> token.text.any { it in range } }) {
                failures += Failure(token.cls, "x_indic_digit_in_token", emptyList(), listOf(token.text))
            }
        }
        for (token in sourceTokens) {
            if (indicDigits.any { range -> token.text.any { it in range } }) {
                failures += Failure(token.cls, "x_indic_digit_in_source", listOf(token.text), emptyList())
            }
        }
        return failures
    }

    /** The tag rules that multiset equality cannot see: a space moved inside a tag, Arabic inside one, bad nesting. */
    private fun tagRuleFailures(tags: List<Token>): List<Failure> {
        val failures = ArrayList<Failure>()
        val spaced = tags.filter { token ->
            val body = token.text.removePrefix("<").removeSuffix(">")
            body.startsWith(" ") || body.endsWith(" ") || body.contains(" =") || body.contains("= ")
        }
        if (spaced.isNotEmpty()) {
            failures += Failure(TokenClass.TAG, "b_tag_space", emptyList(), spaced.map { it.text })
        }
        val arabic = tags.filter { token -> token.text.any { it in arabicRange } }
        if (arabic.isNotEmpty()) {
            failures += Failure(TokenClass.TAG, "b_tag_arabic", emptyList(), arabic.map { it.text })
        }
        val open = ArrayList<String>()
        val broken = ArrayList<String>()
        for (token in tags) {
            val body = token.text.removePrefix("<").removeSuffix(">")
            if (body.endsWith("/")) continue
            // A bracketed markup token is self-contained: it opens and closes itself, so it never enters the stack.
            if (token.text.startsWith("[")) continue
            if (body.startsWith("/")) {
                val name = tagName(body.removePrefix("/"))
                if (open.isEmpty() || open.last() != name) broken += token.text else open.removeAt(open.size - 1)
            } else {
                val name = tagName(body)
                if (name !in voidTags) open += name
            }
        }
        if (broken.isNotEmpty() || open.isNotEmpty()) {
            failures += Failure(TokenClass.TAG, "b_tag_nesting", open.map { "<$it>" }, broken)
        }
        return failures
    }

    private fun tagName(body: String): String = body.takeWhile { !it.isWhitespace() && it != '=' && it != '/' }.lowercase()

    /**
     * Isolate wrapping, after the check has passed. Only the wrappable classes, only inside Arabic, and never
     * around a token that already carries its own isolates.
     */
    fun wrap(text: String, mode: WrapMode, brackets: BracketSyntax = BracketSyntax.BINDING): String {
        if (!mode.wraps || text.isEmpty()) return text
        if (text.none { it in arabicRange }) return text
        val tokens = extract(text, brackets).filter { it.cls in wrappable }
        if (tokens.isEmpty()) return text
        val out = StringBuilder(text.length + tokens.size * 2)
        var cursor = 0
        for (token in tokens) {
            if (token.start < cursor) continue
            out.append(text, cursor, token.start)
            val before = if (token.start > 0) text[token.start - 1] else null
            val after = if (token.start + token.text.length < text.length) text[token.start + token.text.length] else null
            val alreadyWrapped = before != null && after != null &&
                before in listOf('\u2066', '\u2067', '\u2068') && after == ArabicIntegrityGate.PDI
            if (alreadyWrapped) {
                out.append(token.text)
            } else {
                out.append(ArabicIntegrityGate.FSI).append(token.text).append(ArabicIntegrityGate.PDI)
            }
            cursor = token.start + token.text.length
        }
        out.append(text, cursor, text.length)
        return out.toString()
    }

    /** Check first, wrap second. A failing string is returned unchanged so the caller keeps the source. */
    fun checkAndWrap(
        source: String,
        translated: String,
        mode: WrapMode = WrapMode.ISOLATED,
        brackets: BracketSyntax = BracketSyntax.BINDING,
    ): Result {
        val failures = check(source, translated, brackets)
        if (failures.isNotEmpty()) return Result(false, failures, translated, mode)
        return Result(true, emptyList(), wrap(translated, mode, brackets), mode)
    }

    /**
     * The bracket meaning each engine path declares. Null means the path has not declared one, and the caller has to
     * record that rather than assume; [checkAndWrap] then treats brackets as plain text.
     */
    fun bracketSyntaxFor(engine: GameEngine): BracketSyntax? =
        if (engine == GameEngine.UNKNOWN) null else bracketSyntaxFor(engine.name)

    /**
     * The declared bracket meaning per engine, from `engine-brackets.properties`. One file, read here, so a game's
     * bracket meaning is configuration and not a branch in code: Mindustry's colour markup was judged by the binding
     * rule until it declared itself, and that rejected good Arabic while looking like a translation defect.
     */
    internal val bracketDeclarations: Map<String, BracketSyntax> by lazy { loadBracketDeclarations() }

    private fun loadBracketDeclarations(): Map<String, BracketSyntax> {
        val stream = TokenIntegrityGate::class.java.classLoader
            ?.getResourceAsStream("engine-brackets.properties") ?: return emptyMap()
        val declared = linkedMapOf<String, BracketSyntax>()
        stream.bufferedReader(Charsets.UTF_8).useLines { lines ->
            lines.forEach { raw ->
                val line = raw.substringBefore('#').trim()
                if (line.isEmpty() || '=' !in line) return@forEach
                val engine = line.substringBefore('=').trim().lowercase()
                val syntax = BracketSyntax.entries.firstOrNull { it.id.equals(line.substringAfter('=').trim(), true) }
                    ?: return@forEach
                declared[engine] = syntax
            }
        }
        return declared
    }

    fun bracketSyntaxFor(engineName: String): BracketSyntax? {
        val name = engineName.trim().lowercase()
        if (name.isEmpty()) return null
        bracketDeclarations[name]?.let { return it }
        // Names carry versions and vendor prefixes ("Mindustry 1115", "libGDX 1.12"), so a declared key that the name
        // contains still counts as a declaration.
        return bracketDeclarations.entries.firstOrNull { name.contains(it.key) }?.value
    }

    /** The wrapping a lane writes in, from the engine that will draw the string. */
    fun modeFor(engine: GameEngine): WrapMode = when (engine) {
        GameEngine.ANDROID -> WrapMode.ISOLATED
        GameEngine.GODOT, GameEngine.UNREAL, GameEngine.HTML5 -> WrapMode.SKIP_ENGINE_NATIVE
        GameEngine.UNITY -> WrapMode.SKIP_PRESHAPING
        GameEngine.UNKNOWN -> WrapMode.SKIP_NO_BIDI
    }

    /** The same decision for engines named outside [GameEngine], such as the ones the engine radar reported. */
    fun modeFor(engineName: String): WrapMode {
        val name = engineName.trim().lowercase()
        return when {
            name.contains("renpy") || name.contains("godot") -> WrapMode.SKIP_ENGINE_NATIVE
            name.contains("unity") || name.contains("libgdx") || name.contains("monogame") ||
                name.contains("cocos") || name.contains("spritefont") -> WrapMode.SKIP_PRESHAPING
            name.contains("android") || name.contains("java") -> WrapMode.ISOLATED
            else -> WrapMode.SKIP_NO_BIDI
        }
    }

    /**
     * One report line: the key, the class, and what was expected against what was found. Bounded, because a
     * rejected string can carry a long payload and the report has to stay readable.
     */
    fun describe(key: String?, failure: Failure): String {
        val expected = failure.expected.joinToString(" ").take(60).ifEmpty { "-" }
        val found = failure.found.joinToString(" ").take(60).ifEmpty { "-" }
        return "token|key=${key ?: "-"}|class=${failure.cls.id} ${failure.cls.label}|code=${failure.code}" +
            "|expected=$expected|found=$found"
    }
}
