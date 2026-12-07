package com.omega.arabify

/**
 * Compact, content-free map of an APK for diagnosis: names, sizes and the first bytes
 * (magic) of a few important entries. No file contents or strings are included.
 */
internal object ApkStructureSummary {
 data class Entry(val path: String, val size: Long, val compressedSize: Long)

 private const val MAX_CHARS = 4500
 private val interesting = Regex("(?i).*(\\.pck|\\.so|\\.dex|\\.arsc|\\.translation|\\.csv|\\.po|\\.mo|\\.gdc|\\.gde|\\.res|\\.tres|\\.import|\\.dat|\\.bundle|\\.pak|project\\.binary|AndroidManifest\\.xml)$")

 fun hex(b: ByteArray): String = b.joinToString(" ") { "%02x".format(it) }

 /** Godot pack header: "GDPC" then pack format, major, minor, patch (little-endian ints). */
 fun godotPackHeader(head: ByteArray): String? {
  if (head.size < 20 || String(head, 0, 4, Charsets.ISO_8859_1) != "GDPC") return null
  fun i(o: Int) = (head[o].toInt() and 255) or ((head[o + 1].toInt() and 255) shl 8) or ((head[o + 2].toInt() and 255) shl 16) or ((head[o + 3].toInt() and 255) shl 24)
  return "GDPC packFormat=${i(4)} engine=${i(8)}.${i(12)}.${i(16)}"
 }

 fun build(label: String, entries: List<Entry>, readHead: (String) -> ByteArray?): String {
  val sb = StringBuilder()
  sb.appendLine("== $label: ${entries.size} ملف، ${entries.sumOf { it.size }} bytes")
  sb.appendLine("-- حسب الامتداد (العدد/الحجم):")
  entries.groupBy { it.path.substringAfterLast('/', it.path).substringAfterLast('.', "(none)").lowercase() }
   .entries.sortedByDescending { e -> e.value.sumOf { it.size } }.take(14)
   .forEach { (ext, l) -> sb.appendLine("$ext: ${l.size} / ${l.sumOf { it.size }}") }
  sb.appendLine("-- حسب المجلد:")
  entries.groupBy { it.path.split('/').dropLast(1).take(3).joinToString("/").ifEmpty { "/" } }
   .entries.sortedByDescending { e -> e.value.sumOf { it.size } }.take(20)
   .forEach { (dir, l) -> sb.appendLine("$dir: ${l.size} / ${l.sumOf { it.size }}") }
  sb.appendLine("-- ملفات مهمة وأكبر الملفات (الحجم، المجموع المضغوط، أول بايتات):")
  val picked = (entries.filter { interesting.matches(it.path) && !it.path.startsWith("res/") }
   + entries.sortedByDescending { it.size }.take(20)).distinctBy { it.path }.take(45)
  for (e in picked) {
   if (sb.length > MAX_CHARS) { sb.appendLine("… (اختُصر)"); break }
   val head = try { readHead(e.path) } catch (_: Exception) { null }
   val pack = head?.let { godotPackHeader(it) }
   sb.appendLine("${e.path} | ${e.size} | ${e.compressedSize} | ${head?.take(8)?.toByteArray()?.let(::hex) ?: "-"}" + (pack?.let { " | $it" } ?: ""))
  }
  return sb.toString()
 }
}
