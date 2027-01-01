package usb.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import usb.service.OperationToken

class ShellP3Test {
    @Test
    fun idleReadyMessageHasNoStatusDetails() {
        val state = AppUiState(statusMessage = UiMessage.Key(UiMessageKey.Ready))
        assertFalse(shellHasStatusDetails(state))
    }

    @Test
    fun noMessageHasNoStatusDetails() {
        assertFalse(shellHasStatusDetails(AppUiState()))
    }

    @Test
    fun nonReadyStatusMessageHasDetails() {
        val state = AppUiState(statusMessage = UiMessage.Key(UiMessageKey.NoDevice))
        assertTrue(shellHasStatusDetails(state))
    }

    @Test
    fun rawStatusMessageHasDetails() {
        val state = AppUiState(statusMessage = UiMessage.Raw("probe failed"))
        assertTrue(shellHasStatusDetails(state))
    }

    @Test
    fun readyWithOperationStillHasDetails() {
        val state = AppUiState(statusMessage = UiMessage.Key(UiMessageKey.Ready))
        // Operation presence alone qualifies, independent of the idle message.
        val withOperation = state.copy(
            operation = OperationProgress(
                state = OperationState.Running,
                title = OperationTitle.Upload,
                token = OperationToken(1L),
            ),
        )
        assertTrue(shellHasStatusDetails(withOperation))
    }

    @Test
    fun tabLabelFontScaleCapsAtLargeScales() {
        assertEquals(1.0f, navigationTabLabelFontScale(1.0f), 0.001f)
        assertEquals(1.15f, navigationTabLabelFontScale(1.15f), 0.001f)
        assertEquals(1.3f, navigationTabLabelFontScale(2.0f), 0.001f)
        assertEquals(0.85f, navigationTabLabelFontScale(0.7f), 0.001f)
    }
}
