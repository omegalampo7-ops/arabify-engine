package com.omega.arabify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ApkStructureSummaryTest {
 private fun le(vararg v: Int) = v.flatMap { listOf(it and 255, (it shr 8) and 255, 0, 0) }.map { it.toByte() }.toByteArray()

 @Test fun godotPackHeaderIsParsed() {
  val head = "GDPC".toByteArray() + le(2, 4, 3, 1)
  assertEquals("GDPC packFormat=2 engine=4.3.1", ApkStructureSummary.godotPackHeader(head))
 }

 @Test fun nonPackIsNotParsed() {
  assertNull(ApkStructureSummary.godotPackHeader("PK\u0003\u0004".toByteArray() + ByteArray(20)))
 }

 @Test fun summaryListsNamesSizesAndMagicButNoContent() {
  val secret = "TOP-SECRET-GAME-STRING"
  val entries = listOf(
   ApkStructureSummary.Entry("assets/main.pck", 5000, 4000),
   ApkStructureSummary.Entry("lib/arm64-v8a/libgodot_android.so", 9000, 3000),
   ApkStructureSummary.Entry("resources.arsc", 700, 300),
   ApkStructureSummary.Entry("res/drawable/a.png", 10, 10)
  )
  val text = ApkStructureSummary.build("base.apk", entries) { p ->
   if (p == "assets/main.pck") "GDPC".toByteArray() + le(2, 4, 3, 1) + secret.toByteArray() else byteArrayOf(0x7f, 0x45, 0x4c, 0x46)
  }
  assertTrue(text, text.contains("assets/main.pck | 5000 | 4000 | 47 44 50 43"))
  assertTrue(text, text.contains("engine=4.3.1"))
  assertTrue(text, text.contains("libgodot_android.so | 9000 | 3000 | 7f 45 4c 46"))
  assertTrue(text, !text.contains(secret))
 }

 @Test fun outputIsBounded() {
  val many = (1..5000).map { ApkStructureSummary.Entry("assets/dir$it/file$it.pck", it.toLong() * 10, it.toLong()) }
  val text = ApkStructureSummary.build("big.apk", many) { null }
  assertTrue(text.length.toString(), text.length < 9000)
 }
}
