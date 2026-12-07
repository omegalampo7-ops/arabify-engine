package com.omega.arabify

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Writer for Godot 3.x PHashTranslation resources, following the generate()
 * algorithm of Godot 3.5 core/compressed_translation.cpp: table size is the
 * next larger prime from Godot's list, keys are bucketed by hash(0, key) %
 * size, and each bucket searches the smallest hash function id d >= 1 with no
 * collision. Strings are stored raw (compressed size equals uncompressed
 * size), which the engine accepts; smaz compression is not reimplemented.
 *
 * The RSRC wrapper is taken from a real translation file of the same game
 * (header and property-name table), so the output keeps that game's Godot
 * minor version. Returns null on any structural doubt.
 */
internal object GodotPHashTranslationWriter {
    private val primes = intArrayOf(
        5, 13, 23, 47, 97, 193, 389, 769, 1543, 3079, 6151, 12289, 24593, 49157, 98317,
        196613, 393241, 786433, 1572869, 3145739, 6291469, 12582917, 25165843, 50331653,
    )

    /** Godot's Math::larger_prime: the first listed prime strictly larger than [value]. */
    fun largerPrime(value: Int): Int = primes.firstOrNull { it > value } ?: -1

    /**
     * @param messages key to translated text, both UTF-8; keys must be the
     *   exact message ids the game asks for.
     * @param template bytes of an existing `.translation` file from the game.
     */
    fun generate(messages: Map<String, String>, locale: String?, template: ByteArray): ByteArray? {
        if (messages.isEmpty()) return null
        val parsed = GodotPHashTranslationReader.parse(template) ?: return null
        val names = parsed.propertyNames
        val iLocale = names.indexOf("locale")
        val iHash = names.indexOf("hash_table")
        val iBucket = names.indexOf("bucket_table")
        val iStrings = names.indexOf("strings")
        if (listOf(iLocale, iHash, iBucket, iStrings).any { it < 0 } || parsed.resourceOffset <= 0) return null

        val size = largerPrime(messages.size)
        if (size < 0) return null
        val keys = messages.keys.toList()
        val buckets = Array(size) { ArrayList<Int>() }
        keys.forEachIndexed { index, key ->
            buckets[((GodotPHashTranslationReader.hash(0, key).toLong() and 0xFFFFFFFFL) % size).toInt()] += index
        }
        val values = keys.map { (messages.getValue(it) + "\u0000").toByteArray(Charsets.UTF_8) }
        val offsets = IntArray(keys.size)
        var total = 0
        values.forEachIndexed { i, v -> offsets[i] = total; total += v.size }
        val strings = ByteArray(total)
        values.forEachIndexed { i, v -> System.arraycopy(v, 0, strings, offsets[i], v.size) }

        val hashTable = IntArray(size) { -1 }
        val bucketWords = ArrayList<Int>()
        for (slot in 0 until size) {
            val items = buckets[slot]
            if (items.isEmpty()) continue
            var d = 1
            var table: java.util.TreeMap<Long, Int>
            while (true) {
                table = java.util.TreeMap()
                var ok = true
                for (item in items) {
                    val k = GodotPHashTranslationReader.hash(d, keys[item]).toLong() and 0xFFFFFFFFL
                    if (table.containsKey(k)) { ok = false; break }
                    table[k] = item
                }
                if (ok) break
                d++
                if (d > 100_000) return null
            }
            hashTable[slot] = bucketWords.size
            bucketWords += table.size
            bucketWords += d
            for ((k, item) in table) {
                bucketWords += k.toInt()
                bucketWords += offsets[item]
                bucketWords += values[item].size
                bucketWords += values[item].size
            }
        }

        val out = ByteArrayOutputStream()
        out.write(template, 0, parsed.resourceOffset)
        fun int(v: Int) { out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array()) }
        fun string(s: String) { val b = s.toByteArray(Charsets.UTF_8); int(b.size + 1); out.write(b); out.write(0) }
        val localeText = locale?.takeIf { it.isNotEmpty() }
        if (parsed.godot4) {
            // Godot 4 layout as observed in a real file: same five properties
            // the game's own file has (ending in the nil script property), then
            // the file tail after resourceEnd copied verbatim.

            val iScript = names.indexOf("script")
            if (localeText == null || iScript < 0 || parsed.resourceEnd <= 0 || parsed.resourceEnd > template.size) return null
            string("OptimizedTranslation")
            int(5)
            int(iLocale); int(5); string(localeText)
            int(iHash); int(32); int(hashTable.size); hashTable.forEach { int(it) }
            int(iBucket); int(32); int(bucketWords.size); bucketWords.forEach { int(it) }
            int(iStrings); int(31); int(strings.size); out.write(strings)
            repeat((4 - strings.size % 4) % 4) { out.write(0) }
            int(iScript); int(1)
            out.write(template, parsed.resourceEnd, template.size - parsed.resourceEnd)
        } else {
            string("PHashTranslation")
            int(if (localeText != null) 4 else 3)
            if (localeText != null) { int(iLocale); int(5); string(localeText) }
            int(iHash); int(32); int(hashTable.size); hashTable.forEach { int(it) }
            int(iBucket); int(32); int(bucketWords.size); bucketWords.forEach { int(it) }
            int(iStrings); int(31); int(strings.size); out.write(strings)
            repeat((4 - strings.size % 4) % 4) { out.write(0) }
            out.write("RSRC".toByteArray(Charsets.ISO_8859_1))
        }
        val result = out.toByteArray()
        // Never return bytes our own reader cannot read back.
        val back = GodotPHashTranslationReader.parse(result) ?: return null
        if (messages.any { (k, v) -> back.lookup(k) != v }) return null
        return result
    }
}
