package usb.files.transfer

/** Domain conflict for USB↔SAF transfers. UI maps to/from its own types at the boundary. */
data class TransferConflict(
    val pathLabel: String,
    val name: String,
    val isDirectory: Boolean,
    val destinationEmpty: Boolean? = null,
)

enum class TransferDecision {
    Skip,
    ReplaceFile,
    Cancel,
}

/**
 * Park/resume cursor for [BatchTransferService.downloadChildren]. [remainingRoots] are
 * not-yet-started sibling roots; when [activeRoot] is set, [remainingRelative] continues
 * inside that root (including the conflicted entry) without re-placing the nonempty dest dir.
 */
data class DownloadCursor(
    val remainingRoots: List<String>,
    val activeRoot: String? = null,
    val remainingRelative: List<String> = emptyList(),
)

/**
 * Park/resume cursor for SAF→USB tree uploads. [remainingRoots] are not-yet-started sibling
 * names at the destination level; when [activeRoot] is set, [remainingRelative] continues
 * inside that source root and [ancestorUris] preserves the source-URI chain for cycle-safe
 * resume. Mirrors [DownloadCursor] so one dialog/park model can serve both directions.
 */
data class UploadCursor(
    val remainingRoots: List<String> = emptyList(),
    val activeRoot: String? = null,
    val remainingRelative: List<String> = emptyList(),
    val ancestorUris: List<String> = emptyList(),
)
