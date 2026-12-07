package com.omega.arabify

import org.junit.Assert.fail
import org.junit.Test

/**
 * The census: what the A1/A11 gate rejects in the strings this repo actually holds, today. It is not a gate on the
 * glossaries - a reviewed entry that trips a token rule is a finding, and the point is to print it, not to fail on
 * it. The game tables are counted from the CI report, because their strings live in an APK built on an emulator.
 */
class TokenGateCensusTest {

    private data class Row(
        val origin: String,
        val english: String,
        val arabic: String,
        val brackets: TokenIntegrityGate.BracketSyntax,
    )

    /** Real strings the repo holds that carry tokens: the resource fixture a game is localized from. */
    private fun fixtureStrings(): List<String> {
        val file = java.io.File("src/test/resources/arscfixture/res/values/strings.xml")
        if (!file.isFile) return emptyList()
        return Regex("<(?:string|item)[^>]*>([^<]+)</(?:string|item)>")
            .findAll(file.readText())
            .map { it.groupValues[1].trim() }
            .filter { it.isNotEmpty() }
            .toList()
    }

    @Test
    fun censusOfTheStringsThisRepoHolds() {
        val rows = buildList {
            ArabicUiGlossary.reviewedTerms.forEach { (english, arabic) ->
                add(Row("ui-glossary", english, arabic, TokenIntegrityGate.BracketSyntax.BINDING))
            }
            MindustryGlossary.instance.terms.filter { it.ar.isNotBlank() }.forEach { term ->
                add(Row("mindustry-glossary", term.en, term.ar, TokenIntegrityGate.BracketSyntax.ENGINE_MARKUP))
            }
        }

        // A zero is only worth reporting if there was something to check. Every class has to appear at least once
        // across the corpus, or the census fails as vacuous instead of printing 0 and being read as clean.
        val corpus = rows.flatMap { listOf(it.english, it.arabic) } + fixtureStrings() + SeedCorpus.strings
        val uncovered = TokenIntegrityGate.TokenClass.entries.filter { cls ->
            corpus.none { text -> TokenIntegrityGate.extract(text).any { it.cls == cls } }
        }
        if (uncovered.isNotEmpty()) {
            fail("vacuous: nothing to check for " + uncovered.joinToString(", ") { "${it.id} (${it.label})" })
        }

        val rejected = rows.mapNotNull { row ->
            val failures = TokenIntegrityGate.check(row.english, row.arabic, row.brackets)
            if (failures.isEmpty()) null else row to failures
        }

        val byClass = rejected
            .flatMap { (_, failures) -> failures.map { it.cls } }
            .groupingBy { it }
            .eachCount()

        // What the older gates already catch on the same pairs, so a zero from the new gate is not read as "nothing
        // to see here": if the old gates are also silent, the glossaries are simply clean; if they are not, the
        // difference is what the new gate adds.
        val older = rows.mapNotNull { row ->
            val flags = buildList {
                addAll(TranslationQualityGate.review(row.english, row.arabic).flags)
                addAll(ArabicContentCoverage.check(row.english, row.arabic).map { it.code })
                addAll(ArabicStyleLint.lint(row.arabic).findings.map { it.code })
                addAll(ArabicSpellingGate.check(row.arabic).map { it.code })
                addAll(ArabicTagGuard.check(row.english, row.arabic).let { guard -> guard.spacing.map { "A14_tag_spacing" } })
            }
            if (flags.isEmpty()) null else row to flags
        }

        println(
            buildString {
                appendLine("A1+A11 census over the strings this repo holds")
                appendLine("scanned=${rows.size} rejected=${rejected.size}")
                appendLine("pairs that carry any token at all=" + rows.count { TokenIntegrityGate.extract(it.english, it.brackets).isNotEmpty() })
                appendLine("older gates: flagged=${older.size} " + older.flatMap { it.second }.groupingBy { it }.eachCount())
                appendLine(
                    "by class: " + TokenIntegrityGate.TokenClass.entries.joinToString(", ") { cls ->
                        "${cls.id} ${cls.label}=${byClass[cls] ?: 0}"
                    },
                )
                rejected.take(10).forEach { (row, failures) ->
                    appendLine(
                        "  ${row.origin} | ${row.english} -> ${row.arabic} | " +
                            failures.joinToString("; ") { "${it.code} expected=${it.expected} found=${it.found}" },
                    )
                }
            },
        )
    }
}
