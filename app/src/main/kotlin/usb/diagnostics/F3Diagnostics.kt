package usb.diagnostics

import java.util.concurrent.CancellationException
import usb.device.UsbDisk
import usb.fs.F3ProbeNative
import usb.fs.F3ProbeReport
import usb.operation.DiskOperation
import usb.operation.OperationState

/** The F3 probe wrote sectors and could not prove that the device was left usable. */
class F3ProbeRestorationException(
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

/**
 * Destructive F3 capacity probe. The probe writes patterns across the advertised
 * capacity, so it requires the same identity/capacity confirmation as any raw write;
 * a mismatch is refused before [DiskOperation.mutationAttempted] is raised.
 *
 * A successful native run still reports Partial when the device could not be reset
 * or the report itself says restoration failed: the synthetic capacity is known but
 * the disk must be treated as possibly left in a probe state. Probe errors are
 * rethrown after the operation is marked Partial, never reported as Verified.
 */
object F3Diagnostics {
    fun probeCapacity(
        disk: UsbDisk,
        identity: String,
        confirmation: DestructiveConfirmation,
        resetDevice: () -> Boolean = {
            disk.bulkOnlyReset()
            true
        },
        operation: DiskOperation = DiskOperation("f3-probe"),
    ): F3ProbeReport =
        probeCapacityWith(
            disk = disk,
            identity = identity,
            confirmation = confirmation,
            resetDevice = resetDevice,
            operation = operation,
            prober = { device, reset, cancelled, progress ->
                F3ProbeNative.probe(
                    device = device,
                    resetDevice = reset,
                    isCancelled = cancelled,
                    onProgress = progress,
                )
            },
        )

    /** Test seam: same confirmation/state handling with an injected native probe. */
    internal fun probeCapacityWith(
        disk: UsbDisk,
        identity: String,
        confirmation: DestructiveConfirmation,
        resetDevice: () -> Boolean,
        operation: DiskOperation,
        prober: (
            UsbDisk,
            () -> Boolean,
            () -> Boolean,
            (Long, Long) -> Unit,
        ) -> F3ProbeReport,
    ): F3ProbeReport {
        confirmation.requireMatch(identity, disk)

        var resetAttempted = false
        var resetSucceeded = false
        var resetFailure: Throwable? = null
        val guardedReset: () -> Boolean = {
            resetAttempted = true
            try {
                val reset = resetDevice()
                if (reset) resetSucceeded = true
                reset
            } catch (failure: Throwable) {
                if (resetFailure == null) resetFailure = failure
                false
            }
        }

        operation.mutationAttempted = true
        val report =
            try {
                prober(
                    disk,
                    guardedReset,
                    { !operation.isActive() },
                    operation::report,
                )
            } catch (failure: Throwable) {
                resetFailure?.let { if (it !== failure) failure.addSuppressed(it) }
                markPartial(
                    operation,
                    if (operation.isActive()) {
                        failure
                    } else {
                        CancellationException("F3 probe cancelled after it began writing")
                    },
                )
                throw failure
            }

        val resetFailed: Throwable? =
            if (resetAttempted && !resetSucceeded) {
                resetFailure
                    ?: F3ProbeRestorationException("F3 probe could not reset the device")
            } else {
                null
            }
        val restorationFailure = when {
            resetFailure != null -> resetFailure
            resetFailed != null -> resetFailed
            !report.restoredOk ->
                F3ProbeRestorationException("F3 probe did not restore the device")
            else -> null
        }
        val normalized =
            if (restorationFailure == null) {
                report
            } else {
                report.copy(restoredOk = false)
            }

        if (restorationFailure != null) {
            markPartial(operation, restorationFailure)
        } else if (!operation.isActive()) {
            markPartial(
                operation,
                CancellationException("F3 probe cancelled after it began writing"),
            )
        } else if (operation.state == OperationState.Queued ||
            operation.state == OperationState.Running
        ) {
            operation.state = OperationState.Completed
        }
        return normalized
    }

    private fun markPartial(operation: DiskOperation, failure: Throwable) {
        when (operation.state) {
            OperationState.Queued, OperationState.Running -> {
                operation.state = OperationState.Partial
                operation.failureCause = failure
            }
            is OperationState.Partial -> {
                if (operation.failureCause == null) operation.failureCause = failure
            }
            else -> Unit
        }
    }
}

/**
 * Placeholder transport reset for callers that do not pass [F3Diagnostics.probeCapacity]'s
 * explicit callback. UsbDisk exposes no public BOT reset; fail loudly rather than claim
 * the device was restored.
 */
private fun UsbDisk.bulkOnlyReset() {
    throw UnsupportedOperationException(
        "UsbDisk has no public bulk-only reset; pass an explicit resetDevice callback",
    )
}
