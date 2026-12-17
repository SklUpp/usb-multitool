package usb.multitool

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import usb.ui.AppUiState
import usb.ui.DevicePresence
import usb.ui.FilesScreen
import usb.ui.PartitionTab

/** Emulator-rendered warning contract for an unconfirmed volume close/sync. */
@RunWith(AndroidJUnit4::class)
class FilesScreenWarningEmulatorTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun restartWarning(): String =
        InstrumentationRegistry.getInstrumentation().targetContext.getString(
            R.string.msg_volume_sync_unconfirmed,
            "I/O error",
        )

    private fun assertRestartGuidance(message: String) {
        // Guard the intentional wording invariant, not only a resource self-comparison:
        // reverting the string to "unplug and reconnect" must fail here. Both shipped
        // locales are checked explicitly so the test works on ru/en emulators.
        val language =
            InstrumentationRegistry.getInstrumentation().targetContext
                .resources.configuration.locales[0].language
        if (language == "ru") {
            assertTrue("warning must tell the user to close the app: $message", message.contains("полностью закройте"))
            assertTrue("warning must tell the user to open the app again: $message", message.contains("откройте его заново"))
            assertTrue("warning must forbid writing until restart: $message", message.contains("перед записью"))
        } else {
            val lower = message.lowercase()
            assertTrue("warning must tell the user to fully close the app: $message", lower.contains("fully close"))
            assertTrue("warning must tell the user to open the app again: $message", lower.contains("open it again"))
            assertTrue("warning must forbid writing until restart: $message", lower.contains("before writing"))
        }
    }

    @Test
    fun unconfirmedWarningSaysRestartAndOffersNoReconnectButton() {
        val expected = restartWarning()
        assertRestartGuidance(expected)
        val reconnect =
            InstrumentationRegistry.getInstrumentation().targetContext
                .getString(R.string.files_reconnect_usb)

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
        composeRule.onNodeWithText("Reconnect USB").assertDoesNotExist()
    }

    @Test
    fun retainedPartitionsAlsoShowRestartWarningWithoutReconnect() {
        val expected = restartWarning()
        assertRestartGuidance(expected)
        val reconnect =
            InstrumentationRegistry.getInstrumentation().targetContext
                .getString(R.string.files_reconnect_usb)

        composeRule.setContent {
            MaterialTheme {
                FilesScreen(
                    state = AppUiState(
                        presence = DevicePresence.Ready,
                        selectedPartitionId = "1",
                        partitions = listOf(
                            PartitionTab(
                                id = "1",
                                name = "DATA",
                                readOnly = false,
                                startLba = 0uL,
                                sectorCount = 2048uL,
                            ),
                        ),
                        volumeSyncUnconfirmed = "I/O error",
                    ),
                    onIntent = {},
                )
            }
        }

        composeRule.onNodeWithText(expected).assertIsDisplayed()
        composeRule.onNodeWithText(reconnect).assertDoesNotExist()
        composeRule.onNodeWithText("Reconnect USB").assertDoesNotExist()
    }
}
