package usb.device

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicInteger

/**
 * CBW → optional data → CSW over [UsbBulkChannel].
 * Short bulk transfers are retried until the requested length is satisfied.
 */
class BotSessionImpl(
    private val channel: UsbBulkChannel,
    private val lun: Byte = 0,
) : BotSession {
    private val tagCounter = AtomicInteger(1)
    private val cbwBuffer = ByteBuffer.allocate(BotConstants.CBW_SIZE)
    private val cswBuffer = ByteBuffer.allocate(BotConstants.CSW_SIZE)

    @Synchronized
    override fun transfer(
        cdb: ScsiCdb,
        data: ByteBuffer?,
        timeoutMs: Int,
    ): CswResult {
        if (!channel.isConnected()) throw DiskException.Disconnected()
        require(cdb.bytes.size in 1..16) { "CDB length ${cdb.bytes.size} out of range" }
        when (cdb.direction) {
            ScsiDirection.NONE -> require(cdb.transferLength == 0 && data == null)
            ScsiDirection.IN, ScsiDirection.OUT -> {
                require(cdb.transferLength > 0)
                require(data != null) { "data buffer required" }
                require(data.remaining() >= cdb.transferLength) {
                    "data remaining ${data.remaining()} < ${cdb.transferLength}"
                }
            }
        }

        val tag = tagCounter.getAndIncrement()
        sendCbw(tag, cdb, timeoutMs)

        var deliveredIn = -1
        when (cdb.direction) {
            ScsiDirection.IN -> {
                val dest = data!!
                val mark = dest.position()
                val oldLimit = dest.limit()
                try {
                    dest.limit(mark + cdb.transferLength)
                    deliveredIn = transferDataIn(dest, cdb.transferLength, timeoutMs)
                } catch (e: DiskException.IoFailure) {
                    deliveredIn = dest.position() - mark
                    // BOT 1.0 §5.3: a stalled bulk-IN pipe must be unstalled before
                    // reading the CSW; do not escalate to Bulk-Only Reset first.
                    try {
                        channel.clearHaltIn()
                    } catch (clearFailure: Throwable) {
                        e.addSuppressed(clearFailure)
                        throw e
                    }
                } finally {
                    dest.limit(oldLimit)
                }
            }
            ScsiDirection.OUT -> {
                val src = data!!
                val mark = src.position()
                val oldLimit = src.limit()
                try {
                    src.limit(mark + cdb.transferLength)
                    transferExactOut(src, cdb.transferLength, timeoutMs)
                } finally {
                    src.limit(oldLimit)
                }
            }
            ScsiDirection.NONE -> Unit
        }

        val csw = readCsw(tag, cdb.transferLength, timeoutMs)
        if (csw.status == CswStatus.PASSED &&
            deliveredIn in 0 until cdb.transferLength &&
            isReadCapacity(cdb)
        ) {
            throw DiskException.IoFailure(
                "READ CAPACITY delivered $deliveredIn of ${cdb.transferLength} bytes",
            )
        }
        if (csw.status == CswStatus.PASSED && cdb.direction == ScsiDirection.IN &&
            deliveredIn >= 0 && csw.residue != cdb.transferLength - deliveredIn
        ) {
            // Device CSW disagrees with bytes actually received: classifying later
            // stages (SENSE/SMART/INQUIRY) from it would be guesswork. Fail closed.
            throw DiskException.InvalidCsw(
                "CSW residue ${csw.residue} inconsistent with delivered $deliveredIn of ${cdb.transferLength} bytes",
            )
        }
        return csw
    }

    /** Capacity parameter data is fixed-size; a short data phase poisons the geometry. */
    private fun isReadCapacity(cdb: ScsiCdb): Boolean {
        if (cdb.bytes.isEmpty()) return false
        return when (cdb.bytes[0].toInt() and 0xFF) {
            ScsiCommand.OP_READ_CAPACITY10 -> true
            ScsiCommand.OP_READ_CAPACITY16 ->
                cdb.bytes.size > 1 && (cdb.bytes[1].toInt() and 0xFF) == 0x10
            else -> false
        }
    }

    @Synchronized
    override fun bulkOnlyReset() {
        Recovery.bulkOnlyReset(channel)
    }

    override fun isConnected(): Boolean = channel.isConnected()

    @Synchronized
    override fun resetDevice(): Boolean = channel.resetDevice()

    override fun close() {
        channel.close()
    }

    private fun sendCbw(tag: Int, cdb: ScsiCdb, timeoutMs: Int) {
        cbwBuffer.clear()
        cbwBuffer.order(ByteOrder.LITTLE_ENDIAN)
        cbwBuffer.putInt(BotConstants.CBW_SIGNATURE)
        cbwBuffer.putInt(tag)
        cbwBuffer.putInt(cdb.transferLength)
        cbwBuffer.put(
            when (cdb.direction) {
                ScsiDirection.IN -> 0x80.toByte()
                ScsiDirection.OUT, ScsiDirection.NONE -> 0x00
            },
        )
        cbwBuffer.put(lun)
        cbwBuffer.put(cdb.bytes.size.toByte())
        cbwBuffer.put(cdb.bytes)
        while (cbwBuffer.position() < BotConstants.CBW_SIZE) {
            cbwBuffer.put(0)
        }
        cbwBuffer.flip()
        transferExactOut(cbwBuffer, BotConstants.CBW_SIZE, timeoutMs)
    }

    private fun readCsw(expectedTag: Int, transferLength: Int, timeoutMs: Int): CswResult {
        cswBuffer.clear()
        try {
            transferExactIn(cswBuffer, BotConstants.CSW_SIZE, timeoutMs)
        } catch (e: DiskException.IoFailure) {
            throw DiskException.CswReadFailure("CSW read failed", e)
        }
        cswBuffer.flip()
        cswBuffer.order(ByteOrder.LITTLE_ENDIAN)
        val signature = cswBuffer.int
        if (signature != BotConstants.CSW_SIGNATURE) {
            throw DiskException.InvalidCsw("bad CSW signature 0x${signature.toString(16)}")
        }
        val tag = cswBuffer.int
        val residue = cswBuffer.int
        val status = CswStatus.from(cswBuffer.get().toInt() and 0xFF)
        if (tag != expectedTag) {
            throw DiskException.InvalidCsw("CSW tag mismatch: got $tag expected $expectedTag")
        }
        if (status != CswStatus.PHASE_ERROR && residue !in 0..transferLength) {
            throw DiskException.NonMeaningfulCsw(
                "CSW residue $residue outside transfer length $transferLength",
            )
        }
        return CswResult(status, tag, residue)
    }

    private fun transferDataIn(destination: ByteBuffer, length: Int, timeoutMs: Int): Int {
        var remaining = length
        var total = 0
        while (remaining > 0) {
            if (!channel.isConnected()) throw DiskException.Disconnected()
            val requested = remaining
            val n = channel.bulkIn(destination, requested, timeoutMs)
            if (n < 0) throw DiskException.IoFailure("short bulk IN returned $n")
            // Zero bytes is a standalone ZLP: the device ended the data phase.
            if (n == 0) break
            total += n
            remaining -= n
            if (n < requested) {
                // Short read: device ended the BOT data phase early.
                // Stop reading data so the next read cleanly consumes the CSW.
                break
            }
        }
        return total
    }

    private fun transferExactIn(destination: ByteBuffer, length: Int, timeoutMs: Int) {
        var remaining = length
        while (remaining > 0) {
            if (!channel.isConnected()) throw DiskException.Disconnected()
            val n = channel.bulkIn(destination, remaining, timeoutMs)
            if (n <= 0) throw DiskException.IoFailure("short bulk IN returned $n")
            remaining -= n
        }
    }

    private fun transferExactOut(source: ByteBuffer, length: Int, timeoutMs: Int) {
        var remaining = length
        while (remaining > 0) {
            if (!channel.isConnected()) throw DiskException.Disconnected()
            val n = channel.bulkOut(source, remaining, timeoutMs)
            if (n <= 0) throw DiskException.IoFailure("short bulk OUT returned $n")
            remaining -= n
        }
    }
}
