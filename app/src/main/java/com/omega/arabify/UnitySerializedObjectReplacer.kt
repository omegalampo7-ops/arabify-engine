package com.omega.arabify

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Replaces the payload of one object in a SerializedFile and fixes the
 * object table, the later objects' offsets and the file size. Reuses the
 * offset-shift routines proven by the text and font patchers. The new
 * payload size may change freely: the object is zero-padded to the file's
 * object alignment (8 when every object starts on 8, else the call is
 * refused) so every later object keeps its alignment. The output is re-inspected and every
 * other object must still read back byte-identical, or nothing is written.
 */
internal object UnitySerializedObjectReplacer {
    fun replacePayload(
        input: File,
        output: File,
        header: UnitySerializedHeader,
        typeTable: UnitySerializedTypeTable,
        objectTable: UnitySerializedObjectTable,
        pathId: Long,
        newPayload: ByteArray,
    ): Boolean {
        if (input.canonicalFile == output.canonicalFile) return false
        if (header.fileSize != input.length()) return false
        if (header.endian != "little" && header.endian != "big") return false
        val order = if (header.endian == "little") ByteOrder.LITTLE_ENDIAN else ByteOrder.BIG_ENDIAN
        val target = objectTable.objects.singleOrNull { it.pathId == pathId } ?: return false
        if (newPayload.isEmpty() || target.byteSize !in 1L..Int.MAX_VALUE.toLong()) return false
        val align = 8L
        if (objectTable.objects.any { it.byteStart % align != 0L }) return false
        fun up(v: Long) = (v + align - 1) / align * align
        val oldEndAbsolute = header.dataOffset + target.byteStart + target.byteSize
        val isLast = objectTable.objects.none { it.byteStart > target.byteStart }
        val oldTotal = if (isLast) target.byteSize else up(target.byteSize)
        val newTotal = if (isLast) newPayload.size.toLong() else up(newPayload.size.toLong())
        val delta = newTotal - oldTotal
        if (Math.abs(delta) > 16L * 1024 * 1024 || oldEndAbsolute > header.fileSize) return false
        if (!isLast && header.dataOffset + target.byteStart + oldTotal > header.fileSize) return false
        val padded = newPayload.copyOf(newTotal.toInt())
        val absolute = Math.addExact(header.dataOffset, target.byteStart)
        if (absolute != target.absoluteDataOffset) return false
        val metadata = ByteArray(header.metadataSize.toInt())
        RandomAccessFile(input, "r").use {
            it.seek(header.headerSize.toLong()); it.readFully(metadata)
        }
        val entries = UnityTextAssetSerializedPatcher.locateObjectEntryFields(
            header, typeTable, metadata, order
        )
        if (entries.size != objectTable.objects.size) return false
        val patchedMetadata = UnityTextAssetSerializedPatcher.patchObjectTable(
            metadata, entries, target, newPayload.size.toLong(), delta, order
        )
        val parent = output.absoluteFile.parentFile ?: return false
        if (!parent.isDirectory && !parent.mkdirs()) return false
        val temp = Files.createTempFile(parent.toPath(), ".arabify-obj-", ".tmp").toFile()
        try {
            UnityTextAssetSerializedPatcher.writePatchedFile(
                input, temp, header, header.fileSize + delta, patchedMetadata,
                absolute, oldTotal, padded
            )
            // Verify: same objects, target payload replaced, all others identical.
            val inspection = temp.inputStream().use {
                UnitySerializedFileInspector.inspect(it, temp.length())
            } ?: return false
            val table = inspection.objectTable ?: return false
            if (table.objects.size != objectTable.objects.size) return false
            for (old in objectTable.objects) {
                val now = table.objects.singleOrNull { it.pathId == old.pathId } ?: return false
                val expected = if (old.pathId == pathId) newPayload
                else UnityMonoBehaviourSceneText.readPayload(input, old) ?: return false
                val actual = UnityMonoBehaviourSceneText.readPayload(temp, now) ?: return false
                if (!expected.contentEquals(actual)) return false
            }
            Files.move(temp.toPath(), output.absoluteFile.toPath(),
                StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            return true
        } finally {
            temp.delete()
        }
    }
}
