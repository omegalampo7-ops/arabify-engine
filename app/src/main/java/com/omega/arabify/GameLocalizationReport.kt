package com.omega.arabify

/**
 * The standard block a game's localization run writes into its report file.
 *
 * Why this exists: the Mindustry workflow built its report inline in its own instrumented test, so a second game had
 * no report shape to reuse and the demo page ended up claiming three games with one run behind it. This is the shape,
 * in one place: what was found, what was translated, what was skipped and why, what was repaired, which font was used,
 * and whether the signature verified. A game adds its own extra sections after this block.
 *
 * The keys are exactly the ones the existing workflow scripts parse (`translatedStrings=`, `skippedStrings=`,
 * `skipReasons=`, `repairedStrings=`, `repairReasons=`, `qualitySummary=`), so adopting it changes no parsing.
 */
internal object GameLocalizationReport {

    data class Counts(
        val gamePackage: String,
        val translationMode: String? = null,
        val slotEntry: String? = null,
        val translatedStrings: Int,
        val skippedStrings: Int,
        val skipReasons: Map<String, Int> = emptyMap(),
        val repairedStrings: Int? = null,
        val repairReasons: Map<String, Int> = emptyMap(),
        /** Whatever the slot localizer reported for the font step; kept as text so a game can say more than true/false. */
        val fontReplaced: String? = null,
        val fontReason: String? = null,
        /** The game font's licence status and the authority the merge rested on, so a client sees what it stood on. */
        val fontLicenceStatus: String? = null,
        val qualitySummary: String? = null,
        val signatureVerified: Boolean? = null,
    )

    /** The block, one `key=value` per line, in a stable order. Empty values are omitted rather than printed blank. */
    fun standard(counts: Counts): String = buildString {
        line("gamePackage", counts.gamePackage)
        counts.translationMode?.let { line("translationMode", it) }
        counts.slotEntry?.let { line("slotEntry", it) }
        line("translatedStrings", counts.translatedStrings.toString())
        line("skippedStrings", counts.skippedStrings.toString())
        line("skipReasons", reasons(counts.skipReasons))
        counts.repairedStrings?.let { line("repairedStrings", it.toString()) }
        line("repairReasons", reasons(counts.repairReasons))
        counts.fontReplaced?.let { line("fontReplaced", it) }
        counts.fontReason?.let { line("fontReason", it) }
        counts.fontLicenceStatus?.let { line("fontLicenceStatus", it) }
        counts.qualitySummary?.let { line("qualitySummary", it) }
        counts.signatureVerified?.let { line("signatureVerified", it.toString()) }
    }

    /** One named sample section, e.g. `flagSamplesLeftover:` followed by its lines. An empty list prints the header. */
    fun section(name: String, lines: List<String>): String =
        "$name:\n" + lines.joinToString("\n") + "\n"

    private fun reasons(map: Map<String, Int>): String =
        map.entries.sortedByDescending { it.value }.joinToString(", ") { (reason, count) -> "$reason:$count" }

    private fun StringBuilder.line(key: String, value: String) {
        append(key).append('=').append(value).append('\n')
    }
}
