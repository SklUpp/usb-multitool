package usb.device

import java.nio.ByteBuffer

/**
 * usbfs bulk-URB fast path: one URB per chunk, up to 64 KiB. Falls back to the
 * 16 KiB bulkTransfer loop when the library or kernel async API is missing.
 *
 * A channel that transfers more than once creates a native context, which
 * reuses two URB + bounce-buffer slots instead of allocating 64 KiB per call.
 * The context is owned by the channel and destroyed on close.
 */
internal object NativeUsbUrb {
    private const val EPERM = 1
    private const val ENOMEM = 12
    private const val EINVAL = 22
    private const val ENOTTY = 25
    private const val ENOSYS = 38

    private val loaded: Boolean by lazy {
        runCatching { System.loadLibrary("usb_native") }.isSuccess
    }

    val available: Boolean get() = loaded

    /** Errnos that mean usbfs cannot serve bulk URBs for this channel at all. */
    fun isUnsupported(errno: Int): Boolean =
        errno == EPERM || errno == ENOMEM || errno == EINVAL ||
            errno == ENOTTY || errno == ENOSYS

    /** Returns a reusable native context, or 0 when the native library is absent. */
    fun createContext(): Long {
        if (!loaded) return 0L
        return try {
            nativeCreateContext()
        } catch (_: UnsatisfiedLinkError) {
            0L
        }
    }

    fun destroyContext(context: Long) {
        if (!loaded || context == 0L) return
        try {
            nativeDestroyContext(context)
        } catch (_: UnsatisfiedLinkError) {
        }
    }

    fun bulkTransfer(
        fd: Int,
        endpointAddress: Int,
        buffer: ByteBuffer,
        length: Int,
        timeoutMs: Int,
        submitted: IntArray,
    ): Int = bulkTransfer(0L, fd, endpointAddress, buffer, length, timeoutMs, submitted)

    /**
     * One transfer through [context]'s pooled slots; a zero context keeps the
     * per-call allocation path (and remains valid if creation failed).
     */
    fun bulkTransfer(
        context: Long,
        fd: Int,
        endpointAddress: Int,
        buffer: ByteBuffer,
        length: Int,
        timeoutMs: Int,
        submitted: IntArray,
    ): Int {
        submitted[0] = 0
        if (!loaded || !buffer.isDirect) {
            return -ENOSYS
        }
        return try {
            if (context != 0L) {
                nativeBulkTransferPooled(
                    context,
                    fd,
                    endpointAddress,
                    buffer,
                    length,
                    timeoutMs,
                    submitted,
                )
            } else {
                nativeBulkTransfer(fd, endpointAddress, buffer, length, timeoutMs, submitted)
            }
        } catch (_: UnsatisfiedLinkError) {
            submitted[0] = 0
            -ENOSYS
        }
    }

    fun bulkTransferHeap(
        fd: Int,
        endpointAddress: Int,
        array: ByteArray,
        offset: Int,
        length: Int,
        timeoutMs: Int,
        submitted: IntArray,
    ): Int = bulkTransferHeap(
        0L,
        fd,
        endpointAddress,
        array,
        offset,
        length,
        timeoutMs,
        submitted,
    )

    /**
     * Same transfer through [context]'s pooled slots, but bytes move between
     * the heap [array] at [offset] and the slot bounce buffer inside JNI
     * (Get/SetByteArrayRegion): one copy, no direct scratch buffer. Bounds
     * are validated here so a bad range fails with -EINVAL even when the
     * native library is absent; the C layer re-checks the 64 KiB ceiling.
     */
    fun bulkTransferHeap(
        context: Long,
        fd: Int,
        endpointAddress: Int,
        array: ByteArray,
        offset: Int,
        length: Int,
        timeoutMs: Int,
        submitted: IntArray,
    ): Int {
        submitted[0] = 0
        if (offset < 0 || length <= 0 || offset > array.size ||
            length > array.size - offset
        ) {
            return -EINVAL
        }
        if (!loaded) return -ENOSYS
        return try {
            if (context != 0L) {
                nativeBulkTransferHeapPooled(
                    context,
                    fd,
                    endpointAddress,
                    array,
                    offset,
                    length,
                    timeoutMs,
                    submitted,
                )
            } else {
                nativeBulkTransferHeap(
                    fd,
                    endpointAddress,
                    array,
                    offset,
                    length,
                    timeoutMs,
                    submitted,
                )
            }
        } catch (_: UnsatisfiedLinkError) {
            submitted[0] = 0
            -ENOSYS
        }
    }

    fun resetDevice(fd: Int): Boolean {
        if (!loaded || fd < 0) return false
        return try {
            nativeResetDevice(fd) == 0
        } catch (_: UnsatisfiedLinkError) {
            false
        }
    }

    @JvmStatic
    external fun nativeCreateContext(): Long

    @JvmStatic
    external fun nativeDestroyContext(context: Long)

    @JvmStatic
    external fun nativeBulkTransfer(
        fd: Int,
        endpointAddress: Int,
        buffer: ByteBuffer,
        length: Int,
        timeoutMs: Int,
        submitted: IntArray,
    ): Int

    @JvmStatic
    external fun nativeBulkTransferPooled(
        context: Long,
        fd: Int,
        endpointAddress: Int,
        buffer: ByteBuffer,
        length: Int,
        timeoutMs: Int,
        submitted: IntArray,
    ): Int

    @JvmStatic
    external fun nativeBulkTransferHeap(
        fd: Int,
        endpointAddress: Int,
        array: ByteArray,
        offset: Int,
        length: Int,
        timeoutMs: Int,
        submitted: IntArray,
    ): Int

    @JvmStatic
    external fun nativeBulkTransferHeapPooled(
        context: Long,
        fd: Int,
        endpointAddress: Int,
        array: ByteArray,
        offset: Int,
        length: Int,
        timeoutMs: Int,
        submitted: IntArray,
    ): Int

    @JvmStatic
    external fun nativeResetDevice(fd: Int): Int
}
