package com.omega.arabify

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class Il2CppGlobalMetadataTest {

    private fun buildMetadata(
        version: Int = 29,
        literals: List<String> = listOf("Start Game", "Options", "player_score_value", "OK"),
        trailingGarbage: Int = 0,
        byteSizeCountField: Boolean = false
    ): ByteArray {
        val dataBlob = literals.joinToString("") { it }.toByteArray(Charsets.US_ASCII)
        val tableOffset = 24 + trailingGarbage
        val tableBytes = literals.size * 8
        val dataOffset = tableOffset + tableBytes
        val buffer = ByteBuffer.allocate(dataOffset + dataBlob.size).order(ByteOrder.LITTLE_ENDIAN)
        buffer.putInt(0, Il2CppGlobalMetadata.MAGIC.toInt())
        buffer.putInt(4, version)
        buffer.putInt(8, tableOffset)
        // Older documentation describes an entry count here; a real metadata
        // v31 file (Daggerfall Unity IL2CPP build) carries the byte size.
        buffer.putInt(12, if (byteSizeCountField) tableBytes else literals.size)
        buffer.putInt(16, dataOffset)
        buffer.putInt(20, dataBlob.size)
        var index = 0
        literals.forEachIndexed { i, literal ->
            buffer.putInt(tableOffset + i * 8, literal.length)
            buffer.putInt(tableOffset + i * 8 + 4, index)
            index += literal.length
        }
        System.arraycopy(dataBlob, 0, buffer.array(), dataOffset, dataBlob.size)
        return buffer.array()
    }


    private fun buildV39Metadata(
        version: Int = 39,
        literals: List<String> = listOf(
        "", "Start Game", "Options", "player_score_value", "MainMenu", "The End"
        ),
        corruptOffsets: Boolean = false,
        trailingSection: Boolean = true,
    ): ByteArray {
        // v39 geometry (real NeonDrop file): pair 0 is the table offset and
        // its BYTE size, pair 1 carries (entry count, blob file offset), the
        // table holds 4-byte blob-relative offsets, each literal spans
        // [offsets[i], offsets[i+1]) with no separator or prefix byte, and
        // the final literal runs to the next section's start.
        val offsets = IntArray(literals.size)
        val blob = StringBuilder()
        literals.forEachIndexed { i, literal ->
            offsets[i] = blob.length
            blob.append(literal)
        }
        val tableOffset = 64
        val tableBytes = literals.size * 4
        val blobOffset = tableOffset + tableBytes
        val blobBytes = blob.toString().toByteArray(Charsets.ISO_8859_1)
        val nextSectionOffset = blobOffset + blobBytes.size
        val totalBytes = if (trailingSection) nextSectionOffset + 16 else nextSectionOffset
        val buffer = ByteBuffer.allocate(totalBytes).order(ByteOrder.LITTLE_ENDIAN)
        buffer.putInt(0, Il2CppGlobalMetadata.MAGIC.toInt())
        buffer.putInt(4, version)
        buffer.putInt(8, tableOffset)
        buffer.putInt(12, tableBytes)
        buffer.putInt(16, literals.size)
        buffer.putInt(20, blobOffset)
        if (trailingSection) {
            // Pair 2: the section that starts right after the blob. The
            // inspector derives the blob end from this offset field.
            buffer.putInt(24, nextSectionOffset)
            buffer.putInt(28, 0)
        }
        literals.forEachIndexed { i, _ ->
            buffer.putInt(tableOffset + i * 4, if (corruptOffsets && i == 2) 999 else offsets[i])
        }
        System.arraycopy(blobBytes, 0, buffer.array(), blobOffset, blobBytes.size)
        return buffer.array()
    }

    @Test
    fun `parses the v39 offset-table geometry observed on real Unity 6 metadata`() {
        val inventory = Il2CppGlobalMetadata.inspect(buildV39Metadata())
        assertEquals(39, inventory.metadataVersion)
        assertEquals(6, inventory.literalCount)
        // "Start Game" and "The End" (spaces) count; "player_score_value"
        // and "MainMenu" pass the length clause (a documented heuristic
        // weakness); "" and "Options" (7 letters, no space) do not. The
        // final literal is now read, not skipped.
        assertEquals(4, inventory.translatableEnglishCount)
        val expectedBlobBytes =
            "Start GameOptionsplayer_score_valueMainMenuThe End".length.toLong()
        assertEquals(expectedBlobBytes, inventory.literalDataBytes)
    }

    @Test
    fun `v39 literals keep their first byte`() {
        // Regression: an earlier reading skipped one byte per literal,
        // turning "BEST : " into "EST : ". A literal whose only path to
        // the heuristic is its full length proves the first byte is kept:
        // "MainMenu" is 8 letters (passes), "ainMenu" would be 7 (fails).
        val inventory = Il2CppGlobalMetadata.inspect(
            buildV39Metadata(literals = listOf("MainMenu"))
        )
        assertEquals(1, inventory.literalCount)
        assertEquals(1, inventory.translatableEnglishCount)
    }

    @Test
    fun `refuses a v39 blob whose end no later section bounds`() {
        assertThrows(IllegalArgumentException::class.java) {
            Il2CppGlobalMetadata.inspect(buildV39Metadata(trailingSection = false))
        }
    }

    @Test
    fun `refuses a v39-shaped table whose offsets are not monotonic`() {
        assertThrows(IllegalArgumentException::class.java) {
            Il2CppGlobalMetadata.inspect(buildV39Metadata(corruptOffsets = true))
        }
    }

    @Test
    fun `parses the string literal table and counts English UI candidates`() {
        val inventory = Il2CppGlobalMetadata.inspect(buildMetadata())
        assertEquals(29, inventory.metadataVersion)
        assertEquals(4, inventory.literalCount)
        // "Start Game" (space), "Options" (8 letters), "OK" (too short,
        // no space) is excluded; the snake_case identifier is excluded.
        assertEquals(2, inventory.translatableEnglishCount)
        assertTrue(inventory.literalDataBytes > 0)
    }

    @Test
    fun `accepts the byte-size count field observed on real metadata v31`() {
        val inventory = Il2CppGlobalMetadata.inspect(
            buildMetadata(version = 31, byteSizeCountField = true)
        )
        assertEquals(31, inventory.metadataVersion)
        assertEquals(4, inventory.literalCount)
        assertEquals(2, inventory.translatableEnglishCount)
    }

    @Test
    fun `rejects a bad magic`() {
        val bytes = buildMetadata()
        bytes[0] = 0
        assertThrows(IllegalArgumentException::class.java) {
            Il2CppGlobalMetadata.inspect(bytes)
        }
    }

    @Test
    fun `rejects a truncated header`() {
        assertThrows(IllegalArgumentException::class.java) {
            Il2CppGlobalMetadata.inspect(ByteArray(10))
        }
    }

    @Test
    fun `rejects an out-of-bounds literal entry`() {
        val bytes = buildMetadata()
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        // Corrupt the first literal's length to run past the data blob.
        buffer.putInt(24, 1 shl 20)
        assertThrows(IllegalArgumentException::class.java) {
            Il2CppGlobalMetadata.inspect(bytes)
        }
    }

    @Test
    fun `rejects a literal count field matching neither known semantics`() {
        val bytes = buildMetadata()
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        // 4 literals: neither entry count (4) nor byte size (32).
        buffer.putInt(12, 50_000_000)
        assertThrows(IllegalArgumentException::class.java) {
            Il2CppGlobalMetadata.inspect(bytes)
        }
    }

    @Test
    fun `accepts an empty literal table`() {
        val inventory = Il2CppGlobalMetadata.inspect(buildMetadata(literals = emptyList()))
        assertEquals(0, inventory.literalCount)
        assertEquals(0, inventory.translatableEnglishCount)
    }

    @Test
    fun `rejects a data region running past the buffer`() {
        val bytes = buildMetadata()
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        buffer.putInt(20, bytes.size + 64)
        assertThrows(IllegalArgumentException::class.java) {
            Il2CppGlobalMetadata.inspect(bytes)
        }
    }
}
