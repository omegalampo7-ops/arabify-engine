package com.omega.arabify

/**
 * A value dropped into an Arabic sentence needs an isolate, or the sentence's punctuation attaches to the
 * wrong side of it. On Android the platform call for this is
 * `BidiFormatter.getInstance().unicodeWrap(value, TextDirectionHeuristics.RTL)`; this is the same operation
 * expressed with the characters themselves (FSI..PDI, UAX #9), so it works in the JVM tests, in the asset
 * pipeline and on an engine that has no BidiFormatter at all.
 *
 * A value that is already right-to-left needs no isolate, which is what makes this the same call and not a
 * blanket wrapper.
 */
object ArabicBidiWrap {

    fun unicodeWrap(value: String): String =
        if (value.isEmpty() || isRightToLeftOnly(value)) value else "${ArabicIntegrityGate.FSI}$value${ArabicIntegrityGate.PDI}"

    /** True when the value carries no strong left-to-right character that would fight the sentence. */
    fun isRightToLeftOnly(value: String): Boolean = value.none { c ->
        (c in 'A'..'Z') || (c in 'a'..'z') || (c in '0'..'9') ||
            (c in '\u0660'..'\u0669') || (c in '\u06F0'..'\u06F9')
    }
}
