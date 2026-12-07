package com.omega.arabify

import android.app.Activity
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Bundle
import android.widget.Toast
import com.android.apksig.ApkVerifier
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest

internal object ApkRestoreInstaller {
    private const val MAX_APK_COUNT = 64
    private const val MAX_APK_BYTES = 1_500L * 1024L * 1024L
    private const val MAX_TOTAL_BYTES = 3L * 1024L * 1024L * 1024L

    /**
     * Re-check the extracted set immediately before it enters PackageInstaller.
     * The archive hashes protect extraction; this second gate protects the gap
     * between extraction and installation and rejects mixed-signature sets.
     */
    internal fun validateBackup(context: Context, backup: VerifiedApkBackup) {
        require(isValidPackageName(backup.packageName)) { "اسم حزمة التطبيق غير صالح." }
        require(backup.apks.size in 1..MAX_APK_COUNT) { "عدد ملفات APK للاستعادة غير صالح." }
        require(backup.apks.first().name == "base.apk") { "ملف base.apk يجب أن يكون أول ملف في النسخة." }
        backup.apks.drop(1).forEachIndexed { index, apk ->
            val expectedName = "splits/split-%02d.apk".format(index + 1)
            require(apk.name == expectedName) { "ترتيب ملفات Split داخل النسخة غير صالح." }
        }
        require(backup.apks.map { it.name }.distinct().size == backup.apks.size) {
            "توجد أسماء APK مكررة داخل النسخة."
        }

        var totalBytes = 0L
        backup.apks.forEach { apk ->
            require(!Files.isSymbolicLink(apk.file.toPath())) { "ملف الاستعادة لا يجوز أن يكون رابطًا رمزيًا." }
            require(apk.file.isFile && apk.sizeBytes in 1..MAX_APK_BYTES && apk.file.length() == apk.sizeBytes) {
                "ملف الاستعادة غير موجود أو تغير حجمه: ${apk.name}"
            }
            totalBytes = Math.addExact(totalBytes, apk.sizeBytes)
            require(totalBytes <= MAX_TOTAL_BYTES) { "الحجم الإجمالي للنسخة يتجاوز 3GB." }
            require(
                apk.sha256.length == 64 &&
                    apk.sha256.all { it in '0'..'9' || it.lowercaseChar() in 'a'..'f' }
            ) { "قيمة SHA-256 غير صالحة: ${apk.name}" }
            require(ApkBackupManager.sha256(apk.file).equals(apk.sha256, ignoreCase = true)) {
                "تغير محتوى ملف الاستعادة بعد التحقق: ${apk.name}"
            }
        }

        val base = backup.apks.first()
        val baseInfo = context.packageManager.getPackageArchiveInfo(
            base.file.absolutePath,
            PackageManager.GET_SIGNING_CERTIFICATES
        ) ?: throw IllegalArgumentException("تعذر قراءة بيانات APK الأساسي.")
        require(baseInfo.packageName == backup.packageName) {
            "اسم الحزمة داخل base.apk لا يطابق بيانات النسخة الاحتياطية."
        }

        // PackageManager archive metadata describes only base.apk. Parse every
        // member manifest so mixed package/version sets and invalid split graphs
        // are rejected before PackageInstaller creates an install session.
        val splitIdentities = backup.apks.map { ApkSplitSetMetadata.read(it.file) }
        ApkSplitSetMetadata.validate(splitIdentities, backup.packageName)
        val baseIdentity = splitIdentities.first()
        require(baseInfo.longVersionCode == baseIdentity.longVersionCode) {
            "إصدار base.apk لا يطابق AndroidManifest داخل النسخة الاحتياطية."
        }
        if (backup.versionName != null) {
            require(baseInfo.versionName == backup.versionName) {
                "إصدار base.apk لا يطابق بيانات النسخة الاحتياطية."
            }
        }

        val expectedSigners = signerFingerprints(base.file)
        backup.apks.drop(1).forEach { apk ->
            require(signerFingerprints(apk.file) == expectedSigners) {
                "ملفات Split لا تستخدم نفس شهادة توقيع APK الأساسي."
            }
        }
    }

    private fun isValidPackageName(value: String): Boolean {
        val parts = value.split('.')
        return parts.size >= 2 && parts.all { part ->
            part.isNotEmpty() && part.all {
                it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it == '_'
            }
        }
    }

    private fun signerFingerprints(apk: File): Set<String> {
        val result = try {
            ApkVerifier.Builder(apk).build().verify()
        } catch (error: Exception) {
            throw IllegalArgumentException("تعذر التحقق من توقيع ${apk.name}.", error)
        }
        require(result.isVerified) {
            "توقيع APK غير صالح (${apk.name}): ${result.errors.joinToString("; ")}"
        }
        val fingerprints = result.signerCertificates.map { certificate ->
            MessageDigest.getInstance("SHA-256")
                .digest(certificate.encoded)
                .joinToString("") { "%02x".format(it) }
        }.toSet()
        require(fingerprints.isNotEmpty()) { "لم يتم العثور على شهادة توقيع في ${apk.name}." }
        return fingerprints
    }

    /**
     * Stage the whole set through the same app-owned PackageInstaller.Session
     * path used by the product. No shell-readable external-storage/FUSE copy
     * is required; each member is streamed into one atomic install session.
     */
    internal fun stageSession(context: Context, backup: VerifiedApkBackup): Int {
        validateBackup(context, backup)
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(backup.packageName)
            setInstallReason(PackageManager.INSTALL_REASON_USER)
            setSize(backup.apks.sumOf { it.sizeBytes })
        }
        val sessionId = installer.createSession(params)
        try {
            installer.openSession(sessionId).use { session ->
                backup.apks.forEach { apk ->
                    val name = apk.name.substringAfterLast('/')
                    val digest = MessageDigest.getInstance("SHA-256")
                    var copied = 0L
                    apk.file.inputStream().use { input ->
                        session.openWrite(name, 0, apk.sizeBytes).use { output ->
                            val buffer = ByteArray(64 * 1024)
                            while (true) {
                                val count = input.read(buffer)
                                if (count < 0) break
                                copied = Math.addExact(copied, count.toLong())
                                require(copied <= apk.sizeBytes) {
                                    "زاد حجم ملف الاستعادة أثناء التجهيز: ${apk.name}"
                                }
                                digest.update(buffer, 0, count)
                                output.write(buffer, 0, count)
                            }
                            require(copied == apk.sizeBytes) {
                                "تغير حجم ملف الاستعادة أثناء التجهيز: ${apk.name}"
                            }
                            session.fsync(output)
                        }
                    }
                    val stagedHash = digest.digest().joinToString("") { "%02x".format(it) }
                    require(stagedHash.equals(apk.sha256, ignoreCase = true)) {
                        "تغير محتوى ملف الاستعادة أثناء إرساله إلى PackageInstaller: ${apk.name}"
                    }
                }
            }
            return sessionId
        } catch (error: Exception) {
            runCatching { installer.abandonSession(sessionId) }
            throw error
        }
    }

    fun install(context: Context, backup: VerifiedApkBackup) {
        val installer = context.packageManager.packageInstaller
        val sessionId = stageSession(context, backup)
        try {
            installer.openSession(sessionId).use { session ->
                // Keep the mutable PackageInstaller callback on a private activity.
                // MainActivity is exported for the launcher and must never forward
                // an arbitrary EXTRA_INTENT supplied by another application.
                val callback = Intent(context, ApkRestoreStatusActivity::class.java)
                    .setAction(ACTION_INSTALL_STATUS)
                val pending = PendingIntent.getActivity(
                    context, sessionId, callback,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
                )
                session.commit(pending.intentSender)
            }
        } catch (error: Exception) {
            runCatching { installer.abandonSession(sessionId) }
            throw error
        }
    }

    const val ACTION_INSTALL_STATUS = "com.omega.arabify.ACTION_INSTALL_STATUS"
}

/**
 * PackageInstaller returns a confirmation Intent through the mutable PendingIntent.
 * This callback is deliberately non-exported; additionally, only an explicit
 * component belonging to a system installer package is allowed to be launched.
 */
internal class ApkRestoreStatusActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val callback = intent
        if (callback.action != ApkRestoreInstaller.ACTION_INSTALL_STATUS) {
            finish()
            return
        }

        android.util.Log.i(
            "ApkRestore",
            "install status=${callback.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)} " +
                "message=${callback.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)}"
        )

        when (callback.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> launchSystemConfirmation(callback)
            PackageInstaller.STATUS_SUCCESS -> {
                Toast.makeText(this, "تم تثبيت النسخة الاحتياطية بنجاح.", Toast.LENGTH_LONG).show()
                finish()
            }
            else -> {
                val message = callback.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
                    ?: "تعذر تثبيت النسخة الاحتياطية."
                Toast.makeText(this, message, Toast.LENGTH_LONG).show()
                finish()
            }
        }
    }

    private fun launchSystemConfirmation(callback: Intent) {
        @Suppress("DEPRECATION")
        val confirmation = callback.getParcelableExtra(Intent.EXTRA_INTENT) as? Intent
        // PMS scopes the confirmation by package only
        // (PackageInstallerSession.sendPendingUserActionIntent calls
        // intent.setPackage(...) and never sets a component), so resolve the
        // target ourselves before the trust check.
        val targetPackage = confirmation?.`package`
            ?: confirmation?.resolveActivity(packageManager)?.packageName
        val installerFlags = targetPackage?.let { packageName ->
            runCatching { packageManager.getApplicationInfo(packageName, 0).flags }.getOrNull()
        }
        if (confirmation == null || targetPackage == null || installerFlags == null ||
            !isTrustedInstallerConfirmation(targetPackage, installerFlags)
        ) {
            Toast.makeText(this, "رفض فتح شاشة تثبيت غير موثوقة.", Toast.LENGTH_LONG).show()
            finish()
            return
        }

        try {
            startActivity(confirmation)
        } catch (_: Exception) {
            Toast.makeText(this, "تعذر فتح تأكيد تثبيت النسخة الاحتياطية.", Toast.LENGTH_LONG).show()
        } finally {
            finish()
        }
    }
}

internal fun isTrustedInstallerConfirmation(componentPackageName: String?, applicationFlags: Int): Boolean {
    if (componentPackageName.isNullOrBlank()) return false
    val systemFlags = ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP
    return applicationFlags and systemFlags != 0
}
