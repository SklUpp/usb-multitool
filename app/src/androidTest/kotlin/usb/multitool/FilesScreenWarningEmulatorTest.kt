package usb.multitool

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import usb.ui.AppUiState
import usb.ui.FilesScreen

/** Emulator-rendered warning contract for an unconfirmed volume close/sync. */
@RunWith(AndroidJUnit4::class)
class FilesScreenWarningEmulatorTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun unconfirmedWarningSaysRestartAndOffersNoReconnectButton() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val expected = context.getString(R.string.msg_volume_sync_unconfirmed, "I/O error")
        val reconnect = context.getString(R.string.files_reconnect_usb)

        composeRule.setContent {
            MaterialTheme {
                FilesScreen(
                    state = AppUiState(volumeSyncUnconfirmed = "I/O error"),
                    onIntent = {},
                )
            }
        }

        composeRule.onNodeWithText(expected).assertIsDisplayed()
        composeRule.onNodeWithText(reconnect).assertDoesNotExist()
    }
}
