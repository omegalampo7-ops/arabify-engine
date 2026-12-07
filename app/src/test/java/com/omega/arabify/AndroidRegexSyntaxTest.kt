package com.omega.arabify

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Android's regex engine is ICU, and ICU rejects a bare closing brace where the JVM's engine accepts it. That
 * difference is invisible to every JVM test: `Regex("\\{[^{}]*}")` runs fine here and throws
 * "Syntax error in regexp pattern near index 9" on the device, which is what cost 3,342 strings on the Mindustry
 * run. This test checks the shape of the pattern strings themselves, because the behaviour cannot be checked
 * without an Android runtime.
 */
class AndroidRegexSyntaxTest {

    /** True when the pattern has a `}` outside a character class that is not escaped, a property close, or a quantifier. */
    private fun hasBareClosingBrace(pattern: String): Boolean {
        var inClass = false
        var escaped = false
        for (i in pattern.indices) {
            val c = pattern[i]
            if (escaped) { escaped = false; continue }
            when {
                c == '\\' -> { escaped = true; continue }
                c == '[' -> { inClass = true; continue }
                c == ']' -> { inClass = false; continue }
                c != '}' -> continue
                inClass -> continue
            }
            val open = pattern.lastIndexOf('{', i)
            if (open > 0) {
                if ((pattern[open - 1] == 'p' || pattern[open - 1] == 'P') &&
                    open >= 2 && pattern[open - 2] == '\\'
                ) continue
                if (pattern.substring(open + 1, i).matches(Regex("[0-9]+(,[0-9]*)?"))) continue
            }
            return true
        }
        return false
    }

    /** A Kotlin string literal's runtime value: `\\` becomes `\`, so the escaping can be judged as the engine sees it. */
    private fun unescape(literal: String): String = literal.replace("\\\\", "\\").replace("\\\"", "\"")

    @Test
    fun theCheckerFlagsThePatternThatBrokeTheRun() {
        assertTrue("an unescaped closing brace must be flagged", hasBareClosingBrace("\\{[^{}]*}"))
        assertTrue("an unescaped closing brace must be flagged", hasBareClosingBrace("\\{\\d+}"))
    }

    @Test
    fun theCheckerAcceptsTheEscapedAndLegitimateForms() {
        assertEquals(false, hasBareClosingBrace("\\{[^{}]*\\}"))
        assertEquals(false, hasBareClosingBrace("\\p{L}+"))
        assertEquals(false, hasBareClosingBrace("a{2,4}"))
        assertEquals(false, hasBareClosingBrace("[^\\p{L}]+"))
    }

    @Test
    fun noMainSourcePatternHasABareClosingBrace() {
        val dir = File("src/main/java/com/omega/arabify")
        assertTrue("source directory missing: ${dir.absolutePath}", dir.isDirectory)
        val literal = Regex("""Regex\(\s*"((?:[^"\\]|\\.)*)"""")
        val offenders = mutableListOf<String>()
        dir.listFiles { f -> f.name.endsWith(".kt") }?.sortedBy { it.name }?.forEach { file ->
            file.readLines().forEachIndexed { index, line ->
                literal.findAll(line).forEach { match ->
                    val pattern = match.groupValues[1]
                    // A template builds its pattern at runtime; its literal form says nothing useful.
                    if (pattern.contains("$")) return@forEach
                    if (hasBareClosingBrace(unescape(pattern))) {
                        offenders += "${file.name}:${index + 1} ${match.groupValues[1]}"
                    }
                }
            }
        }
        assertTrue("patterns Android's engine rejects:\n" + offenders.joinToString("\n"), offenders.isEmpty())
    }
}
