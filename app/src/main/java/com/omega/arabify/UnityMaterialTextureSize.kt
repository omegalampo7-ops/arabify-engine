package com.omega.arabify

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Updates the _TextureHeight float of a TMP material when its atlas grows.
 * Property layout measured on the pinned NeonDrop materials: the float
 * property name is a length-prefixed string padded to 4, followed by the
 * float. The material is patched only when its _MainTex points at the grown
 * atlas texture and its stored _TextureHeight equals the old height.
 * Payload length never changes.
 */
internal object UnityMaterialTextureSize {
    private val order = ByteOrder.LITTLE_ENDIAN

    private fun find(payload: ByteArray, key: String): Int {
        val needle = key.toByteArray(Charsets.ISO_8859_1)
        outer@ for (i in 4..payload.size - needle.size) {
            // the string is preceded by its own length prefix
            if (ByteBuffer.wrap(payload).order(order).getInt(i - 4) != needle.size) continue
            for (j in needle.indices) if (payload[i + j] != needle[j]) continue@outer
            return i
        }
        return -1
    }

    private fun valueOffset(nameStart: Int, nameLen: Int) = (nameStart + nameLen + 3) / 4 * 4

    /** Returns the patched payload, the same payload when it does not apply, or null on a layout surprise. */
    fun growHeight(payload: ByteArray, atlasPathId: Long, oldHeight: Int, newHeight: Int): ByteArray? {
        val h = find(payload, "_TextureHeight")
        val main = find(payload, "_MainTex")
        if (h < 0 || main < 0) return payload
        val b = ByteBuffer.wrap(payload).order(order)
        val pptr = valueOffset(main, "_MainTex".length)
        if (pptr + 12 > payload.size) return null
        if (b.getInt(pptr) != 0 || b.getLong(pptr + 4) != atlasPathId) return payload
        val at = valueOffset(h, "_TextureHeight".length)
        if (at + 4 > payload.size) return null
        if (b.getFloat(at) != oldHeight.toFloat()) return null
        val out = payload.copyOf()
        ByteBuffer.wrap(out).order(order).putFloat(at, newHeight.toFloat())
        return out
    }
}
