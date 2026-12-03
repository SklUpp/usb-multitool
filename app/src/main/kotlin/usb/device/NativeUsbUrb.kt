package usb.device

import java.nio.ByteBuffer

/**
 * usbfs bulk-URB fast path: one URB per chunk, up to 64 KiB. Falls back to the
 * 16 KiB bulkTransfer loop when the library or kernel async API is missing.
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

    fun bulkTransfer(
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
            nativeBulkTransfer(fd, endpointAddress, buffer, length, timeoutMs, submitted)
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
    external fun nativeBulkTransfer(
        fd: Int,
        endpointAddress: Int,
        buffer: ByteBuffer,
        length: Int,
        timeoutMs: Int,
        submitted: IntArray,
    ): Int

    @JvmStatic
    external fun nativeResetDevice(fd: Int): Int
}
