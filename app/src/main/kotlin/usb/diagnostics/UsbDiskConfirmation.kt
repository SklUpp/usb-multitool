package usb.diagnostics

import usb.operation.DestructiveConfirmation
import usb.operation.ConfirmationMismatchException

import usb.device.UsbDisk

/**
 * Throws [ConfirmationMismatchException] before any sector write when the
 * live disk does not match the identity/capacity the user confirmed.
 */
fun DestructiveConfirmation.requireMatch(identity: String, disk: UsbDisk) {
    requireMatch(identity, disk.geometry.capacityBytes)
}
