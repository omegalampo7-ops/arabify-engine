package com.omega.arabify

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Godot 3.x tokenized GDScript ("GDSC", bytecode version 13, not compressed).
 *
 * Layout (little endian): "GDSC", version, identifier count, constant count, line count,
 * token count; identifiers (u32 length, bytes xor 0xb6); constants (Godot variants);
 * line map (8 bytes each); tokens (1 byte, or 4 bytes when the high bit is set; low 8 bits
 * are the token id, the rest is an identifier/constant index).
 *
 * Tokens refer to constants by index, so string constants can change length without any
 * offset fixing. Only the constant block is rewritten; every other byte is kept as read.
 * Anything this parser does not fully understand returns null and the file stays untouched.
 */
internal object GdscV13 {
    const val TK_IDENTIFIER = 1
    const val TK_CONSTANT = 2
    const val TK_OP_ASSIGN = 23
    const val TK_BRACKET_OPEN = 76
    const val TK_BRACKET_CLOSE = 77
    const val TK_CURLY_BRACKET_OPEN = 78
    const val TK_CURLY_BRACKET_CLOSE = 79
    const val TK_PARENTHESIS_OPEN = 80
    const val TK_PARENTHESIS_CLOSE = 81
    const val TK_COMMA = 82
    const val TK_COLON = 86

    private const val MAX_COUNT = 2_000_000
    private const val TYPE_NIL = 0
    private const val TYPE_BOOL = 1
    private const val TYPE_INT = 2
    private const val TYPE_REAL = 3
    private const val TYPE_STRING = 4

    sealed class Constant {
        class Text(val value: String) : Constant()
        class Raw(val bytes: ByteArray) : Constant()
    }

    class Token(val id: Int, val payload: Int)

    class Script(
        val header: ByteArray,
        val identifiers: ByteArray,
        val constants: List<Constant>,
        val tail: ByteArray,
        val tokens: List<Token>,
    ) {
        val stringCount: Int get() = constants.count { it is Constant.Text }
    }

    fun isGdsc(bytes: ByteArray): Boolean =
        bytes.size >= 24 && bytes[0] == 'G'.code.toByte() && bytes[1] == 'D'.code.toByte() &&
            bytes[2] == 'S'.code.toByte() && bytes[3] == 'C'.code.toByte() && u32(bytes, 4) == 13

    fun parse(bytes: ByteArray): Script? = try {
        parseOrThrow(bytes)
    } catch (_: Exception) {
        null
    }

    private fun parseOrThrow(bytes: ByteArray): Script? {
        if (!isGdsc(bytes)) return null
        val identifierCount = u32(bytes, 8)
        val constantCount = u32(bytes, 12)
        val lineCount = u32(bytes, 16)
        val tokenCount = u32(bytes, 20)
        if (listOf(identifierCount, constantCount, lineCount, tokenCount).any { it < 0 || it > MAX_COUNT }) return null
        var pos = 24
        for (i in 0 until identifierCount) {
            val len = u32(bytes, pos)
            if (len < 0 || pos + 4 + len > bytes.size) return null
            pos += 4 + len
        }
        val identifiersEnd = pos
        val constants = ArrayList<Constant>(constantCount)
        for (i in 0 until constantCount) {
            val size = variantSize(bytes, pos) ?: return null
            if (pos + size > bytes.size) return null
            val type = u32(bytes, pos) and 0xFFFF
            if (type == TYPE_STRING) {
                val len = u32(bytes, pos + 4)
                val text = String(bytes, pos + 8, len, Charsets.UTF_8)
                // Only take it as text when it survives a round trip; otherwise keep the raw bytes.
                constants += if (text.toByteArray(Charsets.UTF_8).contentEquals(bytes.copyOfRange(pos + 8, pos + 8 + len))) {
                    Constant.Text(text)
                } else {
                    Constant.Raw(bytes.copyOfRange(pos, pos + size))
                }
            } else {
                constants += Constant.Raw(bytes.copyOfRange(pos, pos + size))
            }
            pos += size
        }
        val tailStart = pos
        val lineBytes = lineCount.toLong() * 8L
        if (pos + lineBytes > bytes.size) return null
        pos += lineBytes.toInt()
        val tokens = ArrayList<Token>(tokenCount)
        for (i in 0 until tokenCount) {
            if (pos >= bytes.size) return null
            val first = bytes[pos].toInt() and 0xFF
            val value: Int
            if (first and 0x80 != 0) {
                if (pos + 4 > bytes.size) return null
                value = u32(bytes, pos) and 0x7FFFFFFF
                pos += 4
            } else {
                value = first
                pos += 1
            }
            tokens += Token(value and 0x7F, value ushr 8)
        }
        if (pos != bytes.size) return null
        return Script(
            bytes.copyOfRange(0, 24),
            bytes.copyOfRange(24, identifiersEnd),
            constants,
            bytes.copyOfRange(tailStart, bytes.size),
            tokens,
        )
    }

    /** Size in bytes of the variant at [pos], or null for a type this reader does not handle. */
    private fun variantSize(bytes: ByteArray, pos: Int): Int? {
        if (pos + 4 > bytes.size) return null
        val header = u32(bytes, pos)
        val type = header and 0xFFFF
        val wide = (header ushr 16) and 1 != 0
        return when (type) {
            TYPE_NIL -> 4
            TYPE_BOOL -> 8
            TYPE_INT, TYPE_REAL -> 4 + if (wide) 8 else 4
            TYPE_STRING -> {
                if (pos + 8 > bytes.size) return null
                val len = u32(bytes, pos + 4)
                if (len < 0 || len > bytes.size) return null
                8 + len + ((4 - len % 4) % 4)
            }
            else -> null
        }
    }

    fun serialize(script: Script, constants: List<Constant> = script.constants): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(script.header)
        out.write(script.identifiers)
        for (constant in constants) {
            when (constant) {
                is Constant.Raw -> out.write(constant.bytes)
                is Constant.Text -> {
                    val data = constant.value.toByteArray(Charsets.UTF_8)
                    val buffer = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
                    buffer.putInt(TYPE_STRING).putInt(data.size)
                    out.write(buffer.array())
                    out.write(data)
                    repeat((4 - data.size % 4) % 4) { out.write(0) }
                }
            }
        }
        out.write(script.tail)
        return out.toByteArray()
    }

    private fun u32(bytes: ByteArray, pos: Int): Int =
        (bytes[pos].toInt() and 0xFF) or ((bytes[pos + 1].toInt() and 0xFF) shl 8) or
            ((bytes[pos + 2].toInt() and 0xFF) shl 16) or ((bytes[pos + 3].toInt() and 0xFF) shl 24)
}
