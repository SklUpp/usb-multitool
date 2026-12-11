package usb.service

import usb.device.UsbExclusiveClaim

/**
 * Everything the UI layer needs from the process-wide disk controller: submit work,
 * follow attachment lifecycle, ask whether work is outstanding, and share the single
 * USB claim. Wake/service binding and process-IO scope stay on [DiskController] itself.
 *
 * Production wiring: `MainActivity`'s ViewModel factory is the composition root. The
 * ViewModel keeps `DiskController.get()` as a constructor default for tests and for
 * process-IO teardown, which is intentionally not part of this port.
 */
interface DiskWorkAccess : OperationSubmitter {
    /** The process-wide claim; every files session must use this same instance. */
    val usbClaim: UsbExclusiveClaim


    fun onConnected(deviceId: String? = null)

    fun onDisconnected()

    /** Admission predicate for the service and liveness checks. */
    fun hasOutstandingWork(): Boolean
}
