package usb.multitool

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import androidx.compose.ui.test.swipeUp
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Captures the main surfaces and nested screens in demo mode (fake stick, no
 * hardware) as PNGs under `<externalFiles>/screenshots/` for the CI
 * `ui-screenshots` artifact. Visual smoke only — assertions stay at
 * "screen rendered" level. Editor dialogs that need a loaded Ventoy document
 * are out of scope: the demo seed has no document.
 */
@RunWith(AndroidJUnit4::class)
class DemoScreenshotsTest {
    @get:Rule
    val composeRule = createEmptyComposeRule()

    private var scenario: ActivityScenario<MainActivity>? = null

    private val context: Context
        get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun string(id: Int): String = context.getString(id)

    private fun prefs() = context.getSharedPreferences("ui_prefs", Context.MODE_PRIVATE)

    @Before
    fun launchWithDemoMode() {
        // The viewmodel reads the flag once at init, so set it before launching.
        prefs().edit().putBoolean("demo_mode", true).commit()
        scenario = ActivityScenario.launch(MainActivity::class.java)
    }

    @After
    fun tearDown() {
        scenario?.close()
        scenario = null
        prefs().edit().putBoolean("demo_mode", false).commit()
    }

    private fun awaitText(text: String) {
        composeRule.waitUntil(timeoutMillis = 20_000) {
            composeRule.onAllNodesWithText(text, substring = true)
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.waitForIdle()
    }

    private fun saveScreenshot(name: String) {
        // Whole-display capture: dialog windows are separate roots that the
        // semantics captureToImage cannot reach.
        val device = androidx.test.uiautomator.UiDevice.getInstance(
            InstrumentationRegistry.getInstrumentation(),
        )
        val dir = File(context.getExternalFilesDir(null), "screenshots")
        dir.mkdirs()
        // Emulator under load sometimes raises a system "isn't responding" sheet
        // over the launcher; dismiss it so it never lands in a capture.
        runCatching { device.findObject(androidx.test.uiautomator.By.text("Wait"))?.click() }
        assertTrue(device.takeScreenshot(File(dir, name)))
    }

    private fun clickText(label: String) = clickBy(hasText(label) and hasClickAction())

    private fun clickBy(matcher: androidx.compose.ui.test.SemanticsMatcher) {
        // Lazy-list items can exist in semantics while partially off-screen: touch
        // injection then lands outside the window. Swipe until fully visible.
        repeat(16) {
            try {
                val interaction = composeRule.onAllNodes(matcher)[0]
                val node = interaction.fetchSemanticsNode()
                if (node != null && isFullyVisible(node.boundsInRoot)) {
                    interaction.performClick()
                    composeRule.waitForIdle()
                    return
                }
            } catch (e: AssertionError) {
                // Not composed yet (below the lazy-list prefetch window): swipe on.
            }
            try {
                composeRule.onAllNodes(hasScrollAction())[0]
                    .performTouchInput { swipeUp() }
            } catch (e: AssertionError) {
                // No scrollable ancestor composed yet; retry after idle.
            }
            composeRule.waitForIdle()
        }
        composeRule.onAllNodes(matcher)[0].performClick()
        composeRule.waitForIdle()
    }

    private fun isFullyVisible(bounds: androidx.compose.ui.geometry.Rect): Boolean {
        val root = composeRule.onRoot().fetchSemanticsNode()?.boundsInRoot ?: return false
        return bounds.left >= root.left && bounds.top >= root.top &&
            bounds.right <= root.right && bounds.bottom <= root.bottom
    }

    private fun openTab(labelRes: Int) {
        clickText(string(labelRes))
    }

    /** For Column+verticalScroll screens every node is composed; scroll action works directly. */
    private fun scrollToText(label: String) {
        composeRule.onAllNodesWithText(label)[0].performScrollTo()
        composeRule.waitForIdle()
    }

    /** LazyColumn composes only visible items: swipe the list until the marker appears. */
    private fun scrollLazyUntilText(label: String) {
        repeat(16) {
            if (composeRule.onAllNodesWithText(label, substring = true)
                    .fetchSemanticsNodes().isNotEmpty()
            ) {
                return
            }
            composeRule.onAllNodes(hasScrollAction())[0]
                .performTouchInput { swipeUp() }
            composeRule.waitForIdle()
        }
        composeRule.onNodeWithText(label).assertIsDisplayed()
    }

    private fun pressBack() {
        scenario?.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        composeRule.waitForIdle()
    }

    @Test
    fun captureMainScreensInDemoMode() {
        awaitText(string(R.string.tab_partitions))

        // Partitions root + create editor + RawWrite section.
        openTab(R.string.tab_partitions)
        awaitText(string(R.string.partitions_layout_title))
        saveScreenshot("01-partitions.png")

        // The create editor opens from a creatable free segment of the strip.
        val freeSuffix = string(R.string.partitions_strip_free_tap_a11y)
            .substringAfter("%1\$s").trim()
        clickBy(hasContentDescription(freeSuffix, substring = true) and hasClickAction())
        awaitText(string(R.string.partitions_create_title))
        saveScreenshot("02-partition-create.png")
        composeRule.onAllNodes(
            hasContentDescription(string(R.string.action_cancel)) and hasClickAction(),
        )[0].performClick()
        composeRule.waitForIdle()

        scrollLazyUntilText(string(R.string.partitions_raw_redesign_title))
        saveScreenshot("03-partitions-raw.png")

        // Files root + seeded folder.
        openTab(R.string.tab_files)
        awaitText(string(R.string.tab_files))
        saveScreenshot("04-files.png")
        clickText("ISOs")
        composeRule.waitForIdle()
        saveScreenshot("05-files-folder.png")
        pressBack()

        // Ventoy root + global settings card area.
        openTab(R.string.tab_ventoy)
        awaitText(string(R.string.tab_ventoy))
        saveScreenshot("06-ventoy.png")
        scrollToText(string(R.string.settings_title))
        saveScreenshot("07-ventoy-settings.png")

        // Diagnostics root + F3 / Backups sections.
        openTab(R.string.tab_diagnostics)
        awaitText(string(R.string.tab_diagnostics))
        saveScreenshot("08-diagnostics.png")
        scrollToText(string(R.string.diagnostics_f3_title))
        saveScreenshot("09-diagnostics-f3.png")
        scrollToText(string(R.string.diagnostics_backups_title))
        saveScreenshot("10-diagnostics-backups.png")

        // Settings + demo section.
        composeRule.onAllNodes(
            hasContentDescription(string(R.string.settings_title_screen)) and hasClickAction(),
        )[0].performClick()
        awaitText(string(R.string.settings_appearance_title))
        saveScreenshot("11-settings.png")
        scrollToText(string(R.string.settings_demo_title))
        saveScreenshot("12-settings-demo.png")
    }
}
