package usb.files.transfer

import java.io.IOException
import usb.files.FilesOperationPolicy
import usb.operation.DiskOperation
import usb.operation.OperationState

internal object TransferSupport {
    const val OCTET_STREAM = "application/octet-stream"

    fun decideConflict(
        conflict: TransferConflict,
        decide: (TransferConflict) -> TransferDecision,
    ): TransferDecision {
        val decision = decide(conflict)
        if (conflict.isDirectory && decision == TransferDecision.ReplaceFile) {
            throw IOException(
                FilesOperationPolicy.directoryConflictSkipOnlyMessage(conflict.pathLabel),
            )
        }
        return decision
    }

    fun markPartialIfMutated(operation: DiskOperation, failure: Throwable) {
        if (!operation.mutationAttempted) return
        if (operation.state != OperationState.Partial) {
            operation.state = OperationState.Partial
            if (operation.failureCause == null) operation.failureCause = failure
        }
    }
}

/** Mutable upload park position; [snapshot] is published before every conflict. */
internal class UploadParkState(
    var remainingRoots: List<String>,
    var activeRoot: String? = null,
    var remainingRelative: List<String> = emptyList(),
    var remainingChildren: List<String> = emptyList(),
    var ancestorUris: List<String> = emptyList(),
) {
    fun snapshot(): UploadCursor =
        UploadCursor(
            remainingRoots = remainingRoots,
            activeRoot = activeRoot,
            remainingRelative = remainingRelative,
            remainingChildren = remainingChildren,
            ancestorUris = ancestorUris,
        )

    /** Enter [root]; [ancestor] is its tree-scoped document URI. */
    fun beginRoot(root: String, ancestor: String) {
        activeRoot = root
        remainingRelative = emptyList()
        ancestorUris = listOf(ancestor)
    }

    /** Record the pending entry (path segments under the active root) before a conflict. */
    fun pending(path: List<String>, ancestors: List<String>) {
        remainingRelative = path
        ancestorUris = ancestors
    }

    /** Drop the first settled child name; resume must not re-copy it. */
    fun settle(name: String) {
        remainingRelative = remainingRelative.toMutableList().also { pending ->
            val index = pending.indexOf(name)
            if (index >= 0) pending.removeAt(index)
        }
    }

    /** Leave the active root and move on to the next sibling. */
    fun finishRoot() {
        activeRoot = null
        remainingRelative = emptyList()
        ancestorUris = emptyList()
        remainingRoots = remainingRoots.drop(1)
    }
}

/** Mutable park position published via [DownloadCursor] snapshots. */
internal class DownloadParkState(
    var remainingRoots: List<String>,
    var activeRoot: String? = null,
    var remainingRelative: List<String> = emptyList(),
) {
    fun snapshot(): DownloadCursor =
        DownloadCursor(
            remainingRoots = remainingRoots,
            activeRoot = activeRoot,
            remainingRelative = remainingRelative,
        )
}

