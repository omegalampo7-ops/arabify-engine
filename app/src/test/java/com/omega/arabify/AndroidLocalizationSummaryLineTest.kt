package com.omega.arabify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class AndroidLocalizationSummaryLineTest {
    private fun report(
        translated: Int,
        discovered: Int,
        existingArabic: Int,
        skipped: Int,
        reasons: Map<String, Int> = emptyMap(),
    ) = AndroidLocalizationReport(
        "com.example.game", discovered, translated, existingArabic, skipped, File("x.apk"), reasons,
    )

    @Test
    fun namesTheSkippedRemainderInsteadOfOnlyTheTotal() {
        val line = report(translated = 200, discovered = 322, existingArabic = 0, skipped = 122).summaryLine()
        assertTrue(line, line.contains("200 نصًا من 322"))
        assertTrue(line, line.contains("122 بقيت بلغتها الأصلية"))
    }

    @Test
    fun separatesAlreadyArabicFromUntranslated() {
        val line = report(translated = 200, discovered = 322, existingArabic = 20, skipped = 102).summaryLine()
        assertTrue(line, line.contains("20 عربي أصلًا"))
        assertTrue(line, line.contains("102 بقيت بلغتها الأصلية"))
    }

    @Test
    fun fullRunKeepsTheShortForm() {
        assertEquals(
            "اكتمل إنشاء الموارد العربية: 322 نصًا من 322",
            report(translated = 322, discovered = 322, existingArabic = 0, skipped = 0).summaryLine(),
        )
    }

    @Test
    fun reasonsAreLabelledAndOrderedByCount() {
        val line = report(
            translated = 200,
            discovered = 322,
            existingArabic = 0,
            skipped = 122,
            reasons = mapOf(
                "no_arabic_output" to 85,
                "placeholder_lost" to 17,
                "already_arabic_source" to 20,
            ),
        ).summaryReasonsLine()
        assertEquals("أسباب ترك النصوص: المترجم رجّع نفس النص: 85، نص عربي أصلًا: 20، متغيرات ضاعت: 17", line)
    }

    @Test
    fun unknownReasonKeepsItsRawKey() {
        val line = report(
            translated = 1,
            discovered = 2,
            existingArabic = 0,
            skipped = 1,
            reasons = mapOf("some_new_reason" to 1),
        ).summaryReasonsLine()
        assertEquals("أسباب ترك النصوص: some_new_reason: 1", line)
    }

    @Test
    fun noReasonsMeansNoLine() {
        assertNull(report(translated = 322, discovered = 322, existingArabic = 0, skipped = 0).summaryReasonsLine())
    }
}
