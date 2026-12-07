package com.omega.arabify

import java.io.File
import kotlin.system.exitProcess

/**
 * Fills a Ren'Py project's generated translation files with Arabic.
 *
 * The developer's own pipeline produces the skeleton (`renpy.sh <project> translate <language>`);
 * this reads the files it wrote and rewrites only the literals, so the result drops straight into
 * the project's `game/tl/<language>/` directory.
 *
 * Usage: `renpyFill <projectDir> <language> <translations.tsv>`
 *
 * The TSV holds one `original<TAB>arabic` pair per line. Escapes `\n`, `\t` and `\\` are read, so a
 * long string with a line break can be written on one line. Blank lines and lines starting with `#`
 * are ignored. An original that matches no unit in the project is reported as unused rather than
 * silently dropped, because that is usually a stale glossary entry.
 */
internal object RenpyCli {
    /** Ren'Py ignores everything in the tl directory that is not a .rpy file, so this travels with the language. */
    const val REPORT_FILE = "arabify-report.txt"

    const val USAGE =
        "renpyFill <projectDir> <language> <translations.tsv> " +
            "[--font <path>] [--copy-font <ttf>] [--glossary <tsv>]"

    data class Translation(val original: String, val arabic: String)

    /** Runs the fill and returns the report lines; throws [IllegalArgumentException] on bad input. */
    fun run(args: List<String>): List<String> {
        val positional = args.takeWhile { !it.startsWith("--") }
        require(positional.size == 3) { USAGE }
        var copyFontFrom: File? = null
        var glossaryFile: File? = null
        var fontPath = RenpyArabicSetup.DEFAULT_FONT_PATH
        val flags = args.drop(positional.size)
        var flagIndex = 0
        while (flagIndex < flags.size) {
            val flag = flags[flagIndex]
            require(flagIndex + 1 < flags.size) { "$flag needs a value\n$USAGE" }
            when (flag) {
                "--copy-font" -> copyFontFrom = File(flags[flagIndex + 1])
                "--glossary" -> glossaryFile = File(flags[flagIndex + 1])
                "--font" -> fontPath = flags[flagIndex + 1]
                else -> throw IllegalArgumentException("unknown option $flag\n$USAGE")
            }
            flagIndex += 2
        }
        val project = File(positional[0])
        val language = positional[1]
        val translationsFile = File(positional[2])
        require(project.isDirectory) { "not a project directory: ${project.path}" }
        require(translationsFile.isFile) { "no translations file: ${translationsFile.path}" }
        require(language.matches(Regex("[a-z][a-z0-9_]*"))) { "not a language name: $language" }

        val translations = readTranslations(translationsFile)
        val tlDir = File(project, "game/tl/$language")
        require(tlDir.isDirectory) {
            "no $tlDir: run `renpy.sh ${project.name} translate $language` first, then fill what it wrote"
        }
        val files = tlDir.listFiles { file -> file.isFile && file.name.endsWith(".rpy") }
            ?.sortedBy { it.name }
            .orEmpty()
        require(files.isNotEmpty()) { "no .rpy files in $tlDir" }

        val texts = files.associateWith { it.readText() }
        val present = texts.values.flatMap { RenpyTranslation.parse(it) }.map { it.original }.toSet()

        val report = ArrayList<String>()
        val reasons = LinkedHashMap<String, Int>()
        val untranslated = ArrayList<String>()
        var units = 0
        var filled = 0
        for ((file, text) in texts) {
            val result = RenpyTranslation.fill(text) { translations[it] }
            if (result.entries == 0) continue
            file.writeText(result.text)
            units += result.entries
            filled += result.filled
            result.skipped.forEach {
                reasons.merge(it.reason.substringBefore(':'), 1, Int::plus)
                untranslated += "${file.name}:${it.line}\t${it.reason}\t${oneLine(it.original)}"
            }
            report += "${file.name}: ${result.entries} units, ${result.filled} filled, ${result.skipped.size} left"
        }
        report += "total: $units units, $filled filled, ${units - filled} left"
        reasons.forEach { (reason, count) -> report += "  left because $reason: $count" }
        val unused = translations.keys.count { it !in present }
        if (unused > 0) report += "unused translations (no unit matched): $unused"
        report += "wrote $tlDir"
        val glossaryRows = ArrayList<String>()
        glossaryFile?.let { file ->
            require(file.isFile) { "no glossary at ${file.path}" }
            val terms = RenpyGlossary.read(file)
            var used = 0
            val findings = ArrayList<RenpyGlossary.Finding>()
            files.forEach { file ->
                val (fileUsed, fileFindings) = RenpyGlossary.check(file.name, file.readText(), terms)
                used += fileUsed
                findings += fileFindings
            }
            report += "glossary: ${terms.size} terms, $used uses agree, ${findings.size} disagree"
            findings.forEach {
                val row = "${it.file}:${it.line}\t${it.term.english} -> ${it.term.arabic}\t${oneLine(it.actual)}"
                glossaryRows += row
                report += "  $row"
            }
        }
        if (untranslated.isNotEmpty() || glossaryRows.isNotEmpty()) {
            val reportFile = File(tlDir, REPORT_FILE)
            reportFile.writeText(
                buildString {
                    appendLine("# Arabify: $units units, $filled filled, ${units - filled} left untranslated")
                    appendLine("# file:line<TAB>reason<TAB>original")
                    untranslated.forEach { appendLine(it) }
                    if (glossaryRows.isNotEmpty()) {
                        appendLine("# glossary disagreements: file:line<TAB>term<TAB>actual")
                        glossaryRows.forEach { appendLine(it) }
                    }
                },
            )
            report += "wrote ${reportFile.path} with ${untranslated.size} untranslated strings and " +
                "${glossaryRows.size} glossary disagreements"
        }
        report += RenpyArabicSetup.write(project, language, fontPath, copyFontFrom).lines
        return report
    }

    /** `original<TAB>arabic` pairs, escapes read, later duplicates winning. */
    fun readTranslations(file: File): Map<String, String> {
        val map = LinkedHashMap<String, String>()
        file.forEachLine { line ->
            if (line.isBlank() || line.startsWith("#")) return@forEachLine
            val tab = line.indexOf('\t')
            require(tab > 0) { "line without a tab between original and Arabic: $line" }
            val original = unescape(line.substring(0, tab))
            map[original] = unescape(line.substring(tab + 1))
        }
        return map
    }

    /** One line per string, so a line break inside a long string cannot break the report's shape. */
    private fun oneLine(text: String): String =
        text.replace("\\", "\\\\").replace("\n", "\\n").replace("\t", "\\t")

    private fun unescape(value: String): String {
        val out = StringBuilder(value.length)
        var index = 0
        while (index < value.length) {
            val c = value[index]
            if (c != '\\' || index + 1 >= value.length) {
                out.append(c)
                index++
                continue
            }
            when (val next = value[index + 1]) {
                'n' -> out.append('\n')
                't' -> out.append('\t')
                '\\' -> out.append('\\')
                else -> out.append('\\').append(next)
            }
            index += 2
        }
        return out.toString()
    }
}

fun main(args: Array<String>) {
    // The report is Arabic, and a JVM launched from a build tool often defaults its stdout to
    // ASCII, which turns every reason into question marks. Print UTF-8 explicitly.
    val out = java.io.PrintStream(java.io.FileOutputStream(java.io.FileDescriptor.out), true, "UTF-8")
    val lines = try {
        RenpyCli.run(args.toList())
    } catch (error: IllegalArgumentException) {
        out.println("error: ${error.message}")
        exitProcess(2)
    }
    lines.forEach(out::println)
}
