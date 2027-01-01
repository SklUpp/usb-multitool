package usb.device

import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean

data class MassStorageInterface(
    val device: UsbDevice,
    val usbInterface: UsbInterface,
    val inEndpoint: UsbEndpoint,
    val outEndpoint: UsbEndpoint,
)

/** What one USB mass-storage interface speaks. */
internal enum class MassStorageProtocol { Bot, Uas, Unsupported }

/** Result of [MassStorageDiscovery.classifyDevice]. */
sealed interface UsbDeviceKind {
    /** SCSI transparent / Bulk-Only transport: usable through [BotSession]. */
    data class Bot(val massStorage: MassStorageInterface) : UsbDeviceKind

    /** USB Attached SCSI (protocol 0x62): visible, but not served by BOT. */
    data class UasOnly(val usbInterface: UsbInterface) : UsbDeviceKind

    data object Unsupported : UsbDeviceKind
}

object MassStorageDiscovery {
    private const val CLASS_MASS_STORAGE = UsbConstants.USB_CLASS_MASS_STORAGE
    private const val SUBCLASS_SCSI = 0x06
    private const val PROTOCOL_BOT = 0x50

    /** USB mass-storage interface protocol for UAS (USB Attached SCSI). */
    const val PROTOCOL_UAS = 0x62

    /**
     * Pure protocol decision for one interface, independent of Android types so
     * the BOT/UAS split is unit-testable: only a SCSI/BOT interface with both
     * bulk endpoints can run Bulk-Only; protocol 0x62 is UAS.
     */
    internal fun classifyProtocol(
        interfaceClass: Int,
        interfaceSubclass: Int,
        interfaceProtocol: Int,
        hasBulkIn: Boolean,
        hasBulkOut: Boolean,
    ): MassStorageProtocol =
        when {
            interfaceClass != CLASS_MASS_STORAGE -> MassStorageProtocol.Unsupported
            interfaceProtocol == PROTOCOL_UAS -> MassStorageProtocol.Uas
            interfaceSubclass == SUBCLASS_SCSI &&
                interfaceProtocol == PROTOCOL_BOT &&
                hasBulkIn && hasBulkOut -> MassStorageProtocol.Bot
            else -> MassStorageProtocol.Unsupported
        }

    /** Find first SCSI transparent / Bulk-Only interface on [device]. */
    fun findBotInterface(device: UsbDevice): MassStorageInterface? {
        for (i in 0 until device.interfaceCount) {
            val intf = device.getInterface(i)
            if (intf.interfaceClass != CLASS_MASS_STORAGE) continue
            if (intf.interfaceSubclass != SUBCLASS_SCSI) continue
            if (intf.interfaceProtocol != PROTOCOL_BOT) continue
            var inn: UsbEndpoint? = null
            var out: UsbEndpoint? = null
            for (e in 0 until intf.endpointCount) {
                val ep = intf.getEndpoint(e)
                if (ep.type != UsbConstants.USB_ENDPOINT_XFER_BULK) continue
                when (ep.direction) {
                    UsbConstants.USB_DIR_IN -> if (inn == null) inn = ep
                    UsbConstants.USB_DIR_OUT -> if (out == null) out = ep
                }
            }
            if (inn != null && out != null) {
                return MassStorageInterface(device, intf, inn, out)
            }
        }
        return null
    }

    /**
     * Classify a device as BOT / UAS-only / unsupported in one interface scan.
     * A BOT interface wins when a device exposes both; UAS-only is reported so
     * callers can refuse it explicitly instead of treating it as "no disk".
     */
    fun classifyDevice(device: UsbDevice): UsbDeviceKind {
        var uas: UsbInterface? = null
        for (i in 0 until device.interfaceCount) {
            val intf = device.getInterface(i)
            if (intf.interfaceClass != CLASS_MASS_STORAGE) continue
            var inn: UsbEndpoint? = null
            var out: UsbEndpoint? = null
            for (e in 0 until intf.endpointCount) {
                val ep = intf.getEndpoint(e)
                if (ep.type != UsbConstants.USB_ENDPOINT_XFER_BULK) continue
                when (ep.direction) {
                    UsbConstants.USB_DIR_IN -> if (inn == null) inn = ep
                    UsbConstants.USB_DIR_OUT -> if (out == null) out = ep
                }
            }
            when (
                classifyProtocol(
                    intf.interfaceClass,
                    intf.interfaceSubclass,
                    intf.interfaceProtocol,
                    inn != null,
                    out != null,
                )
            ) {
                MassStorageProtocol.Bot ->
                    return UsbDeviceKind.Bot(
                        MassStorageInterface(device, intf, inn!!, out!!),
                    )
                MassStorageProtocol.Uas -> if (uas == null) uas = intf
                MassStorageProtocol.Unsupported -> {}
            }
        }
        return uas?.let { UsbDeviceKind.UasOnly(it) } ?: UsbDeviceKind.Unsupported
    }
}

/**
 * Owns one [UsbDeviceConnection] and claims the BOT interface with force=true.
 * All bulkTransfer calls loop until [length] bytes move or the pipe fails.
 */
class AndroidUsbBulkChannel private constructor(
    private val connection: UsbDeviceConnection,
    private val usbInterface: UsbInterface,
    private val inEndpoint: UsbEndpoint,
    private val outEndpoint: UsbEndpoint,
) : UsbBulkChannel {
    private val closed = AtomicBoolean(false)
    private val lock = Any()
    private val urbSubmitted = IntArray(1)
    /** Direct ByteBuffers cannot be passed to android.hardware.usb bulkTransfer. */
    private val directScratch = ByteArray(BotConstants.MAX_BULK_REQUEST)
    @Volatile
    private var urbState = UrbState.UNKNOWN
    /** Native URB pool owned by this channel; destroyed on close/disable. */
    private var urbContext = 0L

    override val interfaceId: Int get() = usbInterface.id

    override fun bulkIn(destination: ByteBuffer, length: Int, timeoutMs: Int): Int =
        bulkTransfer(inEndpoint, destination, length, timeoutMs)

    override fun bulkOut(source: ByteBuffer, length: Int, timeoutMs: Int): Int =
        bulkTransfer(outEndpoint, source, length, timeoutMs)

    override fun controlTransfer(
        requestType: Int,
        request: Int,
        value: Int,
        index: Int,
        buffer: ByteArray?,
        length: Int,
    ): Int {
        // Same lock as bulkTransfer/close: an endpoint-zero transfer must never
        // interleave with a bulk data/CSW phase on this connection. The monitor
        // is reentrant, so a caller already holding it cannot deadlock.
        synchronized(lock) {
            ensureOpen()
            return connection.controlTransfer(
                requestType,
                request,
                value,
                index,
                buffer,
                length,
                BotConstants.TRANSFER_TIMEOUT_MS,
            )
        }
    }

    override fun clearHaltIn() = clearHalt(inEndpoint)

    override fun clearHaltOut() = clearHalt(outEndpoint)

    override fun isConnected(): Boolean = !closed.get()

    override fun resetDevice(): Boolean {
        synchronized(lock) {
            if (closed.get()) return false
            val fd = connection.fileDescriptor
            if (fd < 0) return false
            return NativeUsbUrb.resetDevice(fd)
        }
    }

    override fun close() {
        synchronized(lock) {
            if (!closed.compareAndSet(false, true)) return
            urbState = UrbState.DISABLED
            releaseUrbContext()
            runCatching { connection.releaseInterface(usbInterface) }
            connection.close()
        }
    }

    private fun clearHalt(endpoint: UsbEndpoint) {
        // Same lock as bulkTransfer/controlTransfer: clearing a halt mid-phase
        // would corrupt the BOT transaction. Reentrant monitor, no deadlock
        // if a caller already holds the lock.
        synchronized(lock) {
            ensureOpen()
            val result = connection.controlTransfer(
                BotConstants.REQUEST_TYPE_ENDPOINT_OUT,
                BotConstants.CLEAR_FEATURE,
                BotConstants.ENDPOINT_HALT,
                endpoint.address,
                null,
                0,
                BotConstants.TRANSFER_TIMEOUT_MS,
            )
            if (result < 0) {
                throw DiskException.IoFailure(
                    "Clear Feature HALT failed on ep 0x${endpoint.address.toString(16)}",
                )
            }
        }
    }

    private fun bulkTransfer(
        endpoint: UsbEndpoint,
        buffer: ByteBuffer,
        length: Int,
        timeoutMs: Int,
    ): Int {
        synchronized(lock) {
            ensureOpen()
            require(length >= 0)
            require(buffer.remaining() >= length) {
                "buffer remaining ${buffer.remaining()} < requested $length"
            }
            if (length == 0) return 0

            // The URB fast path hands JNI the heap backing array + offset, so
            // it requires an accessible array. Direct (or read-only-view)
            // buffers take the legacy loop below, which handles them via its
            // own 16 KiB scratch; every in-tree caller passes heap buffers.
            val heapBacked = buffer.hasArray() && !buffer.isReadOnly
            if (length > BotConstants.MAX_BULK_REQUEST && heapBacked &&
                urbFastPathAvailable()
            ) {
                return bulkTransferUrb(endpoint, buffer, length, timeoutMs)
            }
            return bulkTransferLegacy(endpoint, buffer, length, timeoutMs)
        }
    }

    /**
     * A >16 KiB request moves one URB per chunk. If the kernel cannot serve
     * URBs, the channel permanently falls back to the 16 KiB bulkTransfer loop.
     *
     * Caller ([bulkTransfer]) already holds [lock]; this helper must not
     * re-acquire it (the previous nested synchronized was redundant, though
     * harmless because the monitor is reentrant).
     */
    private fun bulkTransferUrb(
        endpoint: UsbEndpoint,
        buffer: ByteBuffer,
        length: Int,
        timeoutMs: Int,
    ): Int {
        // Caller ([bulkTransfer]) guaranteed a heap-backed, writable buffer.
        // JNI copies array<->slot bounce in one step; no direct scratch copy.
        val start = buffer.position()
        val array = buffer.array()
        val baseOffset = buffer.arrayOffset() + start
        var transferred = 0
        while (transferred < length) {
            val chunk = minOf(length - transferred, URB_MAX_TRANSFER)
            val n = NativeUsbUrb.bulkTransferHeap(
                urbContext,
                connection.fileDescriptor,
                endpoint.address,
                array,
                baseOffset + transferred,
                chunk,
                timeoutMs,
                urbSubmitted,
            )
            if (n < 0) {
                val errno = -n
                // Only a pre-submission rejection is safe to replay. A completed
                // URB with a negative status must not be retried.
                if (urbSubmitted[0] == 0 && NativeUsbUrb.isUnsupported(errno)) {
                    urbState = UrbState.DISABLED
                    releaseUrbContext()
                    buffer.position(start + transferred)
                    return transferred + bulkTransferLegacy(
                        endpoint,
                        buffer,
                        length - transferred,
                        timeoutMs,
                    )
                }
                throw DiskException.IoFailure(
                    "bulkTransfer failed on ep 0x${endpoint.address.toString(16)} (errno $errno)",
                )
            }
            if (n == 0) {
                // A standalone IN ZLP terminates the data phase, including when it
                // follows an exact multiple of the max packet size.
                if (endpoint.direction == UsbConstants.USB_DIR_IN) break
                throw DiskException.IoFailure("bulkTransfer returned 0 bytes")
            }
            transferred += n
            // A short bulk IN packet ends the BOT data phase. The next IN
            // URB would read the 13-byte CSW into the caller's buffer.
            if (endpoint.direction == UsbConstants.USB_DIR_IN && n < chunk) break
        }
        buffer.position(start + transferred)
        return transferred
    }

    private fun urbFastPathAvailable(): Boolean {
        if (urbState == UrbState.DISABLED) return false
        if (urbState == UrbState.ENABLED) return true
        val usable = NativeUsbUrb.available && connection.fileDescriptor >= 0
        if (usable) {
            // One context per channel: two URB + bounce slots reused for every
            // subsequent chunk instead of a native allocation per 64 KiB.
            urbContext = NativeUsbUrb.createContext()
            urbState = UrbState.ENABLED
        } else {
            urbState = UrbState.DISABLED
        }
        return usable
    }

    /** Caller holds [lock]; frees the native pool unless a URB is still in flight. */
    private fun releaseUrbContext() {
        val context = urbContext
        urbContext = 0L
        if (context != 0L) NativeUsbUrb.destroyContext(context)
    }

    private fun bulkTransferLegacy(
        endpoint: UsbEndpoint,
        buffer: ByteBuffer,
        length: Int,
        timeoutMs: Int,
    ): Int {
        val direct = !buffer.hasArray()
        val directOut = direct && endpoint.direction == UsbConstants.USB_DIR_OUT
        val heapArray = if (direct) null else buffer.array()
        val heapOffset = if (direct) 0 else buffer.arrayOffset() + buffer.position()
        val source = if (directOut) {
            buffer.duplicate().apply { limit(position() + length) }
        } else {
            null
        }
        val sourceStart = source?.position() ?: 0

        var transferred = 0
        while (transferred < length) {
            val chunk = minOf(length - transferred, BotConstants.MAX_BULK_REQUEST)
            val n =
                if (direct) {
                    if (source != null) {
                        source.position(sourceStart + transferred)
                        source.get(directScratch, 0, chunk)
                    }
                    val read = connection.bulkTransfer(
                        endpoint,
                        directScratch,
                        0,
                        chunk,
                        timeoutMs,
                    )
                    if (read > 0 && endpoint.direction == UsbConstants.USB_DIR_IN) {
                        buffer.put(directScratch, 0, read)
                    }
                    read
                } else {
                    connection.bulkTransfer(
                        endpoint,
                        heapArray!!,
                        heapOffset + transferred,
                        chunk,
                        timeoutMs,
                    )
                }
            if (n < 0) {
                throw DiskException.IoFailure(
                    "bulkTransfer failed on ep 0x${endpoint.address.toString(16)}",
                )
            }
            if (n == 0) {
                // A standalone IN ZLP terminates the data phase, including when it
                // follows an exact multiple of the max packet size.
                if (endpoint.direction == UsbConstants.USB_DIR_IN) break
                throw DiskException.IoFailure("bulkTransfer returned 0 bytes")
            }
            transferred += n
            // A short bulk IN packet ends the BOT data phase. The next IN
            // URB would read the 13-byte CSW into the caller's buffer.
            if (endpoint.direction == UsbConstants.USB_DIR_IN && n < chunk) break
        }

        if (directOut) {
            buffer.position(buffer.position() + transferred)
        } else if (!direct) {
            buffer.position(buffer.position() + transferred)
        }
        return transferred
    }

    private enum class UrbState { UNKNOWN, ENABLED, DISABLED }

    private fun ensureOpen() {
        if (closed.get()) throw DiskException.Closed()
    }

    companion object {
        private const val URB_MAX_TRANSFER = 64 * 1024

        fun open(manager: UsbManager, target: MassStorageInterface): AndroidUsbBulkChannel {
            val connection = manager.openDevice(target.device)
                ?: throw DiskException.IoFailure("UsbManager.openDevice returned null")
            if (!connection.claimInterface(target.usbInterface, true)) {
                connection.close()
                throw DiskException.IoFailure("claimInterface(force=true) failed")
            }
            return AndroidUsbBulkChannel(
                connection,
                target.usbInterface,
                target.inEndpoint,
                target.outEndpoint,
            )
        }
    }
}
