package com.omega.arabify

/**
 * Presentation forms (FB50-FDFF, FE70-FEFF) are a render-time workaround, and only for one kind of engine:
 * the one that does not shape Arabic itself. Handing them to an engine that does shape is a double
 * distortion (shaped text shaped again), and handing logical text to an engine that cannot shape leaves the
 * letters disconnected. So the same string is right for one engine and wrong for the other, and the engine's
 * capability is the thing that decides.
 *
 * The rule this encodes:
 * - engine shapes, text logical: correct.
 * - engine shapes, text in presentation forms: reject, this is the double-distortion case.
 * - engine does not shape, text in presentation forms: correct, but the conversion has to be flagged as a
 *   render step rather than written into the stored string.
 * - engine does not shape, text logical: flag that the render step is missing.
 */
object ArabicShapingPolicy {

    data class Finding(val code: String, val detail: String)

    fun hasPresentationForms(text: String): Boolean =
        text.any { it in '\uFB50'..'\uFDFF' || it in '\uFE70'..'\uFEFF' }

    /** The same check, taking the engine's declared capability instead of a hand-picked boolean. */
    internal fun check(text: String, capability: ArabicEngineShaping.Capability): List<Finding> =
        check(text, capability.shapesArabic)

    fun check(text: String, engineShapesArabic: Boolean): List<Finding> {
        val shaped = hasPresentationForms(text)
        return when {
            engineShapesArabic && shaped -> listOf(
                Finding("presentation_forms_wrong_for_engine", "engine shapes Arabic; presentation forms would distort twice"),
            )
            !engineShapesArabic && !shaped -> listOf(
                Finding("presentation_forms_needed_at_render", "engine does not shape Arabic; convert at render, never in the stored text"),
            )
            else -> emptyList()
        }
    }
}
