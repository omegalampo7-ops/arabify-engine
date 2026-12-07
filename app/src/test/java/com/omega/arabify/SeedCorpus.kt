package com.omega.arabify

/**
 * The D7 seed strings, exposed so the census corpus cannot quietly lose its token coverage. The glossaries are short
 * labels with no tokens in them, so without these the census would scan sixty-odd strings, find nothing to check and
 * print a zero that reads like a clean bill.
 */
internal object SeedCorpus {
    val strings: List<String> = listOf(
        "Use <color=#F2E6BD>gold</color> now.",
        "%1\$s has %2\$d coins",
        "%s of %s",
        "{0} new messages",
        "Press [interact] to open",
        "Tom &amp; Jerry",
        "100%% done",
        "Line one\\nLine two\\t!",
        "Hello \${name}",
        // A real line break, not the two-character escape: class h is the newline itself.
        "one\ntwo",
    )
}
