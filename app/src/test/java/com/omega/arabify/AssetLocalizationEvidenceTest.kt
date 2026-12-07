package com.omega.arabify

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AssetLocalizationEvidenceTest {
    private fun report(patched: Int?) = AssetLocalizationReport(
        packageName = null,
        filesDiscovered = 0,
        filesTranslated = 0,
        stringsTranslated = 0,
        stringsSkipped = 0,
        outputApk = File("unused.apk"),
        tmpStaticAssetsPatched = patched,
    )

    @Test
    fun absentOrZeroStaticAtlasChangesAreNotReportedAsSuccess() {
        assertNull(formatTmpStaticAtlasEvidence(report(null)))
        assertNull(formatTmpStaticAtlasEvidence(report(0)))
    }

    @Test
    fun patchedStaticAtlasesAreReportedWithTheVisualEvidenceBoundary() {
        val line = formatTmpStaticAtlasEvidence(report(5))
        assertEquals(
            "أطالس TextMesh Pro الثابتة: عُدّل 5 أصلًا. تحقق الملفات لا يثبت ظهور العربية داخل اللعبة.",
            line,
        )
        assertTrue(line!!.contains("لا يثبت ظهور العربية داخل اللعبة"))
    }
}
