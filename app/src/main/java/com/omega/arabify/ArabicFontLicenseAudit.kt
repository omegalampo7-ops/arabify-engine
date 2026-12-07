package com.omega.arabify

/**
 * Merging a font is a modification, and the SIL Open Font License restricts modification of a font that carries a
 * Reserved Font Name: the modified version may not keep that name. A merged Amiri that still calls itself Amiri is
 * a licence violation whatever its filename says.
 *
 * The audit reads the licence text and the two family names and answers one question: may this merged font ship
 * under this name. It never answers "safe" from the font being open source, and it never answers "safe" at all
 * without licence text: a missing licence is `license_unverified`, because the scout has not read the licence of
 * Amiri, Noto or Cairo on our behalf and neither has this code.
 */
internal object ArabicFontLicenseAudit {

    enum class Severity { REJECT, FLAG }

    data class Finding(val code: String, val severity: Severity, val detail: String)

    /** `with Reserved Font Name "Amiri"`, `with Reserved Font Names 'A' and 'B'`, and the unquoted forms. */
    private val reservation = Regex(
        """with\s+Reserved\s+Font\s+Name[s]?\s+([^.\n;]+)""",
        RegexOption.IGNORE_CASE,
    )

    private val quoted = Regex("""["']([^"']+)["']""")

    /** The names the licence reserves, in the order they appear. Empty when the licence reserves none. */
    fun reservedFontNames(licenseText: String): List<String> {
        val names = LinkedHashSet<String>()
        for (match in reservation.findAll(licenseText)) {
            val tail = match.groupValues[1].trim()
            val quotedNames = quoted.findAll(tail).map { it.groupValues[1].trim() }.toList()
            if (quotedNames.isNotEmpty()) {
                quotedNames.forEach { names += it }
            } else {
                tail.split(",", " and ")
                    .map { it.trim().trim('.') }
                    .filter { it.isNotEmpty() }
                    .forEach { names += it }
            }
        }
        return names.toList()
    }

    /**
     * A merged font's family name when the licence reserves the original one. The OFL forbids the Reserved Font
     * Name from appearing in the modified version's name at all, so the original name is dropped rather than
     * suffixed: "Amiri Arabic" would still carry "Amiri" and is not a rename.
     */
    fun renamedFamily(originalFamily: String): String {
        require(originalFamily.isNotBlank()) { "a font family name is required" }
        return "Arabify Arabic"
    }

    fun assess(licenseText: String?, originalFamily: String, mergedFamily: String): List<Finding> {
        if (licenseText.isNullOrBlank()) {
            return listOf(
                Finding(
                    "license_unverified",
                    Severity.FLAG,
                    "no licence text for $originalFamily; a merged font may not ship until the licence is read",
                ),
            )
        }
        val reserved = reservedFontNames(licenseText)
        if (reserved.isEmpty()) return emptyList()
        val kept = reserved.firstOrNull { mergedFamily.contains(it, ignoreCase = true) }
            ?: return emptyList()
        return listOf(
            Finding(
                "reserved_font_name_not_renamed",
                Severity.REJECT,
                "$originalFamily reserves the name \"$kept\"; the merged font must be renamed (for example " +
                    "\"${renamedFamily(originalFamily)}\") before it is distributed",
            ),
        )
    }
}
