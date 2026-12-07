package com.omega.arabify

import java.io.ByteArrayOutputStream

/**
 * Minimal Zstandard decoder (RFC 8878) for small inputs such as Godot 4's
 * compressed GDScript (`.gdc`) bodies. Single or multiple frames, no
 * dictionaries, content checksums are skipped. Returns null on any structural
 * problem so callers fall back. Written from the format specification and
 * checked against frames produced by the reference encoder.
 */
internal object ZstdDecoder {
    private const val MAX_OUTPUT = 64 * 1024 * 1024

    private val llNorm = shortArrayOf(4, 3, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 1, 1, 1, 2, 2, 2, 2, 2, 2, 2, 2, 2, 3, 2, 1, 1, 1, 1, 1, -1, -1, -1, -1)
    private val mlNorm = shortArrayOf(1, 4, 3, 2, 2, 2, 2, 2, 2, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, -1, -1, -1, -1, -1, -1, -1)
    private val ofNorm = shortArrayOf(1, 1, 1, 1, 1, 1, 2, 2, 2, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, -1, -1, -1, -1, -1)
    private val llBits = intArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1, 1, 1, 1, 2, 2, 3, 3, 4, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16)
    private val mlBits = intArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1, 1, 1, 1, 2, 2, 3, 3, 4, 4, 5, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16)
    private val llBase = IntArray(36).also { b -> for (i in 0 until 16) b[i] = i; var v = 16; for (i in 16 until 36) { b[i] = v; v += 1 shl llBits[i] } }
    private val mlBase = IntArray(53).also { b -> for (i in 0 until 32) b[i] = i + 3; var v = 35; for (i in 32 until 53) { b[i] = v; v += 1 shl mlBits[i] } }

    private class Fail : RuntimeException() { override fun fillInStackTrace(): Throwable = this }
    private fun fail(): Nothing = throw Fail()

    /** Decoding table: for state s -> symbol, number of bits, baseline. */
    private class Fse(val accuracy: Int, val symbol: IntArray, val nbBits: IntArray, val base: IntArray)

    private fun highBit(v: Int): Int = 31 - Integer.numberOfLeadingZeros(v)

    private fun buildFse(norm: ShortArray, count: Int, accuracy: Int): Fse {
        val size = 1 shl accuracy
        val sym = IntArray(size); val nb = IntArray(size); val base = IntArray(size)
        val next = IntArray(count)
        var high = size - 1
        for (s in 0 until count) {
            if (norm[s].toInt() == -1) { sym[high--] = s; next[s] = 1 } else next[s] = norm[s].toInt()
        }
        val step = (size shr 1) + (size shr 3) + 3
        val mask = size - 1
        var pos = 0
        for (s in 0 until count) {
            val c = norm[s].toInt()
            if (c <= 0) continue
            repeat(c) {
                sym[pos] = s
                do { pos = (pos + step) and mask } while (pos > high)
            }
        }
        if (pos != 0) fail()
        for (u in 0 until size) {
            val s = sym[u]
            val ns = next[s]++
            val bits = accuracy - highBit(ns)
            nb[u] = bits
            base[u] = (ns shl bits) - size
        }
        return Fse(accuracy, sym, nb, base)
    }

    /** Forward little-endian bit reader. */
    private class Fwd(val d: ByteArray, var bytePos: Int, val end: Int) {
        var bit = 0
        fun peek(n: Int): Int {
            var v = 0L
            for (i in 0 until 4) { val p = bytePos + i; if (p < end) v = v or ((d[p].toLong() and 0xFF) shl (8 * i)) }
            return ((v shr bit) and ((1L shl n) - 1)).toInt()
        }
        fun skip(n: Int) { bit += n; bytePos += bit shr 3; bit = bit and 7 }
        fun read(n: Int): Int { val v = peek(n); skip(n); return v }
        fun alignedPos(): Int = if (bit == 0) bytePos else bytePos + 1
    }

    /** Backward bit reader: consumes from the highest bit (below the sentinel) downward. */
    private class Back(val d: ByteArray, start: Int, end: Int) {
        val s = start
        var pos: Long // bits remaining
        init {
            if (end <= start) fail()
            val last = d[end - 1].toInt() and 0xFF
            if (last == 0) fail()
            pos = (end - 1 - start).toLong() * 8 + highBit(last)
        }
        private fun bitAt(i: Long): Int {
            if (i < 0) return 0
            return (d[(s + (i shr 3)).toInt()].toInt() shr (i and 7).toInt()) and 1
        }
        fun peek(n: Int): Int {
            var v = 0
            for (k in 0 until n) v = v or (bitAt(pos - n + k) shl k)
            return v
        }
        fun read(n: Int): Int { val v = peek(n); pos -= n; return v }
        val overflow: Boolean get() = pos < 0
    }

    private fun readFseTable(data: ByteArray, start: Int, end: Int, maxSym: Int, maxAccuracy: Int): Pair<Fse, Int> {
        val r = Fwd(data, start, end)
        val accuracy = r.read(4) + 5
        if (accuracy > maxAccuracy) fail()
        var remaining = (1 shl accuracy) + 1
        var threshold = 1 shl accuracy
        var nbBits = accuracy + 1
        val norm = ShortArray(maxSym + 2)
        var sym = 0
        var prevZero = false
        while (remaining > 1 && sym <= maxSym) {
            if (prevZero) {
                var n0 = sym
                while ((r.peek(16)) == 0xFFFF) { n0 += 24; r.skip(16) }
                while ((r.peek(2)) == 3) { n0 += 3; r.skip(2) }
                n0 += r.read(2)
                if (n0 > maxSym + 1) fail()
                while (sym < n0) norm[sym++] = 0
                if (sym > maxSym) break
            }
            val max = (2 * threshold - 1) - remaining
            val low = r.peek(nbBits - 1)
            var count: Int
            if (low < max) { count = low; r.skip(nbBits - 1) }
            else { count = r.peek(nbBits) and (2 * threshold - 1); if (count >= threshold) count -= max; r.skip(nbBits) }
            count--
            remaining -= if (count < 0) -count else count
            norm[sym++] = count.toShort()
            prevZero = count == 0
            while (remaining < threshold) { nbBits--; threshold = threshold shr 1 }
        }
        if (remaining != 1) fail()
        val used = r.alignedPos()
        if (used > end) fail()
        return Pair(buildFse(norm, sym, accuracy), used)
    }

    private class Huff(val maxBits: Int, val symbol: IntArray, val bits: IntArray)

    private fun buildHuff(weights: IntArray): Huff {
        var total = 0
        for (w in weights) if (w > 0) total += 1 shl (w - 1)
        if (total == 0) fail()
        val maxBits = highBit(total) + 1
        val full = 1 shl maxBits
        val missing = full - total
        if (missing <= 0 || (missing and (missing - 1)) != 0) fail()
        val all = weights.copyOf(weights.size + 1)
        all[weights.size] = highBit(missing) + 1
        if (maxBits > 11) fail()
        val sym = IntArray(full); val bits = IntArray(full)
        var pos = 0
        for (w in 1..maxBits) {
            for (s in all.indices) {
                if (all[s] != w) continue
                val len = 1 shl (w - 1)
                for (i in 0 until len) { sym[pos + i] = s; bits[pos + i] = maxBits + 1 - w }
                pos += len
            }
        }
        if (pos != full) fail()
        return Huff(maxBits, sym, bits)
    }

    private fun readHuffTree(d: ByteArray, start: Int, end: Int): Pair<Huff, Int> {
        val hb = d[start].toInt() and 0xFF
        if (hb >= 128) {
            val n = hb - 127
            val bytes = (n + 1) / 2
            if (start + 1 + bytes > end) fail()
            val w = IntArray(n)
            for (i in 0 until n) {
                val b = d[start + 1 + i / 2].toInt() and 0xFF
                w[i] = if (i % 2 == 0) b shr 4 else b and 15
            }
            return Pair(buildHuff(w), start + 1 + bytes)
        }
        val compEnd = start + 1 + hb
        if (compEnd > end) fail()
        val (fse, used) = readFseTable(d, start + 1, compEnd, 255, 6)
        val back = Back(d, used, compEnd)
        var s1 = back.read(fse.accuracy)
        var s2 = back.read(fse.accuracy)
        val out = ArrayList<Int>()
        while (true) {
            out += fse.symbol[s1]
            s1 = fse.base[s1] + back.read(fse.nbBits[s1])
            if (back.overflow) { out += fse.symbol[s2]; break }
            out += fse.symbol[s2]
            s2 = fse.base[s2] + back.read(fse.nbBits[s2])
            if (back.overflow) { out += fse.symbol[s1]; break }
            if (out.size > 255) fail()
        }
        if (out.size > 255) fail()
        return Pair(buildHuff(out.toIntArray()), compEnd)
    }

    private fun huffStream(h: Huff, d: ByteArray, start: Int, end: Int, outCount: Int, out: ByteArray, outPos: Int) {
        val br = Back(d, start, end)
        for (i in 0 until outCount) {
            val idx = br.peek(h.maxBits)
            out[outPos + i] = h.symbol[idx].toByte()
            br.pos -= h.bits[idx]
        }
        if (br.pos != 0L) fail()
    }

    private class State {
        var huff: Huff? = null
        var ll: Fse? = null; var of: Fse? = null; var ml: Fse? = null
        var rep = intArrayOf(1, 4, 8)
    }

    fun decompress(data: ByteArray): ByteArray? = try { run(data) } catch (_: Fail) { null } catch (_: IndexOutOfBoundsException) { null }

    private fun le(d: ByteArray, p: Int, n: Int): Long { var v = 0L; for (i in 0 until n) v = v or ((d[p + i].toLong() and 0xFF) shl (8 * i)); return v }

    private fun run(d: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        var p = 0
        var frames = 0
        while (p < d.size) {
            if (d.size - p < 4) fail()
            val magic = le(d, p, 4)
            if (magic in 0x184D2A50L..0x184D2A5FL) { p += 8 + le(d, p + 4, 4).toInt(); continue }
            if (magic != 0xFD2FB528L) fail()
            p += 4
            val fhd = d[p++].toInt() and 0xFF
            val fcsFlag = fhd shr 6
            val single = (fhd shr 5) and 1
            val checksum = (fhd shr 2) and 1
            val dictFlag = fhd and 3
            if (dictFlag != 0) fail()
            if (single == 0) p += 1
            p += when (fcsFlag) { 0 -> if (single == 1) 1 else 0; 1 -> 2; 2 -> 4; else -> 8 }
            val st = State()
            val hist = ByteArrayOutputStream()
            var last = false
            while (!last) {
                val h = le(d, p, 3).toInt(); p += 3
                last = (h and 1) == 1
                val type = (h shr 1) and 3
                val size = h shr 3
                when (type) {
                    0 -> { hist.write(d, p, size); p += size }
                    1 -> { val b = d[p++].toInt(); repeat(size) { hist.write(b) } }
                    2 -> { block(d, p, p + size, st, hist); p += size }
                    else -> fail()
                }
                if (hist.size() > MAX_OUTPUT) fail()
            }
            if (checksum == 1) p += 4
            out.write(hist.toByteArray())
            frames++
        }
        if (frames == 0) fail()
        return out.toByteArray()
    }

    private fun block(d: ByteArray, start: Int, end: Int, st: State, hist: ByteArrayOutputStream) {
        var p = start
        // Literals section.
        val b0 = d[p].toInt() and 0xFF
        val ltype = b0 and 3
        val sf = (b0 shr 2) and 3
        val lits: ByteArray
        if (ltype <= 1) {
            val regen: Int
            when (sf) {
                0, 2 -> { regen = b0 shr 3; p += 1 }
                1 -> { regen = ((b0 shr 4) or ((d[p + 1].toInt() and 0xFF) shl 4)); p += 2 }
                else -> { regen = ((b0 shr 4) or ((d[p + 1].toInt() and 0xFF) shl 4) or ((d[p + 2].toInt() and 0xFF) shl 12)); p += 3 }
            }
            if (ltype == 0) { lits = d.copyOfRange(p, p + regen); p += regen }
            else { lits = ByteArray(regen) { d[p] }; p += 1 }
        } else {
            val hdr = le(d, p, 5)
            val streams: Int; val regen: Int; val comp: Int; val hlen: Int
            when (sf) {
                0 -> { streams = 1; regen = ((hdr shr 4) and 0x3FF).toInt(); comp = ((hdr shr 14) and 0x3FF).toInt(); hlen = 3 }
                1 -> { streams = 4; regen = ((hdr shr 4) and 0x3FF).toInt(); comp = ((hdr shr 14) and 0x3FF).toInt(); hlen = 3 }
                2 -> { streams = 4; regen = ((hdr shr 4) and 0x3FFF).toInt(); comp = ((hdr shr 18) and 0x3FFF).toInt(); hlen = 4 }
                else -> { streams = 4; regen = ((hdr shr 4) and 0x3FFFF).toInt(); comp = ((hdr shr 22) and 0x3FFFF).toInt(); hlen = 5 }
            }
            p += hlen
            val litEnd = p + comp
            if (litEnd > end) fail()
            var sp = p
            if (ltype == 2) { val (h, np) = readHuffTree(d, p, litEnd); st.huff = h; sp = np }
            val huff = st.huff ?: fail()
            lits = ByteArray(regen)
            if (streams == 1) {
                huffStream(huff, d, sp, litEnd, regen, lits, 0)
            } else {
                if (sp + 6 > litEnd) fail()
                val s1 = le(d, sp, 2).toInt(); val s2 = le(d, sp + 2, 2).toInt(); val s3 = le(d, sp + 4, 2).toInt()
                val a = sp + 6; val b = a + s1; val c = b + s2; val e = c + s3
                if (e > litEnd) fail()
                val per = (regen + 3) / 4
                val last = regen - 3 * per
                if (last < 0) fail()
                huffStream(huff, d, a, b, per, lits, 0)
                huffStream(huff, d, b, c, per, lits, per)
                huffStream(huff, d, c, e, per, lits, 2 * per)
                huffStream(huff, d, e, litEnd, last, lits, 3 * per)
            }
            p = litEnd
        }
        // Sequences section.
        var nbSeq = d[p++].toInt() and 0xFF
        if (nbSeq == 0) { hist.write(lits); return }
        if (nbSeq >= 128) {
            if (nbSeq < 255) { nbSeq = ((nbSeq - 128) shl 8) + (d[p++].toInt() and 0xFF) }
            else { nbSeq = (d[p].toInt() and 0xFF) + ((d[p + 1].toInt() and 0xFF) shl 8) + 0x7F00; p += 2 }
        }
        val modes = d[p++].toInt() and 0xFF
        fun table(mode: Int, prev: Fse?, norm: ShortArray, acc: Int, maxSym: Int, maxAcc: Int): Fse {
            return when (mode) {
                0 -> buildFse(norm, norm.size, acc)
                1 -> { val s = d[p++].toInt() and 0xFF; Fse(0, intArrayOf(s), intArrayOf(0), intArrayOf(0)) }
                2 -> { val (f, np) = readFseTable(d, p, end, maxSym, maxAcc); p = np; f }
                else -> prev ?: fail()
            }
        }
        val llT = table((modes shr 6) and 3, st.ll, llNorm, 6, 35, 9)
        val ofT = table((modes shr 4) and 3, st.of, ofNorm, 5, 31, 8)
        val mlT = table((modes shr 2) and 3, st.ml, mlNorm, 6, 52, 9)
        st.ll = llT; st.of = ofT; st.ml = mlT
        val br = Back(d, p, end)
        var sLl = br.read(llT.accuracy); var sOf = br.read(ofT.accuracy); var sMl = br.read(mlT.accuracy)
        val buf = hist.toByteArray().let { it }
        var cur = ByteArray(buf.size + 65536 + lits.size * 4 + 1024).also { buf.copyInto(it) }
        var len = buf.size
        fun ensure(extra: Int) { if (len + extra > cur.size) { if (len + extra > MAX_OUTPUT) fail(); cur = cur.copyOf(maxOf(cur.size * 2, len + extra)) } }
        var litPos = 0
        val rep = st.rep
        for (i in 0 until nbSeq) {
            val ofCode = ofT.symbol[sOf]; val mlCode = mlT.symbol[sMl]; val llCode = llT.symbol[sLl]
            if (mlCode > 52 || llCode > 35 || ofCode > 31) fail()
            val ofVal = (1 shl ofCode) + br.read(ofCode)
            val ml = mlBase[mlCode] + br.read(mlBits[mlCode])
            val ll = llBase[llCode] + br.read(llBits[llCode])
            val off: Int
            if (ofVal > 3) {
                off = ofVal - 3
                rep[2] = rep[1]; rep[1] = rep[0]; rep[0] = off
            } else {
                val idx = ofVal - 1 + (if (ll == 0) 1 else 0)
                off = if (idx == 3) rep[0] - 1 else rep[idx]
                if (off <= 0) fail()
                if (idx == 1) { val t = rep[1]; rep[1] = rep[0]; rep[0] = t }
                else if (idx == 2) { val t = rep[2]; rep[2] = rep[1]; rep[1] = rep[0]; rep[0] = t }
                else if (idx == 3) { rep[2] = rep[1]; rep[1] = rep[0]; rep[0] = off }
            }
            if (litPos + ll > lits.size) fail()
            ensure(ll + ml)
            System.arraycopy(lits, litPos, cur, len, ll); len += ll; litPos += ll
            if (off > len) fail()
            for (k in 0 until ml) { cur[len] = cur[len - off]; len++ }
            if (i != nbSeq - 1) {
                sLl = llT.base[sLl] + br.read(llT.nbBits[sLl])
                sMl = mlT.base[sMl] + br.read(mlT.nbBits[sMl])
                sOf = ofT.base[sOf] + br.read(ofT.nbBits[sOf])
            }
        }
        if (br.pos != 0L) fail()
        ensure(lits.size - litPos)
        System.arraycopy(lits, litPos, cur, len, lits.size - litPos); len += lits.size - litPos
        hist.reset()
        hist.write(cur, 0, len)
    }
}
