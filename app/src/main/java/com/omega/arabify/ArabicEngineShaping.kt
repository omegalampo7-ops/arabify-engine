package com.omega.arabify

/**
 * Whether an engine shapes Arabic on its own, which decides whether the text we hand it is logical or pre-shaped.
 *
 * The rule this encodes, from the engine radar: never assume any engine shapes Arabic by default. Assuming it does
 * and being wrong leaves disconnected letters on screen; assuming it does not and being wrong shapes twice, which
 * [ArabicShapingPolicy] already rejects. Of the two, the first is the one that ships.
 *
 * Nothing in this table is measured by a test in this repo. Each entry is what the engine's own documentation says,
 * [Evidence.UNVERIFIED] marks the ones the repo has no build or log behind, and an engine that is not in the table
 * at all answers [Shaping.NONE] with [Capability.assumed] true, because that is the answer that fails safely.
 */
internal object ArabicEngineShaping {

    enum class Shaping {
        /** The engine's text stack shapes Arabic itself. Logical text is correct, presentation forms are a bug. */
        BUILT_IN,

        /** The engine shapes only with a separate package or plugin, so its presence has to be established. */
        PLUGIN_REQUIRED,

        /** The engine does not shape Arabic. Only pre-shaped text renders joined, and only for this engine. */
        NONE,
    }

    enum class Evidence { DOCUMENTED, UNVERIFIED }

    data class Capability(
        val shaping: Shaping,
        val note: String,
        val evidence: Evidence = Evidence.DOCUMENTED,
        /** True when nothing established this and the answer is the safe default. */
        val assumed: Boolean = false,
    ) {
        val shapesArabic: Boolean get() = shaping == Shaping.BUILT_IN
    }

    fun capability(engine: GameEngine): Capability = when (engine) {
        GameEngine.ANDROID -> Capability(Shaping.BUILT_IN, "Android's text stack shapes Arabic in every TextView")
        GameEngine.GODOT -> Capability(Shaping.BUILT_IN, "Godot's TextServer shapes text through ICU and HarfBuzz")
        GameEngine.UNREAL -> Capability(Shaping.BUILT_IN, "Slate shapes text through HarfBuzz")
        GameEngine.HTML5 -> Capability(
            Shaping.BUILT_IN,
            "the browser's text layout shapes Arabic; a canvas that draws glyphs itself is not visible from here",
            Evidence.UNVERIFIED,
        )
        GameEngine.UNITY -> Capability(
            Shaping.PLUGIN_REQUIRED,
            "Unity's own text components do not shape Arabic; TextMeshPro needs an Arabic support plugin",
        )
        GameEngine.UNKNOWN -> Capability(
            Shaping.NONE,
            "engine not identified; assuming it shapes Arabic is the failure that ships disconnected letters",
            assumed = true,
        )
    }

    /** For engines named outside [GameEngine], such as the ones the radar reported. */
    fun capability(engineName: String): Capability {
        val name = engineName.trim().lowercase()
        return when {
            name.contains("monogame") || name.contains("spritefont") -> Capability(
                Shaping.NONE,
                "MonoGame's SpriteFont has no shaping: it draws the codepoints it is given",
            )
            name.contains("fontstashsharp") -> Capability(
                Shaping.PLUGIN_REQUIRED,
                "FontStashSharp shapes only with its separate HarfBuzz package",
            )
            name.contains("cocos") -> Capability(
                Shaping.NONE,
                "Cocos does not shape Arabic, and its wrapper breaks words at the wrap point",
            )
            name.contains("renpy") -> Capability(
                Shaping.BUILT_IN,
                "Ren'Py's text layout is believed to shape through HarfBuzz; no build here establishes it",
                Evidence.UNVERIFIED,
            )
            name.contains("unity") -> capability(GameEngine.UNITY)
            name.contains("unreal") -> capability(GameEngine.UNREAL)
            name.contains("godot") -> capability(GameEngine.GODOT)
            name.contains("android") -> capability(GameEngine.ANDROID)
            name.contains("html") || name.contains("web") -> capability(GameEngine.HTML5)
            else -> Capability(
                Shaping.NONE,
                "unknown engine '$engineName'; assuming it shapes Arabic is the failure that ships disconnected letters",
                assumed = true,
            )
        }
    }
}
