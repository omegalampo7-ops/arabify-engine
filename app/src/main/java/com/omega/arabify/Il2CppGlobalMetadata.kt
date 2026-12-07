package com.omega.arabify

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Read-only inspector for Unity IL2CPP `global-metadata.dat`.
 *
 * The file starts with Il2CppGlobalMetadataHeader: a 32-bit sanity magic
 * (0xFAB11BAF), a 32-bit format version, then absolute offset/count pairs
 * for every metadata section. The first two pairs describe the string
 * literal table (one 8-byte entry per literal: length + index into the
 * string literal data blob) and the string literal data blob itself. This
 * layout is stable across metadata versions 24-31.x; newer versions only
 * append sections after it.
 *
 * Verified against a real metadata v31 file (Daggerfall Unity Android
 * v1.1.1.9 IL2CPP build, MIT-licensed): the literal table's "count" field
 * does NOT consistently hold an entry count. On that file it holds the
 * table's byte size (176448 = 22056 * 8), while older documentation
 * describes entry-count semantics. The reliable entry count across both
 * conventions is the section geometry: the literal table is always
 * immediately followed by the literal data blob, so
 * entries = (dataOffset - tableOffset) / 8. The header field is then
 * cross-checked against BOTH semantics and a file that matches neither is
 * refused (the caller degrades to the plain refusal message).
 *
 * Unity 6 can ship a newer layout (observed: metadata v39 on a real Unity
 * 6000.4.2f1 IL2CPP game) where the literal table is 4-byte blob-relative
 * offsets instead of 8-byte (length, index) pairs, the pair-1 count field
 * carries the blob's file offset, and literals are raw concatenated bytes
 * with spans derived from successive offsets. That geometry is validated
 * structurally per file (never assumed from the version field) and used
 * only for the same read-only inventory. See
 * docs/IL2CPP-METADATA-LITERALS-DESIGN.md.
 *
 * Scope: this is deliberately read-only. No string is modified, no claim of
 * IL2CPP translation support is made. The inventory lets the app report
 * honestly what an IL2CPP game carries instead of a bare refusal, and it is
 * the verified foundation any future writer must reproduce first.
 */
internal object Il2CppGlobalMetadata {

    internal const val MAGIC = 0xFAB11BAFL
    private const val HEADER_MIN_BYTES = 24
    private const val MAX_LITERALS = 2_000_000
    private const val MAX_LITERAL_BYTES = 512L * 1024 * 1024

    internal data class Inventory(
        val metadataVersion: Int,
        val literalCount: Int,
        val literalDataBytes: Long,
        /** Literals that look like user-visible English UI strings. */
        val translatableEnglishCount: Int
    )

    internal fun inspect(bytes: ByteArray): Inventory {
        require(bytes.size >= HEADER_MIN_BYTES) {
            "global-metadata.dat too small for a header (${'$'}{bytes.size} bytes)."
        }
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val magic = buffer.getInt(0).toLong() and 0xFFFFFFFFL
        require(magic == MAGIC) {
            "global-metadata.dat magic mismatch: 0x${'$'}{magic.toString(16)}."
        }
        val version = buffer.getInt(4)
        require(version in 21..40) {
            "global-metadata.dat version $version is outside the known 21..40 range."
        }
        val literalTableOffset = buffer.getInt(8)
        val literalTableCountField = buffer.getInt(12)
        val literalDataOffset = buffer.getInt(16)
        val literalDataCount = buffer.getInt(20)
        val classic = runCatching {
            inspectClassicGeometry(
                bytes, buffer, version,
                literalTableOffset, literalTableCountField,
                literalDataOffset, literalDataCount
            )
        }
        if (classic.isSuccess) return classic.getOrThrow()
        val v39 = runCatching {
            inspectV39Geometry(
                bytes, buffer, version,
                literalTableOffset, literalTableCountField,
                literalDataOffset, literalDataCount
            )
        }
        if (v39.isSuccess) return v39.getOrThrow()
        throw classic.exceptionOrNull()!!
    }

    private fun inspectClassicGeometry(
        bytes: ByteArray,
        buffer: ByteBuffer,
        version: Int,
        literalTableOffset: Int,
        literalTableCountField: Int,
        literalDataOffset: Int,
        literalDataCount: Int,
    ): Inventory {
        require(literalTableOffset >= HEADER_MIN_BYTES && literalDataOffset >= literalTableOffset) {
            "global-metadata.dat string literal table is out of bounds."
        }
        val tableBytes = literalDataOffset - literalTableOffset
        require(tableBytes % 8 == 0) {
            "global-metadata.dat string literal table is misaligned."
        }
        val literalCount = tableBytes / 8
        require(literalCount <= MAX_LITERALS) {
            "global-metadata.dat declares an implausible literal count: $literalCount."
        }
        require(literalTableCountField == literalCount || literalTableCountField == tableBytes) {
            "global-metadata.dat literal count field matches neither entry-count nor byte-size semantics."
        }
        require(literalTableOffset.toLong() + tableBytes <= bytes.size) {
            "global-metadata.dat string literal table runs past the buffer."
        }
        require(
            literalDataOffset >= 0 &&
                literalDataCount >= 0 &&
                literalDataOffset.toLong() + literalDataCount <= bytes.size &&
                literalDataCount <= MAX_LITERAL_BYTES
        ) {
            "global-metadata.dat string literal data region is out of bounds."
        }

        var translatable = 0
        for (index in 0 until literalCount) {
            val entryOffset = literalTableOffset + index * 8
            val length = buffer.getInt(entryOffset)
            val dataIndex = buffer.getInt(entryOffset + 4)
            require(length >= 0 && dataIndex >= 0 && dataIndex.toLong() + length <= literalDataCount) {
                "global-metadata.dat literal #$index points outside the data blob."
            }
            if (looksLikeEnglishUiString(bytes, literalDataOffset + dataIndex, length)) {
                translatable++
            }
        }
        return Inventory(
            metadataVersion = version,
            literalCount = literalCount,
            literalDataBytes = literalDataCount.toLong(),
            translatableEnglishCount = translatable
        )
    }

    /**
     * Metadata v39 geometry (verified on a real Unity 6000.4.2f1 IL2CPP
     * game): the literal table is 4-byte blob-relative offsets, pair 1's
     * count field carries the blob's file offset (adjacent to the table),
     * and pair 1's offset field carries the entry count. Literals are raw
     * concatenated bytes with NO per-literal separator or prefix byte:
     * literal i spans [offsets[i], offsets[i+1]) inside the blob (an
     * earlier reading of a one-byte lead-in was an extraction artifact;
     * known strings such as "BEST : " match [offset, next offset)
     * exactly). The final literal spans [offsets[last], blobEnd) where
     * blobEnd is the smallest header pair offset field beyond the blob:
     * the next section's start. Every invariant is checked per file;
     * anything off falls back to the classic error.
     */
    private fun inspectV39Geometry(
        bytes: ByteArray,
        buffer: ByteBuffer,
        version: Int,
        literalTableOffset: Int,
        literalTableCountField: Int,
        literalDataOffset: Int,
        literalDataCount: Int,
    ): Inventory {
        val tableBytes = literalTableCountField
        require(tableBytes > 0 && tableBytes % 4 == 0) {
            "global-metadata.dat v39 literal table is misaligned."
        }
        val literalCount = tableBytes / 4
        require(literalCount in 1..MAX_LITERALS) {
            "global-metadata.dat declares an implausible literal count: $literalCount."
        }
        // Pair 1 reads (entry count, blob file offset) on the real v39 file.
        require(literalDataOffset == literalCount) {
            "global-metadata.dat v39 literal count field mismatch."
        }
        val blobOffset = literalDataCount
        require(
            literalTableOffset >= HEADER_MIN_BYTES &&
                blobOffset.toLong() == literalTableOffset.toLong() + tableBytes &&
                blobOffset >= 0 && blobOffset < bytes.size
        ) {
            "global-metadata.dat v39 literal sections are out of bounds."
        }
        var previous = -1
        for (index in 0 until literalCount) {
            val offset = buffer.getInt(literalTableOffset + index * 4)
            require(offset >= 0 && (index == 0 || offset >= previous)) {
                "global-metadata.dat v39 literal offsets are not monotonic."
            }
            if (index == 0) {
                require(offset == 0) {
                    "global-metadata.dat v39 literal table does not start at zero."
                }
            }
            previous = offset
        }
        val lastOffset = previous
        // The blob runs until the next section starts: the smallest header
        // pair offset field beyond the blob's last literal. Sections may
        // point inside the blob (a real file carries one that does), so
        // only fields past the final literal's start qualify.
        var blobEnd = -1
        var pairStart = 8
        while (pairStart + 8 <= literalTableOffset) {
            val field = buffer.getInt(pairStart)
            if (field > blobOffset + lastOffset && (blobEnd < 0 || field < blobEnd)) {
                blobEnd = field
            }
            pairStart += 8
        }
        require(blobEnd >= 0 && blobEnd <= bytes.size &&
            blobEnd.toLong() - blobOffset <= MAX_LITERAL_BYTES
        ) {
            "global-metadata.dat v39 literal blob end is not derivable."
        }
        var translatable = 0
        for (index in 0 until literalCount) {
            val start = buffer.getInt(literalTableOffset + index * 4)
            val end = if (index + 1 < literalCount) {
                buffer.getInt(literalTableOffset + (index + 1) * 4)
            } else {
                blobEnd - blobOffset
            }
            val length = end - start
            if (length >= 0 &&
                blobOffset.toLong() + start + length <= bytes.size &&
                looksLikeEnglishUiString(bytes, blobOffset + start, length)
            ) {
                translatable++
            }
        }
        return Inventory(
            metadataVersion = version,
            literalCount = literalCount,
            literalDataBytes = blobEnd.toLong() - blobOffset,
            translatableEnglishCount = translatable
        )
    }

    /**
     * Conservative English-UI-string heuristic: 2..120 bytes, printable
     * ASCII only, at least one letter, and either a space or enough length
     * to be a phrase candidate. Symbolic names (class/member identifiers)
     * dominate the table, so this intentionally undercounts rather than
     * overclaims.
     */
    private fun looksLikeEnglishUiString(bytes: ByteArray, offset: Int, length: Int): Boolean {
        if (length !in 2..120) return false
        if (offset < 0 || offset.toLong() + length > bytes.size) return false
        var letters = 0
        var spaces = 0
        for (i in 0 until length) {
            val c = bytes[offset + i].toInt() and 0xFF
            if (c == 0x20) {
                spaces++
            } else if (c in 0x41..0x5A || c in 0x61..0x7A) {
                letters++
            } else if (c < 0x21 || c > 0x7E) {
                return false
            }
        }
        if (letters == 0) return false
        return spaces > 0 || length >= 8
    }
}
