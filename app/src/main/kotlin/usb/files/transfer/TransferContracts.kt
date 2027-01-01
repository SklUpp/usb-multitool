package usb.files.transfer

/** Domain conflict for USB↔SAF transfers. UI maps to/from its own types at the boundary. */
data class TransferConflict(
    val pathLabel: String,
    val name: String,
    val isDirectory: Boolean,
    val destinationEmpty: Boolean? = null,
    /**
     * False when the destination engine cannot safely replace the existing entry
     * (SAF downloads: the provider offers no atomic rename), so the UI must not
     * offer ReplaceFile. USB uploads keep the default true.
     */
    val replaceFileAvailable: Boolean = true,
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
 * Park/resume cursor for SAF→USB tree uploads. [remainingRoots] are sibling names at the
 * destination level and keep the active root at their head (same shape as [DownloadCursor]);
 * when [activeRoot] is set, [remainingRelative] continues inside that source root,
 * [remainingChildren] snapshots the unresolved sibling names of the directory that holds
 * the pending entry (provider listings carry no order guarantee), and [ancestorUris]
 * preserves the source-URI chain for cycle-safe resume.
 */
data class UploadCursor(
    val remainingRoots: List<String> = emptyList(),
    val activeRoot: String? = null,
    val remainingRelative: List<String> = emptyList(),
    val remainingChildren: List<String> = emptyList(),
    val ancestorUris: List<String> = emptyList(),
)
