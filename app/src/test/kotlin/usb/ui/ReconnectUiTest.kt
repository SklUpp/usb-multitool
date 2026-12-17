package usb.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import usb.service.OperationTokenGenerator

class ReconnectUiTest {
    @Test
    fun reconnectSetsBusyAndIgnoresDuplicateUntilFinished() {
        val accepted = UiReducer.reduce(AppUiState(), UiIntent.ReconnectUsbVolume)

        assertTrue(accepted.state.reconnectInFlight)
        assertTrue(accepted.state.deviceBusy)
        assertEquals(listOf(UiEffect.ReconnectUsbVolume), accepted.effects)
        assertEquals(
            UiMessage.Key(UiMessageKey.ReconnectUsbRequested),
            accepted.state.statusMessage,
        )

        val duplicate = UiReducer.reduce(accepted.state, UiIntent.ReconnectUsbVolume)
        assertTrue(duplicate.effects.isEmpty())
        assertEquals(
            UiMessage.Key(UiMessageKey.WaitForOperation),
            duplicate.state.statusMessage,
        )

        val finished = UiReducer.reduce(duplicate.state, UiIntent.ReconnectUsbFinished)
        assertFalse(finished.state.reconnectInFlight)
        assertFalse(finished.state.deviceBusy)
    }

    @Test
    fun reconnectRefusedWhileOperationOwnsDevice() {
        val operation =
            OperationProgress(
                state = OperationState.Running,
                title = OperationTitle.ProbeDevice,
                token = OperationTokenGenerator.next(),
            )

        val result = UiReducer.reduce(
            AppUiState(operation = operation),
            UiIntent.ReconnectUsbVolume,
        )

        assertTrue(result.effects.isEmpty())
        assertFalse(result.state.reconnectInFlight)
        assertEquals(UiMessage.Key(UiMessageKey.DeviceBusy), result.state.statusMessage)
    }
}
