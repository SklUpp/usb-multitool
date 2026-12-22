package usb.fs

/**
 * Combine a primary files-operation failure with a subsequent volume-close failure.
 * Close errors must never erase the original cause: attach as [Throwable.addSuppressed].
 * When there is no primary error, returns [closeError] so the caller can decide whether
 * to surface it as status (success path) or rethrow.
 */
internal fun mergeCloseFailure(
    primary: Throwable?,
    closeError: Throwable,
    cleanupError: Throwable? = null,
): Throwable {
    val merged = if (primary != null) {
        if (closeError !== primary) primary.addSuppressed(closeError)
        primary
    } else {
        closeError
    }
    if (cleanupError != null && cleanupError !== merged) merged.addSuppressed(cleanupError)
    return merged
}

/**
 * Run [block] and always run [close]. A failure from [block] stays primary
 * (any close failure is attached as suppressed, never replacing it); a close
 * failure on the success path is thrown. Use instead of
 * `try { ... } finally { close() }`, where Kotlin would silently replace the
 * body exception with the close exception.
 */
internal inline fun <T> withCloseSuppressing(close: () -> Unit, block: () -> T): T {
    var primary: Throwable? = null
    try {
        return block()
    } catch (failure: Throwable) {
        primary = failure
        throw failure
    } finally {
        try {
            close()
        } catch (closeFailure: Throwable) {
            val current = primary
            if (current == null) throw closeFailure
            if (closeFailure !== current) current.addSuppressed(closeFailure)
        }
    }
}

/** Finally-block close for try/catch sites: [primary] (body failure) stays primary. */
internal inline fun closeSuppressingInto(primary: Throwable?, close: () -> Unit) {
    try {
        close()
    } catch (closeFailure: Throwable) {
        if (primary == null) throw closeFailure
        if (closeFailure !== primary) primary.addSuppressed(closeFailure)
    }
}

/**
 * Body succeeded (file created/deleted/synced) but umount/sync of the volume handle failed.
 * Must surface as [usb.operation.OperationState.Partial] — never Completed / green success.
 */
class CloseAfterSuccessException(cause: Throwable) : Exception(
    "Change applied, but volume close/sync was not confirmed: " +
        (cause.message ?: cause.javaClass.simpleName) +
        ". If the stick will not remount, run e2fsck on a PC — this app does not clear dirty flags",
    cause,
)
