package com.omega.arabify

/**
 * Mirroring is a layout decision, and the rule is what gets mirrored: the text the player reads, never
 * the text the game transfers. A file name, a path, a key, an identifier, a URL or a package name is
 * data; flipping it breaks a lookup that has nothing to do with the reader.
 *
 * This never reverses text. Reversing Arabic produces the classic broken output the integrity gate
 * rejects; what mirrors is the interface around the text.
 */
object ArabicMirroring {

    private val URL = Regex("^(https?|ftp)://", RegexOption.IGNORE_CASE)
    private val PACKAGE = Regex("^[a-z][a-z0-9_]*(\\.[a-z0-9_]+){2,}$")
    private val FILE = Regex("^[^\\s]+\\.(png|jpg|jpeg|json|txt|xml|html|css|js|kt|java|unity|asset|bundle|dll|so|apk|dat|pck)$", RegexOption.IGNORE_CASE)
    private val PATH = Regex("[/\\\\]")
    private val KEY = Regex("^[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+$")
    private val ONLY_TOKEN = Regex("^\\s*(\\{\\d+}|\\{[A-Za-z_][A-Za-z0-9_]*}|%[-#+ 0,(]*\\d*(\\.\\d+)?[a-zA-Z]|%%)\\s*$")

    /** True when the string is data the game looks up or transfers, so it must not be mirrored. */
    fun isDataLike(text: String): Boolean {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return false
        return URL.containsMatchIn(trimmed) ||
            PACKAGE.matches(trimmed) ||
            FILE.matches(trimmed) ||
            PATH.containsMatchIn(trimmed) ||
            KEY.matches(trimmed) ||
            ONLY_TOKEN.matches(trimmed)
    }

    /** The layout decision: mirror what the player reads, leave everything else where it is. */
    fun shouldMirrorLayout(text: String): Boolean = !isDataLike(text)
}
