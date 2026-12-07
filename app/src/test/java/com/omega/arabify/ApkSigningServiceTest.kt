package com.omega.arabify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.KeyStore
import java.security.PrivateKey
import java.security.cert.X509Certificate
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

class ApkSigningServiceTest {
 @get:Rule val tmp = TemporaryFolder()

 private fun softwareKey(): Pair<PrivateKey, X509Certificate> {
  val ks = File(tmp.root, "k.p12")
  val keytool = File(System.getProperty("java.home"), "bin/keytool").absolutePath
  val p = ProcessBuilder(keytool, "-genkeypair", "-alias", "a", "-keyalg", "RSA", "-keysize", "2048",
   "-validity", "30", "-dname", "CN=test", "-storetype", "PKCS12", "-keystore", ks.absolutePath,
   "-storepass", "password1", "-keypass", "password1").redirectErrorStream(true).start()
  val out = p.inputStream.bufferedReader().readText()
  assertEquals(out, 0, p.waitFor())
  val store = KeyStore.getInstance("PKCS12").apply { ks.inputStream().use { load(it, "password1".toCharArray()) } }
  return (store.getKey("a", "password1".toCharArray()) as PrivateKey) to (store.getCertificate("a") as X509Certificate)
 }

 /** A split/asset-pack style APK: no AndroidManifest uses-sdk at all. */
 private fun splitLikeApk(): File {
  val f = File(tmp.root, "split.apk")
  ZipOutputStream(f.outputStream()).use { z ->
   z.putNextEntry(ZipEntry("AndroidManifest.xml")); z.write(manifestWithoutUsesSdk()); z.closeEntry()
   z.putNextEntry(ZipEntry("assets/app_version.json")); z.write("{\"v\":1}".toByteArray()); z.closeEntry()
  }
  return f
 }

 /** Smallest valid binary XML: a bare <manifest/> with no uses-sdk, like a real split. */
 private fun manifestWithoutUsesSdk(): ByteArray {
  val b = java.nio.ByteBuffer.allocate(512).order(java.nio.ByteOrder.LITTLE_ENDIAN)
  b.putShort(3).putShort(8).putInt(0)
  val pool = b.position()
  val str = "manifest"
  val poolSize = 28 + 4 + 2 + str.length * 2 + 2 + 2
  b.putShort(1).putShort(28).putInt(poolSize).putInt(1).putInt(0).putInt(0).putInt(28 + 4).putInt(0)
  b.putInt(0)
  b.putShort(str.length.toShort()); str.forEach { b.putShort(it.code.toShort()) }; b.putShort(0); b.putShort(0)
  b.putShort(0x102).putShort(16).putInt(36).putInt(1).putInt(-1).putInt(-1).putInt(0)
  b.putShort(0x14).putShort(0x14).putShort(0).putShort(0).putShort(0).putShort(0)
  b.putShort(0x103).putShort(16).putInt(24).putInt(1).putInt(-1).putInt(-1).putInt(0)
  b.putInt(4, b.position())
  return b.array().copyOf(b.position())
 }

 @Test fun signsApkWithoutMinSdkUsingSha256() {
  val (key, cert) = softwareKey()
  val out = File(tmp.root, "out.apk")
  ApkSigningService.signWith(key, cert, splitLikeApk(), out)
  ZipFile(out).use { z ->
   val sf = z.entries().asSequence().first { it.name.startsWith("META-INF/") && it.name.endsWith(".SF") }
   val text = z.getInputStream(sf).bufferedReader().readText()
   assertTrue(text, text.contains("SHA-256-Digest-Manifest"))
   assertTrue(text, !text.contains("SHA1-Digest-Manifest"))
  }
 }

 @Test fun signingMinSdkMatchesAppMinSdk() = assertEquals(31, ApkSigningService.SIGNING_MIN_SDK)

 @Test fun failureShowsTheWholeCauseChain() {
  val (key, cert) = softwareKey()
  val missing = File(tmp.root, "nope.apk")
  try {
   ApkSigningService.signWith(key, cert, missing, File(tmp.root, "o.apk"))
   fail("expected failure")
  } catch (e: Exception) {
   assertTrue(e.message, e.message!!.contains("nope.apk"))
  }
  val chain = ApkSigningService.rootCauseText(RuntimeException("outer", IllegalArgumentException("inner reason")))
  assertTrue(chain, chain.contains("RuntimeException: outer") && chain.contains("IllegalArgumentException: inner reason"))
 }
}
