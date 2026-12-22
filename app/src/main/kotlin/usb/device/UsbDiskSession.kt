package usb.device

import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager

/**
 * Discovers a BOT mass-storage interface, claims it with force=true,
 * probes capacity, and returns an exclusive [UsbDisk].
 *
 * [lease] is the caller's [UsbExclusiveClaim.Lease]; it moves to the returned disk and is
 * released by [UsbDisk.close]. Pass it only after the previous session is closed/claimed
 * under a single critical section, or two sessions will interleave bulk transfers.
 */
object UsbDiskSession {
    fun open(
        manager: UsbManager,
        device: UsbDevice,
        lease: UsbExclusiveClaim.Lease,
        lun: Byte = 0,
    ): UsbDisk {
        val target = MassStorageDiscovery.findBotInterface(device)
            ?: throw DiskException.IoFailure("no SCSI BOT mass-storage interface on device")
        val channel = AndroidUsbBulkChannel.open(manager, target)
        val session = BotSessionImpl(channel, lun = lun)
        return try {
            lease.bindSession()
            initialize(session)
            UsbDisk(session, lease = lease)
        } catch (e: Throwable) {
            try {
                session.close()
                lease.releaseAfterSessionClose()
            } catch (closeError: Throwable) {
                if (closeError !== e) e.addSuppressed(closeError)
            }
            throw e
        }
    }

    internal fun initialize(session: BotSession) {
        val tur = try {
            session.transfer(ScsiCommand.testUnitReady(), null)
        } catch (e: DiskException.CswReadFailure) {
            recoverAfterInvalidCsw(session, e)
        } catch (e: DiskException.InvalidCsw) {
            recoverAfterInvalidCsw(session, e)
        } catch (e: DiskException.NonMeaningfulCsw) {
            recoverAfterInvalidCsw(session, e)
        }
        when (tur.status) {
            CswStatus.PASSED -> Unit
            CswStatus.FAILED -> {
                val senseBuffer = java.nio.ByteBuffer.allocate(18)
                val sense = try {
                    session.transfer(ScsiCommand.requestSense(18), senseBuffer)
                } catch (e: DiskException.CswReadFailure) {
                    recoverAfterInvalidCsw(session, e)
                } catch (e: DiskException.InvalidCsw) {
                    recoverAfterInvalidCsw(session, e)
                } catch (e: DiskException.NonMeaningfulCsw) {
                    recoverAfterInvalidCsw(session, e)
                }
                if (sense.status != CswStatus.PASSED) {
                    throw DiskException.IoFailure(
                        "REQUEST SENSE failed during USB initialization: ${sense.status}",
                    )
                }
                senseBuffer.flip()
                val parsed = UsbDisk.parseSense(senseBuffer)
                if (parsed.isUnitAttention) Unit else throw parsed
            }
            CswStatus.PHASE_ERROR -> {
                session.bulkOnlyReset()
                throw DiskException.IoFailure("phase error on TEST UNIT READY")
            }
        }
    }
}
