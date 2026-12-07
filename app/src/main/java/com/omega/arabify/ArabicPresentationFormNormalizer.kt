package com.omega.arabify

import java.text.Normalizer

/**
 * Source Arabic that already arrived in presentation forms, and what to do before anything else touches it.
 *
 * A game that was pre-shaped by an earlier tool ships its Arabic as U+FB50..U+FEFF: visual-order ligature and
 * letter forms rather than base letters. Feed that to a shaper and it is shaped twice; feed it to a glossary and
 * nothing matches, because the glossary is written in base letters. So the normalisation belongs at the front of
 * the pipeline, before translation and before shaping.
 *
 * NFKC is applied to the presentation-form runs only, never to the whole string. That restriction is not a
 * performance detail: NFKC over a whole string also rewrites characters that carry meaning of their own
 * (① becomes 1, ﬁ becomes fi, ² becomes 2), and a normaliser that silently changes the player's text is a worse
 * bug than the one it fixes.
 *
 * Once this has run, [ArabicShapingPolicy] cannot fire `presentation_forms_wrong_for_engine` for that string: there
 * are no presentation forms left to hand a shaper. The two do not double-report the same input.
 */
internal object ArabicPresentationFormNormalizer {

    data class Result(
        val text: String,
        val changed: Boolean,
        /** How many runs of presentation forms were rewritten. */
        val runsRewritten: Int,
    )

    fun isPresentationForm(codePoint: Int): Boolean =
        codePoint in 0xFB50..0xFDFF || codePoint in 0xFE70..0xFEFF

    fun hasPresentationForms(text: String): Boolean = text.any { isPresentationForm(it.code) }

    fun normalize(text: String): Result {
        if (!hasPresentationForms(text)) return Result(text, false, 0)
        val out = StringBuilder(text.length)
        var index = 0
        var runs = 0
        while (index < text.length) {
            val codePoint = text.codePointAt(index)
            if (!isPresentationForm(codePoint)) {
                out.appendCodePoint(codePoint)
                index += Character.charCount(codePoint)
                continue
            }
            var end = index
            while (end < text.length) {
                val next = text.codePointAt(end)
                if (!isPresentationForm(next)) break
                end += Character.charCount(next)
            }
            out.append(Normalizer.normalize(text.substring(index, end), Normalizer.Form.NFKC))
            runs++
            index = end
        }
        val normalized = out.toString()
        return Result(normalized, normalized != text, runs)
    }

    /**
     * A flag, not a rejection: the normaliser is the fix, and the caller applies it. Reported so a run can say how
     * many strings arrived pre-shaped instead of quietly repairing them.
     */
    fun findings(text: String): List<ArabicIntegrityGate.Finding> {
        val result = normalize(text)
        if (!result.changed) return emptyList()
        return listOf(
            ArabicIntegrityGate.Finding(
                "source_presentation_forms_normalized",
                ArabicIntegrityGate.Severity.FLAG,
                "${result.runsRewritten} run(s) of U+FB50..U+FEFF rewritten to base letters",
            ),
        )
    }
}
