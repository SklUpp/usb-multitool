package usb.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.BasicAlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.unit.isFinite
import usb.multitool.R
import usb.formatBinarySize
import usb.ventoy.FolderReadProblem

private enum class DownloadPrompt {
    Generic,
    Unpinned,
    AlreadyLatest,
}

@Composable
fun VentoyScreen(
    state: AppUiState,
    onIntent: (UiIntent) -> Unit,
    modifier: Modifier = Modifier,
    onPickWindowsFile: (WindowsImportKind, String?) -> Unit = { _, _ -> },
    onPickVentoySettingsFile: () -> Unit = {},
    onRequestUsbPermission: () -> Unit = {},
    onOpenPlugins: () -> Unit = {},
    onOpenMokGuide: () -> Unit = {},
) {
    // Absent/Disconnected hides device-gated actions; Busy keeps them with enabled guards.
    val usbGone = isUsbDetached(state.presence)
    // Permission is not granted and an ejecting/just-ejected stick has no volume either.
    // Only Busy keeps the cards reachable; these states get the same closed empty state.
    val usbUnavailable = usbGone ||
        state.presence == DevicePresence.PermissionRequired ||
        state.ejectInFlight ||
        state.ejected
    val releaseActionEnabled = state.actionsEnabled && state.ventoyInstallAvailable &&
        !state.ventoyDownloadInFlight &&
        (state.downloadedVentoyRelease != null || state.bundledVentoyRelease != null)
    // Remember epoch+part1 geometry we already asked catalogs for so actionsEnabled
    // flicker mid-flight does not triple-mount while caches are still null. Cleared when
    // all three land, epoch moves (invalidate), or part1 geometry changes after install.
    var catalogLoadEpoch by remember { mutableStateOf<Long?>(null) }
    var catalogLoadPart1Start by remember { mutableStateOf<ULong?>(null) }
    var catalogLoadPart1Count by remember { mutableStateOf<ULong?>(null) }

    val dataPart = state.ventoyDataPartition()
    val dataPartStart = dataPart?.startLba
    val dataPartCount = dataPart?.sectorCount

    LaunchedEffect(
        state.ventoyGlobalSettings,
        state.ventoyFolders,
        state.windowsIsoCandidates,
        state.ventoyCacheEpoch,
        dataPartStart,
        dataPartCount,
    ) {
        if (state.ventoyGlobalSettings != null &&
            state.ventoyFolders != null &&
            state.windowsIsoCandidates != null
        ) {
            // Keep geometry markers so a later part1 move still re-pins settings.
            catalogLoadEpoch = null
        } else if (catalogLoadEpoch != null && catalogLoadEpoch != state.ventoyCacheEpoch) {
            catalogLoadEpoch = null
            catalogLoadPart1Start = null
            catalogLoadPart1Count = null
        } else if (
            catalogLoadEpoch != null &&
            (catalogLoadPart1Start != dataPartStart || catalogLoadPart1Count != dataPartCount)
        ) {
            // refreshPartitions after install/update: allow another automatic pass.
            catalogLoadEpoch = null
            catalogLoadPart1Start = null
            catalogLoadPart1Count = null
        }
    }

    // Keys = external readiness + live part1 geometry. Do not key on cache==null:
    // fill/empty toggles would re-enter while catalogLoadEpoch is cleared and remount.
    // Null checks stay in the body. Part1 keys cover the post-install DeviceChanged that
    // used to leave settings stuck on "not loaded" after a failed first pass.
    LaunchedEffect(
        state.presence,
        state.device?.identity,
        state.device?.attachGeneration,
        state.actionsEnabled,
        state.ventoyCacheEpoch,
        dataPartStart,
        dataPartCount,
    ) {
        if (state.presence != DevicePresence.Ready ||
            state.device == null ||
            !state.actionsEnabled
        ) {
            return@LaunchedEffect
        }
        val pinsStale =
            state.ventoySettingsSource !is usb.ventoy.VentoySettingsSource.Document &&
                state.ventoySettingsSourceStartLba != null &&
                dataPart != null &&
                (state.ventoySettingsSourceStartLba != dataPart.startLba ||
                    state.ventoySettingsSourceSectorCount != dataPart.sectorCount)
        val pinsMissingNeedBind =
            state.ventoySettingsSource !is usb.ventoy.VentoySettingsSource.Document &&
                dataPart != null &&
                (state.ventoySettingsSourceStartLba == null ||
                    state.ventoySettingsSourceSectorCount == null)
        val needCatalogs =
            state.ventoyGlobalSettings == null ||
                state.ventoyFolders == null ||
                state.windowsIsoCandidates == null
        val needSettingsRepin = pinsStale || pinsMissingNeedBind
        if (!needCatalogs && !needSettingsRepin) return@LaunchedEffect
        if (needCatalogs &&
            catalogLoadEpoch == state.ventoyCacheEpoch &&
            catalogLoadPart1Start == dataPartStart &&
            catalogLoadPart1Count == dataPartCount
        ) {
            return@LaunchedEffect
        }
        if (needCatalogs) {
            catalogLoadEpoch = state.ventoyCacheEpoch
            catalogLoadPart1Start = dataPartStart
            catalogLoadPart1Count = dataPartCount
        }
        if (state.ventoyGlobalSettings == null || needSettingsRepin) {
            onIntent(UiIntent.LoadVentoyGlobalSettings)
        }
        if (needCatalogs) {
            if (state.ventoyFolders == null && !state.ventoyFoldersLoading) {
                onIntent(UiIntent.LoadVentoyFolders)
            }
            if (state.windowsIsoCandidates == null) onIntent(UiIntent.LoadWindowsIsoCandidates)
        }
    }



    val scrollState = rememberScrollState()

    // All cards stay mounted so an open editor keeps its draft. While the stick is gone an
    // opaque overlay covers them and owns input, so neither the cards nor their scroll is
    // reachable behind the empty state.
    Box(modifier = modifier.fillMaxSize()) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scrollState)
            .padding(bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
            SectionCard(
                title = stringResource(R.string.ventoy_section_title),
                titleColor = MaterialTheme.colorScheme.onSurface,
                trailing = {
                    // Explanations (install erase, non-atomic update, check/download) live
                    // only behind help — no subtitle and no body paragraph under actions.
                    InfoHelpButton(
                        infoTitle = stringResource(R.string.ventoy_help_title),
                        infoText = stringResource(R.string.ventoy_help_text) +
                            "\n\n" + stringResource(R.string.ventoy_help_details),
                    )
                },
            ) {
                VentoyVersionRow(
                    state = state,
                    onIntent = onIntent,
                    releaseActionEnabled = releaseActionEnabled,
                    showDeviceActions = !usbUnavailable,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilledTonalButton(
                        onClick = onOpenPlugins,
                        enabled = state.actionsEnabled,
                        modifier = Modifier.weight(1f),
                    ) { Text(stringResource(R.string.ventoy_plugins_open)) }
                    FilledTonalButton(
                        onClick = onOpenMokGuide,
                        enabled = true,
                        modifier = Modifier.weight(1f),
                    ) { Text(stringResource(R.string.ventoy_mok_open)) }
                }
                // The centered empty state already names the missing device; only Busy
                // still needs the per-card hint. A confirmation already owns the screen,
                // so it gets no duplicate availability hint.
                when {
                    state.deviceBusy -> EmptyHint(
                        UiMessage.Key(UiMessageKey.WaitForOperation).localized(),
                    )
                    !state.actionsEnabled && !usbUnavailable && state.pendingConfirmation == null ->
                        EmptyHint(UiReducer.presenceMessage(state.presence).localized())
                }
                if (!state.ventoyInstallAvailable) {
                    Text(
                        text = stringResource(R.string.msg_ventoy_store_unavailable),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                state.ventoyDownloadError?.let { error ->
                    Text(
                        text = stringResource(R.string.ventoy_download_failed) +
                            "\n" + normalizeProviderText(error),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.semantics {
                            liveRegion = LiveRegionMode.Polite
                        },
                    )
                }
                state.upstreamVentoyError?.let { error ->
                    Text(
                        text = stringResource(R.string.ventoy_upstream_check_failed) +
                            "\n" + normalizeProviderText(error),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.semantics {
                            liveRegion = LiveRegionMode.Polite
                        },
                    )
                }
            }


            GlobalSettingsCard(
                state = state,
                onIntent = onIntent,
                onPickVentoySettingsFile = onPickVentoySettingsFile,
            )

            VentoyPersistenceCard(state = state, onIntent = onIntent)

            AutounattendSection(
                state = state,
                onIntent = onIntent,
                onPickVentoySettingsFile = onPickVentoySettingsFile,
                onPickWindowsFile = onPickWindowsFile,
            )
        }
        if (usbUnavailable) {
            // Opaque and scrollable on its own: large text never clips, and no card beneath
            // can be revealed, focused, or scrolled into.
            DetachedUsbScaffold(
                presence = state.presence,
                onRequestPermission = onRequestUsbPermission,
                onOpenSettings = { onIntent(UiIntent.SelectTab(ShellTab.Settings)) },
                modifier = Modifier.fillMaxSize(),
                opaque = true,
                ejected = state.ejected,
                onRescan = { onIntent(UiIntent.RequestEjectRescan) },
                onReconnect = { onIntent(UiIntent.ReconnectUsbVolume) },
            )
        }
    }
}

/**
 * Compact Ventoy version card body: installed / bundled / server key-value rows,
 * server refresh, equal Update/Install when a stick is present. Refresh is check-only;
 * no auto upstream check. No uninstall action exists — do not invent one.
 */
@Composable
private fun VentoyVersionRow(
    state: AppUiState,
    onIntent: (UiIntent) -> Unit,
    releaseActionEnabled: Boolean,
    showDeviceActions: Boolean,
) {
    val naText = stringResource(R.string.ventoy_version_na)
    val errorText = stringResource(R.string.ventoy_version_error)
    val updateActionLabel = stringResource(R.string.ventoy_update)
    val installedText = when {
        state.installedVentoyReadError != null -> errorText
        else -> state.installedVentoyRelease ?: naText
    }
    val bundledText = state.bundledVentoyRelease ?: naText
    val upstreamText = state.upstreamVentoyRelease ?: naText
    val checkLabel = stringResource(R.string.ventoy_check_version)
    val versionStyle = MaterialTheme.typography.bodyMedium.copy(
        fontFamily = FontFamily.Monospace,
        fontFeatureSettings = "tnum",
        fontWeight = FontWeight.SemiBold,
    )
    val serverBusy = state.ventoyUpstreamChecking || state.ventoyDownloadInFlight


    // Download offer for Update: uses a checked upstream fact only. Refresh never opens this.
    var downloadPrompt by remember { mutableStateOf<DownloadPrompt?>(null) }
    var promptRelease by remember { mutableStateOf<String?>(null) }
    var promptPinned by remember { mutableStateOf<Boolean?>(null) }
    var promptRequest by remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(
        state.device?.identity,
        state.device?.attachGeneration,
    ) {
        downloadPrompt = null
        promptRelease = null
        promptPinned = null
        promptRequest = null
    }
    // Drop a stale prompt if a newer manual check replaced the bound upstream request.
    LaunchedEffect(state.ventoyUpstreamRequest) {
        if (promptRequest != null && promptRequest != state.ventoyUpstreamRequest) {
            downloadPrompt = null
            promptRelease = null
            promptPinned = null
            promptRequest = null
        }
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .semantics(mergeDescendants = true) { },
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.ventoy_version_installed),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = installedText,
                style = versionStyle,
                color = if (state.installedVentoyReadError != null) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
                modifier = Modifier.weight(1f),
                textAlign = TextAlign.End,
                maxLines = 1,
                overflow = TextOverflow.StartEllipsis,
                softWrap = false,
            )
        }
        if (state.installedVentoyReadError != null) {
            // Re-runs the read-only probe; the host posts a fresh installed-release fact.
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                TextButton(
                    onClick = { onIntent(UiIntent.RecheckVentoyInstalledRelease) },
                    enabled = state.actionsEnabled,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.settings_retry))
                }
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .semantics(mergeDescendants = true) { },
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.ventoy_version_bundled),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = bundledText,
                style = versionStyle,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
                textAlign = TextAlign.End,
                maxLines = 1,
                overflow = TextOverflow.StartEllipsis,
                softWrap = false,
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .semantics(mergeDescendants = true) { },
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.ventoy_version_upstream),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = upstreamText,
                style = versionStyle,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
                textAlign = TextAlign.End,
                maxLines = 1,
                overflow = TextOverflow.StartEllipsis,
                softWrap = false,
            )
            IconButton(
                onClick = { onIntent(UiIntent.CheckVentoyUpstream) },
                enabled = !serverBusy,
                modifier = Modifier
                    .size(48.dp)
                    .semantics { contentDescription = checkLabel },
            ) {
                RefreshingIcon(busy = serverBusy)
            }
        }

        if (state.ventoyDownloadInFlight) {
            // The download lives in a foreground service, so the card must show it even
            // after Activity recreation; silence here was the missing status users saw.
            val release = state.ventoyDownloadRelease.orEmpty()
            val bytes = state.ventoyDownloadBytes.coerceAtLeast(0L)
            val total = state.ventoyDownloadTotal
            val fraction = if (total > 0L) (bytes.toFloat() / total).coerceIn(0f, 1f) else 0f
            val percent = if (total > 0L) ((bytes * 100L) / total).toInt().coerceIn(0, 100) else -1
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics { liveRegion = LiveRegionMode.Polite },
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = when {
                        percent >= 0 ->
                            stringResource(R.string.ventoy_download_progress_percent, release, percent)
                        bytes > 0L -> stringResource(
                            R.string.ventoy_download_progress_downloaded,
                            release,
                            DeviceIdentity.formatCapacity(bytes.toULong(), LocalAppNumberLocale.current),
                        )
                        else -> stringResource(R.string.ventoy_download_progress, release)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.SemiBold,
                )
                if (total > 0L) {
                    LinearProgressIndicator(
                        progress = { fraction },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 4.dp),
                    )
                    Text(
                        text = stringResource(
                            R.string.ventoy_download_progress_bytes,
                            DeviceIdentity.formatCapacity(bytes.toULong(), LocalAppNumberLocale.current),
                            DeviceIdentity.formatCapacity(total.toULong(), LocalAppNumberLocale.current),
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 4.dp),
                    )
                }
            }
        }

        if (showDeviceActions) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(IntrinsicSize.Min),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = {
                        val upstream = state.upstreamVentoyRelease
                        val pinned = state.upstreamVentoyPinned
                        if (upstream != null && pinned != null) {
                            // Install/update writes the verified download or the bundled
                            // payload; the installed version is not the source. Download only
                            // when upstream is newer than that actual local target.
                            val target = ventoyTargetRelease(
                                bundled = state.bundledVentoyRelease,
                                downloaded = state.downloadedVentoyRelease?.release,
                            )
                            val cmp = ventoyReleaseComparison(target, upstream)
                            if (cmp.order != null && cmp.order > 0) {
                                downloadPrompt = if (pinned == false) {
                                    DownloadPrompt.Unpinned
                                } else {
                                    DownloadPrompt.Generic
                                }
                                promptRelease = upstream
                                promptPinned = pinned
                                promptRequest = state.ventoyUpstreamRequest
                            } else {
                                onIntent(
                                    UiIntent.RequestDestructive(DestructiveAction.VENTOY_UPDATE),
                                )
                            }
                        } else {
                            // No checked upstream yet — write bundled/downloaded only.
                            onIntent(
                                UiIntent.RequestDestructive(DestructiveAction.VENTOY_UPDATE),
                            )
                        }
                    },
                    enabled = releaseActionEnabled && !serverBusy,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .heightIn(min = 48.dp)
                        .semantics { contentDescription = updateActionLabel },
                ) {
                    Text(
                        text = updateActionLabel,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                // Existing destructive format+install (not uninstall — none exists).
                Button(
                    onClick = {
                        onIntent(UiIntent.RequestDestructive(DestructiveAction.VENTOY_INSTALL))
                    },
                    enabled = releaseActionEnabled,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .heightIn(min = 48.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer,
                        disabledContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        disabledContentColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f),
                    ),
                ) {
                    Text(
                        stringResource(R.string.ventoy_install),
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
            // A corrupt/unknown store blocks install and update; without this button the
            // only way out was an unlisted intent, so the tab looked dead.
            if (state.ventoyStoreState is usb.ventoy.VentoyReleaseStoreState.Corrupt ||
                state.ventoyStoreState is usb.ventoy.VentoyReleaseStoreState.Unknown
            ) {
                Text(
                    text = stringResource(R.string.ventoy_store_recovery_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
                Button(
                    onClick = { onIntent(UiIntent.RequestDownloadVentoyRelease) },
                    enabled = !state.ventoyDownloadInFlight && state.presence == DevicePresence.Ready,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.ventoy_check_download))
                }
            }
            OperationAction(
                state = state,
                onIntent = onIntent,
                ownerTab = ShellTab.Ventoy,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }

    val prompt = downloadPrompt
    val promptVersion = promptRelease
    if (prompt != null && promptVersion != null) {
        val upstream = promptVersion
        AlertDialog(
            onDismissRequest = {
                downloadPrompt = null
                promptRelease = null
                promptPinned = null
                promptRequest = null
            },
            title = {
                Text(
                    when (prompt) {
                        DownloadPrompt.Unpinned ->
                            stringResource(R.string.ventoy_download_unpinned_warning_title)
                        DownloadPrompt.AlreadyLatest ->
                            stringResource(R.string.ventoy_download_already_latest_title)
                        DownloadPrompt.Generic ->
                            stringResource(R.string.ventoy_download_warning_title)
                    },
                )
            },
            text = {
                Text(
                    when (prompt) {
                        DownloadPrompt.Unpinned -> stringResource(
                            R.string.ventoy_download_unpinned_warning_body,
                            upstream,
                        )
                        DownloadPrompt.AlreadyLatest -> stringResource(
                            R.string.ventoy_download_already_latest_body,
                            state.downloadedVentoyRelease?.release
                                ?: state.installedVentoyRelease
                                ?: state.bundledVentoyRelease.orEmpty(),
                            upstream,
                        )
                        DownloadPrompt.Generic ->
                            stringResource(R.string.ventoy_download_warning_body)
                    },
                )
            },
            confirmButton = {
                if (prompt != DownloadPrompt.AlreadyLatest) {
                    TextButton(
                        onClick = {
                            val release = promptRelease
                            val pinned = promptPinned
                            val request = promptRequest
                            downloadPrompt = null
                            promptRelease = null
                            promptPinned = null
                            promptRequest = null
                            if (release != null && pinned != null && request != null) {
                                onIntent(
                                    UiIntent.ConfirmVentoyReleaseDownload(
                                        release = release,
                                        pinned = pinned,
                                        upstreamRequest = request,
                                    ),
                                )
                            }
                        },
                    ) {
                        Text(stringResource(R.string.ventoy_download_warning_confirm))
                    }
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        downloadPrompt = null
                        promptRelease = null
                        promptPinned = null
                        promptRequest = null
                    },
                ) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }
}

/** Spinning refresh only while [busy]; idle draws a static icon (no per-frame transition). */
@Composable
private fun RefreshingIcon(busy: Boolean) {
    if (busy) {
        val transition = rememberInfiniteTransition(label = "ventoyUpstreamRefresh")
        val rotation by transition.animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 900, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "ventoyUpstreamRefreshRotation",
        )
        GlyphIcon(
            glyph = Glyph.Refresh,
            modifier = Modifier
                .size(22.dp)
                .rotate(rotation),
            tint = MaterialTheme.colorScheme.primary,
        )
    } else {
        GlyphIcon(
            glyph = Glyph.Refresh,
            modifier = Modifier.size(22.dp),
            tint = MaterialTheme.colorScheme.primary,
        )
    }
}






/**
 * Windows image selection and copy status block placed inside the unified Windows section.
 * Phone import and device file selection via real callbacks, with
 * honest copying progress and confirmation gates.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun WindowsImageBlock(
    state: AppUiState,
    onIntent: (UiIntent) -> Unit,
) {
    val sourceDialogIdentity = state.device?.identity
    val sourceDialogGeneration = state.device?.attachGeneration
    var imageSourcePrompt by remember(
        state.device?.identity,
        state.device?.attachGeneration,
    ) { mutableStateOf(false) }

    val selectedImage = state.filesPickSelections[FilesPickPurpose.WindowsImage]
    val operation = state.operation
    val isOpActive = operation?.state == OperationState.Running || operation?.state == OperationState.Queued
    val isImageImportTarget = isOpActive &&
        operation?.title is OperationTitle.ImportTarget &&
        state.filesPickMode?.purpose == FilesPickPurpose.WindowsImage

    val isImageInspecting = (state.isoImportSafInFlight != null || state.isoImportUsbInFlight != null) &&
        state.filesPickMode?.purpose == FilesPickPurpose.WindowsImage

    val copyingTarget = (operation?.title as? OperationTitle.ImportTarget)?.targetName
        ?: selectedImage?.name

    val fileText = when {
        isImageImportTarget && copyingTarget != null ->
            stringResource(R.string.windows_copying_image, copyingTarget)
        isImageImportTarget ->
            stringResource(R.string.windows_copying_generic)
        selectedImage != null ->
            stringResource(R.string.windows_file_status, selectedImage.path)
        else ->
            stringResource(R.string.windows_file_none)
    }
    val hasFile = selectedImage != null || isImageImportTarget

    val chooseDescription = stringResource(R.string.ventoy_pick_windows_image_cd)
    // Detached stick keeps the row and its empty state, only the pick action is disabled:
    // the image is written to the stick, so no source can be chosen without one.
    val canPickImage = state.actionsEnabled && !isUsbDetached(state.presence)

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = fileText,
                style = MaterialTheme.typography.bodySmall.copy(
                    fontFamily = if (hasFile) FontFamily.Monospace else FontFamily.Default,
                ),
                color = if (hasFile) {
                    MaterialTheme.colorScheme.onSurface
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                softWrap = true,
                modifier = Modifier.weight(1f),
            )
            FilledTonalIconButton(
                onClick = { imageSourcePrompt = true },
                enabled = canPickImage,
                modifier = Modifier
                    .size(48.dp)
                    .semantics { contentDescription = chooseDescription },
            ) {
                GlyphIcon(Glyph.File, size = 20.dp)
            }
        }

        selectedImage?.path?.let { path ->
            val digest = state.ventoyIsoSha256[path]
            val hashing = state.ventoyIsoHashingPath == path
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = if (hashing) {
                        stringResource(R.string.ventoy_iso_sha256_busy)
                    } else if (digest != null) {
                        stringResource(R.string.ventoy_iso_sha256_value, digest)
                    } else {
                        stringResource(R.string.ventoy_iso_sha256_missing)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    onClick = { onIntent(UiIntent.ComputeVentoyIsoSha256(path)) },
                    enabled = state.actionsEnabled && !hashing,
                ) {
                    Text(stringResource(R.string.ventoy_iso_sha256))
                }
            }
        }

        if (state.filesPickMode?.purpose == FilesPickPurpose.WindowsImage) {
            if (isImageInspecting) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = stringResource(R.string.import_inspecting),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = { onIntent(UiIntent.CancelWindowsIsoImport) }) {
                        Text(stringResource(R.string.action_cancel))
                    }
                }
            }

            state.isoImportError?.let { problem ->
                Text(
                    text = stringResource(unreadableText(problem)),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
                TextButton(onClick = { onIntent(UiIntent.CancelWindowsIsoImport) }) {
                    Text(stringResource(R.string.import_error_dismiss))
                }
            }
        }
    }

    if (imageSourcePrompt) {
        ModalBottomSheet(
            onDismissRequest = { imageSourcePrompt = false },
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            tonalElevation = 1.dp,
        ) {
            Text(
                text = chooseDescription,
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
            )
            ListItem(
                headlineContent = { Text(stringResource(R.string.raw_choose_stick)) },
                leadingContent = {
                    Icon(
                        painter = painterResource(R.drawable.ic_pick_file_usb_duotone),
                        contentDescription = null,
                        modifier = Modifier.size(24.dp),
                    )
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable {
                        imageSourcePrompt = false
                        onIntent(
                            UiIntent.BeginFilesPick(
                                purpose = FilesPickPurpose.WindowsImage,
                                returnTab = ShellTab.Ventoy,
                                launchSource = FilesPickLaunchSource.Files,
                                expectedIdentity = sourceDialogIdentity,
                                expectedAttachGeneration = sourceDialogGeneration,
                            ),
                        )
                    },
            )
            ListItem(
                headlineContent = { Text(stringResource(R.string.raw_choose_phone)) },
                leadingContent = {
                    Icon(
                        painter = painterResource(R.drawable.ic_pick_file_phone_duotone),
                        contentDescription = null,
                        modifier = Modifier.size(24.dp),
                    )
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable {
                        imageSourcePrompt = false
                        onIntent(
                            UiIntent.BeginFilesPick(
                                purpose = FilesPickPurpose.WindowsImage,
                                returnTab = ShellTab.Ventoy,
                                launchSource = FilesPickLaunchSource.Phone,
                                expectedIdentity = sourceDialogIdentity,
                                expectedAttachGeneration = sourceDialogGeneration,
                            ),
                        )
                    },
            )
        }
    }

    state.pendingIsoImport?.takeIf { it.kind == WindowsImportKind.Image }?.let { proposal ->
        ImportOverwriteDialog(
            proposal = proposal,
            actionsEnabled = state.actionsEnabled,
            onReplace = { onIntent(UiIntent.ConfirmWindowsIsoImport(true)) },
            onCancel = { onIntent(UiIntent.CancelWindowsIsoImport) },
        )
    }
}

/**
 * One existing directory level at a time. Tapping a row enters that folder, Up goes to the
 * parent, and the confirm button chooses the folder that is open right now. A listing that
 * was not read for the current path, or that failed, cannot confirm anything: it is
 * "unreadable", never "gone", and it never emits a hint about a remembered destination.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ImportFolderDialog(
    currentPath: String,
    folders: List<String>?,
    folderError: FolderReadProblem?,
    loading: Boolean,
    blocked: Boolean,
    onEnter: (String) -> Unit,
    onUp: () -> Unit,
    onRefresh: () -> Unit,
    onPick: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val listed = folders.orEmpty()
    val trusted = folders != null && folderError == null && !loading
    val cancelDescription = stringResource(R.string.action_cancel)
    val parent = usb.ventoy.folderParent(currentPath)
    val errorText =
        when (folderError) {
            FolderReadProblem.Missing -> stringResource(R.string.import_folder_missing)
            FolderReadProblem.NotDirectory -> stringResource(R.string.import_folder_not_directory)
            FolderReadProblem.Unreadable -> stringResource(R.string.import_folder_read_failed)
            null -> null
        }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        tonalElevation = 1.dp,
    ) {
        Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(stringResource(R.string.import_folder_title), style = MaterialTheme.typography.titleLarge)
                Text(text = stringResource(R.string.import_folder_current, currentPath), style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace), softWrap = true, modifier = Modifier.semantics { heading() })
            }
            IconButton(onClick = onDismiss, modifier = Modifier.semantics { contentDescription = cancelDescription }) { GlyphIcon(Glyph.Close) }
        }
        Text(text = stringResource(R.string.import_folder_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp))
        if (blocked) {
            Text(text = stringResource(R.string.import_folder_blocked), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 24.dp))
        }
        if (loading && listed.isNotEmpty()) {
            Text(text = stringResource(R.string.import_folder_refreshing), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 24.dp))
        }
        when {
            errorText != null -> ListItem(headlineContent = { Text(text = normalizeProviderText(errorText), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) })
            loading && listed.isEmpty() -> ListItem(headlineContent = { Text(text = stringResource(R.string.import_folder_loading), style = MaterialTheme.typography.bodySmall) })
            folders == null && !blocked -> ListItem(headlineContent = { Text(text = stringResource(R.string.import_folder_not_loaded), style = MaterialTheme.typography.bodySmall) })
            folders == null -> Unit
            listed.isEmpty() -> ListItem(headlineContent = { Text(text = stringResource(R.string.import_folder_empty), style = MaterialTheme.typography.bodySmall) })
            else -> LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                items(items = listed, key = { it }) { folder ->
                    val name = usb.ventoy.folderName(folder)
                    val openLabel = stringResource(R.string.import_folder_open, name)
                    PopupChoiceBlock(enabled = !blocked, onClick = { onEnter(folder) }) {
                        ListItem(
                            headlineContent = { Text(text = "$name/", style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace), maxLines = 1, overflow = TextOverflow.StartEllipsis, softWrap = false) },
                            leadingContent = {
                                Icon(
                                    painter = painterResource(R.drawable.ic_file_folder),
                                    contentDescription = null,
                                )
                            },
                            colors = androidx.compose.material3.ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
                            modifier = Modifier.clearAndSetSemantics { contentDescription = openLabel },
                        )
                    }
                }
            }
        }
        PopupChoiceBlock(enabled = trusted && !blocked, onClick = { onPick(currentPath) }) {
            ListItem(
                headlineContent = { Text(stringResource(R.string.import_folder_use)) },
                supportingContent = { Text(text = stringResource(R.string.import_destination_line, currentPath), style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace), softWrap = true) },
                colors = androidx.compose.material3.ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
            )
        }
        Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (parent != null) {
                TextButton(onClick = onUp, enabled = !blocked) { Text(stringResource(R.string.import_folder_up)) }
            }
            TextButton(onClick = onRefresh, enabled = !blocked) { Text(stringResource(R.string.unattend_refresh)) }
        }
    }
}

/**
 * Existing target: replacing it is destructive, and a template that brings layout or
 * destructive sections needs a second explicit tick. Nothing here deletes the phone copy.
 *
 * Shared with Files/Autounattend. AlertDialog containerColor can equal background with no
 * visible edge; this uses a tonal MD3 container with no stroke. Body scrolls at fontScale 2.0.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ImportOverwriteDialog(
    proposal: IsoImportProposal,
    actionsEnabled: Boolean,
    onReplace: () -> Unit,
    onCancel: () -> Unit,
) {
    var overwriteAck by remember(proposal) { mutableStateOf(false) }
    var markersAck by remember(proposal) { mutableStateOf(proposal.templateMarkers.isEmpty()) }

    BasicAlertDialog(
        onDismissRequest = onCancel,
    ) {
        Surface(
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            contentColor = MaterialTheme.colorScheme.onSurface,
            tonalElevation = 6.dp,
            shadowElevation = 0.dp,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Text(
                    text = stringResource(R.string.import_overwrite_title),
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = stringResource(R.string.import_overwrite_body),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Text(
                        text = stringResource(R.string.import_target_label),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = if (proposal.directory == "/") {
                            "/${proposal.targetName}"
                        } else {
                            "${proposal.directory}/${proposal.targetName}"
                        },
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontFamily = FontFamily.Monospace,
                        ),
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    proposal.sizeBytes?.let { size ->
                        InfoRow(
                            stringResource(R.string.import_size_label),
                            DeviceIdentity.formatCapacity(
                                size.coerceAtLeast(0L).toULong(),
                                LocalAppNumberLocale.current,
                            ),
                            monospaceValue = true,
                        )
                    }
                    if (proposal.templateMarkers.isNotEmpty()) {
                        Text(
                            text = stringResource(R.string.import_markers_title),
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.error,
                        )
                        proposal.templateMarkers.forEach { marker ->
                            Text(
                                text = marker,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .toggleable(
                                    value = markersAck,
                                    enabled = actionsEnabled,
                                    role = Role.Checkbox,
                                    onValueChange = { markersAck = it },
                                ),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Checkbox(
                                checked = markersAck,
                                onCheckedChange = null,
                                enabled = actionsEnabled,
                            )
                            Text(
                                text = stringResource(R.string.import_markers_ack),
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .toggleable(
                                value = overwriteAck,
                                enabled = actionsEnabled,
                                role = Role.Checkbox,
                                onValueChange = { overwriteAck = it },
                            ),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Checkbox(
                            checked = overwriteAck,
                            onCheckedChange = null,
                            enabled = actionsEnabled,
                        )
                        Text(
                            text = stringResource(R.string.import_overwrite_ack),
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(
                        onClick = onCancel,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(stringResource(R.string.action_cancel))
                    }
                    TextButton(
                        onClick = onReplace,
                        enabled = actionsEnabled && overwriteAck && markersAck,
                        colors = ButtonDefaults.textButtonColors(
                            contentColor = MaterialTheme.colorScheme.error,
                        ),
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(stringResource(R.string.import_overwrite_action))
                    }
                }
            }
        }
    }
}

/** Persistence `.dat` creator: preset, label and a FAT32-safe size bound. */
@Composable
private fun VentoyPersistenceCard(
    state: AppUiState,
    onIntent: (UiIntent) -> Unit,
) {
    val candidates = state.windowsIsoCandidates.orEmpty()
    val pickedImage = state.filesPickSelections[FilesPickPurpose.WindowsImage]?.path
    val initialIso = pickedImage
        ?: candidates.firstOrNull()?.path
        ?: ""
    var isoPath by remember(state.device?.identity, state.device?.attachGeneration) {
        mutableStateOf(initialIso)
    }
    var preset by remember { mutableStateOf(PersistencePresetUi.UBUNTU_CASPER) }
    var label by remember(preset) { mutableStateOf(preset.defaultLabel) }
    var sizeText by remember { mutableStateOf("1024") }
    var createConf by remember(preset) { mutableStateOf(false) }
    var datPath by remember(isoPath) {
        mutableStateOf(persistenceDatPath(isoPath))
    }
    var presetMenu by remember { mutableStateOf(false) }
    var isoDialog by remember { mutableStateOf(false) }
    var isoDraft by remember { mutableStateOf("") }
    var datDialog by remember { mutableStateOf(false) }
    var datDraft by remember { mutableStateOf("") }

    val size = sizeText.toIntOrNull()
    val digest = state.ventoyIsoSha256[isoPath]
    val hashing = state.ventoyIsoHashingPath == isoPath
    val canCreate = state.actionsEnabled &&
        isoPath.isNotBlank() &&
        datPath.isNotBlank() &&
        label.isNotBlank() &&
        size != null && size in 1 until 4096 &&
        (!preset.needsPersistenceConf || createConf)

    SectionCard(
        title = stringResource(R.string.ventoy_persistence_title),
        subtitle = stringResource(R.string.ventoy_persistence_subtitle),
    ) {
        Text(
            text = stringResource(R.string.ventoy_persistence_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        PersistencePathRow(
            label = stringResource(R.string.ventoy_persistence_iso),
            value = isoPath.ifBlank { stringResource(R.string.ventoy_version_na) },
            action = stringResource(R.string.action_choose),
            enabled = state.actionsEnabled,
            onClick = {
                isoDraft = isoPath
                isoDialog = true
            },
        )
        if (state.windowsIsoCandidatesError != null && candidates.isEmpty()) {
            Text(
                text = stringResource(R.string.raw_stick_incomplete),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
            TextButton(
                onClick = { onIntent(UiIntent.LoadWindowsIsoCandidates) },
                enabled = state.actionsEnabled,
            ) {
                Text(stringResource(R.string.settings_retry))
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = if (hashing) {
                    stringResource(R.string.ventoy_iso_sha256_busy)
                } else if (digest != null) {
                    stringResource(R.string.ventoy_iso_sha256_value, digest)
                } else {
                    stringResource(R.string.ventoy_iso_sha256_missing)
                },
                style = MaterialTheme.typography.bodySmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            TextButton(
                onClick = { onIntent(UiIntent.ComputeVentoyIsoSha256(isoPath)) },
                enabled = state.actionsEnabled && isoPath.isNotBlank() && !hashing,
            ) {
                Text(stringResource(R.string.ventoy_iso_sha256))
            }
        }
        PersistencePathRow(
            label = stringResource(R.string.ventoy_persistence_dat),
            value = datPath,
            action = stringResource(R.string.action_change),
            enabled = state.actionsEnabled,
            onClick = {
                datDraft = datPath
                datDialog = true
            },
        )
        Box {
            Button(
                onClick = { presetMenu = true },
                enabled = state.actionsEnabled,
            ) {
                Text(persistencePresetLabel(preset))
            }
            DropdownMenu(expanded = presetMenu, onDismissRequest = { presetMenu = false }) {
                PersistencePresetUi.entries.forEach { option ->
                    DropdownMenuItem(
                        text = { Text(persistencePresetLabel(option)) },
                        enabled = state.actionsEnabled,
                        onClick = {
                            preset = option
                            presetMenu = false
                        },
                    )
                }
            }
        }
        OutlinedTextField(
            value = label,
            onValueChange = { label = it },
            label = { Text(stringResource(R.string.ventoy_persistence_label)) },
            singleLine = true,
            enabled = state.actionsEnabled,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = sizeText,
            onValueChange = { value -> sizeText = value.filter(Char::isDigit) },
            label = { Text(stringResource(R.string.ventoy_persistence_size)) },
            singleLine = true,
            enabled = state.actionsEnabled,
            modifier = Modifier.fillMaxWidth(),
        )
        if (preset.needsPersistenceConf) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .toggleable(
                        value = createConf,
                        enabled = state.actionsEnabled,
                        role = Role.Checkbox,
                        onValueChange = { createConf = it },
                    ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(
                    checked = createConf,
                    onCheckedChange = null,
                    enabled = state.actionsEnabled,
                )
                Text(
                    text = stringResource(R.string.ventoy_persistence_conf),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        Text(
            text = stringResource(R.string.ventoy_persistence_size_guard),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Button(
            onClick = {
                val value = size ?: return@Button
                onIntent(
                    UiIntent.RequestCreateVentoyPersistence(
                        VentoyPersistenceDraft(
                            isoPath = isoPath,
                            datPath = datPath,
                            sizeMiB = value,
                            preset = preset,
                            label = label,
                            createPersistenceConf = createConf,
                        ),
                    ),
                )
            },
            enabled = canCreate,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(stringResource(R.string.ventoy_persistence_create))
        }
    }
    if (isoDialog) {
        AlertDialog(
            onDismissRequest = { isoDialog = false },
            title = { Text(stringResource(R.string.ventoy_persistence_iso)) },
            text = {
                if (state.windowsIsoCandidates == null) {
                    Text(stringResource(R.string.ventoy_persistence_iso_loading))
                } else if (candidates.isEmpty()) {
                    Text(stringResource(R.string.ventoy_persistence_iso_empty))
                } else {
                    LazyColumn(modifier = Modifier.heightIn(max = 320.dp)) {
                        items(candidates, key = { it.path }) { candidate ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .selectable(
                                        selected = candidate.path == isoDraft,
                                        role = Role.RadioButton,
                                        onClick = { isoDraft = candidate.path },
                                    )
                                    .padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                RadioButton(
                                    selected = candidate.path == isoDraft,
                                    onClick = null,
                                )
                                Column(modifier = Modifier.padding(start = 8.dp)) {
                                    Text(
                                        text = candidate.name,
                                        style = MaterialTheme.typography.bodyMedium,
                                    )
                                    Text(
                                        text = formatBinarySize(candidate.sizeBytes),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        // Draft selection: Cancel must leave the current ISO untouched.
                        isoPath = isoDraft
                        datPath = persistenceDatPath(isoDraft)
                        isoDialog = false
                    },
                    enabled = isoDraft.isNotBlank(),
                ) {
                    Text(stringResource(R.string.action_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { isoDialog = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }
    if (datDialog) {
        AlertDialog(
            onDismissRequest = { datDialog = false },
            title = { Text(stringResource(R.string.ventoy_persistence_dat)) },
            text = {
                OutlinedTextField(
                    value = datDraft,
                    onValueChange = { datDraft = it },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        datPath = datDraft.trim()
                        datDialog = false
                    },
                    enabled = datDraft.isNotBlank(),
                ) {
                    Text(stringResource(R.string.action_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { datDialog = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }
}

@Composable
private fun PersistencePathRow(
    label: String,
    value: String,
    action: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = value,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        TextButton(
            onClick = onClick,
            enabled = enabled,
            modifier = Modifier.heightIn(min = 48.dp),
        ) {
            Text(action)
        }
    }
}

private fun persistenceDatPath(isoPath: String): String {
    if (isoPath.isBlank()) return ""
    val name = isoPath.substringAfterLast('/')
        .substringBeforeLast('.', missingDelimiterValue = isoPath.substringAfterLast('/'))
    return "/ventoy/$name.dat"
}

@Composable
private fun persistencePresetLabel(preset: PersistencePresetUi): String =
    stringResource(
        when (preset) {
            PersistencePresetUi.UBUNTU_WRITABLE -> R.string.ventoy_preset_ubuntu_writable
            PersistencePresetUi.UBUNTU_CASPER -> R.string.ventoy_preset_ubuntu_casper
            PersistencePresetUi.DEBIAN_KALI -> R.string.ventoy_preset_debian_kali
            PersistencePresetUi.MX_LINUX -> R.string.ventoy_preset_mx
            PersistencePresetUi.CUSTOM -> R.string.ventoy_preset_custom
        },
    )
