package com.omega.arabify

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

class GdscV13Test {
    private fun real(name: String) =
        javaClass.getResourceAsStream("/godot3gdsc/$name")!!.use { it.readBytes() }

    private fun le(v: Int) = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array()

    /** Builds a tiny GDSC: constants are strings; tokens use constant indexes. */
    private fun build(strings: List<String>, tokens: List<Pair<Int, Int>>): ByteArray {
        val o = ByteArrayOutputStream()
        o.write("GDSC".toByteArray())
        o.write(le(13)); o.write(le(0)); o.write(le(strings.size)); o.write(le(0)); o.write(le(tokens.size))
        for (s in strings) {
            val d = s.toByteArray()
            o.write(le(4)); o.write(le(d.size)); o.write(d)
            repeat((4 - d.size % 4) % 4) { o.write(0) }
        }
        for ((id, payload) in tokens) o.write(le((id or (payload shl 8)) or 0x80))
        return o.toByteArray()
    }

    @Test fun realFilesRoundTripByteIdentical() {
        for (n in listOf("Ball.gdc", "LevelControl.gdc", "PortalConnector.gdc")) {
            val bytes = real(n)
            val script = GdscV13.parse(bytes)
            assertNotNull(n, script)
            assertArrayEquals(n, bytes, GdscV13.serialize(script!!))
        }
    }

    @Test fun rejectsGarbageAndOtherVersions() {
        assertNull(GdscV13.parse(ByteArray(10)))
        val b = real("Ball.gdc").also { it[4] = 12 }
        assertNull(GdscV13.parse(b))
        assertNull(GdscV13.parse(real("Ball.gdc").copyOf(40)))
    }

    @Test fun translatesValuesNotKeysOrPaths() = runBlocking {
        val strings = listOf("Find the old key before the gate closes.", "speaker name here and more", "res://scenes/main.tscn", "snake_case_id")
        val tokens = listOf(
            GdscV13.TK_CURLY_BRACKET_OPEN to 0,
            GdscV13.TK_CONSTANT to 1, GdscV13.TK_COLON to 0,
            GdscV13.TK_CONSTANT to 0, GdscV13.TK_COMMA to 0,
            GdscV13.TK_CONSTANT to 2, GdscV13.TK_COMMA to 0,
            GdscV13.TK_CONSTANT to 3,
            GdscV13.TK_CURLY_BRACKET_CLOSE to 0,
        )
        val input = build(strings, tokens)
        val r = GdscLocalizer.localize(input, { "مرحبا بالعالم" }, { it })!!
        assertEquals(1, r.translated)
        val out = GdscV13.parse(r.bytes)!!
        val texts = out.constants.map { (it as GdscV13.Constant.Text).value }
        assertEquals(listOf("مرحبا بالعالم", "speaker name here and more", "res://scenes/main.tscn", "snake_case_id"), texts)
        assertEquals(out.tokens.map { it.id to it.payload }, tokens)
        assertTrue(r.bytes.size % 4 == 0)
    }

    @Test fun untouchedWhenNothingToTranslate() = runBlocking {
        val input = real("Ball.gdc")
        val r = GdscLocalizer.localize(input, { "" }, { it })!!
        assertArrayEquals(input, r.bytes)
        assertEquals(0, r.translated)
    }

    @Test fun englishEchoIsNotCountedAsTranslation() = runBlocking {
        val input = build(listOf("Find the old key before the gate."), listOf(GdscV13.TK_CONSTANT to 0))
        val r = GdscLocalizer.localize(input, { it }, { it })!!
        assertEquals(0, r.translated)
        assertArrayEquals(input, r.bytes)
    }
}
