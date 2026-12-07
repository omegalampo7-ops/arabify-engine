package com.omega.arabify

/**
 * Approximate Arabic shaper for engines with no shaping/bidi (libGDX bitmap
 * text and similar). Logical text -> contextual Presentation Forms-B glyphs
 * -> visual (left-to-right) order. Approximation only: no kerning, no mark
 * positioning, simplified bidi (RTL base, Latin/digit runs kept in order).
 * Placeholders ({0}, %s, %1$d, \n) are kept intact and never mirrored.
 */
internal object ArabicShaper {
    // base -> [isolated, final, initial, medial]; right-joining letters have two forms.
    private val forms: Map<Int, IntArray> = buildMap {
        fun r(base: Int, iso: Int) = put(base, intArrayOf(iso, iso + 1))
        fun d(base: Int, iso: Int) = put(base, intArrayOf(iso, iso + 1, iso + 2, iso + 3))
        put(0x0621, intArrayOf(0xFE80))
        r(0x0622, 0xFE81); r(0x0623, 0xFE83); r(0x0624, 0xFE85); r(0x0625, 0xFE87)
        d(0x0626, 0xFE89); r(0x0627, 0xFE8D); d(0x0628, 0xFE8F); r(0x0629, 0xFE93)
        d(0x062A, 0xFE95); d(0x062B, 0xFE99); d(0x062C, 0xFE9D); d(0x062D, 0xFEA1); d(0x062E, 0xFEA5)
        r(0x062F, 0xFEA9); r(0x0630, 0xFEAB); r(0x0631, 0xFEAD); r(0x0632, 0xFEAF)
        d(0x0633, 0xFEB1); d(0x0634, 0xFEB5); d(0x0635, 0xFEB9); d(0x0636, 0xFEBD)
        d(0x0637, 0xFEC1); d(0x0638, 0xFEC5); d(0x0639, 0xFEC9); d(0x063A, 0xFECD)
        d(0x0641, 0xFED1); d(0x0642, 0xFED5); d(0x0643, 0xFED9); d(0x0644, 0xFEDD)
        d(0x0645, 0xFEE1); d(0x0646, 0xFEE5); d(0x0647, 0xFEE9); r(0x0648, 0xFEED)
        r(0x0649, 0xFEEF); d(0x064A, 0xFEF1)
    }
    private val lamAlef = mapOf(0x0622 to 0xFEF5, 0x0623 to 0xFEF7, 0x0625 to 0xFEF9, 0x0627 to 0xFEFB)

    /**
     * Every codepoint [toVisual] can emit: contextual presentation forms plus lam-alef
     * ligatures (isolated and final). A replacement/merge font must cover ALL of these or
     * glyphs silently vanish at rasterization (libGDX FreeType drops missing glyphs instead
     * of showing tofu). Tajawal, Cairo and Almarai omit the isolated forms (U+FE8D etc.) and
     * fail this requirement; Amiri, Noto Naskh and Rooyin cover the full set.
     */
    val emittedCodepoints: Set<Int> =
        forms.values.flatMap { it.asIterable() }.toSet() +
            lamAlef.values.flatMap { listOf(it, it + 1) }.toSet() + 0xFE80
    private val placeholder = Regex("""__ARABIFY_TOKEN_[A-Za-z0-9_]+__|\{[^}]*\}|%(\d+\$)?[-#+ 0,(]*\d*(\.\d+)?[sdfxXc%]|\\n|\n""")
    private val mirror = mapOf('(' to ')', ')' to '(', '[' to ']', ']' to '[', '<' to '>', '>' to '<', '«' to '»', '»' to '«')

    /**
     * Arabic combining marks, as ranges rather than one block. The first version of this covered only
     * U+064B..U+065F and U+0670, which is the harakat most text uses and nothing else: the Quranic signs
     * (U+0610..U+061A), the Arabic Extended-A marks (U+08D3..U+08FF) and the U+06D6..U+06ED group were all
     * treated as ordinary characters, so they broke joining and were reordered away from their base letter.
     * The list is Unicode data, not a guess, and it has to be regenerated when Unicode adds marks.
     */
    private val markRanges = intArrayOf(
        0x0610, 0x061A,
        0x064B, 0x065F,
        0x0670, 0x0670,
        0x06D6, 0x06DC,
        0x06DF, 0x06E4,
        0x06E7, 0x06E8,
        0x06EA, 0x06ED,
        0x08D3, 0x08E1,
        0x08E3, 0x08FF,
        0x10EF4, 0x10EF4,
        0x10EF6, 0x10EF6,
        0x10EF9, 0x10EF9,
    )

    internal fun isArabicMark(c: Int): Boolean {
        var i = 0
        while (i < markRanges.size) {
            if (c in markRanges[i]..markRanges[i + 1]) return true
            i += 2
        }
        return false
    }

    /** ZWJ asks the two letters around it to join; ZWNJ asks them not to. Only ZWNJ may break joining. */
    private fun isJoiner(c: Int) = c == 0x200D
    private fun isNonJoiner(c: Int) = c == 0x200C
    private fun isArabicLetter(c: Int) = forms.containsKey(c) || c == 0x0640
    private fun joinsNext(c: Int) = (forms[c]?.size ?: 0) == 4 || c == 0x0640   // can connect to following letter
    private fun joinsPrev(c: Int) = (forms[c]?.size ?: 0) >= 2 || c == 0x0640   // can connect to preceding letter

    fun containsArabic(text: String): Boolean = text.any { it.code in 0x0600..0x06FF }

    /** Shapes and reorders one string for visual rendering. Idempotence is NOT guaranteed; call once. */
    fun toVisual(text: String): String {
        if (!containsArabic(text)) return text
        return text.split("\n").joinToString("\n") { visualLine(it) }
    }

    private fun visualLine(line: String): String {
        // split into atomic segments: placeholders vs text
        val segs = ArrayList<Pair<String, Boolean>>() // text, isPlaceholder
        var last = 0
        for (m in placeholder.findAll(line)) {
            if (m.range.first > last) segs.add(line.substring(last, m.range.first) to false)
            segs.add(m.value to true)
            last = m.range.last + 1
        }
        if (last < line.length) segs.add(line.substring(last) to false)
        // shape text segments (joining does not cross placeholders)
        val shaped = segs.map { (t, ph) -> if (ph) t to true else shape(t) to false }
        // reverse overall order; inside each segment reverse RTL runs only
        val out = StringBuilder()
        for ((t, ph) in shaped.asReversed()) out.append(if (ph) t else reorder(t))
        return out.toString()
    }

    private fun shape(t: String): String {
        val cps = t.codePoints().toArray()
        val sb = StringBuilder()
        var i = 0
        fun prevJoins(): Boolean {  // previous base letter in `cps` before i connects forward
            var k = i - 1
            while (k >= 0 && (isArabicMark(cps[k]) || isJoiner(cps[k]))) k--
            return k >= 0 && joinsNext(cps[k])
        }
        while (i < cps.size) {
            val c = cps[i]
            if (!isArabicLetter(c)) { sb.appendCodePoint(c); i++; continue }
            // lam-alef ligature (skipping marks between is not handled; plain adjacency only)
            if (c == 0x0644 && i + 1 < cps.size && lamAlef.containsKey(cps[i + 1])) {
                val lig = lamAlef.getValue(cps[i + 1])
                sb.appendCodePoint(if (prevJoins()) lig + 1 else lig)
                i += 2; continue
            }
            if (c == 0x0640) { sb.appendCodePoint(c); i++; continue }
            val f = forms.getValue(c)
            val before = prevJoins() && joinsPrev(c)
            var k = i + 1
            while (k < cps.size && (isArabicMark(cps[k]) || isJoiner(cps[k]))) k++
            val after = k < cps.size && joinsPrev(cps[k]) && joinsNext(c)
            val idx = when {
                f.size == 1 -> 0
                before && after -> 3
                before -> 1
                after -> 2
                else -> 0
            }
            sb.appendCodePoint(f[minOf(idx, f.size - 1)])
            i++
        }
        return sb.toString()
    }

    private fun isRtl(c: Int) = c in 0x0600..0x06FF || c in 0xFB50..0xFDFF || c in 0xFE70..0xFEFF

    /**
     * RTL base: reverse whole text, then restore LTR (Latin/digit) runs. Marks stay after base glyphs.
     *
     * This walks code points, not UTF-16 code units. Reversing units split every supplementary-plane
     * character in half - an emoji, or the Arabic Extended-C marks (U+10EF4, U+10EF6, U+10EF9) - and produced
     * a string with unpaired surrogates, which renders as nothing or as replacement characters.
     */
    private fun reorder(t: String): String {
        val cps = t.codePoints().toArray()
        cps.reverse()
        val out = IntArray(cps.size)
        var written = 0
        var i = 0
        while (i < cps.size) {
            val cp = cps[i]
            if (Character.isLetterOrDigit(cp) && !isRtl(cp) && cp < 0x10000) {
                var j = i
                while (j < cps.size && Character.isLetterOrDigit(cps[j]) && !isRtl(cps[j]) && cps[j] < 0x10000) j++
                var k = j - 1
                while (k >= i) { out[written++] = cps[k]; k-- }
                i = j
            } else {
                out[written++] = mirror[cp.toChar()]?.code ?: cp
                i++
            }
        }
        // A mark comes before its base after the reversal; move each one after its base.
        var k = 0
        while (k < written - 1) {
            if (isArabicMark(out[k]) && !isArabicMark(out[k + 1])) {
                val m = out[k]; out[k] = out[k + 1]; out[k + 1] = m; k += 2
            } else k++
        }
        val sb = StringBuilder()
        for (idx in 0 until written) sb.appendCodePoint(out[idx])
        return sb.toString()
    }
}
