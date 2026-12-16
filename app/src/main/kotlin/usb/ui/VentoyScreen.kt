package usb.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.widget.Toast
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.material3.Surface
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.IconButton
import androidx.compose.material3.BasicAlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import usb.multitool.R
import usb.formatBinarySize
import usb.fs.FilesystemUsage
import usb.image.Sha256CompareResult
import usb.image.Sha256Matcher
import kotlinx.coroutines.flow.StateFlow

private enum class DownloadPrompt {
    Generic,
    Unpinned,
    AlreadyLatest,
}

/** Ventoy sub-section, hoisted so returning from a Files picker or another tab keeps it. */
enum class VentoySection { Install, Windows, Advanced }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VentoyScreen(
    state: AppUiState,
    onIntent: (UiIntent) -> Unit,
    modifier: Modifier = Modifier,
    section: VentoySection = VentoySection.Install,
    onSectionChange: (VentoySection) -> Unit = {},
    /** High-frequency operation ticker, so download bytes do not rebuild the shell. */
    progressFlow: StateFlow<OperationProgress?>? = null,
    onPickWindowsFile: (WindowsImportKind, String?) -> Unit = { _, _ -> },
    onPickVentoySettingsFile: () -> Unit = {},
    onRequestUsbPermission: () -> Unit = {},
    onOpenPlugins: () -> Unit = {},
    onOpenMokGuide: () -> Unit = {},
    onOpenSettings: () -> Unit = {},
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
        !state.ventoyDownloadActive() &&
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



    val stateHolder = rememberSaveableStateHolder()
    // Section lives in the shell so a Files pick round-trip (XML, ISO, config) returns
    // to the exact subsection the user left, not to Install.
    // Only the active sub-tab is mounted; the catalog loaders above stay alive for all
    // of them, and each sub-tab keeps its own saveable scroll/draft state while hidden.
    Box(modifier = modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize()) {
            val tabLabels = listOf(
                VentoySection.Install to R.string.redesign_ventoy_tab_install,
                VentoySection.Windows to R.string.redesign_ventoy_tab_windows,
                VentoySection.Advanced to R.string.redesign_ventoy_tab_extra,
            )
            SingleChoiceSegmentedButtonRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 4.dp),
            ) {
                tabLabels.forEachIndexed { index, (tab, labelRes) ->
                    SegmentedButton(
                        selected = section == tab,
                        onClick = { onSectionChange(tab) },
                        shape = SegmentedButtonDefaults.itemShape(
                            index = index,
                            count = tabLabels.size,
                        ),
                        icon = {},
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(
                            text = stringResource(labelRes),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
            ) {
                when (section) {
                    VentoySection.Install -> stateHolder.SaveableStateProvider("ventoy_install") {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .verticalScroll(rememberScrollState())
                                .imePadding()
                                .padding(top = 12.dp, bottom = 16.dp),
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
                                    progressFlow = progressFlow,
                                )
                                // The centered empty state already names the missing device; only Busy
                                // still needs the per-card hint. A confirmation already owns the screen,
                                // so it gets no duplicate availability hint.
                                when {
                                    state.deviceBusy -> EmptyHint(
                                        UiMessage.Key(UiMessageKey.WaitForOperation).localized(),
                                    )
                                    !state.actionsEnabled && !usbUnavailable && state.pendingDecision == null ->
                                        EmptyHint(UiReducer.presenceMessage(state.presence).localized())
                                }
                                if (!state.ventoyInstallAvailable) {
                                    Text(
                                        text = stringResource(R.string.msg_ventoy_store_unavailable),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.error,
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
                        }
                    }
                    VentoySection.Windows -> stateHolder.SaveableStateProvider("ventoy_windows") {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .verticalScroll(rememberScrollState())
                                .imePadding()
                                .padding(top = 12.dp, bottom = 16.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            AutounattendSection(
                                state = state,
                                onIntent = onIntent,
                                onPickVentoySettingsFile = onPickVentoySettingsFile,
                                onPickWindowsFile = onPickWindowsFile,
                            )
                        }
                    }
                    VentoySection.Advanced -> stateHolder.SaveableStateProvider("ventoy_advanced") {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .verticalScroll(rememberScrollState())
                                .imePadding()
                                .padding(top = 12.dp, bottom = 16.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            VentoyPersistenceCard(state = state, onIntent = onIntent)

                            GlobalSettingsCard(
                                state = state,
                                onIntent = onIntent,
                                onPickVentoySettingsFile = onPickVentoySettingsFile,
                            )

                            SectionCard(
                                title = stringResource(R.string.redesign_ventoy_tools_title),
                                collapsible = false,
                            ) {
                                VentoyToolRow(
                                    glyph = Glyph.File,
                                    title = stringResource(R.string.ventoy_plugins_open),
                                    description = stringResource(R.string.redesign_ventoy_plugins_hint),
                                    enabled = state.actionsEnabled,
                                    onClick = onOpenPlugins,
                                )
                                VentoyToolRow(
                                    glyph = Glyph.Shield,
                                    title = stringResource(R.string.ventoy_mok_open),
                                    description = stringResource(R.string.redesign_ventoy_mok_hint),
                                    enabled = true,
                                    onClick = onOpenMokGuide,
                                )
                            }
                        }
                    }
                }
            }
        }
        if (usbUnavailable) {
            // Opaque and scrollable on its own: large text never clips, and no card beneath
            // can be revealed, focused, or scrolled into.
            DetachedUsbScaffold(
                presence = state.presence,
                onRequestPermission = onRequestUsbPermission,
                onOpenSettings = onOpenSettings,
                modifier = Modifier.fillMaxSize(),
                opaque = true,
                ejected = state.ejected,
                onRescan = { onIntent(UiIntent.RequestEjectRescan) },
                onReconnect = { onIntent(UiIntent.ReconnectUsbVolume) },
            )
        }
    }
}

/** Compact clickable row used by the Ventoy Settings tools card. */
@Composable
private fun VentoyToolRow(
    glyph: Glyph,
    title: String,
    description: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val shape = MaterialTheme.shapes.medium
    val contentAlpha = if (enabled) 1f else 0.38f
    Surface(
        shape = shape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clip(shape)
                .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            GlyphIcon(
                glyph = glyph,
                size = 22.dp,
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = contentAlpha),
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = contentAlpha),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = contentAlpha),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            GlyphIcon(
                glyph = Glyph.ChevronLeft,
                size = 18.dp,
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = contentAlpha),
                modifier = Modifier.rotate(180f),
            )
        }
    }
}

/** Live download sample from the shared ticker, or null when another op owns the slot. */
@Composable
private fun rememberDownloadOperation(
    fallback: OperationProgress?,
    progressFlow: StateFlow<OperationProgress?>?,
): OperationProgress? {
    val live =
        if (progressFlow != null) {
            progressFlow.collectAsState(initial = fallback).value ?: fallback
        } else {
            fallback
        }
    return live?.takeIf { it.title is OperationTitle.DownloadVentoyRelease }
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
    progressFlow: StateFlow<OperationProgress?>?,
) {
    val naText = stringResource(R.string.ventoy_version_na)
    val errorText = stringResource(R.string.ventoy_version_error)
    val installedText = when {
        state.installedVentoyReadError != null -> errorText
        else -> state.installedVentoyRelease ?: naText
    }
    // One row, one truth: a verified download replaces the packaged archive, so the
    // package version never sits beside a second "Downloaded" entry.
    val bundledText = state.downloadedVentoyRelease?.release
        ?: state.bundledVentoyRelease
        ?: naText
    val upstreamText = state.upstreamVentoyRelease ?: naText
    val checkLabel = stringResource(R.string.ventoy_check_version)
    val upstreamBusyLabel = stringResource(R.string.ui_ventoy_upstream_checking)
    val retryLabel = stringResource(R.string.settings_retry)
    val versionStyle = MaterialTheme.typography.bodyMedium.copy(
        fontFamily = FontFamily.Monospace,
        fontFeatureSettings = "tnum",
        fontWeight = FontWeight.SemiBold,
    )
    val serverBusy = state.ventoyUpstreamChecking || state.ventoyDownloadActive()
    val localTargetRelease = ventoyTargetRelease(
        bundled = state.bundledVentoyRelease,
        downloaded = state.downloadedVentoyRelease?.release,
    )
    // Update may download a checked newer upstream before writing, so its label names
    // that effective target; Install always writes the local bundled/downloaded payload.
    val updateTargetRelease = ventoyUpdateTargetRelease(
        bundled = state.bundledVentoyRelease,
        downloaded = state.downloadedVentoyRelease?.release,
        upstream = state.upstreamVentoyRelease,
        upstreamPinned = state.upstreamVentoyPinned,
    )
    val installedRelease = state.installedVentoyRelease
    val updateActionLabel = when {
        installedRelease != null && updateTargetRelease != null &&
            !installedRelease.equals(updateTargetRelease, ignoreCase = true) ->
            stringResource(R.string.ventoy_update_from_to, installedRelease, updateTargetRelease)
        installedRelease != null && updateTargetRelease == null ->
            stringResource(R.string.ventoy_update_to, installedRelease)
        updateTargetRelease != null ->
            stringResource(R.string.ventoy_update_to, updateTargetRelease)
        else -> stringResource(R.string.ventoy_update)
    }
    val installActionLabel = localTargetRelease?.let { target ->
        stringResource(R.string.ui_ventoy_install_to, target)
    } ?: stringResource(R.string.ventoy_install)
    // Update rewrites an existing Ventoy layout; Install creates one. Both reject
    // 4K-native media, so the UI must say so before the destructive dialog, not after.
    val sectorUnsupported = state.diskSectorSize > 512
    val updateBlockedReason = when {
        sectorUnsupported -> R.string.vd_4kn_unsupported
        state.installedVentoyRelease == null -> R.string.vd_update_requires_ventoy
        else -> null
    }
    val downgradeWarning = state.installedVentoyRelease
        ?.let { installed -> ventoyReleaseComparison(installed, updateTargetRelease) }
        ?.takeIf { it.order != null && it.order < 0 }
        ?.let { cmp ->
            stringResource(
                R.string.vd_downgrade_warning,
                cmp.target.orEmpty(),
                cmp.installed.orEmpty(),
            )
        }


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
                IconButton(
                    onClick = { onIntent(UiIntent.RecheckVentoyInstalledRelease) },
                    enabled = state.actionsEnabled,
                    modifier = Modifier
                        .size(48.dp)
                        .semantics { contentDescription = retryLabel },
                ) {
                    GlyphIcon(glyph = Glyph.Refresh, size = 20.dp)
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
            modifier = Modifier.fillMaxWidth(),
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
                modifier = Modifier
                    .weight(1f)
                    // The value changes when a manual check lands; announce the result.
                    .semantics { liveRegion = LiveRegionMode.Polite },
                textAlign = TextAlign.End,
                maxLines = 1,
                overflow = TextOverflow.StartEllipsis,
                softWrap = false,
            )
            // Not merged: a mergeDescendants row would swallow this button's own node and
            // leave the refresh unreachable for a screen reader.
            IconButton(
                // A manual check must reach the network, not echo the cached tag.
                onClick = { onIntent(UiIntent.CheckVentoyUpstream(force = true)) },
                enabled = !serverBusy,
                modifier = Modifier
                    .size(48.dp)
                    .semantics {
                        contentDescription = if (serverBusy) upstreamBusyLabel else checkLabel
                    },
            ) {
                RefreshingIcon(busy = serverBusy)
            }
        }
        if (serverBusy) {
            Text(
                text = upstreamBusyLabel,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.semantics {
                    liveRegion = LiveRegionMode.Polite
                },
            )
        }

        // The foreground service owns the bytes, but the card renders the shared operation
        // surface so Activity recreation and tab switches cannot hide progress or cancel.
        rememberDownloadOperation(state.operation, progressFlow)?.let { download ->
            OperationInfo(
                operation = download,
                showDetails = true,
                modifier = Modifier.fillMaxWidth(),
            )
            if (download.bytesTotal <= 0L &&
                (download.state == OperationState.Queued ||
                    download.state == OperationState.Running)
            ) {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 4.dp),
                )
                if (download.bytesDone > 0L) {
                    Text(
                        text = DeviceIdentity.formatCapacity(
                            download.bytesDone.coerceAtLeast(0L).toULong(),
                            LocalAppNumberLocale.current,
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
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
                        val localTarget = ventoyTargetRelease(
                            bundled = state.bundledVentoyRelease,
                            downloaded = state.downloadedVentoyRelease?.release,
                        )
                        val target = ventoyUpdateTargetRelease(
                            bundled = state.bundledVentoyRelease,
                            downloaded = state.downloadedVentoyRelease?.release,
                            upstream = upstream,
                            upstreamPinned = pinned,
                        )
                        if (upstream != null && pinned != null &&
                            target != null && target != localTarget
                        ) {
                            // The label named this newer upstream: download it first, then
                            // the user gets the normal destructive confirmation.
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
                    },
                    enabled = releaseActionEnabled && !serverBusy && updateBlockedReason == null,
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
                    enabled = releaseActionEnabled && !sectorUnsupported,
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
                        installActionLabel,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
            updateBlockedReason?.let { reason ->
                Text(
                    text = stringResource(reason),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            downgradeWarning?.let { warning ->
                Text(
                    text = warning,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            Text(
                text = stringResource(R.string.vd_version_actions_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
                // A corrupt/unknown store blocks install and update; without this button the
                // only way out was an unlisted intent, so the tab looked dead.
                if (state.ventoyStoreState is usb.ventoy.VentoyReleaseStoreState.Corrupt ||
                    state.ventoyStoreState is usb.ventoy.VentoyReleaseStoreState.Unknown
                ) {
                    val recoveryUpstream = state.upstreamVentoyRelease
                    val recoveryPinned = state.upstreamVentoyPinned
                    Text(
                        text = stringResource(R.string.ventoy_store_recovery_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                    // Never a silent no-op: an unpinned upstream opens the confirmation
                    // dialog, an unchecked one checks first, only a pinned one downloads.
                    Button(
                        onClick = {
                            when {
                                recoveryUpstream != null && recoveryPinned == false -> {
                                    downloadPrompt = DownloadPrompt.Unpinned
                                    promptRelease = recoveryUpstream
                                    promptPinned = false
                                    promptRequest = state.ventoyUpstreamRequest
                                }
                                recoveryUpstream != null && recoveryPinned == true ->
                                    onIntent(UiIntent.RequestDownloadVentoyRelease)
                                else -> onIntent(UiIntent.CheckVentoyUpstream(force = true))
                            }
                        },
                        enabled = !state.deviceBusy &&
                            !state.ventoyUpstreamChecking &&
                            state.presence == DevicePresence.Ready,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
                    ) {
                        Text(stringResource(R.string.ventoy_check_download))
                    }
                    if (recoveryPinned != true && !state.ventoyUpstreamChecking) {
                        Text(
                            text = stringResource(
                                if (recoveryUpstream == null) {
                                    R.string.ui_ventoy_recovery_check_first
                                } else {
                                    R.string.ui_ventoy_recovery_unpinned
                                },
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            OperationAction(
                state = state,
                onIntent = onIntent,
                                modifier = Modifier.fillMaxWidth(),
            )
        }
    }

    val prompt = downloadPrompt
    val promptVersion = promptRelease
    if (prompt != null && promptVersion != null) {
        val upstream = promptVersion
        AppAlertDialog(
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
                // Release names/URLs can be long at fontScale 2.0: keep the body in a
                // bounded scroll so both buttons stay on screen.
                Column(
                    modifier = Modifier
                        .heightIn(max = 280.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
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
                }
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
                    Text(
                        stringResource(
                            if (prompt == DownloadPrompt.AlreadyLatest) {
                                R.string.action_close
                            } else {
                                R.string.action_cancel
                            },
                        ),
                    )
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
 * Existing target: replacing it is destructive, and a template that brings layout or
 * destructive sections is acknowledged by the same single tick. Nothing here deletes the
 * phone copy.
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
    var destructiveAck by remember(proposal) { mutableStateOf(false) }
    val markers = proposal.templateMarkers
    val visibleMarkers = remember(markers) { markers.take(6) }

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
                    .padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = stringResource(R.string.import_overwrite_title),
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                // Only the facts scroll; the acknowledgement and both actions stay fixed,
                // so a template with many destructive markers cannot push Replace away.
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 280.dp)
                        .verticalScroll(rememberScrollState()),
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
                    if (markers.isNotEmpty()) {
                        Text(
                            text = stringResource(R.string.import_markers_title),
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.error,
                        )
                        visibleMarkers.forEach { marker ->
                            Text(
                                text = marker,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                        if (markers.size > visibleMarkers.size) {
                            Text(
                                text = stringResource(
                                    R.string.import_markers_more,
                                    markers.size - visibleMarkers.size,
                                ),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .toggleable(
                            value = destructiveAck,
                            enabled = actionsEnabled,
                            role = Role.Checkbox,
                            onValueChange = { destructiveAck = it },
                        ),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Checkbox(
                        checked = destructiveAck,
                        onCheckedChange = null,
                        enabled = actionsEnabled,
                    )
                    Text(
                        text = stringResource(
                            if (markers.isEmpty()) {
                                R.string.import_overwrite_ack
                            } else {
                                R.string.import_markers_ack
                            },
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f),
                    )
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
                        enabled = actionsEnabled && destructiveAck,
                        colors = ButtonDefaults.textButtonColors(
                            contentColor = if (markers.isEmpty()) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.error
                            },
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

/** Persistence `.dat` creator wizard: ISO -> profile/size -> review. */
@Composable
private fun VentoyPersistenceCard(
    state: AppUiState,
    onIntent: (UiIntent) -> Unit,
) {
    val candidates = state.windowsIsoCandidates.orEmpty()
    // The card must never seed a non-image path: a picked file can be any document, and
    // a reused tab would otherwise bind persistence to /EFI/... or /ventoy/....
    val imageCandidates = remember(candidates) {
        candidates.filter { isPersistenceImage(it.name) }
    }
    val pickedImage = state.filesPickSelections[FilesPickPurpose.WindowsImage]?.path
    val initialIso = pickedImage?.takeIf(::isPersistenceImage)
        ?: imageCandidates.firstOrNull()?.path
        ?: ""
    val deviceIdentity = state.device?.identity
    val attachGeneration = state.device?.attachGeneration
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val retryLabel = stringResource(R.string.settings_retry)
    val copyShaLabel = stringResource(R.string.settings_ventoy_polish2_sha256_copy)
    var isoPath by rememberSaveable(deviceIdentity, attachGeneration) {
        mutableStateOf(initialIso)
    }
    var presetId by rememberSaveable(deviceIdentity, attachGeneration) {
        mutableStateOf(PersistencePresetUi.UBUNTU_CASPER.id)
    }
    val preset = PersistencePresetUi.entries.firstOrNull { it.id == presetId }
        ?: PersistencePresetUi.UBUNTU_CASPER
    // The label follows the preset only while it is untouched or still equal to the
    // previous preset default; a manually typed label is never overwritten.
    var label by rememberSaveable(deviceIdentity, attachGeneration) {
        mutableStateOf(PersistencePresetUi.UBUNTU_CASPER.defaultLabel)
    }
    var labelAuto by rememberSaveable(deviceIdentity, attachGeneration) { mutableStateOf(true) }
    var sizeText by rememberSaveable(deviceIdentity, attachGeneration) { mutableStateOf("1024") }
    var createConf by rememberSaveable(presetId) { mutableStateOf(false) }
    // A manually edited .dat path survives ISO changes; only an empty or still-derived
    // path is recomputed from the newly chosen image.
    var datPath by rememberSaveable(deviceIdentity, attachGeneration) {
        mutableStateOf(persistenceDatPath(initialIso))
    }
    var datAuto by rememberSaveable(deviceIdentity, attachGeneration) { mutableStateOf(true) }
    var step by rememberSaveable(deviceIdentity, attachGeneration) { mutableStateOf(1) }
    var isoDialog by rememberSaveable(deviceIdentity, attachGeneration) { mutableStateOf(false) }
    var isoDraft by rememberSaveable(deviceIdentity, attachGeneration) { mutableStateOf("") }
    var datDialog by rememberSaveable(deviceIdentity, attachGeneration) { mutableStateOf(false) }
    var datDraft by rememberSaveable(deviceIdentity, attachGeneration) { mutableStateOf("") }

    // Candidates and file picks can arrive after the first composition (stick scan or
    // picker return). Fill the default once they exist, but never overwrite a path the
    // user already selected, and keep the manual .dat path rule from the ISO dialog.
    LaunchedEffect(deviceIdentity, attachGeneration, pickedImage, imageCandidates) {
        if (isoPath.isNotBlank()) return@LaunchedEffect
        val previousDerived = persistenceDatPath(isoPath)
        val candidatePath = pickedImage?.takeIf(::isPersistenceImage)
            ?: imageCandidates.firstOrNull()?.path
            ?: return@LaunchedEffect
        isoPath = candidatePath
        if (isoDraft.isBlank()) isoDraft = candidatePath
        if (datAuto || datPath.isBlank() || datPath == previousDerived) {
            datPath = persistenceDatPath(candidatePath)
            datAuto = true
        }
    }

    val size = sizeText.toIntOrNull()
    val digest = state.ventoyIsoSha256[isoPath]
    val hashing = state.ventoyIsoHashingPath == isoPath
    var verifyShaOpen by rememberSaveable(deviceIdentity, attachGeneration, isoPath) {
        mutableStateOf(false)
    }
    var expectedSha by rememberSaveable(deviceIdentity, attachGeneration, isoPath) {
        mutableStateOf("")
    }
    val labelValid = persistenceLabelFits(label)
    val datAbsolute = datPath.startsWith("/") && ".." !in datPath
    val sizeValid = size != null && size in 1 until 4096
    val isoValid = isoPath.isNotBlank() && isPersistenceImage(isoPath)
    val isoCandidates = imageCandidates

    val dataPart = state.ventoyDataPartition()
    val freeBytes = (dataPart?.let { state.partitionUsageSnapshot(it) }?.usage as? FilesystemUsage.Known)
        ?.space?.freeBytes
    val neededBytes = if (size != null && size in 1 until 4096) {
        size.toULong() * 1024uL * 1024uL
    } else {
        null
    }
    val spaceInsufficient =
        freeBytes != null && neededBytes != null && freeBytes < neededBytes
    val numberLocale = LocalAppNumberLocale.current
    val neededText = neededBytes?.let { DeviceIdentity.formatCapacity(it, numberLocale) }
    val freeText = freeBytes?.let { DeviceIdentity.formatCapacity(it, numberLocale) }
    val spaceRefusalText = if (spaceInsufficient && neededText != null && freeText != null) {
        stringResource(
            R.string.redesign_ventoy_persistence_space_insufficient,
            neededText,
            freeText,
        )
    } else {
        null
    }

    val isoRefusal = when {
        isoPath.isBlank() -> R.string.ui_ventoy_persistence_iso_required
        !isPersistenceImage(isoPath) -> R.string.ui_ventoy_persistence_iso_not_image
        else -> null
    }
    val configRefusal = when {
        label.isBlank() -> R.string.ui_ventoy_persistence_label_required
        !labelValid -> R.string.ui_ventoy_persistence_label_too_long
        !sizeValid -> R.string.ui_ventoy_persistence_size_invalid
        preset.needsPersistenceConf && !createConf ->
            R.string.ui_ventoy_persistence_conf_required
        else -> null
    }
    // First reason Create refuses; shown next to the button so the disabled state explains
    // itself instead of leaving the user guessing.
    val refusal = when {
        isoPath.isBlank() -> R.string.ui_ventoy_persistence_iso_required
        !isPersistenceImage(isoPath) -> R.string.ui_ventoy_persistence_iso_not_image
        datPath.isBlank() -> R.string.ui_ventoy_persistence_dat_required
        !datAbsolute -> R.string.ui_ventoy_persistence_dat_absolute
        label.isBlank() -> R.string.ui_ventoy_persistence_label_required
        !labelValid -> R.string.ui_ventoy_persistence_label_too_long
        !sizeValid -> R.string.ui_ventoy_persistence_size_invalid
        preset.needsPersistenceConf && !createConf ->
            R.string.ui_ventoy_persistence_conf_required
        else -> null
    }
    val canCreate =
        state.actionsEnabled && refusal == null && !spaceInsufficient
    val blockingReason = when (step) {
        1 -> isoRefusal?.let { stringResource(it) }
        2 -> configRefusal?.let { stringResource(it) }
        else -> refusal?.let { stringResource(it) } ?: spaceRefusalText
    } ?: if (!state.actionsEnabled) {
        UiMessage.Key(UiMessageKey.WaitForOperation).localized()
    } else {
        null
    }

    val stepTitle = stringResource(
        when (step) {
            1 -> R.string.redesign_ventoy_persistence_step_iso
            2 -> R.string.redesign_ventoy_persistence_step_config
            else -> R.string.redesign_ventoy_persistence_step_review
        },
    )
    val stepSubtitle = stringResource(
        R.string.redesign_ventoy_persistence_step,
        step,
        stepTitle,
    )

    SectionCard(
        title = stringResource(R.string.redesign_ventoy_persistence_title),
        subtitle = stepSubtitle,
    ) {
        when (step) {
            1 -> {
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
                if (state.windowsIsoCandidates == null) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                        )
                        Text(
                            text = stringResource(R.string.ventoy_persistence_iso_loading),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                        if (state.windowsIsoCandidatesError != null) {
                            IconButton(
                                onClick = { onIntent(UiIntent.LoadWindowsIsoCandidates) },
                                enabled = state.actionsEnabled,
                                modifier = Modifier
                                    .size(48.dp)
                                    .semantics { contentDescription = retryLabel },
                            ) {
                                GlyphIcon(glyph = Glyph.Refresh, size = 20.dp)
                            }
                        }
                    }
                    if (state.windowsIsoCandidatesError != null) {
                        Text(
                            text = stringResource(R.string.raw_stick_incomplete),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                } else if (isoCandidates.isEmpty()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = stringResource(
                                if (state.windowsIsoCandidatesError != null) {
                                    R.string.raw_stick_incomplete
                                } else {
                                    R.string.ventoy_persistence_iso_empty
                                },
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = if (state.windowsIsoCandidatesError != null) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            modifier = Modifier.weight(1f),
                        )
                        IconButton(
                            onClick = { onIntent(UiIntent.LoadWindowsIsoCandidates) },
                            enabled = state.actionsEnabled,
                            modifier = Modifier
                                .size(48.dp)
                                .semantics { contentDescription = retryLabel },
                        ) {
                            GlyphIcon(glyph = Glyph.Refresh, size = 20.dp)
                        }
                    }
                }
                // Manual-only digest: selecting an ISO never reads the whole image on its own.
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.ventoy_iso_sha256),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f),
                            )
                            if (digest != null) {
                                IconButton(
                                    onClick = {
                                        context.getSystemService(ClipboardManager::class.java)
                                            ?.setPrimaryClip(
                                                ClipData.newPlainText(
                                                    "ventoy-iso-sha256",
                                                    digest,
                                                ),
                                            )
                                        Toast.makeText(
                                            context,
                                            R.string.msg_copied,
                                            Toast.LENGTH_SHORT,
                                        ).show()
                                    },
                                    modifier = Modifier
                                        .size(48.dp)
                                        .semantics { contentDescription = copyShaLabel },
                                ) {
                                    GlyphIcon(glyph = Glyph.Copy, size = 20.dp)
                                }
                            }
                        }
                        when {
                            hashing -> Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .semantics(mergeDescendants = true) {
                                        liveRegion = LiveRegionMode.Polite
                                    },
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                )
                                Text(
                                    text = stringResource(R.string.ventoy_iso_sha256_busy),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            digest != null -> SelectionContainer {
                                Text(
                                    text = digest,
                                    style = MaterialTheme.typography.bodySmall.copy(
                                        fontFamily = FontFamily.Monospace,
                                    ),
                                    color = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .semantics { liveRegion = LiveRegionMode.Polite },
                                )
                            }
                            else -> Text(
                                text = stringResource(R.string.ventoy_iso_sha256_missing),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        FilledTonalButton(
                            onClick = { onIntent(UiIntent.ComputeVentoyIsoSha256(isoPath)) },
                            enabled = state.actionsEnabled && isoPath.isNotBlank() && !hashing,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp),
                        ) {
                            if (hashing) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                )
                            } else {
                                GlyphIcon(glyph = Glyph.Refresh, size = 18.dp)
                            }
                            Text(
                                text = stringResource(
                                    if (digest != null) {
                                        R.string.settings_ventoy_polish2_sha256_recompute
                                    } else {
                                        R.string.settings_ventoy_polish2_sha256_compute
                                    },
                                ),
                                modifier = Modifier.padding(start = 8.dp),
                            )
                        }
                        if (digest != null) {
                            TextButton(
                                onClick = { verifyShaOpen = true },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp),
                            ) {
                                GlyphIcon(glyph = Glyph.Check, size = 18.dp)
                                Text(
                                    text = stringResource(R.string.ventoy_sha_verify_action),
                                    modifier = Modifier.padding(start = 8.dp),
                                )
                            }
                        }
                    }
                }
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Button(
                        onClick = { step = 2 },
                        enabled = state.actionsEnabled && isoValid,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(stringResource(R.string.redesign_ventoy_persistence_next))
                    }
                    blockingReason?.let { reason ->
                        Text(
                            text = reason,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (state.actionsEnabled) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            modifier = Modifier.semantics {
                                liveRegion = LiveRegionMode.Polite
                            },
                        )
                    }
                }
            }
            2 -> {
                CompactChoice(
                    options = PersistencePresetUi.entries.map {
                        it to persistencePresetLabel(it)
                    },
                    selected = preset,
                    onSelect = { option ->
                        val previousDefault = preset.defaultLabel
                        labelAuto = labelAuto || label.isBlank() || label == previousDefault
                        presetId = option.id
                        if (labelAuto) label = option.defaultLabel
                    },
                    enabled = state.actionsEnabled,
                    label = stringResource(R.string.redesign_ventoy_persistence_profile),
                )
                OutlinedTextField(
                    value = label,
                    onValueChange = {
                        label = it
                        labelAuto = false
                    },
                    label = { Text(stringResource(R.string.ventoy_persistence_label)) },
                    singleLine = true,
                    enabled = state.actionsEnabled,
                    isError = label.isNotBlank() && !labelValid,
                    supportingText = if (label.isNotBlank() && !labelValid) {
                        { Text(stringResource(R.string.ui_ventoy_persistence_label_too_long)) }
                    } else {
                        null
                    },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = sizeText,
                    onValueChange = { value -> sizeText = value.filter(Char::isDigit) },
                    label = { Text(stringResource(R.string.ventoy_persistence_size)) },
                    singleLine = true,
                    enabled = state.actionsEnabled,
                    isError = sizeText.isNotBlank() && !sizeValid,
                    supportingText = if (sizeText.isNotBlank() && !sizeValid) {
                        { Text(stringResource(R.string.ui_ventoy_persistence_size_invalid)) }
                    } else {
                        null
                    },
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Number,
                        imeAction = ImeAction.Done,
                    ),
                    keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus() }),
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
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.Top,
                ) {
                    TextButton(
                        onClick = { step = 1 },
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(stringResource(R.string.settings_back))
                    }
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Button(
                            onClick = { step = 3 },
                            enabled = state.actionsEnabled && configRefusal == null,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(stringResource(R.string.redesign_ventoy_persistence_next))
                        }
                        blockingReason?.let { reason ->
                            Text(
                                text = reason,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (state.actionsEnabled) {
                                    MaterialTheme.colorScheme.error
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                modifier = Modifier.semantics {
                                    liveRegion = LiveRegionMode.Polite
                                },
                            )
                        }
                    }
                }
            }
            else -> {
                PersistenceSummaryRow(
                    label = stringResource(R.string.ventoy_persistence_iso),
                    value = isoPath.ifBlank { stringResource(R.string.ventoy_version_na) },
                )
                PersistenceSummaryRow(
                    label = stringResource(R.string.redesign_ventoy_persistence_profile),
                    value = persistencePresetLabel(preset),
                )
                PersistenceSummaryRow(
                    label = stringResource(R.string.ventoy_persistence_label),
                    value = label.ifBlank { stringResource(R.string.ventoy_version_na) },
                )
                PersistenceSummaryRow(
                    label = stringResource(R.string.ventoy_persistence_size),
                    value = size?.let {
                        stringResource(R.string.redesign_ventoy_persistence_size_value, it)
                    } ?: stringResource(R.string.ventoy_version_na),
                )
                PersistencePathRow(
                    label = stringResource(R.string.ventoy_persistence_dat),
                    value = datPath.ifBlank { stringResource(R.string.ventoy_version_na) },
                    action = stringResource(R.string.action_change),
                    enabled = state.actionsEnabled,
                    onClick = {
                        datDraft = datPath
                        datDialog = true
                    },
                )
                freeText?.let { free ->
                    Text(
                        text = stringResource(R.string.redesign_ventoy_persistence_free, free),
                        style = MaterialTheme.typography.labelSmall,
                        color = if (spaceInsufficient) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.Top,
                ) {
                    TextButton(
                        onClick = { step = 2 },
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(stringResource(R.string.settings_back))
                    }
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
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
                        blockingReason?.let { reason ->
                            Text(
                                text = reason,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (state.actionsEnabled) {
                                    MaterialTheme.colorScheme.error
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                modifier = Modifier.semantics {
                                    liveRegion = LiveRegionMode.Polite
                                },
                            )
                        }
                    }
                }
            }
        }
    }
    if (isoDialog) {
        AppAlertDialog(
            onDismissRequest = { isoDialog = false },
            title = { Text(stringResource(R.string.ventoy_persistence_iso)) },
            text = {
                if (state.windowsIsoCandidates == null) {
                    Text(stringResource(R.string.ventoy_persistence_iso_loading))
                } else if (isoCandidates.isEmpty()) {
                    Text(stringResource(R.string.ventoy_persistence_iso_empty))
                } else {
                    LazyColumn(modifier = Modifier.heightIn(max = 320.dp)) {
                        items(isoCandidates, key = { it.path }) { candidate ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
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
                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .padding(start = 8.dp),
                                ) {
                                    Text(
                                        text = candidate.name,
                                        style = MaterialTheme.typography.bodyMedium,
                                    )
                                    Text(
                                        text = stringResource(
                                            R.string.ui_ventoy_persistence_iso_folder,
                                            candidate.path.substringBeforeLast('/', "/"),
                                        ),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = formatBinarySize(candidate.sizeBytes, state.numberLocale),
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
                        // Keep a manually entered .dat path; refresh only an empty or
                        // still-derived one.
                        val previousDerived = persistenceDatPath(isoPath)
                        isoPath = isoDraft
                        if (datAuto || datPath.isBlank() || datPath == previousDerived) {
                            datPath = persistenceDatPath(isoDraft)
                            datAuto = true
                        }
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
        AppAlertDialog(
            onDismissRequest = { datDialog = false },
            title = { Text(stringResource(R.string.ventoy_persistence_dat)) },
            text = {
                val draftTrimmed = datDraft.trim()
                val draftInvalid = draftTrimmed.isNotBlank() && !draftTrimmed.startsWith("/")
                Column(modifier = Modifier.imePadding()) {
                    OutlinedTextField(
                        value = datDraft,
                        onValueChange = { datDraft = it },
                        singleLine = true,
                        isError = draftInvalid || ".." in draftTrimmed,
                        supportingText = if (draftInvalid || ".." in draftTrimmed) {
                            { Text(stringResource(R.string.ui_ventoy_persistence_dat_absolute)) }
                        } else {
                            null
                        },
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus() }),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        datPath = datDraft.trim()
                        datAuto = false
                        datDialog = false
                    },
                    enabled = datDraft.trim().let {
                        it.isNotBlank() && it.startsWith("/") && ".." !in it
                    },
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
    if (verifyShaOpen && digest != null) {
        ShaVerifyDialog(
            fileName = isoPath.substringAfterLast('/').substringAfterLast(':'),
            actual = digest,
            expected = expectedSha,
            onExpectedChange = { expectedSha = it },
            onDismiss = { verifyShaOpen = false },
        )
    }
}

/** Compares the measured ISO digest with pasted hex or a `.sha256` file's contents. */
@Composable
private fun ShaVerifyDialog(
    fileName: String,
    actual: String,
    expected: String,
    onExpectedChange: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val result = remember(expected, actual, fileName) {
        Sha256Matcher.compare(expected, actual, fileName)
    }
    AppAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.ventoy_sha_verify_title)) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .imePadding(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = stringResource(R.string.ventoy_sha_verify_body),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = expected,
                    onValueChange = onExpectedChange,
                    label = { Text(stringResource(R.string.ventoy_sha_verify_label)) },
                    placeholder = {
                        Text(
                            text = stringResource(R.string.ventoy_sha_verify_placeholder),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    minLines = 2,
                    maxLines = 5,
                    isError = result is Sha256CompareResult.InvalidInput,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    modifier = Modifier.fillMaxWidth(),
                )
                when (result) {
                    Sha256CompareResult.Pending -> Text(
                        text = stringResource(R.string.ventoy_sha_verify_pending),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Sha256CompareResult.InvalidInput -> Text(
                        text = stringResource(R.string.ventoy_sha_verify_invalid),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                    is Sha256CompareResult.Match -> Text(
                        text = stringResource(R.string.ventoy_sha_verify_match),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                    is Sha256CompareResult.Mismatch -> {
                        Text(
                            text = stringResource(R.string.ventoy_sha_verify_mismatch),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        )
                        Text(
                            text = stringResource(R.string.ventoy_sha_verify_expected_value) +
                                "\n" + result.expected,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = FontFamily.Monospace,
                            ),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = stringResource(R.string.ventoy_sha_verify_actual_value) +
                                "\n" + result.actual,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = FontFamily.Monospace,
                            ),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_close))
            }
        },
        dismissButton = if (expected.isNotEmpty()) {
            {
                TextButton(onClick = { onExpectedChange("") }) {
                    Text(stringResource(R.string.ventoy_sha_verify_clear))
                }
            }
        } else {
            null
        },
    )
}

@Composable
private fun PersistenceSummaryRow(
    label: String,
    value: String,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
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

/** Persistence boot images only; Ventoy ignores other raw files for this feature. */
private fun isPersistenceImage(name: String): Boolean =
    name.endsWith(".iso", ignoreCase = true) || name.endsWith(".img", ignoreCase = true)

/** Ventoy persistence labels are FAT-safe and must fit 16 UTF-8 bytes. */
private fun persistenceLabelFits(label: String): Boolean =
    label.toByteArray(Charsets.UTF_8).size in 1..16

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
