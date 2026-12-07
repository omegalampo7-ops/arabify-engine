package com.omega.arabify

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.zip.ZipFile

class GdscV101Test {
    /** Real Pokewilds 0.10 (Godot 4.5). Local only: the 285 MB APK is not in CI. */
    @Test fun realPokewildsScriptsDecodeAndRoundTrip() {
        val path = System.getenv("ARABIFY_POKEWILDS_APK")
        assumeTrue("ARABIFY_POKEWILDS_APK not set", path != null)
        var ok = 0; var refused = 0; var texts = 0
        val reasons = HashMap<String, Int>()
        ZipFile(File(path!!)).use { z ->
            for (e in z.entries()) {
                if (e.isDirectory || !e.name.endsWith(".gdc")) continue
                val f = z.getInputStream(e).use { it.readBytes() }
                when (val r = GdscV101.parse(f)) {
                    is GdscV101.Outcome.Ok -> {
                        ok++
                        assertArrayEquals(e.name, r.script.body, GdscV101.serializeBody(r.script))
                        texts += r.script.constants.count { it is GdscV13.Constant.Text }
                        val raw = GdscV101.serializeFile(r.script, r.script.constants)
                        val again = GdscV101.parse(raw) as GdscV101.Outcome.Ok
                        assertArrayEquals(e.name, r.script.body, again.script.body)
                    }
                    is GdscV101.Outcome.Refused -> { refused++; reasons.merge(r.reason, 1, Int::plus) }
                }
            }
        }
        println("POKEWILDS101 ok=$ok refused=$refused texts=$texts reasons=$reasons")
        assertTrue(ok > 0)
    }

    @Test fun rawBodyFileParsesAndRewrites() {
        fun le(v: Int) = byteArrayOf(v.toByte(), (v shr 8).toByte(), (v shr 16).toByte(), (v shr 24).toByte())
        val s = "Hello brave world"
        val str = s.toByteArray()
        val body = le(0) + le(1) + le(0) + le(1) +
            le(4) + le(str.size) + str + ByteArray((4 - str.size % 4) % 4) +
            byteArrayOf(GdscV101.TK_LITERAL.toByte().let { (it.toInt() or 0x80).toByte() }, 0, 0, 0) + le(1)
        // token with payload 0 would be 5 bytes; use the wide form with constant index 0
        val file = "GDSC".toByteArray() + le(101) + le(0) + body
        val r = GdscV101.parse(file)
        if (r is GdscV101.Outcome.Refused) throw AssertionError(r.reason)
        val sc = (r as GdscV101.Outcome.Ok).script
        assertEquals(s, (sc.constants[0] as GdscV13.Constant.Text).value)
        assertArrayEquals(body, GdscV101.serializeBody(sc))
    }
}

class GdscV101LocalizerTest {
    private fun le(v: Int) = byteArrayOf(v.toByte(), (v shr 8).toByte(), (v shr 16).toByte(), (v shr 24).toByte())
    private fun str(s: String): ByteArray { val d = s.toByteArray(); return le(4) + le(d.size) + d + ByteArray((4 - d.size % 4) % 4) }
    private fun tok(id: Int, payload: Int) = le((id or (payload shl 8)) or 0x80) + le(1)

    private fun script(strings: List<String>, tokens: List<Pair<Int, Int>>): ByteArray {
        val body = le(0) + le(strings.size) + le(0) + le(tokens.size) + strings.fold(ByteArray(0)) { a, x -> a + str(x) } +
            tokens.fold(ByteArray(0)) { a, t -> a + tok(t.first, t.second) }
        return "GDSC".toByteArray() + le(101) + le(0) + body
    }

    private val arabic = "ترجمة طويلة لهذا النص"

    @Test fun translatesDisplayTextButNotKeysComparisonsOrIndexes() = kotlinx.coroutines.runBlocking {
        val lit = GdscV101.TK_LITERAL
        val strings = listOf("The gate is closed. Find the old key.", "Sir Galahad the Brave", "MANSION KEY", "Welcome back, %s!", "color")
        val tokens = listOf(
            lit to 0,                       // value: translated
            lit to 1, 8 to 0, lit to 2,     // "Sir Galahad the Brave" == ... : comparison, kept
            73 to 0, lit to 4, 74 to 0,     // ["color"] index, kept
            lit to 3,                       // "Welcome back, %s!" : translated only if %s survives
        )
        val input = script(strings, tokens)
        val r = GdscLocalizer.localizeV101(input, true) { v -> if (v.contains("%s")) arabic else "$arabic ($v)".take(0) + arabic }!!
        // %s was lost by the stub, so that string must stay English; only the gate sentence changes.
        assertEquals(1, r.translated)
        val out = (GdscV101.parse(r.bytes) as GdscV101.Outcome.Ok).script
        val texts = out.constants.map { (it as GdscV13.Constant.Text).value }
        assertEquals(listOf(arabic, "Sir Galahad the Brave", "MANSION KEY", "Welcome back, %s!", "color"), texts)
        assertEquals(strings.size, texts.size)
        val orig = (GdscV101.parse(input) as GdscV101.Outcome.Ok).script
        assertArrayEquals(orig.tail, out.tail)
        assertArrayEquals(orig.prefix, out.prefix)
    }

    @Test fun keepsMarkersWhenTheTranslationPreservesThem() = kotlinx.coroutines.runBlocking {
        val input = script(listOf("Welcome back, %s! Your turn."), listOf(GdscV101.TK_LITERAL to 0))
        val r = GdscLocalizer.localizeV101(input, true) { "$arabic %s" }!!
        assertEquals(1, r.translated)
    }

    @Test fun refusesUnknownConstantTypes() {
        val body = le(0) + le(1) + le(0) + le(0) + le(5) + ByteArray(8)   // Vector2 constant
        val file = "GDSC".toByteArray() + le(101) + le(0) + body
        assertTrue(GdscV101.parse(file) is GdscV101.Outcome.Refused)
        assertNull(kotlinx.coroutines.runBlocking { GdscLocalizer.localizeV101(file, true) { "x" } })
    }
}

class GdscV101SurveyTest {
    @Test fun surveyPokewildsProseCandidates() {
        val path = System.getenv("ARABIFY_POKEWILDS_APK")
        assumeTrue("ARABIFY_POKEWILDS_APK not set", path != null)
        val seen = ArrayList<String>()
        var files = 0; var translatedFiles = 0
        ZipFile(File(path!!)).use { z ->
            for (e in z.entries()) {
                if (e.isDirectory || !e.name.endsWith(".gdc")) continue
                files++
                val f = z.getInputStream(e).use { it.readBytes() }
                val r = kotlinx.coroutines.runBlocking { GdscLocalizer.localizeV101(f, true) { v -> seen.add(v); "ترجمة" } }!!
                if (r.translated > 0) translatedFiles++
            }
        }
        println("POKESURVEY files=$files filesWithProse=$translatedFiles proseConstants=${seen.size}")
        seen.shuffled(java.util.Random(7)).take(25).forEach { println("POKESAMPLE " + it.replace("\n", "\\n").take(90)) }
    }
}
