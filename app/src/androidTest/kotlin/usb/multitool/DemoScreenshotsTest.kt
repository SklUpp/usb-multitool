package usb.multitool

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream

/**
 * Captures the five main surfaces in demo mode (fake stick, no hardware) as PNGs
 * under `<externalFiles>/screenshots/` for the CI `ui-screenshots` artifact.
 * Visual smoke only — assertions stay at "screen rendered" level.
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
        val bitmap: Bitmap = composeRule.onRoot().captureToImage().asAndroidBitmap()
        val dir = File(context.getExternalFilesDir(null), "screenshots")
        dir.mkdirs()
        FileOutputStream(File(dir, name)).use { out ->
            assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out))
        }
    }

    private fun openTab(labelRes: Int, fileName: String, markerRes: Int) {
        val label = string(labelRes)
        composeRule.onAllNodes(hasText(label) and hasClickAction())[0].performClick()
        awaitText(string(markerRes))
        saveScreenshot(fileName)
    }

    @Test
    fun captureMainScreensInDemoMode() {
        awaitText(string(R.string.tab_partitions))

        openTab(R.string.tab_partitions, "01-partitions.png", R.string.partitions_layout_title)
        openTab(R.string.tab_files, "02-files.png", R.string.tab_files)
        openTab(R.string.tab_ventoy, "03-ventoy.png", R.string.tab_ventoy)
        openTab(R.string.tab_diagnostics, "04-diagnostics.png", R.string.tab_diagnostics)
        val settingsLabel = string(R.string.settings_title_screen)
        composeRule.onAllNodes(hasContentDescription(settingsLabel) and hasClickAction())[0]
            .performClick()
        awaitText(string(R.string.settings_demo_title))
        saveScreenshot("05-settings.png")
    }
}
