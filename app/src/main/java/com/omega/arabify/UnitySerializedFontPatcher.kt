package com.omega.arabify

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * One embedded font (classID 128 Font object with a non-empty m_FontData
 * ByteArray) found inside a standalone SerializedFile, for example
 * "unity default resources" where the Unity built-in Arial/Liberation Sans
 * lives. MonoBehaviour release payloads carry no TypeTree, and Font objects
 * vary across Unity versions, so the m_FontData span is located by a
 * validated sfnt signature scan instead of a version-specific field walk:
 * a candidate must carry a plausible little/big-endian length prefix and the
 * declared bytes must parse as a real font through [FontAnalyzer]. A payload
 * with zero or more than one valid candidate is reported as ambiguous and is
 * never written.
 */
internal data class UnityEmbeddedFont(
    val pathId: Long,
    val name: String,
    val lengthPrefixOffset: Int,
    val fontBytes: ByteArray,
    val profile: FontAnalyzer.FontProfile,
)

internal data class UnityFontPatchReport(
    val pathId: Long,
    val fontName: String,
    val oldFontBytes: Int,
    val newFontBytes: Int,
    val deltaBytes: Long,
    val shiftedObjectCount: Int,
)

/**
 * Replaces the m_FontData bytes of one embedded Font object, growing the
 * object payload when the merged font is larger. The safety contract mirrors
 * UnityMonoBehaviourSceneTextWriter:
 * - Only the target object's bytes change; every other object payload is
 *   byte-compared against the source after writing.
 * - The object table is patched in place (target byteSize, later byteStarts
 *   shifted by the delta); the delta is padded to a multiple of 4 so
 *   following objects keep their 4-byte alignment; header.fileSize is
 *   updated.
 * - The output is written to a temporary sibling, fully re-inspected and
 *   verified, and only then atomically moved into place.
 */
internal object UnitySerializedFontPatcher {
    private const val FONT_CLASS_ID = 128
    private const val MIN_FONT_BYTES = 64
    private const val MAX_FONT_BYTES = 32 * 1024 * 1024
    private const val MAX_PAYLOAD_BYTES = 64L * 1024L * 1024L
    private const val MAX_NAME_BYTES = 1024
    private const val MAX_DELTA_BYTES = 32L * 1024L * 1024L

    private val sfntMagics = listOf(
        byteArrayOf(0x00, 0x01, 0x00, 0x00), // TTF
        byteArrayOf(0x4F, 0x54, 0x54, 0x4F), // OTTO
        byteArrayOf(0x74, 0x72, 0x75, 0x65), // true
        byteArrayOf(0x77, 0x4F, 0x46, 0x46), // wOFF
    )

    fun scanEmbeddedFonts(
        file: File,
        header: UnitySerializedHeader,
        typeTable: UnitySerializedTypeTable,
        objectTable: UnitySerializedObjectTable,
    ): List<UnityEmbeddedFont> {
        require(header.endian == "little" || header.endian == "big")
        val order = if (header.endian == "little") ByteOrder.LITTLE_ENDIAN else ByteOrder.BIG_ENDIAN
        val fonts = ArrayList<UnityEmbeddedFont>()
        RandomAccessFile(file, "r").use { source ->
            require(source.length() == header.fileSize) { "حجم SerializedFile لا يطابق ترويسة الملف." }
            for (target in objectTable.objects) {
                val classId = UnityTextAssetReader.findTypeRecord(header, typeTable, target)?.classId
                    ?: target.classId
                if (classId != FONT_CLASS_ID) continue
                if (target.byteSize !in MIN_FONT_BYTES.toLong()..MAX_PAYLOAD_BYTES) continue
                val payload = ByteArray(target.byteSize.toInt())
                source.seek(target.absoluteDataOffset)
                source.readFully(payload)
                val font = locateEmbeddedFont(target.pathId, payload, order) ?: continue
                fonts.add(font)
            }
        }
        return fonts
    }

    /**
     * Finds the single m_FontData span in a Font payload, or null when the
     * object holds no embedded font (dynamic OS-resolved fonts) or the span
     * is ambiguous. Never throws on malformed data; ambiguity means skip.
     */
    private fun locateEmbeddedFont(
        pathId: Long,
        payload: ByteArray,
        order: ByteOrder,
    ): UnityEmbeddedFont? {
        var found: UnityEmbeddedFont? = null
        var i = 4
        while (i <= payload.size - 4) {
            val magic = matchMagic(payload, i)
            if (magic != null) {
                val length = ByteBuffer.wrap(payload, i - 4, 4).order(order).int
                if (length in MIN_FONT_BYTES..MAX_FONT_BYTES && i + length <= payload.size) {
                    val candidate = payload.copyOfRange(i, i + length)
                    val profile = try {
                        FontAnalyzer.analyze(candidate)
                    } catch (parseFailure: FontAnalyzer.FontParseException) {
                        null
                    }
                    if (profile != null) {
                        if (found != null) return null // ambiguous: more than one font span
                        found = UnityEmbeddedFont(
                            pathId = pathId,
                            name = readName(payload, order),
                            lengthPrefixOffset = i - 4,
                            fontBytes = candidate,
                            profile = profile,
                        )
                    }
                }
            }
            i++
        }
        return found
    }

    private fun matchMagic(payload: ByteArray, offset: Int): ByteArray? {
        for (magic in sfntMagics) {
            if (payload[offset] == magic[0] && payload[offset + 1] == magic[1] &&
                payload[offset + 2] == magic[2] && payload[offset + 3] == magic[3]
            ) {
                return magic
            }
        }
        return null
    }

    private fun readName(payload: ByteArray, order: ByteOrder): String {
        if (payload.size < 4) return ""
        val length = ByteBuffer.wrap(payload, 0, 4).order(order).int
        if (length !in 1..MAX_NAME_BYTES || 4 + length > payload.size) return ""
        return try {
            String(payload, 4, length, Charsets.UTF_8)
        } catch (decodeFailure: Exception) {
            ""
        }
    }

    fun patchEmbeddedFont(
        input: File,
        output: File,
        header: UnitySerializedHeader,
        typeTable: UnitySerializedTypeTable,
        objectTable: UnitySerializedObjectTable,
        font: UnityEmbeddedFont,
        mergedFontBytes: ByteArray,
    ): UnityFontPatchReport {
        require(input.isFile) { "ملف الخط الأصلي غير موجود." }
        require(input.canonicalFile != output.canonicalFile) { "لا يمكن الكتابة فوق ملف الخط نفسه، حتى عبر مسار بديل." }
        require(header.fileSize == input.length()) { "حجم SerializedFile لا يطابق ترويسة الملف." }
        require(mergedFontBytes.size in MIN_FONT_BYTES..MAX_FONT_BYTES) { "حجم الخط المدموج خارج الحد الآمن." }
        // The merged bytes must be a real font before they ever touch a file.
        FontAnalyzer.analyze(mergedFontBytes)
        require(header.endian == "little" || header.endian == "big")
        val order = if (header.endian == "little") ByteOrder.LITTLE_ENDIAN else ByteOrder.BIG_ENDIAN

        val target = objectTable.objects.singleOrNull { it.pathId == font.pathId }
            ?: error("لم يتم العثور على كائن الخط المطلوب داخل جدول الكائنات.")
        val classId = UnityTextAssetReader.findTypeRecord(header, typeTable, target)?.classId
            ?: target.classId
        require(classId == FONT_CLASS_ID) { "الكائن المطلوب ليس Font." }
        require(target.byteSize in 1L..Int.MAX_VALUE.toLong())
        val absoluteObjectOffset = Math.addExact(header.dataOffset, target.byteStart)
        require(absoluteObjectOffset == target.absoluteDataOffset)
        val payload = ByteArray(target.byteSize.toInt())
        val metadata = ByteArray(header.metadataSize.toInt())
        RandomAccessFile(input, "r").use { source ->
            require(source.length() == header.fileSize)
            source.seek(absoluteObjectOffset)
            source.readFully(payload)
            source.seek(header.headerSize.toLong())
            source.readFully(metadata)
        }

        // Re-verify the scanned span: the recorded offset must still hold the
        // scanned font, otherwise the write target is not provably m_FontData.
        require(font.lengthPrefixOffset in 0..(payload.size - 4)) { "إزاحة بيانات الخط خارج حجم الكائن." }
        val oldLength = ByteBuffer.wrap(payload, font.lengthPrefixOffset, 4).order(order).int
        val oldDataOffset = font.lengthPrefixOffset + 4
        require(oldLength in MIN_FONT_BYTES..(payload.size - oldDataOffset)) { "طول الخط القديم غير صالح عند الإزاحة المسجلة." }
        val oldBytes = payload.copyOfRange(oldDataOffset, oldDataOffset + oldLength)
        require(oldBytes.contentEquals(font.fontBytes)) {
            "الخط عند الإزاحة المسجلة لا يطابق نتيجة الفحص؛ أُوقفت العملية."
        }
        val oldEndAbsolute = absoluteObjectOffset + oldDataOffset.toLong() + oldLength
        val oldPadding = ((4L - (oldEndAbsolute % 4L)) % 4L).toInt()
        val oldFieldEnd = oldDataOffset + oldLength + oldPadding
        require(oldFieldEnd <= payload.size) { "حشوة محاذاة الخط القديم تتجاوز حجم الكائن." }

        val newPayload = buildPatchedPayload(
            payload, font.lengthPrefixOffset, oldFieldEnd, mergedFontBytes, absoluteObjectOffset, order
        )
        val delta = newPayload.size.toLong() - target.byteSize
        require(Math.abs(delta) <= MAX_DELTA_BYTES) { "فرق حجم الكائن يتجاوز الحد الآمن." }
        val newFileSize = Math.addExact(header.fileSize, delta)

        val entries = UnityTextAssetSerializedPatcher.locateObjectEntryFields(header, typeTable, metadata, order)
        require(entries.size == objectTable.objects.size) { "تعذر مطابقة جدول الكائنات مع مواضع الحقول." }
        val patchedMetadata = UnityTextAssetSerializedPatcher.patchObjectTable(
            metadata, entries, target, newPayload.size.toLong(), delta, order
        )

        val report = UnityFontPatchReport(
            pathId = font.pathId,
            fontName = font.name,
            oldFontBytes = oldLength,
            newFontBytes = mergedFontBytes.size,
            deltaBytes = delta,
            shiftedObjectCount = objectTable.objects.count { it.byteStart > target.byteStart },
        )

        val outputParent = output.absoluteFile.parentFile
            ?: error("مجلد الملف الناتج غير صالح.")
        require(outputParent.isDirectory || outputParent.mkdirs()) {
            "تعذر تجهيز مجلد الملف الناتج."
        }
        val temporaryOutput = Files.createTempFile(
            outputParent.toPath(), ".arabify-font-", ".tmp"
        ).toFile()
        try {
            UnityTextAssetSerializedPatcher.writePatchedFile(
                input, temporaryOutput, header, newFileSize, patchedMetadata,
                absoluteObjectOffset, target.byteSize, newPayload
            )
            verifyPatchedFile(
                input, temporaryOutput, header, objectTable, target,
                font.lengthPrefixOffset, oldFieldEnd, mergedFontBytes,
                newPayload.size.toLong(), delta, order
            )
            Files.move(
                temporaryOutput.toPath(),
                output.absoluteFile.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING
            )
            return report
        } finally {
            temporaryOutput.delete()
        }
    }

    private fun buildPatchedPayload(
        payload: ByteArray,
        lengthPrefixOffset: Int,
        oldFieldEnd: Int,
        mergedFontBytes: ByteArray,
        absoluteObjectOffset: Long,
        order: ByteOrder,
    ): ByteArray {
        val out = ByteArrayOutputStream(payload.size + mergedFontBytes.size + 16)
        out.write(payload, 0, lengthPrefixOffset)
        out.write(ByteBuffer.allocate(4).order(order).putInt(mergedFontBytes.size).array(), 0, 4)
        out.write(mergedFontBytes, 0, mergedFontBytes.size)
        val afterFontAbsolute = absoluteObjectOffset + lengthPrefixOffset + 4L + mergedFontBytes.size
        val fontPadding = ((4L - (afterFontAbsolute % 4L)) % 4L).toInt()
        repeat(fontPadding) { out.write(0) }
        out.write(payload, oldFieldEnd, payload.size - oldFieldEnd)
        val unpaddedDelta = out.size() - payload.size
        val deltaPadding = ((4 - (unpaddedDelta % 4)) % 4)
        repeat(deltaPadding) { out.write(0) }
        return out.toByteArray()
    }

    private fun verifyPatchedFile(
        input: File,
        output: File,
        header: UnitySerializedHeader,
        objectTable: UnitySerializedObjectTable,
        target: UnitySerializedObjectInfo,
        lengthPrefixOffset: Int,
        oldFieldEnd: Int,
        mergedFontBytes: ByteArray,
        newObjectSize: Long,
        delta: Long,
        order: ByteOrder,
    ) {
        val inspection = output.inputStream().use {
            UnitySerializedFileInspector.inspect(it, output.length())
        } ?: error("فشل التحقق: تعذر فحص ملف الخط الناتج.")
        require(inspection.objectTable != null) { "فشل التحقق: جدول كائنات الملف الناتج غير مقروء." }
        val newObjects = inspection.objectTable.objects
        require(newObjects.size == objectTable.objects.size) { "فشل التحقق: عدد الكائنات تغيّر." }

        objectTable.objects.forEachIndexed { index, old ->
            val new = newObjects[index]
            require(new.pathId == old.pathId) { "فشل التحقق: ترتيب الكائنات تغيّر." }
            if (old.pathId == target.pathId) {
                require(new.byteStart == old.byteStart && new.byteSize == newObjectSize) {
                    "فشل التحقق: حجم كائن الخط لم يُحدّث."
                }
            } else {
                val expectedStart = if (old.byteStart > target.byteStart) old.byteStart + delta else old.byteStart
                require(new.byteStart == expectedStart && new.byteSize == old.byteSize) {
                    "فشل التحقق: إزاحة كائن آخر غير صحيحة."
                }
            }
        }

        // Re-read the target: bytes before the font span and after the old
        // span end must be identical, and the new length-prefixed font must
        // equal the merged bytes exactly and parse as a real font.
        val newTarget = newObjects.single { it.pathId == target.pathId }
        val newAbsoluteOffset = Math.addExact(inspection.header.dataOffset, newTarget.byteStart)
        val newPayload = ByteArray(newTarget.byteSize.toInt())
        val oldPayload = ByteArray(target.byteSize.toInt())
        RandomAccessFile(output, "r").use { source ->
            source.seek(newAbsoluteOffset)
            source.readFully(newPayload)
        }
        RandomAccessFile(input, "r").use { source ->
            source.seek(target.absoluteDataOffset)
            source.readFully(oldPayload)
        }
        require(
            newPayload.copyOfRange(0, lengthPrefixOffset)
                .contentEquals(oldPayload.copyOfRange(0, lengthPrefixOffset))
        ) { "فشل التحقق: بايتات ما قبل بيانات الخط تغيّرت." }
        val newLength = ByteBuffer.wrap(newPayload, lengthPrefixOffset, 4).order(order).int
        require(newLength == mergedFontBytes.size) { "فشل التحقق: طول الخط المكتوب غير صحيح." }
        val newDataOffset = lengthPrefixOffset + 4
        val writtenFont = newPayload.copyOfRange(newDataOffset, newDataOffset + newLength)
        require(writtenFont.contentEquals(mergedFontBytes)) {
            "فشل التحقق: الخط المكتوب لا يطابق المدموج."
        }
        FontAnalyzer.analyze(writtenFont) // written bytes must parse as a real font
        val newEndAbsolute = newAbsoluteOffset + newDataOffset.toLong() + newLength
        val newPadding = ((4L - (newEndAbsolute % 4L)) % 4L).toInt()
        val newFieldEnd = newDataOffset + newLength + newPadding
        require(
            newPayload.copyOfRange(newFieldEnd, newPayload.size)
                .contentEquals(oldPayload.copyOfRange(oldFieldEnd, oldPayload.size))
        ) { "فشل التحقق: الحقول التالية للخط تغيّرت." }

        // Byte-compare every other object payload against the source file.
        val buffer = ByteArray(256 * 1024)
        RandomAccessFile(input, "r").use { oldFile ->
            RandomAccessFile(output, "r").use { newFile ->
                objectTable.objects.forEach { old ->
                    if (old.pathId == target.pathId) return@forEach
                    val oldStart = Math.addExact(header.dataOffset, old.byteStart)
                    val newStart = oldStart + (if (old.byteStart > target.byteStart) delta else 0L)
                    var remaining = old.byteSize
                    var offset = 0L
                    while (remaining > 0L) {
                        val chunk = minOf(remaining, buffer.size.toLong()).toInt()
                        val oldBytes = ByteArray(chunk)
                        oldFile.seek(oldStart + offset)
                        oldFile.readFully(oldBytes)
                        newFile.seek(newStart + offset)
                        newFile.readFully(buffer, 0, chunk)
                        require(oldBytes.contentEquals(buffer.copyOf(chunk))) {
                            "فشل التحقق: تغيّرت بايتات كائن غير مستهدف (pathId=${old.pathId})."
                        }
                        remaining -= chunk
                        offset += chunk
                    }
                }
            }
        }
    }
}
