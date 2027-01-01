package usb.fs

import usb.device.BlockDevice
import usb.device.DiskException
import java.util.concurrent.CancellationException
import usb.requireLinkedEngine

/** f3's device classification, in upstream enum order. */
enum class F3FakeType(val code: Int) {
    GOOD(0),
    BAD(1),
    LIMBO(2),
    WRAPAROUND(3),
    CHAIN(4),
    ;

    companion object {
        fun fromCode(code: Int): F3FakeType? = entries.firstOrNull { it.code == code }
    }
}

/**
 * Result of [F3ProbeNative.probe].
 * Sizes are bytes; [blockOrder] is log2 of the physical block size f3 used.
 */
data class F3ProbeReport(
    val fakeType: F3FakeType,
    val realSizeBytes: Long,
    val announcedSizeBytes: Long,
    val wrap: Int,
    val cacheSizeBytes: Long,
    val blockOrder: Int,
    val restoredOk: Boolean,
)

/** Thrown when f3 fails before producing a report. */
open class F3ProbeException(message: String, val restoredOk: Boolean) : IllegalStateException(message)

/** Cancellation that still reports whether written blocks were restored. */
class F3ProbeCancelledException(message: String, restoredOk: Boolean) :
    CancellationException(message) {
    val restoredOk: Boolean = restoredOk
}

/** Probe I/O failure that still reports whether written blocks were restored. */
class F3ProbeIoException(message: String, val restoredOk: Boolean) : DiskException.IoFailure(message)

/**
 * Real AltraMayor/f3 probe over a [BlockDevice].
 *
 * The probe writes to the device; f3's lazy bridge saves only blocks it
 * actually touches. Up to 16 MiB stays in RAM; the rest spills to an unlinked
 * file in the app cache/tmp directory, capped at 2.25 GiB, and is restored
 * before returning even after cancellation or I/O failure.
 */
object F3ProbeNative {
    private const val STATUS_CANCELLED = -1000L
    private const val STATUS_OOM = -1001L
    private const val STATUS_GEOMETRY = -1002L

    @Volatile private var nativeLoaded = false

    private fun ensureNative() {
        if (!nativeLoaded) {
            synchronized(this) {
                if (!nativeLoaded) {
                    try {
                        System.loadLibrary("usb_native")
                    } catch (_: UnsatisfiedLinkError) {
                        // Pure JVM test environments and APKs built without the
                        // engine lack the shared library; the ensuing native
                        // call is mapped to EngineMissingException("f3") by
                        // requireLinkedEngine. Never throw IllegalStateException here.
                    }
                    nativeLoaded = true
                }
            }
        }
    }

    /**
     * Cooperative callbacks. JNI calls these primitive methods directly, so no
     * lambda boxing or Kotlin function-object dispatch is needed in C.
     */
    internal class Callbacks(
        private val resetDevice: () -> Boolean,
        private val isCancelled: () -> Boolean,
        private val onProgress: (Long, Long) -> Unit,
    ) {
        fun reset(): Boolean = resetDevice()

        fun cancelled(): Boolean = isCancelled()

        fun progress(done: Long, total: Long) = onProgress(done, total)
    }

    /**
     * Probes [device] for counterfeit flash.
     *
     * @param resetDevice optional USB reset; false means the transport cannot.
     * @param isCancelled polled during probe; true aborts and still restores.
     * @param onProgress (bytes processed, upper-bound total bytes).
     * @param cacheDir writable app directory for saved-block spill; defaults to
     *   `java.io.tmpdir`. Pass `context.cacheDir.absolutePath` on Android.
     * @throws F3ProbeCancelledException when [isCancelled] aborts the probe.
     * @throws F3ProbeException when the 2.25 GiB saved-block cap is exceeded.
     * @throws IllegalArgumentException for unsupported geometry.
     * @throws F3ProbeIoException on device I/O failure.
     * @throws usb.EngineMissingException when the f3 engine is not linked
     *   ([UnsatisfiedLinkError] from the native call is mapped by [requireLinkedEngine]).
     */
    fun probe(
        device: BlockDevice,
        resetDevice: () -> Boolean = { false },
        isCancelled: () -> Boolean = { false },
        onProgress: (Long, Long) -> Unit = { _, _ -> },
        cacheDir: String? = null,
    ): F3ProbeReport {
        val sectorSize = device.sectorSize
        require(sectorSize in 512..4096 && (sectorSize and (sectorSize - 1)) == 0) {
            "unsupported sector size $sectorSize"
        }
        require(device.sectorCount > 0uL) { "empty device" }
        require(device.sectorCount <= Long.MAX_VALUE.toULong()) { "device too large" }
        ensureNative()
        val spillDir = cacheDir
            ?: runCatching { System.getProperty("java.io.tmpdir") }.getOrNull()

        val raw = requireLinkedEngine("f3") {
            nativeProbe(
                device,
                sectorSize.toLong(),
                device.sectorCount.toLong(),
                Callbacks(resetDevice, isCancelled, onProgress),
                spillDir,
            )
        } ?: throw F3ProbeIoException("F3 probe returned no result", false)

        if (raw.isEmpty()) throw F3ProbeIoException("F3 probe returned an empty result", false)
        val status = raw[0]
        if (status != 0L) {
            val restoredOk = raw.size > 1 && raw[1] != 0L
            when (status) {
                STATUS_CANCELLED -> throw F3ProbeCancelledException(
                    "F3 probe cancelled (restoredOk=$restoredOk)",
                    restoredOk,
                )
                STATUS_OOM -> throw F3ProbeException(
                    "F3 probe needs more than 2.25 GiB of saved-block storage (restoredOk=$restoredOk)",
                    restoredOk,
                )
                STATUS_GEOMETRY -> throw IllegalArgumentException(
                    "unsupported F3 probe geometry (restoredOk=$restoredOk)",
                )
                else -> throw F3ProbeIoException(
                    "F3 probe failed (status $status, restoredOk=$restoredOk)",
                    restoredOk,
                )
            }
        }
        require(raw.size >= 8) { "short F3 probe result" }
        val fakeType = F3FakeType.fromCode(raw[1].toInt())
            ?: throw IllegalStateException("unknown F3 fake type ${raw[1]}")
        return F3ProbeReport(
            fakeType = fakeType,
            realSizeBytes = raw[2],
            announcedSizeBytes = raw[3],
            wrap = raw[4].toInt(),
            cacheSizeBytes = raw[5],
            blockOrder = raw[6].toInt(),
            restoredOk = raw[7] != 0L,
        )
    }

    @JvmStatic
    private external fun nativeProbe(
        device: BlockDevice,
        sectorSize: Long,
        sectorCount: Long,
        callbacks: Callbacks,
        cacheDir: String?,
    ): LongArray?
}
