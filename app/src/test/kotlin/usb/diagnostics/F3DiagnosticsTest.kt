package usb.diagnostics

import usb.operation.DestructiveConfirmation
import usb.operation.ConfirmationMismatchException

import java.io.IOException
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import usb.device.BlockGeometry
import usb.device.FakeBotSession
import usb.device.UsbDisk
import usb.device.capacityBytes
import usb.fs.F3FakeType
import usb.fs.F3ProbeReport
import usb.operation.DiskOperation
import usb.operation.OperationState

class F3DiagnosticsTest {
    private fun disk(): UsbDisk = UsbDisk(FakeBotSession(), BlockGeometry(512, 8UL))

    private fun confirmation(usb: UsbDisk) = DestructiveConfirmation("F3-TEST", usb.capacityBytes)

    private fun report(restoredOk: Boolean = true) =
        F3ProbeReport(
            fakeType = F3FakeType.GOOD,
            realSizeBytes = 4096L,
            announcedSizeBytes = 4096L,
            wrap = 0,
            cacheSizeBytes = 0L,
            blockOrder = 0,
            restoredOk = restoredOk,
        )

    @Test
    fun confirmationMismatchWritesNothingAndDoesNotMarkMutation() {
        val usb = disk()
        val operation = DiskOperation("f3-probe")
        var probed = false
        assertThrows(ConfirmationMismatchException::class.java) {
            F3Diagnostics.probeCapacityWith(
                disk = usb,
                identity = "OTHER",
                confirmation = confirmation(usb),
                resetDevice = { true },
                operation = operation,
            ) { _, _, _, _ ->
                probed = true
                report()
            }
        }
        assertFalse(probed)
        assertFalse(operation.mutationAttempted)
        assertEquals(OperationState.Queued, operation.state)
    }

    @Test
    fun successfulProbeCompletesAndReturnsReport() {
        val usb = disk()
        val operation = DiskOperation("f3-probe")
        var resetCalls = 0
        val result =
            F3Diagnostics.probeCapacityWith(
                disk = usb,
                identity = "F3-TEST",
                confirmation = confirmation(usb),
                resetDevice = { resetCalls++; true },
                operation = operation,
            ) { _, reset, cancelled, _ ->
                assertFalse(cancelled())
                assertTrue(reset())
                report()
            }
        assertTrue(result.restoredOk)
        assertEquals(1, resetCalls)
        assertTrue(operation.mutationAttempted)
        assertEquals(OperationState.Completed, operation.state)
    }

    @Test
    fun reportWithFailedRestorationReturnsPartialAndNormalizedReport() {
        val usb = disk()
        val operation = DiskOperation("f3-probe")
        val result =
            F3Diagnostics.probeCapacityWith(
                disk = usb,
                identity = "F3-TEST",
                confirmation = confirmation(usb),
                resetDevice = { true },
                operation = operation,
            ) { _, _, _, _ -> report(restoredOk = false) }
        assertFalse(result.restoredOk)
        assertEquals(OperationState.Partial, operation.state)
        assertTrue(operation.failureCause is F3ProbeRestorationException)
    }

    @Test
    fun failedResetCallbackForcesPartialEvenIfReportClaimsRestored() {
        val usb = disk()
        val operation = DiskOperation("f3-probe")
        val result =
            F3Diagnostics.probeCapacityWith(
                disk = usb,
                identity = "F3-TEST",
                confirmation = confirmation(usb),
                resetDevice = { false },
                operation = operation,
            ) { _, reset, _, _ ->
                assertFalse(reset())
                report(restoredOk = true)
            }
        assertFalse(result.restoredOk)
        assertEquals(OperationState.Partial, operation.state)
        assertTrue(operation.failureCause is F3ProbeRestorationException)
    }

    @Test
    fun probeFailureIsPartialAndRethrown() {
        val usb = disk()
        val operation = DiskOperation("f3-probe")
        val boom = IOException("probe transport failed")
        val thrown =
            assertThrows(IOException::class.java) {
                F3Diagnostics.probeCapacityWith(
                    disk = usb,
                    identity = "F3-TEST",
                    confirmation = confirmation(usb),
                    resetDevice = { true },
                    operation = operation,
                ) { _, _, _, _ -> throw boom }
            }
        assertSame(boom, thrown)
        assertEquals(OperationState.Partial, operation.state)
        assertSame(boom, operation.failureCause)
        assertTrue(operation.mutationAttempted)
    }

    @Test
    fun resetFailureIsSuppressedOntoProbeFailure() {
        val usb = disk()
        val operation = DiskOperation("f3-probe")
        val probeFailure = IOException("probe failed")
        val resetFailure = IllegalStateException("reset failed")
        val thrown =
            assertThrows(IOException::class.java) {
                F3Diagnostics.probeCapacityWith(
                    disk = usb,
                    identity = "F3-TEST",
                    confirmation = confirmation(usb),
                    resetDevice = { throw resetFailure },
                    operation = operation,
                ) { _, reset, _, _ ->
                    reset()
                    throw probeFailure
                }
            }
        assertSame(probeFailure, thrown)
        assertEquals(1, thrown.suppressed.size)
        assertSame(resetFailure, thrown.suppressed[0])
        assertEquals(OperationState.Partial, operation.state)
    }

    @Test
    fun cancellationAfterMutationBeginsIsPartialNotCompleted() {
        val usb = disk()
        val active = AtomicBoolean(false)
        val operation = DiskOperation(name = "f3-probe", active = { active.get() })
        val result =
            F3Diagnostics.probeCapacityWith(
                disk = usb,
                identity = "F3-TEST",
                confirmation = confirmation(usb),
                resetDevice = { true },
                operation = operation,
            ) { _, _, cancelled, _ ->
                assertTrue(cancelled())
                report()
            }
        assertTrue(result.restoredOk)
        assertEquals(OperationState.Partial, operation.state)
        assertTrue(operation.failureCause is CancellationException)
        assertTrue(operation.mutationAttempted)
    }

    @Test
    fun existingPartialCauseIsNotOverwritten() {
        val usb = disk()
        val prior = IOException("prior failure")
        val operation = DiskOperation("f3-probe")
        operation.state = OperationState.Partial
        operation.failureCause = prior
        F3Diagnostics.probeCapacityWith(
            disk = usb,
            identity = "F3-TEST",
            confirmation = confirmation(usb),
            resetDevice = { true },
            operation = operation,
        ) { _, _, _, _ -> report(restoredOk = false) }
        assertEquals(OperationState.Partial, operation.state)
        assertSame(prior, operation.failureCause)
    }
}
