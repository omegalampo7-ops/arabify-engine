package com.omega.arabify

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Reader and resizer for a Unity 6 Alpha8 Texture2D whose pixels live in a
 * .resS stream (StreamingInfo). Layout measured on the pinned NeonDrop APK:
 * name string (padded to 4), one int, width, height, completeImageSize,
 * m_MipsStripped, textureFormat, ..., then StreamingInfo
 * (u64 offset, u32 size, path string) as the last fields. Anything that does
 * not match this layout returns null.
 */
internal object UnityTexture2DStreamed {
    data class Info(
        val width: Int,
        val height: Int,
        val completeImageSize: Int,
        val format: Int,
        val streamOffset: Long,
        val streamSize: Int,
        val streamPath: String,
        val heightOffset: Int,
        val completeImageSizeOffset: Int,
        val streamOffsetOffset: Int,
        val streamSizeOffset: Int,
    )

    private const val ALPHA8 = 1

    fun parse(payload: ByteArray): Info? {
        if (payload.size < 48) return null
        val b = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN)
        val nameLen = b.getInt(0)
        if (nameLen < 0 || nameLen > 256) return null
        val p = (4 + nameLen + 3) and 3.inv()
        if (p + 24 > payload.size) return null
        val width = b.getInt(p + 4)
        val height = b.getInt(p + 8)
        val size = b.getInt(p + 12)
        val format = b.getInt(p + 20)
        if (format != ALPHA8 || width <= 0 || height <= 0 || size != width * height) return null
        // StreamingInfo is the tail: offset u64, size u32, path (len + bytes padded to 4).
        for (pathLen in 1..64) {
            val tail = payload.size - (4 + ((pathLen + 3) and 3.inv()))
            if (tail < p + 24 + 12 || b.getInt(tail) != pathLen) continue
            val path = String(payload, tail + 4, pathLen, Charsets.ISO_8859_1)
            if (!path.endsWith(".resS")) continue
            val sizeOffset = tail - 4
            val offsetOffset = tail - 12
            val streamSize = b.getInt(sizeOffset)
            if (streamSize != size) continue
            return Info(
                width, height, size, format, b.getLong(offsetOffset), streamSize, path,
                p + 8, p + 12, offsetOffset, sizeOffset,
            )
        }
        return null
    }

    /**
     * Returns the payload with height, completeImageSize, stream offset and
     * stream size rewritten for a taller atlas stored at [newStreamOffset].
     */
    fun withHeight(payload: ByteArray, info: Info, newHeight: Int, newStreamOffset: Long): ByteArray? {
        if (newHeight <= info.height || newStreamOffset < 0) return null
        val newSize = info.width.toLong() * newHeight
        if (newSize > Int.MAX_VALUE) return null
        val out = payload.copyOf()
        val b = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)
        b.putInt(info.heightOffset, newHeight)
        b.putInt(info.completeImageSizeOffset, newSize.toInt())
        b.putLong(info.streamOffsetOffset, newStreamOffset)
        b.putInt(info.streamSizeOffset, newSize.toInt())
        val back = parse(out) ?: return null
        if (back.height != newHeight || back.streamOffset != newStreamOffset ||
            back.width != info.width || back.streamPath != info.streamPath
        ) return null
        return out
    }
}
