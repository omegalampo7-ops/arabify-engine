package com.omega.arabify

/**
 * Explains the static TextMesh Pro atlas stage without implying that a
 * structurally patched APK has been visually validated inside the game.
 */
internal fun formatTmpStaticAtlasEvidence(report: AssetLocalizationReport): String? {
    val patched = report.tmpStaticAssetsPatched?.takeIf { it > 0 } ?: return null
    return "أطالس TextMesh Pro الثابتة: عُدّل $patched أصلًا. تحقق الملفات لا يثبت ظهور العربية داخل اللعبة."
}
