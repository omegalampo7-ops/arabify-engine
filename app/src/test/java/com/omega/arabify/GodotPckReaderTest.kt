package com.omega.arabify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class GodotPckReaderTest {

    private fun log(line: String) {
        println(line)
        File("build/licence-lines.txt").appendText("$line\n", Charsets.UTF_8)
    }

    /** Builds a pack the way the engine writes one: header, directory, then the payload at file_base. */
    private fun pack(entries: List<Pair<String, ByteArray>>, flags: Int = 0, version: Int = 2): ByteArray {
        val headerSize = 4 + 5 * 4 + 8 + 64 + 4 // magic, version, major, minor, patch, flags, file_base, 16 reserved, count
        val directorySize = entries.sumOf { 4 + it.first.toByteArray(Charsets.UTF_8).size + 8 + 8 + 16 + 4 }
        val fileBase = headerSize + directorySize
        val out = ByteArrayOutputStream()
        fun u32(v: Int) = out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array())
        fun u64(v: Long) = out.write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(v).array())
        u32(0x43504447); u32(version); u32(4); u32(4); u32(0); u32(flags); u64(fileBase.toLong())
        repeat(16) { u32(0) }
        u32(entries.size)
        var offset = 0L
        entries.forEach { (path, data) ->
            val pathBytes = path.toByteArray(Charsets.UTF_8)
            u32(pathBytes.size); out.write(pathBytes)
            u64(offset); u64(data.size.toLong()); out.write(ByteArray(16) { 0 }); u32(0)
            offset += data.size
        }
        entries.forEach { out.write(it.second) }
        return out.toByteArray()
    }

    @Test
    fun readsTheDirectoryAndTheEntryBytes() {
        val bytes = pack(
            listOf(
                "project.binary" to byteArrayOf(1, 2, 3),
                "locale/ar.translation" to "عربي".toByteArray(Charsets.UTF_8),
            ),
        )
        val result = GodotPckReader.parse(bytes)

        assertTrue(result is GodotPckReader.Result.Ok)
        val p = (result as GodotPckReader.Result.Ok).pack
        log("PCK-LINE entries=${p.entries.map { it.path }} base=${p.fileBase}")
        assertEquals(listOf("project.binary", "locale/ar.translation"), p.entries.map { it.path })
        val payload = p.read(bytes, "locale/ar.translation")!!
        log("PCK-HEX read=${payload.joinToString(" ") { "%02x".format(it) }} expected=${"عربي".toByteArray(Charsets.UTF_8).joinToString(" ") { "%02x".format(it) }} at=${p.entry("locale/ar.translation")!!.offset}")
        assertEquals("عربي".toByteArray(Charsets.UTF_8).toList(), payload.toList())
        assertNull(p.read(bytes, "missing"))
    }

    @Test
    fun refusesAnEncryptedDirectoryInsteadOfGuessing() {
        val bytes = pack(listOf("project.binary" to byteArrayOf(1)), flags = 1)
        val result = GodotPckReader.parse(bytes)

        assertTrue(result is GodotPckReader.Result.Refused)
        assertEquals("pack directory is encrypted", (result as GodotPckReader.Result.Refused).reason)
    }

    @Test
    fun refusesATruncatedDirectoryRatherThanReturningHalfOfIt() {
        val bytes = pack(listOf("project.binary" to byteArrayOf(1, 2, 3))).copyOf(60)
        val result = GodotPckReader.parse(bytes)

        assertTrue("a truncated pack was accepted", result is GodotPckReader.Result.Refused)
    }

    @Test
    fun refusesAnotherPackVersionByNumber() {
        val bytes = pack(listOf("project.binary" to byteArrayOf(1)), version = 3)
        val result = GodotPckReader.parse(bytes)

        assertEquals("unsupported pack version 3", (result as GodotPckReader.Result.Refused).reason)
    }
}
