package com.omega.arabify

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ArabicCaseLintTest {

    @Test
    fun flagsACaseTransformOnAnArabicLiteral() {
        val found = ArabicStyleLint.findCaseTransformsOnArabicLiterals("val x = \"مرحبا\".uppercase()")

        assertEquals(1, found.size)
        assertEquals("B6_case_transform_on_arabic", found.first().code)
    }

    @Test
    fun flagsTheJavaSpellingToo() {
        val found = ArabicStyleLint.findCaseTransformsOnArabicLiterals("label = \"تم\".toUpperCase()")

        assertEquals(1, found.size)
    }

    @Test
    fun leavesLatinLiteralsAndOtherCallsAlone() {
        assertTrue(ArabicStyleLint.findCaseTransformsOnArabicLiterals("val k = \"hello\".uppercase()").isEmpty())
        assertTrue(ArabicStyleLint.findCaseTransformsOnArabicLiterals("val v = \"مرحبا\".trim()").isEmpty())
    }

    @Test
    fun ourOwnSourcesHaveNoCaseTransformOnArabic() {
        val dir = File("src/main/java/com/omega/arabify")
        assertTrue("source directory not found: ${dir.absolutePath}", dir.isDirectory)

        val offenders = dir.listFiles { file -> file.extension == "kt" }.orEmpty().flatMap { file ->
            ArabicStyleLint.findCaseTransformsOnArabicLiterals(file.readText(Charsets.UTF_8))
                .map { "${file.name}: ${it.detail}" }
        }

        assertTrue("case transform on an Arabic literal: $offenders", offenders.isEmpty())
    }
}
