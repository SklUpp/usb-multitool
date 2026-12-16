package usb.ui

import android.content.res.Resources
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalResources
import usb.multitool.R

private val APPLIED_SETTINGS = Regex("^Applied (\\d+) Ventoy global settings?$")
private val LINKED_IMAGES = Regex("^Linked (\\d+) image\\(s\\) to .+$")
private val IMPORTED_BYTES = Regex("^Imported (\\d+) bytes to .+$")
private val WROTE_PATH = Regex("^Wrote (.+)$")

/**
 * Known backend operation result strings are English technical text. Translate the ones
 * that users see in the status surfaces; unknown provider details stay as-is.
 */
internal fun localizedOperationResult(message: String?, resources: Resources): String? {
    val text = message?.trim().orEmpty()
    if (text.isEmpty()) return null
    APPLIED_SETTINGS.matchEntire(text)?.let {
        return resources.getString(
            R.string.op_result_ventoy_settings_applied,
            it.groupValues[1].toIntOrNull() ?: 0,
        )
    }
    if (text == "No Ventoy setting changed") {
        return resources.getString(R.string.op_result_ventoy_no_changes)
    }
    if (text == "ventoy.json plugin fields saved") {
        return resources.getString(R.string.op_result_ventoy_plugins_saved)
    }
    if (text.startsWith("Global controls saved")) {
        return resources.getString(R.string.op_result_global_controls_saved)
    }
    LINKED_IMAGES.matchEntire(text)?.let {
        return resources.getString(
            R.string.op_result_linked_images,
            it.groupValues[1].toIntOrNull() ?: 0,
        )
    }
    IMPORTED_BYTES.matchEntire(text)?.let {
        return resources.getString(
            R.string.op_result_imported_bytes,
            it.groupValues[1].toLongOrNull() ?: 0L,
        )
    }
    WROTE_PATH.matchEntire(text)?.let {
        return resources.getString(R.string.op_result_wrote_path, it.groupValues[1])
    }
    if (text == "No Ventoy data partition on this disk") {
        return resources.getString(R.string.op_result_no_ventoy_data_partition)
    }
    return text
}

@Composable
internal fun localizedOperationResult(message: String?): String? =
    localizedOperationResult(message, LocalResources.current)
