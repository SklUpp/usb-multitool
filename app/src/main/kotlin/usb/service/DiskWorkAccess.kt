package usb.service

import usb.device.UsbExclusiveClaim
import usb.operation.DiskOperation

/**
 * Everything the UI layer needs from the process-wide disk controller: submit work,
 * follow attachment lifecycle, ask whether work is outstanding, and share the single
 * USB claim. Wake/service binding and process-IO scope stay on [DiskController] itself.
 *
 * Production wiring: the only `DiskController.get()` call is the composition root in
 * `MainActivity`'s ViewModel factory; tests inject a fake.
 */
interface DiskWorkAccess {
    /** The process-wide claim; every files session must use this same instance. */
    val usbClaim: UsbExclusiveClaim

    fun submit(operation: DiskOperation, token: OperationToken): OperationHandle

    fun onConnected(deviceId: String? = null)

    fun onDisconnected()

    /** Admission predicate for the service and liveness checks. */
    fun hasOutstandingWork(): Boolean
}
