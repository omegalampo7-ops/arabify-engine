package com.omega.arabify

import java.io.ByteArrayOutputStream

/**
 * Godot 4.5 tokenized GDScript ("GDSC", version 101). Layout, little endian:
 * "GDSC", version, decompressed size (0 = body stored raw), body (zstd when size != 0).
 * Body: identifier, constant, line, token counts (4 x u32); identifiers (u32 length in code points,
 * 4 bytes per code point, xor 0xb6); constants (Godot 4 variants); line map and column map
 * (8 bytes per entry); tokens (5 bytes, or 8 when the first byte has bit 0x80).
 * Tokens refer to constants by index, so only the constants block is rewritten. The writer stores
 * the body raw (size 0), which the engine accepts. Unknown constant types make the file refuse.
 */
internal object GdscV101 {
    const val VERSION = 101
    const val TK_LITERAL = 3
    const val TK_COLON = 84
    private const val TYPE_NIL = 0
    private const val TYPE_BOOL = 1
    private const val TYPE_INT = 2
    private const val TYPE_FLOAT = 3
    private const val TYPE_STRING = 4
    private const val TYPE_STRING_NAME = 21
    private const val MAX_COUNT = 1_000_000

    class Script(
        val prefix: ByteArray,          // 4 counts + identifiers, kept verbatim
        val constants: List<GdscV13.Constant>,
        val tail: ByteArray,            // line map, column map, tokens, kept verbatim
        val tokens: List<GdscV13.Token>,
        val body: ByteArray,            // the decoded body, for round-trip checks
    )

    sealed class Outcome {
        class Ok(val script: Script) : Outcome()
        class Refused(val reason: String) : Outcome()
    }

    fun isGdsc101(bytes: ByteArray) = bytes.size >= 16 && bytes[0] == 'G'.code.toByte() && bytes[1] == 'D'.code.toByte() &&
        bytes[2] == 'S'.code.toByte() && bytes[3] == 'C'.code.toByte() && u32(bytes, 4) == VERSION

    fun parse(file: ByteArray): Outcome {
        if (!isGdsc101(file)) return Outcome.Refused("not GDSC 101")
        return try {
            val size = u32(file, 8)
            val body = if (size == 0) file.copyOfRange(12, file.size) else (ZstdDecoder.decompress(file.copyOfRange(12, file.size))?.also { require(it.size == size) { "decompressed size differs from header" } } ?: throw IllegalArgumentException("zstd body refused"))
            parseBody(body)
        } catch (e: Exception) {
            Outcome.Refused(e.message ?: e.javaClass.simpleName)
        }
    }

    private fun parseBody(b: ByteArray): Outcome {
        require(b.size >= 16) { "body too short" }
        val idCount = u32(b, 0); val constCount = u32(b, 4); val lineCount = u32(b, 8); val tokenCount = u32(b, 12)
        require(listOf(idCount, constCount, lineCount, tokenCount).all { it in 0..MAX_COUNT }) { "counts out of range" }
        var pos = 16
        for (i in 0 until idCount) {
            val len = u32(b, pos)
            require(len >= 0 && len.toLong() * 4 + pos + 4 <= b.size) { "identifier overrun" }
            pos += 4 + len * 4
        }
        val prefix = b.copyOfRange(0, pos)
        val constants = ArrayList<GdscV13.Constant>(constCount)
        for (i in 0 until constCount) {
            require(pos + 4 <= b.size) { "constant overrun" }
            val header = u32(b, pos)
            val type = header and 0xFFFF
            val wide = (header ushr 16) and 1 != 0
            val size = when (type) {
                TYPE_NIL -> 4
                TYPE_BOOL -> 8
                TYPE_INT, TYPE_FLOAT -> 4 + if (wide) 8 else 4
                TYPE_STRING, TYPE_STRING_NAME -> {
                    require(pos + 8 <= b.size) { "string overrun" }
                    val len = u32(b, pos + 4)
                    require(len in 0..b.size) { "string length" }
                    8 + len + ((4 - len % 4) % 4)
                }
                else -> return Outcome.Refused("constant type $type not supported")
            }
            require(pos + size <= b.size) { "constant overrun" }
            if (type == TYPE_STRING) {
                val len = u32(b, pos + 4)
                val raw = b.copyOfRange(pos + 8, pos + 8 + len)
                val text = String(raw, Charsets.UTF_8)
                constants += if (text.toByteArray(Charsets.UTF_8).contentEquals(raw) && header == TYPE_STRING) GdscV13.Constant.Text(text)
                else GdscV13.Constant.Raw(b.copyOfRange(pos, pos + size))
            } else constants += GdscV13.Constant.Raw(b.copyOfRange(pos, pos + size))
            pos += size
        }
        val tailStart = pos
        val mapBytes = lineCount.toLong() * 16
        require(pos + mapBytes <= b.size) { "line map overrun" }
        pos += mapBytes.toInt()
        val tokens = ArrayList<GdscV13.Token>(tokenCount)
        for (i in 0 until tokenCount) {
            require(pos < b.size) { "token overrun" }
            val wide = (b[pos].toInt() and 0x80) != 0
            val value: Int
            if (wide) { require(pos + 8 <= b.size) { "token overrun" }; value = u32(b, pos) and 0x7FFFFFFF; pos += 8 }
            else { value = b[pos].toInt() and 0xFF; pos += 5; require(pos <= b.size) { "token overrun" } }
            tokens += GdscV13.Token(value and 0x7F, value ushr 8)
        }
        require(pos == b.size) { "trailing bytes after tokens" }
        return Outcome.Ok(Script(prefix, constants, b.copyOfRange(tailStart, b.size), tokens, b))
    }

    /** The body (decoded form) with the given constants substituted. */
    fun serializeBody(s: Script, constants: List<GdscV13.Constant> = s.constants): ByteArray {
        val o = ByteArrayOutputStream()
        o.write(s.prefix)
        for (c in constants) when (c) {
            is GdscV13.Constant.Raw -> o.write(c.bytes)
            is GdscV13.Constant.Text -> {
                val d = c.value.toByteArray(Charsets.UTF_8)
                o.write(le(TYPE_STRING)); o.write(le(d.size)); o.write(d)
                repeat((4 - d.size % 4) % 4) { o.write(0) }
            }
        }
        o.write(s.tail)
        return o.toByteArray()
    }

    /** A file the engine reads: raw body, decompressed size field 0. */
    fun serializeFile(s: Script, constants: List<GdscV13.Constant>): ByteArray {
        val o = ByteArrayOutputStream()
        o.write("GDSC".toByteArray()); o.write(le(VERSION)); o.write(le(0))
        o.write(serializeBody(s, constants))
        return o.toByteArray()
    }

    private fun le(v: Int) = byteArrayOf(v.toByte(), (v shr 8).toByte(), (v shr 16).toByte(), (v shr 24).toByte())
    private fun u32(b: ByteArray, p: Int): Int =
        (b[p].toInt() and 0xFF) or ((b[p + 1].toInt() and 0xFF) shl 8) or ((b[p + 2].toInt() and 0xFF) shl 16) or ((b[p + 3].toInt() and 0xFF) shl 24)
}
