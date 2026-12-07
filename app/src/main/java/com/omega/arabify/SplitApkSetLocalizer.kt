package com.omega.arabify

import android.content.Context
import android.content.pm.ApplicationInfo
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Rebuilds every member of a split APK set (base + config splits) so the whole
 * set can be re-signed with one key and installed in a single session.
 *
 * Every member is rebuilt through the same ZIP policy even when it holds no
 * translatable text, because every APK in a split set must carry the SAME
 * signer: once one member is re-signed, an untouched sibling that keeps its
 * original signature would break the install. Rebuilding also strips stale
 * META-INF signatures from every member, so the device signing step starts
 * from a clean unsigned set.
 *
 * Translation is tolerant per member; the set fails only when NO member
 * contains translatable text. Signing and the install session stay on the
 * device path (ApkSigningService / ApkRestoreInstaller).
 */
internal object SplitApkSetLocalizer {

    private const val MAX_SET_MEMBERS = 64

    data class MemberReport(
        val sourceName: String,
        val outputApk: File,
        val report: AssetLocalizationReport,
        val transformed: Boolean
    )

    data class SetReport(val members: List<MemberReport>) {
        val anyTransformed: Boolean get() = members.any { it.transformed }
        val stringsTranslated: Int get() = members.sumOf { it.report.stringsTranslated }
        val stringsSkipped: Int get() = members.sumOf { it.report.stringsSkipped }
    }

    suspend fun localizeSet(
        inputApks: List<File>,
        outputDir: File,
        onProgress: (Int, Int) -> Unit = { _, _ -> },
        tx: suspend (String) -> String
    ): SetReport = rebuildSetAtomically(inputApks, outputDir) { apk, out ->
        val report = AndroidAssetLocalizer.transformToUnsignedApk(
            apk, out,
            onProgress = onProgress, requireTranslations = false, tx = tx
        )
        report to (report.stringsTranslated > 0)
    }

    /**
     * JVM-pure resources (values-ar) variant: every member is tried with the
     * resources.arsc transform first (writes an -ar config for string,
     * plurals and string-array entries). A member whose table is missing or
     * holds no translatable default strings falls back to the tolerant asset
     * text rebuild, and a member with neither is still rebuilt unsigned so the
     * whole set can share one signer. The set fails only when NO member
     * translated anything.
     */
    suspend fun transformResourceSetToUnsigned(
        inputApks: List<File>,
        outputDir: File,
        onProgress: (Int, Int) -> Unit = { _, _ -> },
        tx: suspend (String) -> String
    ): SetReport = rebuildSetAtomically(inputApks, outputDir) { apk, out ->
        transformResourceMember(apk, out, onProgress, tx)
    }

    /**
     * Build every member in a private sibling directory and publish the complete
     * set with one same-filesystem atomic directory move. A failed member, a
     * cancellation, or a set with no translations must never leave a partial
     * "base.apk + split" directory that a later install could mistake as complete.
     *
     * The destination must be absent or empty; existing user data is never
     * replaced. Inputs are checked for symlinks and duplicate canonical paths
     * before any output is created.
     */
    private suspend fun rebuildSetAtomically(
        inputApks: List<File>,
        outputDir: File,
        transformMember: suspend (File, File) -> Pair<AssetLocalizationReport, Boolean>
    ): SetReport {
        require(inputApks.isNotEmpty()) { "مجموعة Split فارغة." }
        require(inputApks.size <= MAX_SET_MEMBERS) { "عدد ملفات Split يتجاوز الحد الآمن (64)." }

        val canonicalInputs = inputApks.map { apk ->
            require(!Files.isSymbolicLink(apk.toPath())) { "لا يجوز استخدام رابط رمزي كملف APK داخل مجموعة Split." }
            require(apk.isFile && apk.length() > 0L) { "ملف APK مفقود أو فارغ: ${apk.name}" }
            apk.canonicalPath
        }
        require(canonicalInputs.distinct().size == canonicalInputs.size) {
            "تحتوي مجموعة Split على ملف APK مكرر."
        }

        require(!Files.isSymbolicLink(outputDir.toPath())) { "مجلد إخراج مجموعة Split لا يجوز أن يكون رابطًا رمزيًا." }
        val outputRoot = outputDir.canonicalFile
        val parent = outputRoot.parentFile
            ?: throw IllegalArgumentException("مجلد إخراج مجموعة Split لا يملك مجلدًا أبًا صالحًا.")
        require(parent.mkdirs() || parent.isDirectory) { "تعذر إنشاء مجلد العمل لمجموعة Split." }

        if (outputRoot.exists()) {
            require(outputRoot.isDirectory) { "مسار إخراج مجموعة Split موجود وليس مجلدًا." }
            require(outputRoot.listFiles()?.isEmpty() == true) {
                "مجلد إخراج مجموعة Split يحتوي بيانات سابقة؛ لن نستبدلها."
            }
        }

        val stagingDir = Files.createTempDirectory(
            parent.toPath(),
            ".${outputRoot.name}.staging-"
        ).toFile()
        var published = false
        try {
            val stagedMembers = inputApks.mapIndexed { index, apk ->
                val name = if (index == 0) "base.apk" else "split_%02d.apk".format(index)
                val stagedApk = File(stagingDir, name)
                require(stagedApk.canonicalFile.parentFile == stagingDir.canonicalFile) {
                    "مسار ملف Split المؤقت غير آمن."
                }
                val (report, transformed) = transformMember(apk, stagedApk)
                require(stagedApk.isFile && stagedApk.length() > 0L) {
                    "لم ينتج ملف APK صالحًا أثناء إعادة بناء عضو Split: ${apk.name}"
                }
                MemberReport(apk.name, stagedApk, report, transformed)
            }

            require(stagedMembers.any { it.transformed }) {
                "لم يتم العثور على نصوص قابلة للترجمة في أي ملف من مجموعة Split."
            }

            val finalMembers = stagedMembers.map { member ->
                val finalApk = File(outputRoot, member.outputApk.name)
                member.copy(
                    outputApk = finalApk,
                    report = member.report.copy(outputApk = finalApk)
                )
            }
            if (outputRoot.exists()) {
                require(outputRoot.delete()) { "تعذر تجهيز مجلد إخراج مجموعة Split للنشر." }
            }
            Files.move(stagingDir.toPath(), outputRoot.toPath(), StandardCopyOption.ATOMIC_MOVE)
            published = true
            return SetReport(finalMembers)
        } finally {
            if (!published) stagingDir.deleteRecursively()
        }
    }

    private suspend fun transformResourceMember(
        apk: File,
        out: File,
        onProgress: (Int, Int) -> Unit,
        tx: suspend (String) -> String
    ): Pair<AssetLocalizationReport, Boolean> {
        try {
            val report = AndroidResourceLocalizer.transformEnglishStringsToUnsigned(
                apk, out, tx, onProgress
            )
            return AssetLocalizationReport(
                report.packageName,
                filesDiscovered = 1,
                filesTranslated = 1,
                stringsTranslated = report.translatedStrings,
                stringsSkipped = report.skippedStrings + report.existingArabicStrings,
                outputApk = out
            ) to true
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // No resource table or no translatable default strings: fall back
            // to the tolerant asset-text rebuild so the member still shares
            // the set's single signer.
            val report = AndroidAssetLocalizer.transformToUnsignedApk(
                apk, out, onProgress = onProgress, requireTranslations = false, tx = tx
            )
            return report to (report.stringsTranslated > 0)
        }
    }

    /**
     * Device-side resources orchestration: transform the whole set tolerantly,
     * then sign every member with the persisted app key.
     */
    suspend fun localizeAndSignResourceSet(
        context: Context,
        inputApks: List<File>,
        workDir: File,
        translator: OfflineArabicTranslator,
        onProgress: (Int, Int) -> Unit = { _, _ -> }
    ): Pair<SetReport, List<File>> {
        val setReport = transformResourceSetToUnsigned(
            inputApks, File(workDir, "unsigned"), onProgress
        ) { value -> translator.translateEnglishToArabic(value) }
        val signed = signSet(context, setReport, File(workDir, "signed"))
        return setReport to signed
    }

    /**
     * Device-side orchestration: rebuild the whole set tolerantly, then sign
     * every member with the persisted app key. Native libraries need no flag
     * resolution: DEFLATED .so entries keep their install-time extraction
     * semantics and STORED entries are re-aligned by ApkZipEntryPolicy, so a
     * rebuilt member installs exactly like its original.
     */
    suspend fun localizeAndSignSet(
        context: Context,
        inputApks: List<File>,
        workDir: File,
        translator: OfflineArabicTranslator,
        godotFonts: ((SelectableFont) -> ByteArray)? = null,
        godotFontLicences: ((SelectableFont) -> String?)? = null,
        onProgress: (Int, Int) -> Unit = { _, _ -> }
    ): Pair<SetReport, List<File>> {
        val tx: suspend (String) -> String = { value -> translator.translateEnglishToArabic(value) }
        val setReport = if (godotFonts == null) localizeSet(
            inputApks, File(workDir, "unsigned"), onProgress, tx
        ) else rebuildSetAtomically(inputApks, File(workDir, "unsigned")) { apk, out ->
            // Godot 3 .gdc stage first; a member with nothing it can translate takes the generic text rebuild.
            val gd = Godot3GdscMemberLocalizer.transform(
                apk, out, godotFonts, godotFontLicences,
                spaceProbe = { dir -> StoragePreflight.availableBytes(context, dir) },
                tx = tx,
            )
            if (gd != null) gd.first to true else {
                val report = AndroidAssetLocalizer.transformToUnsignedApk(
                    apk, out, onProgress = onProgress, requireTranslations = false, tx = tx
                )
                report to (report.stringsTranslated > 0)
            }
        }
        val signed = signSet(context, setReport, File(workDir, "signed"))
        return setReport to signed
    }

    /**
     * Signs every rebuilt member with the app key. The key is persisted in
     * AndroidKeyStore, so all members share one signer - the hard requirement
     * for installing a split set. Device-only (AndroidKeyStore); covered by
     * the CI emulator path, not JVM tests.
     */
    fun signSet(context: Context, setReport: SetReport, signedDir: File): List<File> {
        signedDir.mkdirs()
        return setReport.members.map { member ->
            val signed = File(signedDir, member.outputApk.name)
            ApkSigningService.signAndVerify(context, member.outputApk, signed)
            signed
        }
    }
}
