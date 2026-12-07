package com.omega.arabify

internal enum class GameEngine(val displayName: String) {
 UNITY("Unity"), UNREAL("Unreal Engine"), GODOT("Godot"),
 ANDROID("Android Native"), HTML5("HTML5 / Web"), UNKNOWN("غير معروف")
}
internal object EngineDetector {
 fun detect(paths: Collection<String>): GameEngine {
  val p=paths.map { it.lowercase() }
  if(p.any { it.contains("assets/bin/data/managed") || it.endsWith("globalgamemanagers") || it.endsWith("unityplayeractivity") || it.endsWith("libil2cpp.so") }) return GameEngine.UNITY
  if(p.any { it.contains("ue4game") || it.contains("unrealgame") || it.contains("/paks/") || it.endsWith(".pak") || it.endsWith(".ucas") || it.endsWith(".utoc") || it.endsWith("libue4.so") || it.endsWith("libunreal.so") }) return GameEngine.UNREAL
  if(godotEvidence(paths)!=null) return GameEngine.GODOT
  if(p.any { it.endsWith(".html") || it.endsWith(".js") || it.contains("www/") }) return GameEngine.HTML5
  if(p.any { it == "classes.dex" || it.matches(Regex("classes[0-9]+\\.dex")) }) return GameEngine.ANDROID
  return GameEngine.UNKNOWN
 }
 /**
  * The path that proves Godot, or null. Only real Godot artifacts count: the native runtime
  * (libgodot*.so), a .pck data pack, or project.binary. A folder or file that merely has
  * "godot" in its name does not.
  */
 fun godotEvidence(paths: Collection<String>): String? = paths.firstOrNull {
  val name=it.lowercase().substringAfterLast('/')
  (name.startsWith("libgodot") && name.endsWith(".so")) || name.endsWith(".pck") || name=="project.binary"
 }
 /**
  * Engine of a split set. The base APK of a Godot or Unity game often holds only the Java
  * launcher (so it scans as plain Android) while the engine files sit in an asset-pack split.
  * A specific engine found in any member wins over the generic Android label.
  */
 fun pickForSet(engines: List<GameEngine>): GameEngine =
  engines.firstOrNull { it != GameEngine.ANDROID && it != GameEngine.UNKNOWN } ?: engines.firstOrNull() ?: GameEngine.UNKNOWN
}
