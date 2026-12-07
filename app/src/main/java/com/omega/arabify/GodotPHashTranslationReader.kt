package com.omega.arabify

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Reader for Godot 3.x binary translation resources (`*.translation`, RSRC
 * format 3, class PHashTranslation). Format facts come from Godot 3.5's
 * core/compressed_translation.{h,cpp} and were checked against the four real
 * `.translation` files of the free F-Droid game Ball2Box (build 68).
 *
 * The table stores only a hash of each message key, never the key text, so
 * [entries] returns hashes with decoded values and [lookup] verifies a
 * candidate key. Read-only: patched-file evidence needs a writer, which does
 * not exist yet. Any structural doubt returns null.
 */
internal object GodotPHashTranslationReader {
    data class Entry(val keyHash: Long, val value: String)
    data class Translation(
        val locale: String?,
        val entries: List<Entry>,
        val hashTable: IntArray,
        val bucketTable: IntArray,
        /** Byte offset of the single internal resource inside the file. */
        val resourceOffset: Int = -1,
        /** The file's property-name table (indices used by property records). */
        val propertyNames: List<String> = emptyList(),
        /** True for Godot 4 (RSRC format 6, OptimizedTranslation). */
        val godot4: Boolean = false,
        /** Offset just after the resource's last property; the file tail follows. */
        val resourceEnd: Int = -1,
    ) {
        /** Verifies a candidate key the way Godot does (two hashes) and returns its value. */
        fun lookup(key: String): String? {
            if (hashTable.isEmpty()) return null
            val slot = hashTable[((hash(0, key).toLong() and 0xFFFFFFFFL) % hashTable.size).toInt()]
            if (slot == -1) return null
            val wanted = hash(bucketTable[slot + 1], key).toLong() and 0xFFFFFFFFL
            val size = bucketTable[slot]
            for (i in 0 until size) {
                if ((bucketTable[slot + 2 + i * 4].toLong() and 0xFFFFFFFFL) == wanted) {
                    return entries.firstOrNull { it.keyHash == wanted }?.value
                }
            }
            return null
        }
    }

    /** Godot's PHashTranslation string hash (32-bit wrap). */
    fun hash(seed: Int, text: String): Int {
        var d = if (seed == 0) 0x1000193 else seed
        for (b in text.toByteArray(Charsets.UTF_8)) d = (d * 0x1000193) xor (b.toInt() and 0xFF).let { if (it >= 0x80) it - 0x100 else it }
        return d
    }

    fun parse(data: ByteArray): Translation? {
        try {
            if (data.size < 8 || String(data, 0, 4, Charsets.ISO_8859_1) != "RSRC") return null
            val b = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
            var p = 4
            if (b.getInt(p) != 0) return null // big-endian resources not seen
            p += 4 + 4 // big-endian flag, use_real64
            val major = b.getInt(p); p += 4
            p += 4 // minor
            val format = b.getInt(p); p += 4
            val godot3 = major == 3 && format == 3
            val godot4 = major == 4 && format == 6
            if (!godot3 && !godot4) return null
            fun str(): String { val l = b.getInt(p); p += 4; require(l in 1..4096); val s = String(data, p, l - 1, Charsets.UTF_8); p += l; return s }
            val cls = str()
            if (cls != (if (godot3) "PHashTranslation" else "OptimizedTranslation")) return null
            p += 8 + 14 * 4
            val names = ArrayList<String>()
            repeat(b.getInt(p).also { p += 4; require(it in 0..256) }) { names += str() }
            require(b.getInt(p) == 0); p += 4 // external resources unsupported
            val internalCount = b.getInt(p); p += 4
            require(internalCount == 1)
            str(); val offset = b.getLong(p).toInt(); p += 8
            p = offset
            str() // type again
            val props = b.getInt(p); p += 4
            require(props in 0..16)
            var locale: String? = null
            var hashTable: IntArray? = null
            var bucketTable: IntArray? = null
            var strings: ByteArray? = null
            repeat(props) {
                val name = names[b.getInt(p)]; p += 4
                val type = b.getInt(p); p += 4
                when (type) {
                    5 -> { val s = str(); if (name == "locale") locale = s }
                    32 -> {
                        val n = b.getInt(p); p += 4
                        require(n in 0..1_000_000 && p + n * 4 <= data.size)
                        val arr = IntArray(n) { b.getInt(p + it * 4) }; p += n * 4
                        if (name == "hash_table") hashTable = arr else if (name == "bucket_table") bucketTable = arr
                    }
                    31 -> {
                        val n = b.getInt(p); p += 4
                        require(n in 0..16_000_000 && p + n <= data.size)
                        if (name == "strings") strings = data.copyOfRange(p, p + n)
                        p += n + (4 - n % 4) % 4
                    }
                    1 -> {} // nil (Godot 4 writes script = nil)
                    else -> return null
                }
            }
            val ht = hashTable ?: return null
            val bt = bucketTable ?: return null
            val st = strings ?: return null
            val entries = ArrayList<Entry>()
            for (slot in ht.distinct()) {
                if (slot == -1) continue
                require(slot >= 0 && slot + 2 <= bt.size)
                val size = bt[slot]
                require(size in 0..1000 && slot + 2 + size * 4 <= bt.size)
                for (i in 0 until size) {
                    val base = slot + 2 + i * 4
                    val key = bt[base].toLong() and 0xFFFFFFFFL
                    val off = bt[base + 1]; val comp = bt[base + 2]; val uncomp = bt[base + 3]
                    require(off >= 0 && comp >= 0 && off + comp <= st.size)
                    val raw = st.copyOfRange(off, off + comp)
                    val bytes = if (comp == uncomp) raw else Smaz.decompress(raw) ?: return null
                    if (bytes.size != uncomp) return null
                    entries += Entry(key, String(bytes, Charsets.UTF_8).trimEnd('\u0000'))
                }
            }
            return Translation(locale, entries, ht, bt, offset, names, godot4, p)
        } catch (_: IllegalArgumentException) {
            return null
        } catch (_: IndexOutOfBoundsException) {
            return null
        }
    }
}
