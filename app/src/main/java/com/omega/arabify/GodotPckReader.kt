package com.omega.arabify

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Reads a Godot 4 `.pck` pack: the header and the file directory.
 *
 * The layout is taken from the engine's own source, `core/io/file_access_pack.cpp` (`PackedSourcePCK::try_open_pack`),
 * not from a description of it:
 *
 *   uint32 magic "GDPC" (0x43504447)
 *   uint32 pack version (must be 2)
 *   uint32 ver_major, uint32 ver_minor, uint32 patch
 *   uint32 pack_flags        bit 1 directory encrypted, bit 2 file base relative to the pack start
 *   uint64 file_base
 *   uint32 reserved x 16
 *   uint32 file_count
 *   per file: uint32 path length, path bytes, uint64 offset, uint64 size, 16-byte md5, uint32 flags
 *
 * An entry's data starts at `file_base + offset`. Flags: bit 1 removal marker, bit 2 encrypted file.
 *
 * Deliberate limits: this reads. It does not rewrite a pack, it does not handle an encrypted directory (it
 * refuses, because the directory is the one thing it cannot read without the game's key), and it does not know
 * whether the engine would accept an edited pack. Nothing in the pipeline calls it yet.
 */
internal object GodotPckReader {

    private const val MAGIC = 0x43504447 // "GDPC" little-endian
    private const val SUPPORTED_VERSION = 2
    private const val FLAG_DIR_ENCRYPTED = 1
    private const val FLAG_REL_FILEBASE = 2
    private const val FLAG_FILE_REMOVAL = 1
    private const val FLAG_FILE_ENCRYPTED = 2

    data class Entry(
        val path: String,
        val offset: Long,
        val size: Long,
        val md5: ByteArray,
        val encrypted: Boolean,
        val removal: Boolean,
    ) {
        override fun equals(other: Any?): Boolean = other is Entry && other.path == path && other.offset == offset
        override fun hashCode(): Int = path.hashCode() * 31 + offset.hashCode()
    }

    data class Pack(
        val version: Int,
        val engineMajor: Int,
        val engineMinor: Int,
        val fileBase: Long,
        val entries: List<Entry>,
    ) {
        fun entry(path: String): Entry? = entries.firstOrNull { it.path == path }

        /** The bytes of one entry, or null when the entry is missing, removed, encrypted or outside the pack. */
        fun read(bytes: ByteArray, path: String): ByteArray? {
            val entry = entry(path) ?: return null
            if (entry.removal || entry.encrypted) return null
            if (entry.offset < 0 || entry.size < 0) return null
            val end = entry.offset + entry.size
            if (end > bytes.size) return null
            return bytes.copyOfRange(entry.offset.toInt(), end.toInt())
        }
    }

    sealed class Result {
        data class Ok(val pack: Pack) : Result()
        data class Refused(val reason: String) : Result()
    }

    fun parse(bytes: ByteArray): Result {
        if (bytes.size < 4 + 5 * 4 + 8 + 64 + 4) return Result.Refused("too short for a pack header")
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        if (buffer.int != MAGIC) return Result.Refused("not a Godot pack (no GDPC magic)")
        val start = 0L
        val version = buffer.int
        if (version != SUPPORTED_VERSION) return Result.Refused("unsupported pack version $version")
        val major = buffer.int
        val minor = buffer.int
        buffer.int // patch number, not used for validation
        val flags = buffer.int
        var fileBase = buffer.long
        repeat(16) { buffer.int }
        val fileCount = buffer.int
        if (fileCount < 0) return Result.Refused("negative file count")
        if (flags and FLAG_DIR_ENCRYPTED != 0) return Result.Refused("pack directory is encrypted")
        if (flags and FLAG_REL_FILEBASE != 0) fileBase += start

        val entries = ArrayList<Entry>(fileCount)
        for (index in 0 until fileCount) {
            if (buffer.remaining() < 4) return Result.Refused("directory ends inside entry ${index + 1}")
            val pathLength = buffer.int
            if (pathLength < 0 || buffer.remaining() < pathLength + 8 + 8 + 16 + 4) {
                return Result.Refused("entry ${index + 1} does not fit in the pack")
            }
            val pathBytes = ByteArray(pathLength)
            buffer.get(pathBytes)
            val path = String(pathBytes, Charsets.UTF_8)
            val offset = buffer.long
            val size = buffer.long
            val md5 = ByteArray(16)
            buffer.get(md5)
            val fileFlags = buffer.int
            if (path.isEmpty()) return Result.Refused("entry ${index + 1} has an empty path")
            entries += Entry(
                path = path,
                offset = fileBase + offset,
                size = size,
                md5 = md5,
                encrypted = fileFlags and FLAG_FILE_ENCRYPTED != 0,
                removal = fileFlags and FLAG_FILE_REMOVAL != 0,
            )
        }
        return Result.Ok(Pack(version, major, minor, fileBase, entries))
    }
}
