package usb.multitool

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Real Activity launch + shell smoke on the Android emulator. */
@RunWith(AndroidJUnit4::class)
class MainActivityEmulatorTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    private fun filesTabLabel(): String =
        InstrumentationRegistry.getInstrumentation().targetContext.getString(R.string.tab_files)

    private fun awaitFilesTab() {
        val filesTab = filesTabLabel()
        composeRule.waitUntil(timeoutMillis = 15_000) {
            composeRule.onAllNodesWithText(filesTab).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText(filesTab).assertIsDisplayed()
    }

    @Test
    fun launcherActivityShowsFilesShell() {
        awaitFilesTab()
    }

    @Test
    fun launcherActivityRecreationKeepsShellAlive() {
        awaitFilesTab()
        composeRule.activityRule.scenario.recreate()
        awaitFilesTab()
    }
}
