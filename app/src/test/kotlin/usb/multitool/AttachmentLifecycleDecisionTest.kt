package usb.multitool

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import usb.service.OperationTokenGenerator
import usb.ui.AppUiState
import usb.ui.OperationProgress
import usb.ui.OperationState
import usb.ui.OperationTitle

class AttachmentLifecycleDecisionTest {
    @Test
    fun runningAndQueuedOperationsKeepReceiverLive() {
        assertTrue(
            attachmentNeedsLiveReceiver(
                AppUiState(
                    operation = OperationProgress(
                        state = OperationState.Running,
                        title = OperationTitle.ProbeDevice,
                        token = OperationTokenGenerator.next(),
                    ),
                ),
            ),
        )
        assertTrue(
            attachmentNeedsLiveReceiver(
                AppUiState(
                    operation = OperationProgress(
                        state = OperationState.Queued,
                        title = OperationTitle.ProbeDevice,
                        token = OperationTokenGenerator.next(),
                    ),
                ),
            ),
        )
    }

    @Test
    fun inFlightEjectReconnectAndDurableLatchesKeepReceiverLive() {
        assertTrue(attachmentNeedsLiveReceiver(AppUiState(ejectInFlight = true)))
        assertTrue(attachmentNeedsLiveReceiver(AppUiState(reconnectInFlight = true)))
        assertTrue(attachmentNeedsLiveReceiver(AppUiState(ejected = true)))
        assertTrue(
            attachmentNeedsLiveReceiver(
                AppUiState(volumeSyncUnconfirmed = "I/O error"),
            ),
        )
        assertTrue(attachmentNeedsLiveReceiver(AppUiState(volumeSyncUnconfirmed = "")))
    }

    @Test
    fun idleStateStopsReceiverAndReconcilesOnStart() {
        assertFalse(attachmentNeedsLiveReceiver(AppUiState()))
        assertFalse(
            attachmentNeedsLiveReceiver(
                AppUiState(
                    operation = OperationProgress(
                        state = OperationState.Completed,
                        title = OperationTitle.ProbeDevice,
                        token = OperationTokenGenerator.next(),
                    ),
                ),
            ),
        )
    }
}
