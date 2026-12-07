package com.omega.arabify

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.android.apksig.ApkSigner
import com.android.apksig.ApkVerifier
import java.io.File
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.cert.X509Certificate
import java.util.Date
import javax.security.auth.x500.X500Principal

internal object ApkSigningService {
 private const val KEY_ALIAS = "arabify_local_apk_signing_v1"

 /**
  * Minimum Android level the signed output must support. ARABIFY itself needs API 31, so every
  * device that can run this signer can verify SHA-256 signatures. Passing it explicitly stops
  * apksig from guessing an old level for APKs without a minSdk (split APKs and asset packs
  * carry no uses-sdk), which would pick SHA-1 and the Keystore key refuses SHA-1.
  */
 const val SIGNING_MIN_SDK = 31

 fun signAndVerify(context: Context, unsignedApk: File, signedApk: File) {
  require(unsignedApk.isFile) { "ملف APK غير الموقع غير موجود." }
  val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
  if (!keyStore.containsAlias(KEY_ALIAS)) generateSigningKey()
  val privateKey = keyStore.getKey(KEY_ALIAS, null) as? PrivateKey
   ?: error("تعذر الوصول إلى مفتاح توقيع ARABIFY.")
  val certificate = keyStore.getCertificate(KEY_ALIAS) as? X509Certificate
   ?: error("تعذر قراءة شهادة توقيع ARABIFY.")
  signWith(privateKey, certificate, unsignedApk, signedApk)
 }

 /** Key-agnostic signing core, so JVM tests can use a software key. */
 internal fun signWith(privateKey: PrivateKey, certificate: X509Certificate, unsignedApk: File, signedApk: File) {
  try {
   val signerConfig = ApkSigner.SignerConfig.Builder("ARABIFY", privateKey, listOf(certificate)).build()
   ApkSigner.Builder(listOf(signerConfig))
    .setInputApk(unsignedApk)
    .setOutputApk(signedApk)
    .setMinSdkVersion(SIGNING_MIN_SDK)
    .setV1SigningEnabled(true)
    .setV2SigningEnabled(true)
    .setV3SigningEnabled(true)
    .build()
    .sign()
  } catch (e: Exception) {
   throw IllegalStateException("فشل التوقيع (${unsignedApk.name}): " + rootCauseText(e), e)
  }
  val verification = ApkVerifier.Builder(signedApk).setMinCheckedPlatformVersion(SIGNING_MIN_SDK).build().verify()
  check(verification.isVerified) {
   "فشل التحقق من توقيع APK: " + verification.errors.joinToString("; ")
  }
 }

 /** apksig wraps the real failure; show every link of the chain so it is readable on the phone. */
 internal fun rootCauseText(e: Throwable): String {
  val parts = mutableListOf<String>()
  var t: Throwable? = e
  var depth = 0
  while (t != null && depth < 6) {
   parts += t.javaClass.simpleName + (t.message?.let { ": " + it.take(160) } ?: "")
   t = t.cause?.takeIf { it !== t }
   depth++
  }
  return parts.joinToString(" <- ")
 }

 private fun generateSigningKey() {
  val now = System.currentTimeMillis()
  val generator = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, "AndroidKeyStore")
  val spec = KeyGenParameterSpec.Builder(
   KEY_ALIAS,
   KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY
  )
   .setKeySize(2048)
   .setDigests(KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_SHA512)
   .setSignaturePaddings(KeyProperties.SIGNATURE_PADDING_RSA_PKCS1)
   .setCertificateSubject(X500Principal("CN=ARABIFY Local APK Signer"))
   .setCertificateSerialNumber(BigInteger.ONE)
   .setCertificateNotBefore(Date(now - 86_400_000L))
   .setCertificateNotAfter(Date(now + 3_650L * 86_400_000L))
   .build()
  generator.initialize(spec)
  generator.generateKeyPair()
 }
}
