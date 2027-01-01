package usb.ui

import android.content.res.Resources
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.util.Locale
import kotlinx.coroutines.flow.StateFlow
import usb.formatBinaryBytesPerSecond
import usb.formatEtaDuration
import usb.formatEtaDurationSpoken
import usb.multitool.R
import usb.remainingSeconds
import usb.image.ReadbackProblem
import usb.image.ReadbackVerdict

/**
 * One numeric progress line: percent, throughput and ETA only when measured. Each fact
 * stays separate so a missing speed never hides a known ETA and vice versa.
 */
internal fun operationProgressFacts(metric: String?, speed: String?, eta: String?): String =
    listOfNotNull(metric, speed, eta).filter { it.isNotEmpty() }.joinToString(FACT_SEPARATOR)

/** Field separator shared by every status surface: bar, dialog, snackbar and journal prefix. */
internal const val FACT_SEPARATOR = ", "

/** Colour family of one status fact; `error` is reserved for real failures. */
internal enum class StatusTone { Neutral, Success, Warning, Error }

@Composable
internal fun StatusTone.contentColor(): Color =
    when (this) {
        StatusTone.Neutral -> MaterialTheme.colorScheme.onSurfaceVariant
        StatusTone.Success -> MaterialTheme.colorScheme.primary
        // Partial / unverified: tertiary (amber), not error — error is reserved for failures.
        StatusTone.Warning -> MaterialTheme.colorScheme.tertiary
        StatusTone.Error -> MaterialTheme.colorScheme.error
    }

/**
 * One fact set for every surface, in one fixed order: name, state, progress
 * ([operationProgressFacts]), readback verdict, result. Missing values stay null and are
 * omitted by the renderer instead of printing an empty or placeholder line.
 */
internal data class OperationStatusFacts(
    val name: String,
    val state: String,
    val progress: String?,
    /** [progress] with the ETA clock replaced by spoken words for TalkBack. */
    val progressSpoken: String?,
    val readback: String?,
    val readbackTone: StatusTone,
    val result: String?,
    val resultTone: StatusTone,
    val tone: StatusTone,
) {
    /** Compact one-line summary; the progress/result details stay separate. */
    val summary: String get() = if (state.isBlank()) name else "$name: $state"
}

internal fun newerStandaloneStatusMessage(
    operation: OperationProgress?,
    statusMessage: UiMessage?,
    statusSequence: Long,
    operationStatusSequence: Long,
): UiMessage? =
    // A refusal (WaitForOperation, guard messages) can arrive while the operation is
    // still running; sequence ownership, not terminal state, decides what is newer.
    // A null operation keeps the plain status fallback of the host.
    statusMessage?.takeIf { operation == null || statusSequence > operationStatusSequence }

internal fun newerStandaloneStatusMessage(state: AppUiState): UiMessage? =
    newerStandaloneStatusMessage(
        operation = state.operation,
        statusMessage = state.statusMessage,
        statusSequence = state.statusSequence,
        operationStatusSequence = state.operationStatusSequence,
    )

/** What the standalone-status snackbar action should do instead of always opening the journal. */
internal enum class StandaloneNextStep { Journal, GrantPermission }

internal fun standaloneNextStep(message: UiMessage?): StandaloneNextStep =
    if ((message as? UiMessage.Key)?.key == UiMessageKey.PermissionRequired) {
        StandaloneNextStep.GrantPermission
    } else {
        StandaloneNextStep.Journal
    }

/** Errors keep the snackbar visible longer; informational feedback stays short. */
internal fun UiMessage.isErrorStatus(): Boolean = when (this) {
    is UiMessage.Failure -> failure != OperationFailure.Cancelled
    is UiMessage.InvalidTargetLayout -> true
    is UiMessage.Raw -> true
    is UiMessage.Key -> when (key) {
        UiMessageKey.NoDevice,
        UiMessageKey.PermissionRequired,
        UiMessageKey.DeviceBusy,
        UiMessageKey.DeviceDisconnected,
        UiMessageKey.WaitForOperation,
        UiMessageKey.OperationInProgress,
        UiMessageKey.FormatUnsupported,
        UiMessageKey.InvalidFreeRegion,
        UiMessageKey.RawRangeInvalid,
        UiMessageKey.RawShaMismatch,
        UiMessageKey.NoIsoForLink,
        UiMessageKey.NoDeviceForLink,
        UiMessageKey.LinkMismatch,
        UiMessageKey.FilesPickTargetInvalid,
        UiMessageKey.VentoyDataPartitionMissing,
        UiMessageKey.VentoyDataPartitionRequired,
        UiMessageKey.OverwriteNotConfirmed,
        UiMessageKey.TargetChanged,
        UiMessageKey.CannotOpenUsb,
        UiMessageKey.CannotReadUsb,
        UiMessageKey.CannotReadPartitionTable,
        UiMessageKey.UasDeviceUnsupported,
        UiMessageKey.IsoHashFailed,
        UiMessageKey.VentoyStoreUnavailable,
        UiMessageKey.VolumeSyncUnconfirmed,
        UiMessageKey.EjectBusy,
        UiMessageKey.EjectStale,
        UiMessageKey.EjectRescanRequired,
        UiMessageKey.VentoyIsoCandidatesLoadFailed,
        UiMessageKey.VentoyImageLinksLoadFailed,
        UiMessageKey.VentoyBindingsLoadFailed,
        UiMessageKey.VentoyGlobalSettingsReadFailed,
        UiMessageKey.TraceExportFailed,
        UiMessageKey.DiagnosticsExportFailed,
        -> true
        else -> false
    }
    else -> false
}

@Composable
internal fun rememberOperationStatusFacts(
    operation: OperationProgress?,
    diskSectorSize: Int,
    numberLocale: Locale = Locale.US,
): OperationStatusFacts? {
    if (operation == null) return null
    val name = OperationPresentation.label(operation.title)
    val stateLabel = OperationPresentation.stateLabel(operation.state, operation.phase)
    val resources = LocalResources.current
    // smartSummary / readScanSummary are @Composable; resolve here before remember.
    val failureText = operation.failure
        ?.takeIf { it != OperationFailure.Cancelled }
        ?.let { OperationPresentation.failureText(it) }
    val result = (operation.smartResult?.let { smartSummary(it) }
        ?: operation.readScanResult?.let { readScanSummary(it) }
        ?: if (operation.state == OperationState.Partial) {
            localizedOperationResult(operation.resultMessage, resources) ?: failureText
        } else {
            failureText ?: localizedOperationResult(operation.resultMessage, resources)
        })
    return remember(operation, diskSectorSize, resources, name, stateLabel, result, numberLocale) {
        computeOperationStatusFacts(
            op = operation,
            diskSectorSize = diskSectorSize,
            numberLocale = numberLocale,
            resources = resources,
            name = name,
            stateLabel = stateLabel,
            result = result,
        )
    }
}

private fun computeOperationStatusFacts(
    op: OperationProgress,
    diskSectorSize: Int,
    numberLocale: Locale = Locale.US,
    resources: Resources,
    name: String,
    stateLabel: String,
    result: String?,
): OperationStatusFacts {
    val running = op.state == OperationState.Running || op.state == OperationState.Queued
    // The state is its own field, so the metric never falls back to repeating it.
    val metric = when {
        op.bytesTotal > 0L && op.title.reportsCurrentFileBytes() ->
            resources.getString(R.string.op_batch_current_file_pct, (op.fraction * 100).toInt())
        op.bytesTotal > 0L -> resources.getString(
            R.string.op_progress_percent,
            (op.fraction * 100).toInt(),
        )
        op.bytesDone > 0L -> DeviceIdentity.formatCapacity(op.bytesDone.toULong(), numberLocale)
        else -> null
    }
    val speed =
        if (running && op.bytesPerSecond > 0L) formatBinaryBytesPerSecond(op.bytesPerSecond, numberLocale) else null
    val etaSeconds =
        if (running) remainingSeconds(op.bytesDone, op.bytesTotal, op.bytesPerSecond) else null
    val eta = etaSeconds?.let { resources.getString(R.string.op_eta, formatEtaDuration(it)) }
    val progress = operationProgressFacts(metric, speed, eta).takeIf { it.isNotEmpty() }
    val spokenEta = etaSeconds?.let {
        resources.getString(R.string.op_eta, formatEtaDurationSpoken(it, numberLocale))
    }
    val progressSpoken =
        operationProgressFacts(metric, speed, spokenEta).takeIf { it.isNotEmpty() }
    // Data-integrity result: stays visible after the operation ends, unlike a snackbar.
    val readback = op.rawWriteResult?.let { result ->
        val text = when (val verdict = result.readback) {
            ReadbackVerdict.VerifiedSampled ->
                resources.getString(R.string.raw_readback_verified_sampled)
            ReadbackVerdict.Verified ->
                if (result.writtenBytes.toULong() == result.range.byteLength(diskSectorSize)) {
                    resources.getString(R.string.raw_readback_verified)
                } else {
                    resources.getString(R.string.raw_readback_verified_partial, result.writtenBytes)
                }
            ReadbackVerdict.Skipped -> resources.getString(R.string.raw_readback_skipped)
            is ReadbackVerdict.Mismatch -> resources.getString(
                R.string.raw_readback_mismatch,
                verdict.mismatchedSectors.toLong(),
                verdict.firstMismatchLba.toLong(),
            )
            is ReadbackVerdict.Unverified -> resources.getString(
                R.string.raw_readback_unverified,
                verdict.range.startLba.toLong(),
                verdict.range.sectorCount.toLong(),
            )
            is ReadbackVerdict.Incomplete -> resources.getString(
                R.string.raw_readback_incomplete,
                resources.getString(
                    when (verdict.reason) {
                        ReadbackProblem.Cancelled -> R.string.raw_readback_reason_cancelled
                        ReadbackProblem.SourceChanged -> R.string.raw_readback_reason_source_changed
                        ReadbackProblem.IoError -> R.string.raw_readback_reason_io_error
                    },
                ),
            )
        }
        val tone = when (result.readback) {
            is ReadbackVerdict.Mismatch, is ReadbackVerdict.Incomplete -> StatusTone.Error
            is ReadbackVerdict.Unverified, ReadbackVerdict.Skipped -> StatusTone.Warning
            ReadbackVerdict.Verified, ReadbackVerdict.VerifiedSampled -> StatusTone.Success
        }
        val average = result.averageBytesPerSecond?.let {
            resources.getString(R.string.raw_average_speed, formatBinaryBytesPerSecond(it, numberLocale))
        }
        listOfNotNull(text, average).joinToString(" ") to tone
    }
    val tone = when {
        op.state == OperationState.Failed -> StatusTone.Error
        op.state == OperationState.Cancelled -> StatusTone.Neutral
        op.failure != null && op.failure != OperationFailure.Cancelled -> StatusTone.Error
        op.state == OperationState.Partial -> StatusTone.Warning
        op.state == OperationState.Completed -> StatusTone.Success
        else -> StatusTone.Neutral
    }
    return OperationStatusFacts(
        name = name,
        state = stateLabel,
        progress = progress,
        progressSpoken = progressSpoken,
        readback = readback?.first,
        readbackTone = readback?.second ?: StatusTone.Neutral,
        result = result,
        resultTone = when {
            (op.failure != null && op.failure != OperationFailure.Cancelled) ||
                op.state == OperationState.Failed -> StatusTone.Error
            op.state == OperationState.Partial -> StatusTone.Warning
            else -> StatusTone.Neutral
        },
        tone = tone,
    )
}

/** Readback fact for the details dialog; keeps [OperationStatusFacts] private. */
internal fun rawReadbackSummary(
    op: OperationProgress,
    diskSectorSize: Int,
    resources: Resources,
): String? = computeOperationStatusFacts(
    op = op,
    diskSectorSize = diskSectorSize,
    resources = resources,
    name = "",
    stateLabel = "",
    result = null,
).readback

/** High-frequency ticker value: only the child reading this flow recomposes on ticks. */
@Composable
internal fun rememberLiveOperation(
    fallbackOperation: OperationProgress?,
    progressFlow: StateFlow<OperationProgress?>?,
): OperationProgress? =
    if (progressFlow != null) {
        progressFlow.collectAsStateWithLifecycle().value ?: fallbackOperation
    } else {
        fallbackOperation
    }

/**
 * Compact active-operation bar pinned above the bottom navigation or safe area. Shown
 * only while the operation is running or queued. The body opens the status dialog; the
 * trailing Cancel button routes through the existing confirmation instead of cancelling
 * directly. No live region: ticks update the visible percent without announcing each one.
 */
@Composable
internal fun ActiveOperationBar(
    operation: OperationProgress,
    diskSectorSize: Int,
    numberLocale: Locale = Locale.US,
    onOpenDetails: () -> Unit,
    onRequestCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (operation.state != OperationState.Running &&
        operation.state != OperationState.Queued
    ) {
        return
    }
    val facts = rememberOperationStatusFacts(operation, diskSectorSize, numberLocale) ?: return
    val detail = listOfNotNull(facts.state, facts.progress)
        .filter { it.isNotEmpty() }
        .joinToString(FACT_SEPARATOR)
    val spokenDetail = listOfNotNull(facts.state, facts.progressSpoken)
        .filter { it.isNotEmpty() }
        .joinToString(FACT_SEPARATOR)
    val openDetailsLabel = stringResource(R.string.shell_status_open_details)
    val progressDescription = stringResource(R.string.shell_status_progress)
    val cancelable = OperationPresentation.isCancelable(operation)
    val total = operation.bytesTotal
    val animatedFraction by animateFloatAsState(
        targetValue = operation.fraction.coerceIn(0f, 1f),
        animationSpec = tween(100),
        label = "active-op-progress",
    )
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = MaterialTheme.colorScheme.onSurface,
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .semantics(mergeDescendants = true) {}
                        .clickable(
                            role = Role.Button,
                            onClickLabel = openDetailsLabel,
                            onClick = onOpenDetails,
                        )
                        .padding(vertical = 4.dp),
                    verticalArrangement = Arrangement.Center,
                ) {
                    Text(
                        text = facts.name,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (detail.isNotEmpty()) {
                        Text(
                            text = detail,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            // TalkBack hears the spoken ETA, not the clock digits.
                            modifier = if (spokenDetail.isNotEmpty()) {
                                Modifier.clearAndSetSemantics { contentDescription = spokenDetail }
                            } else {
                                Modifier
                            },
                        )
                    }
                }
                if (cancelable) {
                    TextButton(
                        onClick = onRequestCancel,
                        modifier = Modifier.heightIn(min = 48.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.action_cancel),
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
                if (!cancelable) {
                    Text(
                        text = stringResource(R.string.operation_not_cancelable_note),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 12.dp),
                    )
                }
            }
            val progressModifier = Modifier
                .fillMaxWidth()
                .height(3.dp)
                .semantics { contentDescription = progressDescription }
            if (total > 0L) {
                LinearProgressIndicator(
                    progress = { animatedFraction },
                    modifier = progressModifier,
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                )
            } else {
                LinearProgressIndicator(
                    modifier = progressModifier,
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                )
            }
        }
    }
}

/** [ActiveOperationBar] fed by the live ticker, absent on idle and terminal states. */
@Composable
internal fun LiveActiveOperationBar(
    fallbackOperation: OperationProgress?,
    progressFlow: StateFlow<OperationProgress?>?,
    diskSectorSize: Int,
    numberLocale: Locale = Locale.US,
    onOpenDetails: () -> Unit,
    onRequestCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val liveOperation = rememberLiveOperation(fallbackOperation, progressFlow)
    val active = liveOperation?.takeIf {
        it.state == OperationState.Running || it.state == OperationState.Queued
    }
    if (active != null) {
        ActiveOperationBar(
            operation = active,
            diskSectorSize = diskSectorSize,
            numberLocale = numberLocale,
            onOpenDetails = onOpenDetails,
            onRequestCancel = onRequestCancel,
            modifier = modifier,
        )
    }
}

/** Concise terminal-operation feedback for the shell snackbar. */
internal data class OperationOutcomeSnackbar(
    val message: String,
    val isError: Boolean,
)

@Composable
internal fun rememberOperationOutcomeSnackbar(
    operation: OperationProgress?,
    diskSectorSize: Int,
    numberLocale: Locale = Locale.US,
): OperationOutcomeSnackbar? {
    val terminal = operation?.takeIf { it.state.isTerminal() } ?: return null
    val facts = rememberOperationStatusFacts(terminal, diskSectorSize, numberLocale) ?: return null
    val detail = if (facts.tone == StatusTone.Error) {
        facts.result ?: facts.readback
    } else {
        facts.readback ?: facts.result
    }
    val message = if (detail.isNullOrBlank()) {
        facts.summary
    } else {
        facts.summary + FACT_SEPARATOR + detail
    }
    val isError = facts.tone == StatusTone.Error ||
        facts.resultTone == StatusTone.Error ||
        facts.readbackTone == StatusTone.Error
    return OperationOutcomeSnackbar(message = message, isError = isError)
}
