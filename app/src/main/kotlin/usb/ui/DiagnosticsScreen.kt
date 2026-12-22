package usb.ui

import android.net.Uri
import android.provider.DocumentsContract
import java.net.URLDecoder
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import usb.multitool.R

/**
 * SAF document/tree URIs become one canonical display path: percent-decoded document id,
 * forward slashes, no `.`/`..` or duplicate separators. The raw URI is not shown to the user.
 */
internal fun normalizedRestorePath(uri: String): String {
    val parsed = runCatching { Uri.parse(uri) }.getOrNull() ?: return uri
    val documentId =
        runCatching { DocumentsContract.getDocumentId(parsed) }.getOrNull()
            ?: runCatching { DocumentsContract.getTreeDocumentId(parsed) }.getOrNull()
    val source = documentId ?: parsed.path ?: return uri
    val raw = if (documentId != null) source.substringAfter(':', source) else source
    return normalizeDocumentPath(raw)
}

/** Pure segment normalizer shared by restore display and tests. */
internal fun normalizeDocumentPath(raw: String): String {
    var source = runCatching {
        // Keep literal '+' intact; SAF document ids use percent escapes only.
        URLDecoder.decode(raw.replace("+", "%2B"), "UTF-8")
    }.getOrDefault(raw).replace('\\', '/')
    val providerMarker = listOf("/document/", "document/", "/tree/", "tree/")
        .firstOrNull { source.contains(it) }
    if (providerMarker != null) {
        source = source.substringAfter(providerMarker)
    }
    // Drop a SAF volume prefix such as primary:, home: or raw:.
    val firstSlash = source.indexOf('/')
    val colon = source.indexOf(':')
    if (colon >= 0 && (firstSlash < 0 || colon < firstSlash)) {
        source = source.substring(colon + 1)
    }
    val segments = source.split('/')
    val normalized = ArrayList<String>(segments.size)
    for (segment in segments) {
        when (segment) {
            "", "." -> Unit
            ".." -> if (normalized.isNotEmpty()) normalized.removeAt(normalized.lastIndex)
            else -> normalized += segment
        }
    }
    return if (normalized.isEmpty()) "/" else "/" + normalized.joinToString("/")
}

/** Filename only for a compact source row; null when nothing is selected. */
private fun restoreFileName(uri: String?, displayName: String?): String? {
    displayName?.trim()?.takeIf { it.isNotBlank() }?.let { return it }
    val path = uri?.let(::normalizedRestorePath) ?: return null
    if (path == "/") return null
    return path.substringAfterLast('/').takeIf { it.isNotBlank() }
}

@Composable
private fun RestoreFileRow(
    label: String,
    fileName: String?,
    pickDescription: String,
    onPick: () -> Unit,
) {
    Surface(
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .padding(start = 12.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = fileName ?: stringResource(R.string.diagnostics_file_not_selected_short),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = if (fileName != null) FontWeight.Medium else FontWeight.Normal,
                    color = if (fileName != null) {
                        MaterialTheme.colorScheme.onSurface
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            FilledTonalIconButton(
                onClick = onPick,
                modifier = Modifier
                    .size(48.dp)
                    .semantics { contentDescription = pickDescription },
            ) {
                GlyphIcon(glyph = Glyph.File, size = 20.dp)
            }
        }
    }
}

@Composable
private fun BackupActionCard(
    glyph: Glyph,
    title: String,
    explainer: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        contentColor = if (enabled) {
            MaterialTheme.colorScheme.onSurface
        } else {
            MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
        },
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp),
    ) {
        val contentColor = LocalContentColor.current
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            GlyphIcon(glyph = glyph, size = 20.dp, tint = contentColor)
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = explainer,
                    style = MaterialTheme.typography.labelSmall,
                    color = contentColor.copy(alpha = contentColor.alpha * 0.8f),
                )
            }
        }
    }
}

/** Why actions are off right now; presence alone would say “Ready” after eject/busy. */
@Composable
private fun disabledActionReason(state: AppUiState): String = when {
    state.ejectInFlight || state.deviceBusy ->
        UiMessage.Key(UiMessageKey.WaitForOperation).localized()
    state.ejected ->
        UiMessage.Key(UiMessageKey.EjectRescanRequired).localized()
    else -> UiReducer.presenceMessage(state.presence).localized()
}

@Composable
fun DiagnosticsScreen(
    state: AppUiState,
    onIntent: (UiIntent) -> Unit,
    modifier: Modifier = Modifier,
    onPickBackupFolder: () -> Unit = {},
    onPickRescueFile: () -> Unit = {},
    onPickRescueMap: () -> Unit = {},
    onPickRescueFolder: () -> Unit = {},
    onPickGptFile: () -> Unit = {},
    onStartRescueBackup: () -> Unit = {},
    onCreateGptCopy: () -> Unit = {},
    /** Live persisted-grant check from the shell; required so a stale snapshot cannot ship. */
    backupFolderGrantValid: () -> Boolean,
    onOpenSmartDetails: () -> Unit = {},
    onExportDiagnostics: (DiagnosticsExportFormat) -> Unit = {},
) {
    var dangerExpanded by remember(state.device?.identity, state.device?.attachGeneration) {
        mutableStateOf(false)
    }
    // The report carries the drive serial and the on-device log; export needs its own
    // explicit confirmation instead of firing from the button directly.
    var exportConfirmOpen by remember { mutableStateOf(false) }
    // The merged card's pane and restore source survive rotation and scrolling. The picked
    // files themselves live in AppUiState, so switching panes never clears a selection.
    var restoreMode by rememberSaveable { mutableStateOf(false) }
    var restoreFromGpt by rememberSaveable { mutableStateOf(false) }
    val usbPresent = state.device != null &&
        (state.presence == DevicePresence.Ready || state.presence == DevicePresence.Busy)
    // Mirrors the keys emitted by the LazyColumn below so hiding offline cards
    // cannot shift the danger block onto another item. Cached because the item
    // list only changes when USB presence flips.
    val dangerItemIndex = remember(usbPresent) {
        buildList {
            add("steps")
            add("export")
            if (usbPresent) {
                add("checks")
                add("exfat")
                add("f3")
                add("backup-restore")
                add("gpt-repair")
            } else {
                add("presence-hint")
            }
            if (usbPresent) add("danger")
        }.indexOf("danger")
    }
    val dangerActionLabel = stringResource(
        if (dangerExpanded) R.string.diagnostics_collapse else R.string.diagnostics_expand,
    )
    val dangerStateLabel = stringResource(
        if (dangerExpanded) R.string.diagnostics_expanded else R.string.diagnostics_collapsed,
    )
    // Scroll state is hoisted so expanding the danger block can scroll its action into view.
    val listState = rememberLazyListState()
    LaunchedEffect(dangerExpanded) {
        if (dangerExpanded && dangerItemIndex >= 0) {
            listState.animateScrollToItem(dangerItemIndex)
        }
    }

    LazyColumn(
        modifier = modifier.fillMaxWidth(),
        state = listState,
        contentPadding = PaddingValues(bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "steps", contentType = "card") {
            SectionCard(title = stringResource(R.string.diagnostics_steps_title)) {
                Text(
                    text = stringResource(R.string.diagnostics_step1),
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(
                    text = stringResource(R.string.diagnostics_step2),
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(
                    text = stringResource(R.string.diagnostics_step3),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        item(key = "export", contentType = "card") {
            SectionCard(
                title = stringResource(R.string.diagnostics_report_title),
                subtitle = stringResource(R.string.diagnostics_report_subtitle),
            ) {
                FilledTonalButton(
                    onClick = { exportConfirmOpen = true },
                    enabled = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                ) {
                    GlyphIcon(glyph = Glyph.Download, size = 18.dp)
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.vd_diag_export))
                }
            }
        }

        if (usbPresent) {
            item(key = "checks", contentType = "card") {
            SectionCard(
                title = stringResource(R.string.diagnostics_checks_title),
                subtitle = stringResource(R.string.diagnostics_checks_subtitle),
                initiallyExpanded = false,
            ) {
                // Busy disables every check below; name the reason instead of leaving
                // a wall of grey controls with no explanation.
                if (state.presence == DevicePresence.Busy) {
                    EmptyHint(UiMessage.Key(UiMessageKey.WaitForOperation).localized())
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    DiagTile(
                        glyph = Glyph.Shield,
                        title = stringResource(R.string.diagnostics_self_test),
                        hint = stringResource(R.string.diagnostics_self_test_hint),
                        enabled = state.actionsEnabled,
                        highlighted = true,
                        actionLabel = stringResource(R.string.diagnostics_self_test_action),
                        onClick = { onIntent(UiIntent.RunSelfTest) },
                        modifier = Modifier.weight(1f),
                    )
                    DiagTile(
                        glyph = Glyph.Scan,
                        title = stringResource(R.string.diagnostics_read_scan),
                        hint = stringResource(R.string.diagnostics_read_scan_hint),
                        enabled = state.actionsEnabled,
                        actionLabel = stringResource(R.string.diagnostics_read_scan_action),
                        onClick = { onIntent(UiIntent.StartReadScan) },
                        modifier = Modifier.weight(1f),
                    )
                }
                DiagTile(
                    glyph = Glyph.Pulse,
                    title = stringResource(R.string.diagnostics_smart),
                    hint = stringResource(R.string.diagnostics_smart_hint),
                    enabled = state.actionsEnabled,
                    onClick = { onIntent(UiIntent.StartSmartRead) },
                    modifier = Modifier.fillMaxWidth(),
                )
                val checkOp = state.operation
                val checkLines = when {
                    checkOp?.title == OperationTitle.SmartRead ->
                        (checkOp.smartResult ?: state.smartResult)
                            ?.let { smartInspectionLines(it) }
                            .orEmpty()
                    checkOp?.title == OperationTitle.SelfTest ||
                        checkOp?.title == OperationTitle.ReadScan ->
                        OperationPresentation.lines(checkOp)
                    state.smartResult != null ->
                        smartInspectionLines(state.smartResult)
                    else -> emptyList()
                }
                InspectionText(checkLines)
                if (state.smartResult != null) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        FilledTonalButton(
                            onClick = onOpenSmartDetails,
                            enabled = true,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                        ) {
                            GlyphIcon(glyph = Glyph.Gpt, size = 18.dp)
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.smart_full_table_title))
                        }
                    }
                }
                // The report is useful without SMART too: it then carries F3/exFAT/
                // Ventoy facts and states that SMART was not run. It lives in its own
                // always-present card so export never needs an attached stick.
                if (checkOp?.title == OperationTitle.SelfTest ||
                    checkOp?.title == OperationTitle.ReadScan ||
                    checkOp?.title == OperationTitle.SmartRead
                ) {
                    OperationAction(state = state, onIntent = onIntent)
                }
            }
            }

            item(key = "exfat", contentType = "card") {
            val exfatPartitions = remember(state.partitions) {
                state.partitions.filter { it.filesystemId == usb.fs.FilesystemId.EXFAT }
            }
            val exfatPartitionIds = remember(exfatPartitions) {
                exfatPartitions.map { it.id }
            }
            var exfatPartitionId by rememberSaveable(state.device?.attachGeneration) {
                mutableStateOf<String?>(null)
            }
            var selectionResetNotice by rememberSaveable(state.device?.attachGeneration) {
                mutableStateOf(false)
            }
            // Read-only checks do not need the global Files selection: default to the
            // globally selected exFAT volume, then let the card pick in place.
            val rememberedSelectionValid =
                exfatPartitionId == null || exfatPartitions.any { it.id == exfatPartitionId }
            LaunchedEffect(exfatPartitionIds, exfatPartitionId) {
                if (!rememberedSelectionValid) {
                    // A removed/recreated partition invalidates the remembered id; reset
                    // to the live default and say so instead of silently switching.
                    exfatPartitionId = null
                    selectionResetNotice = true
                }
            }
            val exfatPartition = exfatPartitions.firstOrNull { it.id == exfatPartitionId }
                ?: state.selectedPartition()
                    ?.takeIf { it.filesystemId == usb.fs.FilesystemId.EXFAT }
                ?: exfatPartitions.firstOrNull()
            SectionCard(
                title = stringResource(R.string.diagnostics_exfat_title),
                subtitle = stringResource(R.string.diagnostics_exfat_subtitle),
                initiallyExpanded = false,
            ) {
                Text(
                    text = stringResource(R.string.diagnostics_exfat_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (exfatPartition == null) {
                    Text(
                        text = stringResource(R.string.diagnostics_exfat_no_partition),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    if (selectionResetNotice) {
                        Text(
                            text = stringResource(R.string.diagnostics_exfat_selection_reset),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.semantics {
                                liveRegion = LiveRegionMode.Polite
                            },
                        )
                    }
                    if (exfatPartitions.size > 1) {
                        PartitionDropdown(
                            // Only exFAT volumes are selectable; a non-exFAT row could
                            // never enable Check and was silently ignored before.
                            partitions = exfatPartitions,
                            selectedId = exfatPartition.id,
                            writeAccessOf = state::partitionWriteAccess,
                            usageOf = state::partitionUsageSnapshot,
                            phaseOf = state::partitionUsagePhase,
                            sectorSize = state.diskSectorSize,
                            enabled = state.actionsEnabled,
                            onSelect = {
                                exfatPartitionId = it
                                selectionResetNotice = false
                            },
                            showLba = true,
                        )
                    } else {
                        Text(
                            text = exfatPartition.name,
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                        )
                    }
                    val checkForPartition = state.exfatCheckOutcome
                        ?.takeIf { it.partitionId == exfatPartition.id }
                    val repairEnabled = state.actionsEnabled &&
                        checkForPartition != null &&
                        !checkForPartition.clean &&
                        // A repaired outcome describes a completed repair; repeating it
                        // would only rerun an unnecessary destructive write.
                        !checkForPartition.repaired
                    val repairReason = when {
                        !state.actionsEnabled ->
                            disabledActionReason(state)
                        checkForPartition == null ->
                            stringResource(R.string.diagnostics_exfat_repair_hint)
                        checkForPartition.repaired ->
                            stringResource(R.string.diagnostics_exfat_check_again)
                        // Clean means no errors were found; the outcome line below
                        // already names that reason without repeating it here.
                        checkForPartition.clean -> null
                        else -> null
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        FilledTonalButton(
                            onClick = { onIntent(UiIntent.RunExfatCheck(exfatPartition.id)) },
                            enabled = state.actionsEnabled,
                            modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.diagnostics_exfat_check),
                                style = MaterialTheme.typography.labelMedium,
                            )
                        }
                        Button(
                            onClick = { onIntent(UiIntent.RequestExfatRepair(exfatPartition.id)) },
                            // Repair only after a check found something to fix on this
                            // exact partition; the confirmation itself says to run Check.
                            enabled = repairEnabled,
                            modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.error,
                                contentColor = MaterialTheme.colorScheme.onError,
                            ),
                        ) {
                            Text(
                                text = stringResource(R.string.diagnostics_exfat_repair),
                                style = MaterialTheme.typography.labelMedium,
                            )
                        }
                    }
                    repairReason?.let { reason ->
                        Text(
                            text = reason,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    state.exfatCheckOutcome
                        ?.takeIf { it.partitionId == exfatPartition.id }
                        ?.let { outcome ->
                            val outcomeOk = outcome.clean || outcome.repaired
                            Surface(
                                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                shape = MaterialTheme.shapes.small,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    GlyphIcon(
                                        glyph = if (outcomeOk) Glyph.Check else Glyph.Info,
                                        size = 18.dp,
                                        tint = if (outcomeOk) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.error
                                        },
                                    )
                                    Text(
                                        text = if (outcome.repaired) {
                                            stringResource(
                                                R.string.diagnostics_exfat_repaired,
                                                normalizeProviderText(outcome.summary),
                                            )
                                        } else if (outcome.clean) {
                                            stringResource(R.string.diagnostics_exfat_clean)
                                        } else {
                                            stringResource(R.string.diagnostics_exfat_errors)
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = if (outcomeOk) {
                                            MaterialTheme.colorScheme.onSurface
                                        } else {
                                            MaterialTheme.colorScheme.error
                                        },
                                        modifier = Modifier
                                            .weight(1f)
                                            .semantics {
                                                liveRegion = LiveRegionMode.Polite
                                            },
                                    )
                                }
                            }
                        }
                }
            }
            }

            item(key = "f3", contentType = "card") {
            SectionCard(
                title = stringResource(R.string.diagnostics_f3_title),
                subtitle = stringResource(R.string.diagnostics_f3_subtitle),
                initiallyExpanded = false,
            ) {
                Text(
                    text = stringResource(R.string.diagnostics_f3_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                val f3Reason = if (!state.actionsEnabled) disabledActionReason(state) else null
                FilledTonalButton(
                    onClick = { onIntent(UiIntent.RequestF3Probe) },
                    enabled = f3Reason == null,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                ) {
                    GlyphIcon(glyph = Glyph.Pulse, size = 18.dp)
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.diagnostics_f3_run))
                }
                f3Reason?.let { reason ->
                    Text(
                        text = reason,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                state.f3Result?.let { result ->
                    val numberLocale = LocalAppNumberLocale.current
                    val f3Ok = result.capacityTrusted && result.restoredOk
                    // The verdict and its restored-sectors proof arrive together; one
                    // polite live region announces the outcome once, not every line.
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        shape = MaterialTheme.shapes.small,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.diagnostics_f3_result_title),
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                                color = if (f3Ok) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.error
                                },
                            )
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .semantics { liveRegion = LiveRegionMode.Polite },
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text(
                                    text = stringResource(
                                        R.string.diagnostics_f3_announced_value,
                                        usb.formatBinarySize(result.announcedSizeBytes, numberLocale),
                                    ),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Text(
                                    text = stringResource(
                                        R.string.diagnostics_f3_real_value,
                                        usb.formatBinarySize(result.realSizeBytes, numberLocale),
                                    ),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Text(
                                    text = stringResource(
                                        R.string.diagnostics_f3_type_value,
                                        f3TypeLabel(result.fakeType),
                                    ),
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (result.capacityTrusted) {
                                        MaterialTheme.colorScheme.onSurface
                                    } else {
                                        MaterialTheme.colorScheme.error
                                    },
                                )
                                val restoreLabel = stringResource(
                                    if (result.restoredOk) R.string.diagnostics_f3_restored_ok
                                    else R.string.diagnostics_f3_restored_failed,
                                )
                                Text(
                                    text = stringResource(
                                        R.string.diagnostics_f3_restored_value,
                                        restoreLabel,
                                    ),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (result.restoredOk) {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    } else {
                                        MaterialTheme.colorScheme.error
                                    },
                                )
                            }
                        }
                    }
                }
            }
            }
        }

        if (usbPresent) {
            item(key = "backup-restore", contentType = "card") {
                BackupRestoreCard(
                    state = state,
                    restoreMode = restoreMode,
                    restoreFromGpt = restoreFromGpt,
                    onRestoreModeChange = { restoreMode = it },
                    onRestoreFromGptChange = { restoreFromGpt = it },
                    backupFolderGrantValid = backupFolderGrantValid,
                    onIntent = onIntent,
                    onPickBackupFolder = onPickBackupFolder,
                    onStartRescueBackup = onStartRescueBackup,
                    onCreateGptCopy = onCreateGptCopy,
                    onPickRescueFile = onPickRescueFile,
                    onPickRescueMap = onPickRescueMap,
                    onPickRescueFolder = onPickRescueFolder,
                    onPickGptFile = onPickGptFile,
                )
            }

            item(key = "gpt-repair", contentType = "card") {
                GptRepairCard(state = state, onIntent = onIntent)
            }
        } else {
            item(key = "presence-hint", contentType = "hint") {
                PresenceHint(state.presence)
            }
        }

        if (usbPresent) {
            item(key = "danger", contentType = "danger") {
            val wipeReason =
                if (!state.actionsEnabled) disabledActionReason(state) else null
            Surface(
            shape = MaterialTheme.shapes.medium,
            color = MaterialTheme.colorScheme.errorContainer,
            contentColor = MaterialTheme.colorScheme.onErrorContainer,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clickable(
                            role = Role.Button,
                            onClickLabel = dangerActionLabel,
                        ) { dangerExpanded = !dangerExpanded }
                        .semantics { stateDescription = dangerStateLabel },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = stringResource(R.string.diagnostics_danger_zone_title),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier
                            .weight(1f)
                            .semantics { heading() },
                    )
                    GlyphIcon(
                        glyph = if (dangerExpanded) Glyph.ChevronUp else Glyph.ChevronDown,
                        tint = MaterialTheme.colorScheme.onErrorContainer,
                        size = 22.dp,
                    )
                }
                Text(
                    text = stringResource(R.string.diagnostics_danger_zone_body),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                )
                if (dangerExpanded) {
                    Button(
                        onClick = { onIntent(UiIntent.RequestDestructive(DestructiveAction.WIPE)) },
                        enabled = wipeReason == null,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                            contentColor = MaterialTheme.colorScheme.onError,
                        ),
                    ) {
                        GlyphIcon(glyph = Glyph.Trash, size = 18.dp)
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.diagnostics_wipe))
                    }
                    wipeReason?.let { reason ->
                        Text(
                            text = reason,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                        )
                    }
                }
            }
        }
            }
        }
    }

    if (exportConfirmOpen) {
        DiagnosticsExportDialog(
            onDismiss = { exportConfirmOpen = false },
            onExport = onExportDiagnostics,
        )
    }
}

/**
 * One card for both directions: a Backup / Restore pane selector, then only the selected
 * pane's controls. Both panes keep their original actions, reasons and status text; the
 * folder row belongs to Backup because restore never writes into it, and a run started in
 * the other pane keeps its Cancel visible here so a pane switch never hides it.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BackupRestoreCard(
    state: AppUiState,
    restoreMode: Boolean,
    restoreFromGpt: Boolean,
    onRestoreModeChange: (Boolean) -> Unit,
    onRestoreFromGptChange: (Boolean) -> Unit,
    backupFolderGrantValid: () -> Boolean,
    onIntent: (UiIntent) -> Unit,
    onPickBackupFolder: () -> Unit,
    onStartRescueBackup: () -> Unit,
    onCreateGptCopy: () -> Unit,
    onPickRescueFile: () -> Unit,
    onPickRescueMap: () -> Unit,
    onPickRescueFolder: () -> Unit,
    onPickGptFile: () -> Unit,
) {
    val title = stringResource(R.string.diagnostics_backup_restore_title_compact)
    SectionCard(
        title = title,
        subtitle = stringResource(R.string.diagnostics_backup_restore_subtitle_compact),
        trailing = {
            // One help entry for the whole card: where backups go, then both restore paths.
            InfoHelpButton(
                infoTitle = title,
                infoText = stringResource(R.string.vd_diag_backup_folder_hint) +
                    "\n\n" + stringResource(R.string.diagnostics_rescue_note) +
                    "\n\n" + stringResource(R.string.diagnostics_gpt_restore_info_text),
            )
        },
    ) {
        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
            SegmentedButton(
                selected = !restoreMode,
                onClick = { onRestoreModeChange(false) },
                shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
                modifier = Modifier.heightIn(min = 48.dp),
            ) { Text(stringResource(R.string.vd_diag_section_backup)) }
            SegmentedButton(
                selected = restoreMode,
                onClick = { onRestoreModeChange(true) },
                shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
                modifier = Modifier.heightIn(min = 48.dp),
            ) { Text(stringResource(R.string.vd_diag_section_restore)) }
        }
        // A run started in the other pane keeps a visible Cancel here; the selected pane
        // renders its own Apply/Cancel slot, so switching never hides an in-flight run.
        OperationAction(
            state = state,
            onIntent = onIntent,
            matchesTitle = if (restoreMode) {
                { title ->
                    title == OperationTitle.RescueBackup ||
                        title == OperationTitle.GptCriticalBackup
                }
            } else {
                { title ->
                    title == OperationTitle.Destructive(DestructiveAction.RESCUE_RESTORE)
                }
            },
        )
        if (restoreMode) {
            RestoreContent(
                state = state,
                restoreFromGpt = restoreFromGpt,
                onRestoreFromGptChange = onRestoreFromGptChange,
                onIntent = onIntent,
                onPickRescueFile = onPickRescueFile,
                onPickRescueMap = onPickRescueMap,
                onPickRescueFolder = onPickRescueFolder,
                onPickGptFile = onPickGptFile,
            )
        } else {
            BackupContent(
                state = state,
                backupFolderGrantValid = backupFolderGrantValid,
                onIntent = onIntent,
                onPickBackupFolder = onPickBackupFolder,
                onStartRescueBackup = onStartRescueBackup,
                onCreateGptCopy = onCreateGptCopy,
            )
        }
    }
}

/**
 * Backups writer: the single backup-folder path, one change action, and both capture
 * actions. The pane wrapper above owns the heading; repair lives on [GptRepairCard].
 */
@Composable
private fun BackupContent(
    state: AppUiState,
    backupFolderGrantValid: () -> Boolean,
    onIntent: (UiIntent) -> Unit,
    onPickBackupFolder: () -> Unit,
    onStartRescueBackup: () -> Unit,
    onCreateGptCopy: () -> Unit,
) {
    // The persisted SAF grant can vanish after startup while [AppUiState.backupFolderUsable]
    // still holds the old snapshot. Create clicks re-check the live grant: a lost grant
    // publishes that fact and opens the folder picker, which is the only screen that can
    // restore access (Settings has no backup control).
    val requestCreate: (() -> Unit) -> Unit = { create ->
        if (backupFolderGrantValid()) {
            create()
        } else {
            onIntent(
                UiIntent.SetBackupFolder(
                    uri = state.backupFolderUri,
                    name = state.backupFolderName,
                    usable = false,
                ),
            )
            onPickBackupFolder()
        }
    }
    val backupFolderReady = state.backupFolderUsable
    val noDeviceReason =
        if (state.actionsEnabled) null
        else disabledActionReason(state)
    val folderReason = when {
        backupFolderReady -> null
        state.backupFolderUri == null -> stringResource(R.string.msg_choose_backup_folder)
        else -> stringResource(R.string.msg_backup_folder_permission_lost)
    }
    val gptTableReason =
        if (state.partitionScheme == usb.partition.TableScheme.GPT) null
        else stringResource(R.string.diagnostics_create_gpt_requires_gpt)
    // One reason per action, in the order the user can fix it: drive, folder, table.
    val rescueCreateReason = noDeviceReason ?: folderReason
    val gptCreateReason = noDeviceReason ?: folderReason ?: gptTableReason
    val permissionLost = state.backupFolderUri != null && !backupFolderReady
    // Access loss is announced once under the folder row, so it is not repeated below
    // the capture actions.
    val actionReason = noDeviceReason ?: when {
        folderReason == null -> gptTableReason
        permissionLost -> null
        else -> folderReason
    }
    val folderStatusText = if (state.backupFolderUri == null) {
        stringResource(R.string.diagnostics_backup_folder_none)
    } else {
        normalizedRestorePath(state.backupFolderUri)
    }
    val folderStatusColor = when {
        state.backupFolderUri != null && !state.backupFolderUsable ->
            MaterialTheme.colorScheme.error
        state.backupFolderUri == null ->
            MaterialTheme.colorScheme.onSurfaceVariant
        else ->
            MaterialTheme.colorScheme.onSurface
    }
    val backupFolderActionLabel = stringResource(
        if (backupFolderReady) {
            R.string.diagnostics_backup_folder_change_a11y
        } else {
            // One action, not a row button plus a banner button.
            R.string.diagnostics_backup_folder_choose_a11y
        },
    )
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = MaterialTheme.shapes.small,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .padding(start = 12.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = stringResource(R.string.diagnostics_backup_folder),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = folderStatusText,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = folderStatusColor,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            FilledTonalIconButton(
                onClick = onPickBackupFolder,
                modifier = Modifier
                    .size(48.dp)
                    .semantics { contentDescription = backupFolderActionLabel },
            ) {
                GlyphIcon(glyph = Glyph.Folder, size = 20.dp)
            }
        }
    }
    if (permissionLost) {
        // The grant vanished after startup; the row's single button restores it.
        Text(
            text = stringResource(R.string.msg_backup_folder_permission_lost),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.semantics {
                liveRegion = LiveRegionMode.Polite
            },
        )
    }
    BackupActionCard(
        glyph = Glyph.Copy,
        title = stringResource(R.string.diagnostics_backup_save_image_title),
        explainer = stringResource(R.string.vd_diag_create_rescue_hint),
        enabled = rescueCreateReason == null,
        onClick = { requestCreate(onStartRescueBackup) },
    )
    BackupActionCard(
        glyph = Glyph.Gpt,
        title = stringResource(R.string.diagnostics_backup_save_gpt_title),
        explainer = stringResource(R.string.vd_diag_create_gpt_hint),
        enabled = gptCreateReason == null,
        onClick = { requestCreate(onCreateGptCopy) },
    )
    actionReason?.let { reason ->
        Text(
            text = reason,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    // Both writers run from this pane; keep their progress/cancel slot here.
    OperationAction(
        state = state,
        onIntent = onIntent,
        matchesTitle = { title ->
            title == OperationTitle.RescueBackup || title == OperationTitle.GptCriticalBackup
        },
    )
}

/**
 * Restore readers: rescue image + map and a GPT dump. File pickers are compact icon buttons
 * with a content description naming their target; the backup folder is not repeated here
 * because restore never writes into it. The pane wrapper owns the heading, the pane selector
 * and the shared help.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RestoreContent(
    state: AppUiState,
    restoreFromGpt: Boolean,
    onRestoreFromGptChange: (Boolean) -> Unit,
    onIntent: (UiIntent) -> Unit,
    onPickRescueFile: () -> Unit,
    onPickRescueMap: () -> Unit,
    onPickRescueFolder: () -> Unit,
    onPickGptFile: () -> Unit,
) {
    // One guided source: the user picks the pair kind first, then sees only the
    // controls and the single Restore action that can use it. Picking needs no
    // stick (SAF reads the phone); only the restore itself requires the device.
    val clearSelectionLabel = stringResource(R.string.diagnostics_clear_selection)
    val restoreFolderLabel = stringResource(R.string.diagnostics_restore_pick_folder_a11y)
    val canClearSelection = if (restoreFromGpt) {
        state.backupUri != null
    } else {
        state.rescueImageUri != null || state.rescueMapUri != null
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = stringResource(R.string.diagnostics_restore_source_selector),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        if (!restoreFromGpt) {
            FilledTonalIconButton(
                onClick = onPickRescueFolder,
                modifier = Modifier
                    .size(48.dp)
                    .semantics { contentDescription = restoreFolderLabel },
            ) {
                GlyphIcon(glyph = Glyph.Folder, size = 20.dp)
            }
        }
        IconButton(
            onClick = {
                onIntent(
                    if (restoreFromGpt) {
                        UiIntent.ResetGptSelection
                    } else {
                        UiIntent.ResetRescueSelection
                    },
                )
            },
            enabled = canClearSelection,
            modifier = Modifier
                .size(48.dp)
                .semantics { contentDescription = clearSelectionLabel },
        ) {
            GlyphIcon(
                glyph = Glyph.Close,
                size = 20.dp,
            )
        }
    }
    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
        SegmentedButton(
            selected = !restoreFromGpt,
            onClick = { onRestoreFromGptChange(false) },
            shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
            modifier = Modifier.heightIn(min = 48.dp),
        ) { Text(stringResource(R.string.diagnostics_rescue_backup)) }
        SegmentedButton(
            selected = restoreFromGpt,
            onClick = { onRestoreFromGptChange(true) },
            shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
            modifier = Modifier.heightIn(min = 48.dp),
        ) { Text(stringResource(R.string.diagnostics_gpt_copy)) }
    }

    if (!restoreFromGpt) {
        val imageLabel = stringResource(R.string.diagnostics_rescue_image_file)
        val mapLabel = stringResource(R.string.diagnostics_rescue_map_file)
        RestoreFileRow(
            label = imageLabel,
            fileName = restoreFileName(
                state.rescueImageUri,
                state.rescueImageInspection?.displayName,
            ),
            pickDescription = stringResource(
                R.string.diagnostics_pick_file_a11y,
                imageLabel,
            ),
            onPick = onPickRescueFile,
        )
        val mapPickOnly = state.rescueImageUri != null
        RestoreFileRow(
            label = mapLabel,
            fileName = restoreFileName(
                state.rescueMapUri,
                state.rescueMapInspection?.displayName,
            ),
            // A single-file pick cannot discover a sibling map without a tree grant;
            // once an image is present, offer the map-only picker explicitly.
            pickDescription = if (mapPickOnly) {
                stringResource(R.string.diagnostics_pick_map_a11y)
            } else {
                stringResource(R.string.diagnostics_pick_file_a11y, mapLabel)
            },
            onPick = if (mapPickOnly) onPickRescueMap else onPickRescueFile,
        )
        val rescueImage = state.rescueImageInspection
            ?.takeIf { it.uri == state.rescueImageUri }
        val rescueMap = state.rescueMapInspection
            ?.takeIf { it.uri == state.rescueMapUri }
        val rescueReady = state.rescueImageUri != null &&
            state.rescueMapUri != null &&
            rescueImage != null &&
            rescueMap != null &&
            rescueMap.error == null &&
            rescueMap.summary?.sectorSize != null
        val rescueReason = when {
            !state.actionsEnabled ->
                disabledActionReason(state)
            state.rescueImageUri == null ->
                stringResource(R.string.diagnostics_restore_choose_files_reason)
            state.rescueMapUri == null ->
                stringResource(R.string.diagnostics_restore_choose_map_reason)
            !rescueReady ->
                stringResource(R.string.diagnostics_restore_validation_pending)
            else -> null
        }
        OperationAction(
            state = state,
            onIntent = onIntent,
            matchesTitle = { title ->
                title == OperationTitle.Destructive(DestructiveAction.RESCUE_RESTORE)
            },
            applyButton = OperationApply(
                label = stringResource(R.string.diagnostics_restore_image),
                enabled = rescueReason == null,
                onClick = {
                    onIntent(UiIntent.RequestDestructive(DestructiveAction.RESCUE_RESTORE))
                },
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                ),
            ),
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        )
        rescueReason?.let { reason ->
            Text(
                text = reason,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (state.rescueImageUri != null || state.rescueMapUri != null) {
            val restoreLines = buildList {
                if (state.rescueImageUri != null) {
                    addAll(
                        rescueImageInspectionLines(
                            state.rescueImageInspection?.takeIf {
                                it.uri == state.rescueImageUri
                            },
                        ),
                    )
                }
                if (state.rescueMapUri != null) {
                    addAll(
                        rescueMapInspectionLines(
                            state.rescueMapInspection?.takeIf {
                                it.uri == state.rescueMapUri
                            },
                        ),
                    )
                }
            }
            InspectionText(restoreLines)
        }
    } else {
        // A running rescue restore keeps its way out even when the user switches
        // this selector to the GPT branch; without an operation this renders nothing.
        OperationAction(
            state = state,
            onIntent = onIntent,
            matchesTitle = { title ->
                title == OperationTitle.Destructive(DestructiveAction.RESCUE_RESTORE)
            },
            modifier = Modifier.fillMaxWidth(),
        )
        val gptBackupLabel = stringResource(R.string.diagnostics_gpt_backup_file)
        RestoreFileRow(
            label = gptBackupLabel,
            fileName = restoreFileName(
                state.backupUri,
                state.backupInspection?.displayName,
            ),
            pickDescription = stringResource(
                R.string.diagnostics_pick_file_a11y,
                gptBackupLabel,
            ),
            onPick = onPickGptFile,
        )
        val gptRestoreReady = state.backupUri != null &&
            state.backupInspection?.takeIf { it.uri == state.backupUri }?.let {
                it.error == null && it.summary != null
            } == true
        val gptReason = when {
            !state.actionsEnabled ->
                disabledActionReason(state)
            state.backupUri == null ->
                stringResource(R.string.diagnostics_restore_choose_gpt_reason)
            !gptRestoreReady ->
                stringResource(R.string.diagnostics_restore_gpt_validation_pending)
            else -> null
        }
        Button(
            onClick = {
                onIntent(UiIntent.RequestDestructive(DestructiveAction.GPT_RESTORE))
            },
            enabled = gptReason == null,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.errorContainer,
                contentColor = MaterialTheme.colorScheme.onErrorContainer,
            ),
        ) {
            GlyphIcon(glyph = Glyph.Gpt, size = 18.dp)
            Spacer(Modifier.width(8.dp))
            Text(
                text = stringResource(R.string.diagnostics_restore_gpt),
                style = MaterialTheme.typography.labelMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        gptReason?.let { reason ->
            Text(
                text = reason,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (state.backupUri != null) {
            InspectionText(
                gptBackupInspectionLines(
                    state.backupInspection?.takeIf { it.uri == state.backupUri },
                ),
            )
        }
    }
}

/** Live backup-GPT repair. Same GPT validity rules as before the card split. */
@Composable
private fun GptRepairCard(
    state: AppUiState,
    onIntent: (UiIntent) -> Unit,
) {
    SectionCard(
        title = stringResource(R.string.vd_diag_section_repair),
        subtitle = stringResource(R.string.vd_diag_repair_hint),
        initiallyExpanded = false,
    ) {
        // Live backup-GPT repair: RequestDestructive(GPT_REPAIR), never GPT_RESTORE.
        // Actions need a readable primary (not partitionTableDamaged). No backup-folder grant.
        val repairReason = when {
            !state.actionsEnabled ->
                disabledActionReason(state)
            // MBR has no backup GPT to move; name the precondition instead of greying out.
            state.partitionScheme != usb.partition.TableScheme.GPT ->
                stringResource(R.string.msg_gpt_repair_requires_gpt)
            state.partitionTableDamaged ->
                stringResource(R.string.diagnostics_gpt_repair_primary_damaged)
            !state.tableValid ->
                UiMessage.Key(UiMessageKey.TableDamaged).localized()
            else -> null
        }
        val repairLabel = stringResource(R.string.diagnostics_gpt_repair)
        FilledTonalButton(
            onClick = {
                onIntent(UiIntent.RequestDestructive(DestructiveAction.GPT_REPAIR))
            },
            enabled = repairReason == null,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
        ) {
            GlyphIcon(glyph = Glyph.Gpt, size = 18.dp)
            Spacer(Modifier.width(8.dp))
            Text(
                text = repairLabel,
                style = MaterialTheme.typography.labelMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        repairReason?.let { reason ->
            Text(
                text = reason,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.semantics {
                    liveRegion = LiveRegionMode.Polite
                },
            )
        }
        if (state.partitionTableDamaged) {
            Text(
                text = stringResource(R.string.diagnostics_gpt_restore_allowed),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun DiagTile(
    glyph: Glyph,
    title: String,
    hint: String,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    highlighted: Boolean = false,
    actionLabel: String = title,
) {
    // Disabled tiles follow the M3 disabled tokens: a neutral onSurface container at 0.12
    // and content at 0.38, so a tile never looks tappable and never reads as an error.
    val container = when {
        !enabled -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f)
        highlighted -> MaterialTheme.colorScheme.primaryContainer
        else -> MaterialTheme.colorScheme.surfaceContainerHigh
    }
    val recommendedLabel = stringResource(R.string.diagnostics_recommended)
    val content = if (highlighted) {
        MaterialTheme.colorScheme.onPrimaryContainer
    } else {
        MaterialTheme.colorScheme.onSurface
    }
    // A disabled tile must not look tappable: the container is muted and the glyph and both
    // labels are faded together, matching the board's .dis rule.
    val contentAlpha = if (enabled) 1f else 0.38f
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = container,
        border = if (highlighted && enabled) {
            BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.5f))
        } else {
            null
        },
        modifier = modifier
            .heightIn(min = 92.dp)
            .clickable(
                enabled = enabled,
                onClickLabel = actionLabel,
                role = Role.Button,
                onClick = onClick,
            )
            .then(
                if (highlighted) {
                    Modifier.semantics {
                        stateDescription = recommendedLabel
                    }
                } else {
                    Modifier
                },
            ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp)
                .alpha(contentAlpha),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                GlyphIcon(
                    glyph = glyph,
                    size = 24.dp,
                    tint = if (highlighted) {
                        MaterialTheme.colorScheme.onPrimaryContainer
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
                Spacer(Modifier.weight(1f))
                // Decorative "start now" hint; the whole tile stays the only click target.
                GlyphIcon(
                    glyph = Glyph.Play,
                    size = 18.dp,
                    tint = if (highlighted) {
                        MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.7f)
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            }
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = content,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = hint,
                style = MaterialTheme.typography.labelSmall,
                color = if (highlighted) {
                    MaterialTheme.colorScheme.onPrimaryContainer
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** Compact bounded-inspection lines; never invents a value when the provider omitted one. */
@Composable
private fun InspectionText(lines: List<String>) {
    // No inspection, no panel: an empty framed block reads as missing data and steals
    // vertical space. The panel grows with its content up to 200 dp and scrolls inside
    // that bound, independently of the screen's global scroll. Lines can be long (SMART
    // attributes); a bounded LazyColumn with index keys keeps only visible rows composed.
    if (lines.isEmpty()) return
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
        shape = MaterialTheme.shapes.small,
        modifier = Modifier.fillMaxWidth(),
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 200.dp),
            contentPadding = PaddingValues(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            // Inspection lines can repeat verbatim; the index keeps every key unique.
            itemsIndexed(lines, key = { index, _ -> index }) { _, line ->
                Text(
                    text = line,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun f3TypeLabel(type: F3FakeTypeUi): String =
    stringResource(
        when (type) {
            F3FakeTypeUi.GOOD -> R.string.diagnostics_f3_good
            F3FakeTypeUi.BAD -> R.string.diagnostics_f3_bad
            F3FakeTypeUi.LIMBO -> R.string.diagnostics_f3_limbo
            F3FakeTypeUi.WRAPAROUND -> R.string.diagnostics_f3_wraparound
            F3FakeTypeUi.CHAIN -> R.string.diagnostics_f3_chain
        },
    )

