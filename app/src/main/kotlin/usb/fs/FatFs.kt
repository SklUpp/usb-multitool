package usb.fs

import usb.device.BlockDevice
import usb.requireLinkedEngine

/** FatFs R0.16 FR_NO_FILE. */
internal const val FR_NO_FILE: Int = 4

/** FatFs R0.16 FR_NO_PATH — directory path component missing. */
internal const val FR_NO_PATH: Int = 5

/** FatFs R0.16 FR_DENIED — nonempty directory unlink, write-protect, etc. */
internal const val FR_DENIED: Int = 7

/**
 * Shared by [FatVolume.statOrNull] and host tests: FR_NO_FILE (absent entry) and FR_NO_PATH
 * (absent directory component) both mean "does not exist", so both are null; any other
 * failure is an I/O fault and is never made to look creatable.
 */
internal fun mapFatStatOrNullFailure(path: String, failure: FatFsException): UsbFsDirEntry? {
    val message = failure.message.orEmpty()
    if (message.endsWith("stat failed: $FR_NO_FILE") ||
        message.endsWith("stat failed: $FR_NO_PATH")
    ) {
        return null
    }
    throw IllegalStateException(
        "cannot stat $path: ${failure.message ?: "stat failed"}",
        failure,
    )
}

/** User-facing delete failure; FR_DENIED also covers AM_RDO/write-protect, not just nonempty dirs. */
internal fun mapFatDeleteFailure(path: String, failure: FatFsException): Nothing {
    val msg = failure.message.orEmpty()
    if (msg.endsWith("delete failed: $FR_DENIED")) {
        throw FatFsException("Access denied: $path")
    }
    throw failure
}

/**
 * FatFs R0.16 facade. Block callbacks use relative LBAs only;
 * VirtualPartition (or image file) applies the partition start once.
 */
enum class FatKind(val code: Int) {
    UNKNOWN(0),
    FAT12(12),
    FAT16(16),
    FAT32(32),
    EXFAT(64);

    companion object {
        fun fromCode(code: Int): FatKind =
            entries.firstOrNull { it.code == code } ?: UNKNOWN
    }
}

enum class FatMkfsType(val code: Int) {
    FAT(1),
    FAT32(2),
    EXFAT(4),
    ANY(7),
}

data class FatDirEntry(
    val name: String,
    val isDirectory: Boolean,
    val size: Long,
    val attrib: Byte = 0,
)

open class FatFsException(message: String) : Exception(message)

/** FatFs FR_EXIST — exclusive create lost the race. */
class FileExistsException(message: String) : FatFsException(message)

class FileTooLargeException(message: String) : Exception(message)

/** Rejects negative offsets and ranges that overflow before any value reaches JNI. */
internal fun requireValidRange(offset: Long, length: Long) {
    require(offset >= 0) { "negative offset: $offset" }
    require(length >= 0) { "negative length: $length" }
    require(offset <= Long.MAX_VALUE - length) { "offset overflow: $offset + $length" }
}

/** Pure write-policy helpers (host-testable without JNI). */
internal fun resolvePlannedTotal(offset: Long, dataSize: Int, plannedTotalSize: Long): Long {
    requireValidRange(offset, dataSize.toLong())
    return maxOf(offset + dataSize.toLong(), plannedTotalSize)
}

internal fun requireWithinFileLimit(planned: Long, max: Long, kind: FatKind) {
    if (planned > max) {
        throw FileTooLargeException("planned size $planned exceeds $kind limit $max")
    }
}

internal fun requireFullWrite(wrote: Int, expected: Int) {
    if (wrote < expected) {
        throw FatFsException("short write: wrote $wrote of $expected bytes")
    }
}

/**
 * Teardown order for a mounted FAT volume: nativeUmount first flushes only state that
 * a previous write-path attempt left unsynced (including an unconfirmed transport
 * barrier), then unregisters the volume (also when it throws); a clean or read-only
 * volume closes without any I/O. The block backend is always released. Both steps run
 * even when the first fails; the first failure is thrown and later ones are attached
 * as suppressed, so a close failure is never hidden and the block is never released
 * while FatFs still holds it.
 */
internal fun closeVolumeResources(umount: () -> Unit, closeBlock: () -> Unit) {
    var first: Throwable? = null
    try {
        umount()
    } catch (t: Throwable) {
        first = t
    }
    try {
        closeBlock()
    } catch (t: Throwable) {
        val prior = first
        if (prior == null) first = t else prior.addSuppressed(t)
    }
    val failure = first ?: return
    throw failure
}

/**
 * JNI block backend: relative LBA sector I/O. The native layer reuses one scratch
 * array, so [length] says how many bytes of [buffer] this call owns. Return 0 on
 * success.
 */
interface FatBlockCallback {
    fun readSectors(lba: Long, buffer: ByteArray, length: Int): Int
    fun writeSectors(lba: Long, buffer: ByteArray, length: Int): Int
    fun sync(): Int
}

object FatFsNative {
    init {
        try {
            System.loadLibrary("usb_native")
        } catch (_: UnsatisfiedLinkError) {
            // Host unit tests may run without the shared library.
        }
    }

    @JvmStatic external fun nativeOpenBlock(callback: FatBlockCallback, sectorSize: Int, sectorCount: Long): Long
    @JvmStatic external fun nativeCloseBlock(handle: Long)
    @JvmStatic external fun nativeMount(blockHandle: Long, sectorSize: Int, sectorCount: Long, outKind: IntArray): Long
    @JvmStatic external fun nativeUmount(volume: Long): Int
    @JvmStatic external fun nativeSync(volume: Long)
    @JvmStatic external fun nativeList(volume: Long, path: String): Array<FatDirEntry>
    @JvmStatic external fun nativeStat(volume: Long, path: String): FatDirEntry
    @JvmStatic external fun nativeMkdir(volume: Long, path: String)
    @JvmStatic external fun nativeDelete(volume: Long, path: String)
    @JvmStatic external fun nativeRename(volume: Long, from: String, to: String)
    @JvmStatic external fun nativeRead(volume: Long, path: String, offset: Long, length: Int): ByteArray
    @JvmStatic external fun nativeWrite(
        volume: Long,
        path: String,
        offset: Long,
        data: ByteArray,
        plannedTotalSize: Long,
        create: Boolean,
        exclusiveCreate: Boolean,
    ): Int
    @JvmStatic external fun nativeMkfs(blockHandle: Long, sectorSize: Int, sectorCount: Long, type: Int, auSizeBytes: Int)
    @JvmStatic external fun nativeAllocateFilledFile(
        volume: Long,
        path: String,
        sizeBytes: Long,
        fill: Byte,
        callbacks: Any,
    )
    @JvmStatic external fun nativeFormatFileAsExt4(
        volume: Long,
        path: String,
        label: String,
        persistenceConfContent: String?,
    )
    @JvmStatic external fun nativeSetLabel(blockHandle: Long, sectorSize: Int, sectorCount: Long, label: String)
    @JvmStatic external fun nativeGetLabel(blockHandle: Long, sectorSize: Int, sectorCount: Long): String
    @JvmStatic external fun nativeProbe(blockHandle: Long, sectorSize: Int, sectorCount: Long): Int
    @JvmStatic external fun nativeMaxFileSize(kind: Int): Long
    /** Writes total/free bytes into [out]; true only with both values written. */
    @JvmStatic external fun nativeUsage(volume: Long, out: LongArray): Boolean
}

internal class FatAllocateCallbacks(
    private val isCancelled: () -> Boolean,
    private val onProgress: (Long, Long) -> Unit,
) {
    fun cancelled(): Boolean = isCancelled()
    fun progress(done: Long, total: Long) = onProgress(done, total)
}

class FatVolume internal constructor(
    val kind: FatKind,
    private val volumeHandle: Long,
    private val blockHandle: Long,
    private val ownsBlock: Boolean,
): AutoCloseable, UsbFsVolume, UsbFsUsageVolume, UsbFsAccessVolume {
    /** FatFs binding has no read-only mount flag; driver mode is therefore unknown. */
    override val access: FilesystemAccess = FilesystemAccess.Unknown
    @Volatile private var open = true
    /** Depth of allocation callbacks; re-entry would invalidate the volume. */
    private var callbackDepth = 0

    fun isOpen(): Boolean = open

    @Synchronized
    override fun space(): FilesystemSpace {
        ensureOpen()
        val out = LongArray(2)
        if (!FatFsNative.nativeUsage(volumeHandle, out)) {
            throw FatFsException("space query failed")
        }
        return FilesystemSpace(totalBytes = out[0].toULong(), freeBytes = out[1].toULong())
    }

    @Synchronized
    override fun list(path: String): List<UsbFsDirEntry> {
        ensureOpen()
        return FatFsNative.nativeList(volumeHandle, path).map {
            UsbFsDirEntry(it.name, it.isDirectory, it.size)
        }
    }

    @Synchronized
    override fun stat(path: String): UsbFsDirEntry {
        ensureOpen()
        val e = FatFsNative.nativeStat(volumeHandle, path)
        return UsbFsDirEntry(e.name, e.isDirectory, e.size)
    }

    override fun statOrNull(path: String): UsbFsDirEntry? =
        try {
            stat(path)
        } catch (failure: FatFsException) {
            mapFatStatOrNullFailure(path, failure)
        }

    @Synchronized
    override fun mkdir(path: String) {
        ensureOpen()
        FatFsNative.nativeMkdir(volumeHandle, path)
    }

    @Synchronized
    override fun delete(path: String) {
        ensureOpen()
        try {
            FatFsNative.nativeDelete(volumeHandle, path)
        } catch (failure: FatFsException) {
            mapFatDeleteFailure(path, failure)
        }
    }

    @Synchronized
    override fun rename(from: String, to: String) {
        ensureOpen()
        FatFsNative.nativeRename(volumeHandle, from, to)
    }

    @Synchronized
    override fun read(path: String, offset: Long, length: Int): ByteArray {
        ensureOpen()
        requireValidRange(offset, length.toLong())
        requireIoRange(offset, length, MAX_FAT_EXT_IO_BYTES)
        return FatFsNative.nativeRead(volumeHandle, path, offset, length)
    }

    @Synchronized
    override fun write(
        path: String,
        data: ByteArray,
        offset: Long,
        create: Boolean,
        plannedTotalSize: Long,
        exclusiveCreate: Boolean,
    ) {
        ensureOpen()
        requireIoRange(offset, data.size, MAX_FAT_EXT_IO_BYTES)
        val planned = resolvePlannedTotal(offset, data.size, plannedTotalSize)
        requireWithinFileLimit(planned, FatFsNative.nativeMaxFileSize(kind.code), kind)
        val wrote =
            FatFsNative.nativeWrite(
                volumeHandle,
                path,
                offset,
                data,
                planned,
                create,
                exclusiveCreate,
            )
        requireFullWrite(wrote, data.size)
    }

    @Synchronized
    override fun sync() {
        ensureOpen()
        FatFsNative.nativeSync(volumeHandle)
    }

    /**
     * Creates a new file at [path] of exactly [sizeBytes] filled with [fillByte].
     * Fails with [FileExistsException] instead of truncating an existing image.
     * Writes every chunk densely, syncs periodically, and reports
     * [onProgress] as (bytes written, total bytes). When [isCancelled] returns
     * true the partial file is removed and [java.util.concurrent.CancellationException]
     * is thrown.
     */
    @Synchronized
    fun allocateFilledFile(
        path: String,
        sizeBytes: Long,
        fillByte: Byte = 0xFF.toByte(),
        isCancelled: () -> Boolean = { false },
        onProgress: (Long, Long) -> Unit = { _, _ -> },
    ) {
        ensureOpen()
        require(sizeBytes > 0) { "size must be positive" }
        requireWithinFileLimit(sizeBytes, FatFsNative.nativeMaxFileSize(kind.code), kind)
        FatFsNative.nativeAllocateFilledFile(
            volumeHandle,
            path,
            sizeBytes,
            fillByte,
            FatAllocateCallbacks(
                isCancelled = {
                    callbackDepth++
                    try {
                        isCancelled()
                    } finally {
                        callbackDepth--
                    }
                },
                onProgress = { done, total ->
                    callbackDepth++
                    try {
                        onProgress(done, total)
                    } finally {
                        callbackDepth--
                    }
                },
            ),
        )
    }

    /**
     * Formats an existing dense file image at [path] as ext4 and optionally
     * writes [persistenceConfContent] to `/persistence.conf`. The file must be
     * at least 1 MiB and 512-byte aligned; create it with [allocateFilledFile].
     * [label] is limited to 15 UTF-8 bytes. Requires the ext engine at build time.
     * A failed format leaves the file in place; deleting a file this caller
     * created is the caller's job (see VentoyPersistence createdByUs).
     */
    @Synchronized
    fun formatFileAsExt4(
        path: String,
        label: String,
        persistenceConfContent: String? = null,
    ) {
        ensureOpen()
        require(label.toByteArray(Charsets.UTF_8).size <= 15) {
            "ext4 label must be at most 15 UTF-8 bytes"
        }
        require(persistenceConfContent == null || '\u0000' !in persistenceConfContent) {
            "persistence.conf content must not contain NUL"
        }
        requireLinkedEngine("lwext4") {
            FatFsNative.nativeFormatFileAsExt4(volumeHandle, path, label, persistenceConfContent)
        }
    }

    @Synchronized
    override fun close() {
        check(callbackDepth == 0) { "Cannot re-enter FatVolume from allocation callback" }
        if (!open) return
        try {
            closeVolumeResources(
                umount = {
                    val rc = FatFsNative.nativeUmount(volumeHandle)
                    if (rc != 0) {
                        throw FatFsException("volume close failed ($rc)")
                    }
                },
                closeBlock = {
                    if (ownsBlock) FatFsNative.nativeCloseBlock(blockHandle)
                },
            )
        } finally {
            open = false
        }
    }

    private fun ensureOpen() {
        check(callbackDepth == 0) { "Cannot re-enter FatVolume from allocation callback" }
        check(open) { "volume closed" }
    }
}

object FatFs {
    /** Closes every mounted volume on [device] before a destructive label write. */
    fun interface MountedVolumeGate {
        fun closeAll(device: BlockDevice)

        companion object {
            val NOOP: MountedVolumeGate = MountedVolumeGate { }
        }
    }

    fun openBlock(callback: FatBlockCallback, sectorSize: Int, sectorCount: Long): Long =
        FatFsNative.nativeOpenBlock(callback, sectorSize, sectorCount).also {
            require(it != 0L) { "nativeOpenBlock failed" }
        }

    fun closeBlock(handle: Long) = FatFsNative.nativeCloseBlock(handle)

    fun mount(callback: FatBlockCallback, sectorSize: Int, sectorCount: Long): FatVolume {
        val block = openBlock(callback, sectorSize, sectorCount)
        return try {
            mountHandle(block, sectorSize, sectorCount, ownsBlock = true)
        } catch (t: Throwable) {
            closeBlock(block)
            throw t
        }
    }

    fun mountHandle(blockHandle: Long, sectorSize: Int, sectorCount: Long, ownsBlock: Boolean = false): FatVolume {
        val kindOut = IntArray(1)
        val vol = FatFsNative.nativeMount(blockHandle, sectorSize, sectorCount, kindOut)
        if (vol == 0L) throw FatFsException("mount returned null handle")
        return FatVolume(FatKind.fromCode(kindOut[0]), vol, blockHandle, ownsBlock)
    }

    fun mkfs(
        callback: FatBlockCallback,
        sectorSize: Int,
        sectorCount: Long,
        type: FatMkfsType,
        auSizeBytes: Int = 0,
    ) {
        val block = openBlock(callback, sectorSize, sectorCount)
        try {
            FatFsNative.nativeMkfs(block, sectorSize, sectorCount, type.code, auSizeBytes)
        } finally {
            closeBlock(block)
        }
    }

    fun probe(callback: FatBlockCallback, sectorSize: Int, sectorCount: Long): FatKind =
        requireLinkedEngine("fatfs") {
            val block = openBlock(callback, sectorSize, sectorCount)
            try {
                FatKind.fromCode(FatFsNative.nativeProbe(block, sectorSize, sectorCount))
            } finally {
                closeBlock(block)
            }
        }

    /** Write the volume label through FatFs `f_setlabel` (FAT and exFAT). */
    fun setLabel(callback: FatBlockCallback, sectorSize: Int, sectorCount: Long, label: String) {
        requireLinkedEngine("fatfs") {
            val block = openBlock(callback, sectorSize, sectorCount)
            try {
                FatFsNative.nativeSetLabel(block, sectorSize, sectorCount, label)
            } finally {
                closeBlock(block)
            }
        }
    }

    /** Write the label on [device] after [volumeGate] closes any mounted view. */
    fun setLabel(
        device: BlockDevice,
        label: String,
        volumeGate: MountedVolumeGate = MountedVolumeGate.NOOP,
    ) {
        volumeGate.closeAll(device)
        setLabel(
            callback = BlockDeviceFatCallback(device),
            sectorSize = device.sectorSize,
            sectorCount = device.sectorCount.toLong(),
            label = label,
        )
    }

    /** Read the volume label through FatFs `f_getlabel`; empty when the volume has none. */
    fun getLabel(callback: FatBlockCallback, sectorSize: Int, sectorCount: Long): String =
        requireLinkedEngine("fatfs") {
            val block = openBlock(callback, sectorSize, sectorCount)
            try {
                FatFsNative.nativeGetLabel(block, sectorSize, sectorCount)
            } finally {
                closeBlock(block)
            }
        }

    fun maxFileSize(kind: FatKind): Long = FatFsNative.nativeMaxFileSize(kind.code)
}
