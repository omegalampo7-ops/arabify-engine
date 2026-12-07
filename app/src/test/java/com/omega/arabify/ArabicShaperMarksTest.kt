package com.omega.arabify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ArabicShaperMarksTest {

    private fun log(line: String) {
        println(line)
        File("build/licence-lines.txt").appendText("$line\n", Charsets.UTF_8)
    }

    @Test
    fun aMarkOutsideTheHarakatBlockStaysWithItsLetter() {
        // U+08F0 (Arabic Extended-A) was not a mark before this change: it broke joining and was reordered
        // away from its base letter.
        val shaped = ArabicShaper.toVisual("ب\u08F0")

        log("MARKS-LINE extended_a=${shaped.map { it.code.toString(16) }}")
        assertEquals(2, shaped.length)
        assertTrue("the base letter was not shaped: $shaped", shaped[0].code in 0xFE8F..0xFE92 || shaped[0].code in 0xFE70..0xFEFF)
        assertEquals('\u08F0', shaped[1])
    }

    @Test
    fun aQuranicSignIsAMarkAndDoesNotBreakJoining() {
        // U+0610 between two joining letters: before the fix it broke the join, so both letters took
        // isolated forms. With it, the letter before stays connected to the one after.
        val withSign = ArabicShaper.toVisual("ب\u0610ب")
        val plain = ArabicShaper.toVisual("بب")

        log("MARKS-LINE quranic_sign=${withSign.map { it.code.toString(16) }} plain=${plain.map { it.code.toString(16) }}")
        // Visual order is reversed, so the letters come out [second, first] and the mark sits after the
        // letter it belongs to: the sign follows its base, it is not left between the two.
        assertEquals(3, withSign.length)
        assertEquals(plain[0].code, withSign[0].code)
        assertEquals(plain[1].code, withSign[1].code)
        assertEquals('\u0610', withSign[2])
    }

    @Test
    fun zwjKeepsTheJoinAndZwnjBreaksIt() {
        val joined = ArabicShaper.toVisual("ب\u200Dب")
        val broken = ArabicShaper.toVisual("ب\u200Cب")

        log("MARKS-LINE zwj=${joined.map { it.code.toString(16) }} zwnj=${broken.map { it.code.toString(16) }}")
        // ZWJ: the first letter takes a form that connects forward, so it is not the isolated one.
        assertTrue("ZWJ broke the join: ${joined.map { it.code.toString(16) }}", joined[0].code != 0xFE8F)
        // ZWNJ: both letters are isolated.
        assertEquals(0xFE8F.toChar(), broken[0])
    }

    @Test
    fun ordinaryHarakatStillBehaveAsBefore() {
        val shaped = ArabicShaper.toVisual("ب\u064Eب")

        assertEquals(3, shaped.length)
        assertEquals('\u064E', shaped[2])
    }

    @Test
    fun aSupplementaryCharacterSurvivesTheReversal() {
        // The reorder path used to reverse UTF-16 code units, which split every supplementary-plane
        // character in half. An emoji came out as two unpaired surrogates.
        val emoji = String(Character.toChars(0x1F600))
        val shaped = ArabicShaper.toVisual("مرحبا $emoji")

        log("MARKS-LINE emoji=${shaped.map { it.code.toString(16) }}")
        assertTrue("the emoji was split by the reversal: ${shaped.map { it.code.toString(16) }}", shaped.contains(emoji))
        var i = 0
        var lone = 0
        while (i < shaped.length) {
            if (shaped[i].isHighSurrogate() && i + 1 < shaped.length && shaped[i + 1].isLowSurrogate()) i += 2
            else {
                if (shaped[i].isSurrogate()) lone++
                i++
            }
        }
        assertEquals("the output carries $lone unpaired surrogate(s)", 0, lone)
    }

    @Test
    fun anExtendedCMarkIsAMarkAndStaysWithItsLetter() {
        // U+10EF4 is one of the Arabic Extended-C marks HarfBuzz added after a regression test.
        val mark = String(Character.toChars(0x10EF4))
        val shaped = ArabicShaper.toVisual("ب$mark")

        log("MARKS-LINE extended_c=${shaped.map { it.code.toString(16) }}")
        assertTrue("the base was not shaped: ${shaped.map { it.code.toString(16) }}", shaped.codePointAt(0) in 0xFE70..0xFEFF)
        assertEquals(0x10EF4, shaped.codePointAt(shaped.offsetByCodePoints(0, 1)))
    }
}
