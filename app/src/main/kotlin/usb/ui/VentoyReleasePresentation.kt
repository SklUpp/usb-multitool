package usb.ui

/**
 * Pure version facts for the Ventoy header. The downloaded release is what Install/Update
 * will use, so it shadows the bundled release for the target side of the comparison while
 * the installed side stays the real version read from the stick.
 */
data class VentoyReleaseComparison(
    val installed: String?,
    val target: String?,
    /** Null when either side is absent or not dotted-numeric; 0 means identical. */
    val order: Int?,
)

fun ventoyTargetRelease(bundled: String?, downloaded: String?): String? =
    downloaded?.trim()?.takeIf { it.isNotEmpty() }
        ?: bundled?.trim()?.takeIf { it.isNotEmpty() }

/**
 * Release the Update action ends at. Update first downloads a checked upstream that is
 * newer than the local payload, so its label must name that upstream instead of the old
 * local/installed version; Install keeps naming the local bundled/downloaded target.
 * A null pinned answer means the upstream was not checked through the normal fence, so
 * the click handler would write the local target directly.
 */
fun ventoyUpdateTargetRelease(
    bundled: String?,
    downloaded: String?,
    upstream: String?,
    upstreamPinned: Boolean?,
): String? {
    val local = ventoyTargetRelease(bundled, downloaded)
    val checked = upstream?.trim()?.takeIf { it.isNotEmpty() }
    if (upstreamPinned == null || checked == null) return local
    if (local == null) return checked
    val comparison = ventoyReleaseComparison(local, checked)
    return if (comparison.order != null && comparison.order > 0) checked else local
}

/**
 * True when a just-verified download should continue into exactly one Update
 * confirmation without a silent write. Mirrors the Update gate: an installed Ventoy
 * exists, the stick is attached and writable, Update is not blocked by 4K-native media,
 * no modal decision is open, and the downloaded release is strictly newer than the
 * installed one. App start, stale stores, equal/older downloads, first installs and
 * duplicate events therefore never fire on their own.
 */
fun ventoyUpdateAfterDownloadAllowed(state: AppUiState): Boolean {
    if (!state.actionsEnabled || state.hasPendingDecision) return false
    if (state.presence != DevicePresence.Ready) return false
    if (state.diskSectorSize > 512) return false
    if (!state.ventoyInstallAvailable) return false
    val installed = state.installedVentoyRelease?.trim()?.takeIf { it.isNotEmpty() }
        ?: return false
    val downloaded = state.downloadedVentoyRelease?.release
        ?.trim()?.takeIf { it.isNotEmpty() }
        ?: return false
    val comparison = ventoyReleaseComparison(installed, downloaded)
    return comparison.order != null && comparison.order > 0
}

fun ventoyReleaseComparison(installed: String?, target: String?): VentoyReleaseComparison {
    val left = installed?.trim()?.takeIf { it.isNotEmpty() }
    val right = target?.trim()?.takeIf { it.isNotEmpty() }
    if (left == null || right == null) {
        return VentoyReleaseComparison(left, right, order = null)
    }
    if (left == right) {
        return VentoyReleaseComparison(left, right, order = 0)
    }
    val leftParts = dotNumbers(left)
    val rightParts = dotNumbers(right)
    if (leftParts == null || rightParts == null) {
        return VentoyReleaseComparison(left, right, order = null)
    }
    val size = maxOf(leftParts.size, rightParts.size)
    for (index in 0 until size) {
        val a = leftParts.getOrElse(index) { 0L }
        val b = rightParts.getOrElse(index) { 0L }
        if (a != b) return VentoyReleaseComparison(left, right, order = b.compareTo(a))
    }
    return VentoyReleaseComparison(left, right, order = 0)
}

private fun dotNumbers(value: String): List<Long>? {
    val parts = value.split('.')
    if (parts.isEmpty() || parts.any { it.isEmpty() || it.length > 9 || it.any { c -> c !in '0'..'9' } }) {
        return null
    }
    return parts.map { it.toLong() }
}
