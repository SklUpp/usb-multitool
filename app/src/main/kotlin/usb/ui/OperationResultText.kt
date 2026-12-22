package usb.ui

import android.content.res.Resources
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalResources
import usb.multitool.R

private val APPLIED_SETTINGS = Regex("^Applied (\\d+) Ventoy global settings?$")
private val LINKED_IMAGES = Regex("^Linked (\\d+) image\\(s\\) to .+$")
private val IMPORTED_BYTES = Regex("^Imported (\\d+) bytes to .+$")
private val WROTE_PATH = Regex("^Wrote (.+)$")
private val CREATED_FORMATTED = Regex("^Created partition at LBA (\\d+) \\((\\d+) sectors\\), formatted as (.+)$")
private val CREATED_FORMATTED_LABEL = Regex("^Created partition at LBA (\\d+) \\((\\d+) sectors\\), formatted as (.+), label '(.+)'$")
private val CREATED_UNFORMATTED = Regex("^Created partition at LBA (\\d+) \\((\\d+) sectors\\), unformatted$")
private val RENAMED_PARTITION = Regex("^Renamed partition at LBA (\\d+) to '(.+)'$")
private val LABEL_CHANGED = Regex("^Volume label of (.+) changed to '(.+)' \\((.+)\\)$")
private val RESTORED_GPT = Regex("^Restored (\\d+) GPT critical sectors from (.+): (\\d+) partitions, backup at LBA (\\d+) verified$")
private val RELOCATED_GPT = Regex("^GPT backup relocated to LBA (\\d+): (\\d+) partitions kept$")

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
    if (text == "No image selected for the Windows setup link") {
        return resources.getString(R.string.op_result_no_image_selected)
    }
    CREATED_FORMATTED_LABEL.matchEntire(text)?.let {
        return resources.getString(
            R.string.op_result_partition_created_formatted_label,
            it.groupValues[1].toLongOrNull() ?: 0L,
            it.groupValues[2].toLongOrNull() ?: 0L,
            it.groupValues[3],
            it.groupValues[4],
        )
    }
    CREATED_FORMATTED.matchEntire(text)?.let {
        return resources.getString(
            R.string.op_result_partition_created_formatted,
            it.groupValues[1].toLongOrNull() ?: 0L,
            it.groupValues[2].toLongOrNull() ?: 0L,
            it.groupValues[3],
        )
    }
    CREATED_UNFORMATTED.matchEntire(text)?.let {
        return resources.getString(
            R.string.op_result_partition_created_unformatted,
            it.groupValues[1].toLongOrNull() ?: 0L,
            it.groupValues[2].toLongOrNull() ?: 0L,
        )
    }
    RENAMED_PARTITION.matchEntire(text)?.let {
        return resources.getString(
            R.string.op_result_partition_renamed,
            it.groupValues[1].toLongOrNull() ?: 0L,
            it.groupValues[2],
        )
    }
    LABEL_CHANGED.matchEntire(text)?.let {
        return resources.getString(
            R.string.op_result_volume_label_changed,
            it.groupValues[1],
            it.groupValues[2],
            it.groupValues[3],
        )
    }
    RESTORED_GPT.matchEntire(text)?.let {
        return resources.getString(
            R.string.op_result_gpt_restored,
            it.groupValues[1].toLongOrNull() ?: 0L,
            it.groupValues[2],
            it.groupValues[3].toLongOrNull() ?: 0L,
            it.groupValues[4].toLongOrNull() ?: 0L,
        )
    }
    RELOCATED_GPT.matchEntire(text)?.let {
        return resources.getString(
            R.string.op_result_gpt_relocated,
            it.groupValues[1].toLongOrNull() ?: 0L,
            it.groupValues[2].toLongOrNull() ?: 0L,
        )
    }
    return text
}

@Composable
internal fun localizedOperationResult(message: String?): String? =
    localizedOperationResult(message, LocalResources.current)
