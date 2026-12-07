package com.omega.arabify

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

internal data class BackupApk(val name: String, val file: File, val sha256: String, val sizeBytes: Long)
internal data class VerifiedApkBackup(val packageName: String, val appLabel: String, val versionName: String?, val apks: List<BackupApk>)

internal object ApkBackupManager {
    private const val MANIFEST = "manifest.json"
    private const val MAX_APK_BYTES = 1_500L * 1024L * 1024L
    private const val MAX_TOTAL_BYTES = 3L * 1024L * 1024L * 1024L
    private const val MAX_APK_COUNT = 64
    private const val MAX_MANIFEST_BYTES = 1024L * 1024L
    private const val MAX_ZIP_ENTRIES = MAX_APK_COUNT + 1
    const val MAX_ARCHIVE_BYTES = MAX_TOTAL_BYTES + 16L * 1024L * 1024L
    private const val MAX_CENTRAL_DIRECTORY_BYTES = 256L * 1024L
    private const val ZIP_EOCD_MIN_BYTES = 22
    private const val ZIP_EOCD_MAX_SEARCH_BYTES = ZIP_EOCD_MIN_BYTES + 65_535
    private const val ZIP_EOCD_SIGNATURE = 0x06054b50

    fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    fun createBackup(
        packageName: String,
        appLabel: String,
        versionName: String?,
        apkFiles: List<File>,
        output: File,
        trustedRoot: File? = null,
        spaceProbe: (File) -> Long = { it.usableSpace }
    ) {
        require(packageName.isNotBlank()) { "اسم حزمة التطبيق غير صالح." }
        require(apkFiles.isNotEmpty() && apkFiles.size <= MAX_APK_COUNT) { "عدد ملفات APK غير صالح." }
        require(apkFiles.all { it.isFile && it.length() in 1..MAX_APK_BYTES }) { "ملف APK مفقود أو يتجاوز الحد المسموح." }
        val total = apkFiles.sumOf { it.length() }
        require(total <= MAX_TOTAL_BYTES) { "الحجم الإجمالي للنسخة الاحتياطية يتجاوز 3GB." }
        val outputPath = output.toPath().toAbsolutePath().normalize()
        val outputParent = outputPath.parent ?: error("مسار النسخة الاحتياطية غير صالح.")
        requireNoSymbolicLinks(outputParent, "مسار النسخة الاحتياطية يحتوي على رابط رمزي غير آمن.", trustedRoot?.toPath())
        Files.createDirectories(outputParent)
        // The temporary ZIP and its verification extraction coexist until the
        // atomic replacement succeeds, so reserve space for both worst cases.
        requireSufficientSpace(outputParent.toFile(), Math.multiplyExact(total, 2L), spaceProbe)
        requireNoSymbolicLinks(outputPath, "ملف النسخة الاحتياطية هدفه رابط رمزي غير آمن.", trustedRoot?.toPath())
        val canonicalOutput = output.absoluteFile.canonicalFile
        require(apkFiles.none { it.absoluteFile.canonicalFile == canonicalOutput }) {
            "لا يمكن حفظ النسخة الاحتياطية فوق ملف APK الأصلي."
        }

        val entries = apkFiles.mapIndexed { index, file ->
            val name = if (index == 0) "base.apk" else "splits/split-%02d.apk".format(index)
            BackupApk(name, file, sha256(file), file.length())
        }
        val manifest = JSONObject()
            .put("format", "ARABIFY_APK_BACKUP")
            .put("schemaVersion", 1)
            .put("packageName", packageName)
            .put("appLabel", appLabel)
            .put("versionName", versionName ?: JSONObject.NULL)
            .put("createdAtEpochMs", System.currentTimeMillis())
            .put("apks", JSONArray().apply {
                entries.forEach { item ->
                    put(JSONObject()
                        .put("entry", item.name)
                        .put("sizeBytes", item.sizeBytes)
                        .put("sha256", item.sha256))
                }
            })

        // Build and verify in private, unique siblings. The selected backup is
        // replaced only after the complete archive passes its manifest/hash checks.
        val verificationDir = Files.createTempDirectory(outputParent, ".arabify-verify-").toFile()
        try {
            val temporaryArchive = Files.createTempFile(outputParent, ".arabify-backup-", ".tmp").toFile()
            try {
                ZipOutputStream(FileOutputStream(temporaryArchive)).use { zip ->
                    zip.putNextEntry(ZipEntry(MANIFEST))
                    zip.write(manifest.toString().toByteArray(Charsets.UTF_8))
                    zip.closeEntry()
                    entries.forEach { item ->
                        zip.putNextEntry(ZipEntry(item.name))
                        FileInputStream(item.file).use { input -> input.copyTo(zip) }
                        zip.closeEntry()
                    }
                }

                val verified = extractAndVerify(temporaryArchive, verificationDir, trustedRoot)
                check(verified.packageName == packageName && verified.apks.size == apkFiles.size) {
                    "فشل التحقق النهائي من النسخة الاحتياطية."
                }
                requireNoSymbolicLinks(outputPath, "ملف النسخة الاحتياطية هدفه رابط رمزي غير آمن.", trustedRoot?.toPath())
                Files.move(
                    temporaryArchive.toPath(),
                    outputPath,
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING
                )
            } finally {
                temporaryArchive.delete()
            }
        } finally {
            verificationDir.deleteRecursively()
        }
    }

    fun extractAndVerify(
        archive: File,
        destination: File,
        trustedRoot: File? = null,
        spaceProbe: (File) -> Long = { it.usableSpace }
    ): VerifiedApkBackup {
        require(archive.isFile) { "ملف النسخة الاحتياطية غير موجود." }
        validateArchiveEnvelope(archive)
        val destinationPath = destination.toPath().toAbsolutePath().normalize()
        requireNoSymbolicLinks(destinationPath, "مجلد الاستعادة يحتوي على رابط رمزي غير آمن.", trustedRoot?.toPath())
        val destinationExisted = destination.exists()
        require(!destinationExisted || (destination.isDirectory && destination.list()?.isEmpty() == true)) {
            "مجلد الاستعادة موجود وغير فارغ."
        }
        require(destination.mkdirs() || destination.isDirectory) { "تعذر تجهيز مجلد الاستعادة." }
        try {
            return ZipFile(archive).use { zip ->
                require(zip.size() in 2..MAX_ZIP_ENTRIES) {
                    "عدد المدخلات داخل النسخة الاحتياطية يتجاوز الحد المسموح."
                }
                val zipNames = HashSet<String>(zip.size())
                val entries = zip.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    require(zipNames.add(entry.name)) { "مدخل مكرر داخل ملف النسخة الاحتياطية." }
                    require(!entry.isDirectory) { "المجلدات غير مسموحة داخل النسخة الاحتياطية." }
                }
                require(MANIFEST in zipNames) { "ملف النسخة الاحتياطية لا يحتوي على manifest." }
                val manifestEntry = zip.getEntry(MANIFEST)
                val manifestText = zip.getInputStream(manifestEntry).use { input ->
                    BoundedArchiveInput.readAll(input, MAX_MANIFEST_BYTES).toString(Charsets.UTF_8)
                }
                val manifest = JSONObject(manifestText)
                require(manifest.optString("format") == "ARABIFY_APK_BACKUP") { "صيغة النسخة الاحتياطية غير معروفة." }
                require(manifest.optInt("schemaVersion") == 1) { "إصدار النسخة الاحتياطية غير مدعوم." }
                val packageName = manifest.getString("packageName")
                require(packageName.matches(Regex("[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+"))) { "اسم الحزمة غير صالح." }
                val array = manifest.getJSONArray("apks")
                require(array.length() in 1..MAX_APK_COUNT) { "قائمة ملفات APK غير صالحة." }
                // Validate the declared extraction working set before creating any APK files.
                val declaredTotal = (0 until array.length()).fold(0L) { accumulated, index ->
                    val size = array.getJSONObject(index).getLong("sizeBytes")
                    require(size in 1..MAX_APK_BYTES) { "حجم APK في manifest غير صالح." }
                    val next = Math.addExact(accumulated, size)
                    require(next <= MAX_TOTAL_BYTES) { "الحجم الإجمالي للنسخة الاحتياطية أكبر من الحد." }
                    next
                }
                requireSufficientSpace(destination, declaredTotal, spaceProbe)
                var total = 0L
                val expectedEntries = linkedSetOf(MANIFEST)
                val verified = ArrayList<BackupApk>(array.length())
                for (index in 0 until array.length()) {
                    val item = array.getJSONObject(index)
                    val entryName = item.getString("entry")
                    require((index == 0 && entryName == "base.apk") || (index > 0 && entryName == "splits/split-%02d.apk".format(index))) {
                        "مسار ملف داخل النسخة الاحتياطية غير مسموح."
                    }
                    require(expectedEntries.add(entryName)) { "ملف مكرر داخل manifest." }
                    val expectedSize = item.getLong("sizeBytes")
                    require(expectedSize in 1..MAX_APK_BYTES) { "حجم APK في manifest غير صالح." }
                    total = Math.addExact(total, expectedSize)
                    require(total <= MAX_TOTAL_BYTES) { "الحجم الإجمالي للنسخة الاحتياطية أكبر من الحد." }
                    val source = zip.getEntry(entryName) ?: error("ملف APK مفقود من النسخة الاحتياطية: $entryName")
                    require(!source.isDirectory) { "مدخل APK غير صالح." }
                    val target = File(destination, entryName)
                    require(target.canonicalPath.startsWith(destination.canonicalPath + File.separator)) { "مسار استخراج غير آمن." }
                    target.parentFile?.mkdirs()
                    zip.getInputStream(source).use { input ->
                        FileOutputStream(target).use { output ->
                            val buffer = ByteArray(64 * 1024)
                            var copied = 0L
                            while (true) {
                                val count = input.read(buffer)
                                if (count < 0) break
                                copied = Math.addExact(copied, count.toLong())
                                require(copied <= expectedSize && copied <= MAX_APK_BYTES) { "حجم APK الفعلي تجاوز القيمة المسجلة." }
                                output.write(buffer, 0, count)
                            }
                            require(copied == expectedSize) { "حجم APK لا يطابق manifest." }
                        }
                    }
                    val actualHash = sha256(target)
                    require(item.getString("sha256").matches(Regex("[a-fA-F0-9]{64}"))) { "قيمة SHA-256 في manifest غير صالحة." }
                    require(actualHash.equals(item.getString("sha256"), ignoreCase = true)) {
                        "فشل التحقق من SHA-256 للملف $entryName."
                    }
                    verified += BackupApk(entryName, target, actualHash, expectedSize)
                }
                require(zipNames == expectedEntries) { "ملف ZIP يحتوي على مدخلات غير موثقة في manifest." }
                VerifiedApkBackup(
                    packageName = packageName,
                    appLabel = manifest.optString("appLabel", packageName),
                    versionName = manifest.optString("versionName").takeUnless { it == "null" || it.isBlank() },
                    apks = verified
                )
            }
        } catch (error: Exception) {
            if (destinationExisted) {
                destination.listFiles()?.forEach { it.deleteRecursively() }
            } else {
                destination.deleteRecursively()
            }
            throw error
        }
    }

    /**
     * Validate the ZIP envelope before ZipFile parses its central directory.
     * This prevents attacker-controlled entry counts or directory sizes from
     * causing large allocations before our normal per-entry limits run.
     */
    private fun validateArchiveEnvelope(archive: File) {
        val archiveLength = archive.length()
        require(archiveLength in ZIP_EOCD_MIN_BYTES.toLong()..MAX_ARCHIVE_BYTES) {
            "حجم ملف النسخة الاحتياطية يتجاوز الحد المسموح."
        }
        RandomAccessFile(archive, "r").use { input ->
            val tailSize = minOf(archiveLength, ZIP_EOCD_MAX_SEARCH_BYTES.toLong()).toInt()
            val tail = ByteArray(tailSize)
            input.seek(archiveLength - tailSize)
            input.readFully(tail)
            val buffer = ByteBuffer.wrap(tail).order(ByteOrder.LITTLE_ENDIAN)

            var eocdIndex = -1
            for (index in tail.size - ZIP_EOCD_MIN_BYTES downTo 0) {
                if (buffer.getInt(index) != ZIP_EOCD_SIGNATURE) continue
                val commentLength = buffer.getShort(index + 20).toInt() and 0xffff
                if (index + ZIP_EOCD_MIN_BYTES + commentLength == tail.size) {
                    eocdIndex = index
                    break
                }
            }
            require(eocdIndex >= 0) { "نهاية ملف ZIP غير صالحة." }

            val diskNumber = buffer.getShort(eocdIndex + 4).toInt() and 0xffff
            val centralDirectoryDisk = buffer.getShort(eocdIndex + 6).toInt() and 0xffff
            val entriesOnDisk = buffer.getShort(eocdIndex + 8).toInt() and 0xffff
            val totalEntries = buffer.getShort(eocdIndex + 10).toInt() and 0xffff
            val centralDirectorySize =
                buffer.getInt(eocdIndex + 12).toLong() and 0xffff_ffffL
            val centralDirectoryOffset =
                buffer.getInt(eocdIndex + 16).toLong() and 0xffff_ffffL

            require(totalEntries in 2..MAX_ZIP_ENTRIES) {
                "عدد المدخلات داخل النسخة الاحتياطية يتجاوز الحد المسموح."
            }
            require(diskNumber == 0 && centralDirectoryDisk == 0 && entriesOnDisk == totalEntries) {
                "ملفات ZIP متعددة الأقراص أو غير مدعومة."
            }
            require(centralDirectorySize in 1..MAX_CENTRAL_DIRECTORY_BYTES) {
                "حجم فهرس ZIP داخل النسخة الاحتياطية يتجاوز الحد المسموح."
            }

            val eocdOffset = archiveLength - tailSize + eocdIndex
            require(centralDirectoryOffset + centralDirectorySize == eocdOffset) {
                "حدود فهرس ZIP داخل النسخة الاحتياطية غير صالحة."
            }
        }
    }

    /**
     * Refuses the write before any file is created. The figure comes from [spaceProbe], which on
     * Android is [StoragePreflight] asking the platform, not the raw directory reading this used to
     * do, and the headroom is the one policy every writer shares.
     */
    private fun requireSufficientSpace(directory: File, requiredBytes: Long, spaceProbe: (File) -> Long) {
        val availableBytes = spaceProbe(directory)
        require(StoragePreflight.hasRoom(requiredBytes, availableBytes)) {
            StoragePreflight.shortageMessage(requiredBytes, availableBytes)
        }
    }

    /**
     * Rejects symbolic links on the path. On Android the app's own directories sit under
     * platform links (/data/user/0 is a link to /data/data), which the strict walk rejected,
     * so callers pass their own directory as [trustedRoot]: links above and at the root are
     * accepted, every segment below it must still be a real directory or file.
     */
    private fun requireNoSymbolicLinks(path: Path, message: String, trustedRoot: Path? = null) {
        val absolute = path.toAbsolutePath().normalize()
        val root = trustedRoot?.toAbsolutePath()?.normalize()
        if (root != null && absolute.startsWith(root)) {
            var current: Path = root
            for (segment in root.relativize(absolute)) {
                if (segment.toString().isEmpty()) continue
                current = current.resolve(segment)
                require(!Files.isSymbolicLink(current)) { message }
            }
            return
        }
        var current: Path = absolute.root ?: error(message)
        for (segment in absolute) {
            current = current.resolve(segment)
            require(!Files.isSymbolicLink(current)) { message }
        }
    }
}
