package com.omega.arabify

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.StandardCopyOption

internal data class UnitySceneTextPatchReport(
    val pathId: Long,
    val oldObjectBytes: Long,
    val newObjectBytes: Long,
    val deltaBytes: Long,
    val shiftedObjectCount: Int,
)

/**
 * Bounded writer that replaces the m_Text string of one UI-text MonoBehaviour
 * inside a standalone SerializedFile scene (level0, level1, ...). This is the
 * write half of Unity Mono scene coverage: real Mono games keep their UI
 * strings here, not in TextAssets.
 *
 * MonoBehaviour objects carry no embedded TypeTree in release builds, so the
 * field span is not schema-walked: the entry must come from
 * [UnityMonoBehaviourSceneText.scanSceneText], and the writer re-verifies that
 * the scanned value still sits at the recorded offset before touching anything.
 *
 * Safety contract mirrors UnityTextAssetSerializedPatcher:
 * - Only the target object's bytes change; every other object payload is
 *   byte-compared against the source after writing.
 * - The object table is patched in place (target byteSize, later byteStarts
 *   shifted by the delta); the delta is padded to a multiple of 4 so following
 *   objects keep their 4-byte alignment; header.fileSize is updated.
 * - The output is written to a temporary sibling, fully re-inspected and
 *   verified, and only then atomically moved into place.
 */
internal object UnityMonoBehaviourSceneTextWriter {
    private const val MONO_BEHAVIOUR_CLASS_ID = 114
    private const val MAX_REPLACEMENT_BYTES = 64 * 1024
    private const val MAX_DELTA_BYTES = 8L * 1024L * 1024L

    fun patchText(
        input: File,
        output: File,
        header: UnitySerializedHeader,
        typeTable: UnitySerializedTypeTable,
        objectTable: UnitySerializedObjectTable,
        entry: UnityMonoBehaviourSceneText.SceneTextEntry,
        replacement: String,
    ): UnitySceneTextPatchReport {
        require(input.isFile) { "ملف المشهد الأصلي غير موجود." }
        require(input.canonicalFile != output.canonicalFile) { "لا يمكن الكتابة فوق ملف المشهد نفسه، حتى عبر مسار بديل." }
        require(header.fileSize == input.length()) { "حجم SerializedFile لا يطابق ترويسة الملف." }
        require(replacement.isNotEmpty()) { "النص البديل فارغ." }
        val replacementBytes = replacement.toByteArray(Charsets.UTF_8)
        require(replacementBytes.size <= MAX_REPLACEMENT_BYTES) { "النص البديل يتجاوز الحد الآمن." }
        require(isPlainText(replacement)) { "النص البديل يحتوي محارف تحكم غير مسموحة." }
        require(header.endian == "little" || header.endian == "big")
        val order = if (header.endian == "little") ByteOrder.LITTLE_ENDIAN else ByteOrder.BIG_ENDIAN

        val target = objectTable.objects.singleOrNull { it.pathId == entry.pathId }
            ?: error("لم يتم العثور على كائن MonoBehaviour المطلوب داخل جدول الكائنات.")
        val classId = UnityTextAssetReader.findTypeRecord(header, typeTable, target)?.classId
            ?: target.classId
        require(classId == MONO_BEHAVIOUR_CLASS_ID) { "الكائن المطلوب ليس MonoBehaviour." }
        require(target.byteStart == entry.byteStart && target.byteSize == entry.byteSize) {
            "جدول الكائنات تغيّر منذ فحص المشهد؛ أُوقفت العملية."
        }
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

        // Re-verify the scanned field: the recorded offset must still hold the
        // scanned value, otherwise the write target is not provably m_Text.
        require(entry.textFieldOffset in 0..(payload.size - 4)) { "إزاحة حقل النص خارج حجم الكائن." }
        val oldLength = ByteBuffer.wrap(payload, entry.textFieldOffset, 4).order(order).int
        val oldDataOffset = entry.textFieldOffset + 4
        require(oldLength in 1..(payload.size - oldDataOffset)) { "طول النص القديم غير صالح عند الإزاحة المسجلة." }
        val oldBytes = payload.copyOfRange(oldDataOffset, oldDataOffset + oldLength)
        require(String(oldBytes, Charsets.UTF_8) == entry.value) {
            "النص عند الإزاحة المسجلة لا يطابق نتيجة الفحص؛ أُوقفت العملية."
        }
        val oldEndAbsolute = absoluteObjectOffset + oldDataOffset.toLong() + oldLength
        val oldPadding = ((4L - (oldEndAbsolute % 4L)) % 4L).toInt()
        val oldFieldEnd = oldDataOffset + oldLength + oldPadding
        require(oldFieldEnd <= payload.size) { "حشوة محاذاة النص القديم تتجاوز حجم الكائن." }

        val newPayload = buildPatchedPayload(
            payload, entry.textFieldOffset, oldFieldEnd, replacementBytes, absoluteObjectOffset, order
        )
        val delta = newPayload.size.toLong() - target.byteSize
        require(Math.abs(delta) <= MAX_DELTA_BYTES) { "فرق حجم الكائن يتجاوز الحد الآمن." }
        val newFileSize = Math.addExact(header.fileSize, delta)

        val entries = UnityTextAssetSerializedPatcher.locateObjectEntryFields(header, typeTable, metadata, order)
        require(entries.size == objectTable.objects.size) { "تعذر مطابقة جدول الكائنات مع مواضع الحقول." }
        val patchedMetadata = UnityTextAssetSerializedPatcher.patchObjectTable(
            metadata, entries, target, newPayload.size.toLong(), delta, order
        )

        val report = UnitySceneTextPatchReport(
            pathId = entry.pathId,
            oldObjectBytes = target.byteSize,
            newObjectBytes = newPayload.size.toLong(),
            deltaBytes = delta,
            shiftedObjectCount = objectTable.objects.count { it.byteStart > target.byteStart },
        )

        val outputParent = output.absoluteFile.parentFile
            ?: error("مجلد الملف الناتج غير صالح.")
        require(outputParent.isDirectory || outputParent.mkdirs()) {
            "تعذر تجهيز مجلد الملف الناتج."
        }
        val temporaryOutput = Files.createTempFile(
            outputParent.toPath(), ".arabify-scene-", ".tmp"
        ).toFile()
        try {
            UnityTextAssetSerializedPatcher.writePatchedFile(
                input, temporaryOutput, header, newFileSize, patchedMetadata,
                absoluteObjectOffset, target.byteSize, newPayload
            )
            verifyPatchedFile(
                input, temporaryOutput, header, objectTable, target,
                entry.textFieldOffset, oldFieldEnd, replacementBytes,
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
        replacementBytes: ByteArray,
        absoluteObjectOffset: Long,
        order: ByteOrder,
    ): ByteArray {
        val out = java.io.ByteArrayOutputStream(payload.size + replacementBytes.size + 16)
        out.write(payload, 0, lengthPrefixOffset)
        out.write(ByteBuffer.allocate(4).order(order).putInt(replacementBytes.size).array(), 0, 4)
        out.write(replacementBytes, 0, replacementBytes.size)
        val afterTextAbsolute = absoluteObjectOffset + lengthPrefixOffset + 4L + replacementBytes.size
        val textPadding = ((4L - (afterTextAbsolute % 4L)) % 4L).toInt()
        repeat(textPadding) { out.write(0) }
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
        replacementBytes: ByteArray,
        newObjectSize: Long,
        delta: Long,
        order: ByteOrder,
    ) {
        val inspection = output.inputStream().use {
            UnitySerializedFileInspector.inspect(it, output.length())
        } ?: error("فشل التحقق: تعذر فحص ملف المشهد الناتج.")
        require(inspection.objectTable != null) { "فشل التحقق: جدول كائنات الملف الناتج غير مقروء." }
        val newObjects = inspection.objectTable.objects
        require(newObjects.size == objectTable.objects.size) { "فشل التحقق: عدد الكائنات تغيّر." }

        objectTable.objects.forEachIndexed { index, old ->
            val new = newObjects[index]
            require(new.pathId == old.pathId) { "فشل التحقق: ترتيب الكائنات تغيّر." }
            if (old.pathId == target.pathId) {
                require(new.byteStart == old.byteStart && new.byteSize == newObjectSize) {
                    "فشل التحقق: حجم الكائن الهدف لم يُحدّث."
                }
            } else {
                val expectedStart = if (old.byteStart > target.byteStart) old.byteStart + delta else old.byteStart
                require(new.byteStart == expectedStart && new.byteSize == old.byteSize) {
                    "فشل التحقق: إزاحة كائن آخر غير صحيحة."
                }
            }
        }

        // Re-read the target: bytes before the field and after the old field end
        // must be identical, and the new length-prefixed string must decode to
        // the replacement exactly.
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
        ) { "فشل التحقق: بايتات ما قبل حقل النص تغيّرت." }
        val newLength = ByteBuffer.wrap(newPayload, lengthPrefixOffset, 4).order(order).int
        require(newLength == replacementBytes.size) { "فشل التحقق: طول النص المكتوب غير صحيح." }
        val newDataOffset = lengthPrefixOffset + 4
        require(
            newPayload.copyOfRange(newDataOffset, newDataOffset + newLength)
                .contentEquals(replacementBytes)
        ) { "فشل التحقق: النص المكتوب لا يطابق البديل." }
        val newEndAbsolute = newAbsoluteOffset + newDataOffset.toLong() + newLength
        val newPadding = ((4L - (newEndAbsolute % 4L)) % 4L).toInt()
        val newFieldEnd = newDataOffset + newLength + newPadding
        require(
            newPayload.copyOfRange(newFieldEnd, newPayload.size)
                .contentEquals(oldPayload.copyOfRange(oldFieldEnd, oldPayload.size))
        ) { "فشل التحقق: الحقول التالية للنص تغيّرت." }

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

    private fun isPlainText(value: String): Boolean = value.none { character ->
        character == '\u0000' ||
            (character.isISOControl() && character !in setOf('\n', '\r', '\t'))
    }
}
