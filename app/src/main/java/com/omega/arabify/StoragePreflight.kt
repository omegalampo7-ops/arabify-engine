package com.omega.arabify

import android.content.Context
import android.os.storage.StorageManager
import java.io.File

/**
 * One free-space decision for every place the app writes a large file.
 *
 * Before this existed each writer carried its own rule: [ApkInspector] and the TMP static
 * localizer kept a 32 MiB reserve, [ApkBackupManager] an 8 MiB one, the import path in
 * `MainActivity` a 16 MiB one, and every one of them measured only [File.usableSpace]. Three
 * different answers to the same question is how a phone with 200 MiB free starts an operation that
 * needs 300 MiB and ends with a half-written APK.
 *
 * Two things changed here:
 *
 * 1. One policy: the headroom is the larger of [MIN_RESERVE_BYTES] and one percent of what is
 *    being written, and it is the same at every boundary.
 * 2. The platform's own figure is asked for as well, through
 *    [StorageManager.getAllocatableBytes], which accounts for space the system can reclaim.
 *
 * The allocatable figure is deliberately used only when it is *lower* than [File.usableSpace].
 * The app's inputs (the selected APK, the backup archive, the model) live in the same cache
 * directory the output is written to, and the system reclaims space by evicting exactly those
 * cache files. Counting on that space would let a write start and then delete the file it is
 * reading. So eviction is never treated as headroom, but a volume that reports less allocatable
 * space than free space is believed, because that is the platform saying usableSpace overstates
 * what the app can actually have.
 */
internal object StoragePreflight {
    /** Smallest headroom kept free after a write, whatever the write size is. */
    const val MIN_RESERVE_BYTES = 32L * 1024L * 1024L

    /** Headroom as a share of the write: one hundredth of the bytes being written. */
    const val RESERVE_DIVISOR = 100L

    private const val MIB = 1024L * 1024L

    /** Headroom this write has to leave behind. */
    fun reserveFor(requiredBytes: Long): Long =
        maxOf(MIN_RESERVE_BYTES, requiredBytes / RESERVE_DIVISOR)

    /**
     * Bytes that must be free for a write of [requiredBytes], headroom included, or null when the
     * arithmetic cannot be represented.
     */
    fun totalNeeded(requiredBytes: Long): Long? {
        if (requiredBytes < 0L) return null
        val reserve = reserveFor(requiredBytes)
        return try {
            Math.addExact(requiredBytes, reserve)
        } catch (_: ArithmeticException) {
            null
        }
    }

    /** Whether a write of [requiredBytes] fits in [availableBytes] with the headroom kept. */
    fun hasRoom(requiredBytes: Long, availableBytes: Long): Boolean {
        if (requiredBytes < 0L || availableBytes < 0L) return false
        val needed = totalNeeded(requiredBytes) ?: return false
        return availableBytes >= needed
    }

    /**
     * The figure a write into [directory] is judged against.
     *
     * [context] may be null for code that runs without one (pure JVM writers, unit tests); then
     * only [File.usableSpace] is available.
     */
    fun availableBytes(context: Context?, directory: File): Long =
        decide(directory.usableSpace, allocatableBytesOrNull(context, directory))

    /** The rule [availableBytes] applies, separated so it can be tested without a device. */
    internal fun decide(usableSpace: Long, allocatableBytes: Long?): Long {
        if (usableSpace < 0L) return usableSpace
        val allocatable = allocatableBytes ?: return usableSpace
        if (allocatable < 0L) return usableSpace
        return minOf(usableSpace, allocatable)
    }

    /**
     * What the platform says can be allocated on this directory's volume, or null when the
     * question cannot be asked or answered.
     */
    private fun allocatableBytesOrNull(context: Context?, directory: File): Long? {
        if (context == null) return null
        val manager = runCatching {
            context.getSystemService(Context.STORAGE_SERVICE) as? StorageManager
        }.getOrNull() ?: return null
        val uuid = runCatching { manager.getUuidForPath(directory) }.getOrNull() ?: return null
        return runCatching { manager.getAllocatableBytes(uuid) }.getOrNull()
    }

    /** The sentence shown when a write is refused for space, with both figures in MiB. */
    fun shortageMessage(requiredBytes: Long, availableBytes: Long): String {
        val needed = totalNeeded(requiredBytes)
        val neededText = if (needed == null) {
            "أكثر من المساحة القابلة للحساب"
        } else {
            "${needed / MIB} MiB"
        }
        val availableText = if (availableBytes < 0L) "غير معروف" else "${availableBytes / MIB} MiB"
        return "المساحة الحرة غير كافية لإكمال العملية بأمان. المطلوب: $neededText، المتاح: $availableText."
    }

    /**
     * Refuses the write when [directory] cannot take [requiredBytes] plus headroom. Call this
     * before creating any temporary file, so a refusal leaves nothing behind to clean up.
     */
    fun requireRoom(context: Context?, directory: File, requiredBytes: Long) {
        require(requiredBytes >= 0L) { "حجم العملية غير صالح." }
        val available = availableBytes(context, directory)
        require(hasRoom(requiredBytes, available)) { shortageMessage(requiredBytes, available) }
    }
}
