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
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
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
            // A probe can flip presence to Busy between composition and intent
            // delivery, rejecting the requested load. Drop the optimistic marker so
            // the next Ready edge issues the request instead of trusting a load that
            // never started (which left the candidate list spinning forever).
            catalogLoadEpoch = null
            catalogLoadPart1Start = null
            catalogLoadPart1Count = null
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
                                if (state.ventoyInstallAvailable) {
                                    Text(
                                        text = stringResource(R.string.ventoy_wipe_warning),
                                        style = MaterialTheme.typography.bodySmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.error,
                                    )
                                }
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
                reconnectEnabled = !state.reconnectInFlight,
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
            progressFlow.collectAsStateWithLifecycle().value ?: fallback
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
        val titleText = stringResource(
            when (prompt) {
                DownloadPrompt.Unpinned ->
                    R.string.ventoy_download_unpinned_warning_title
                DownloadPrompt.AlreadyLatest ->
                    R.string.ventoy_download_already_latest_title
                DownloadPrompt.Generic ->
                    R.string.ventoy_download_warning_title
            },
        )
        val bodyText = when (prompt) {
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
        }
        val dismissPrompt: () -> Unit = {
            downloadPrompt = null
            promptRelease = null
            promptPinned = null
            promptRequest = null
        }
        AppAlertDialog(
            onDismissRequest = dismissPrompt,
            title = { AppDialogTitle(titleText) },
            text = {
                // Release names/URLs can be long at fontScale 2.0: keep the body in a
                // bounded scroll so both buttons stay on screen.
                AppDialogScrollBody(maxHeight = 280.dp) {
                    Text(
                        text = bodyText,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            },
            confirmButton = {
                if (prompt != DownloadPrompt.AlreadyLatest) {
                    AppDialogActionButton(
                        text = stringResource(R.string.ventoy_download_warning_confirm),
                        onClick = {
                            val release = promptRelease
                            val pinned = promptPinned
                            val request = promptRequest
                            dismissPrompt()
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
                    )
                }
            },
            dismissButton = {
                AppDialogActionButton(
                    text = stringResource(
                        if (prompt == DownloadPrompt.AlreadyLatest) {
                            R.string.action_close
                        } else {
                            R.string.action_cancel
                        },
                    ),
                    onClick = dismissPrompt,
                )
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
@Composable
internal fun ImportOverwriteDialog(
    proposal: IsoImportProposal,
    deviceIdentity: String? = null,
    actionsEnabled: Boolean,
    onReplace: () -> Unit,
    onCancel: () -> Unit,
) {
    var destructiveAck by remember(proposal) { mutableStateOf(false) }
    val markers = proposal.templateMarkers
    val visibleMarkers = remember(markers) { markers.take(6) }
    val hasDestructiveMarkers = remember(markers) { markers.isNotEmpty() }
    val targetPath = remember(proposal.directory, proposal.targetName) {
        if (proposal.directory == "/") {
            "/${proposal.targetName}"
        } else {
            "${proposal.directory}/${proposal.targetName}"
        }
    }
    val numberLocale = LocalAppNumberLocale.current
    val sizeText = remember(proposal.sizeBytes, numberLocale) {
        proposal.sizeBytes?.let { size ->
            DeviceIdentity.formatCapacity(
                size.coerceAtLeast(0L).toULong(),
                numberLocale,
            )
        }
    }
    val ackLabel = stringResource(
        if (hasDestructiveMarkers) R.string.import_markers_ack else R.string.import_overwrite_ack,
    )
    AppAlertDialog(
        onDismissRequest = onCancel,
        title = { AppDialogTitle(stringResource(R.string.import_overwrite_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                // Only the facts scroll; the acknowledgement and both actions stay fixed,
                // so a template with many destructive markers cannot push Replace away.
                AppDialogScrollBody(maxHeight = 280.dp, spacing = 6.dp) {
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
                        text = targetPath,
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontFamily = FontFamily.Monospace,
                        ),
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    deviceIdentity?.let { identity ->
                        Text(
                            text = identity,
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = FontFamily.Monospace,
                            ),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    sizeText?.let { value ->
                        InfoRow(
                            stringResource(R.string.import_size_label),
                            value,
                            monospaceValue = true,
                        )
                    }
                    if (hasDestructiveMarkers) {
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
                AppDialogAckRow(
                    checked = destructiveAck,
                    onCheckedChange = { destructiveAck = it },
                    label = ackLabel,
                    enabled = actionsEnabled,
                )
            }
        },
        confirmButton = {
            AppDialogActionButton(
                text = stringResource(R.string.import_overwrite_action),
                onClick = onReplace,
                enabled = actionsEnabled && destructiveAck,
                destructive = hasDestructiveMarkers,
            )
        },
        dismissButton = {
            AppDialogActionButton(
                text = stringResource(R.string.action_cancel),
                onClick = onCancel,
            )
        },
    )
}

/**
 * Snapshot state for the persistence wizard, held in one stable object so typing in one
 * field invalidates only the section that reads it instead of the whole card.
 */
@Stable
private class VentoyPersistenceWizardState(
    private val isoPathState: MutableState<String>,
    private val presetIdState: MutableState<String>,
    private val labelState: MutableState<String>,
    private val labelAutoState: MutableState<Boolean>,
    private val sizeTextState: MutableState<String>,
    private val createConfState: MutableState<Boolean>,
    private val datPathState: MutableState<String>,
    private val datAutoState: MutableState<Boolean>,
    private val stepState: MutableState<Int>,
    private val isoDialogState: MutableState<Boolean>,
    private val isoDraftState: MutableState<String>,
    private val datDialogState: MutableState<Boolean>,
    private val datDraftState: MutableState<String>,
) {
    var isoPath by isoPathState
    var presetId by presetIdState
    var label by labelState
    var labelAuto by labelAutoState
    var sizeText by sizeTextState
    var createConf by createConfState
    var datPath by datPathState
    var datAuto by datAutoState
    var step by stepState
    var isoDialog by isoDialogState
    var isoDraft by isoDraftState
    var datDialog by datDialogState
    var datDraft by datDraftState
}

@Composable
private fun rememberPersistencePresetOptions(): List<Pair<PersistencePresetUi, String>> {
    val ubuntuWritable = stringResource(R.string.ventoy_preset_ubuntu_writable)
    val ubuntuCasper = stringResource(R.string.ventoy_preset_ubuntu_casper)
    val debianKali = stringResource(R.string.ventoy_preset_debian_kali)
    val mxLinux = stringResource(R.string.ventoy_preset_mx)
    val custom = stringResource(R.string.ventoy_preset_custom)
    return remember(ubuntuWritable, ubuntuCasper, debianKali, mxLinux, custom) {
        listOf(
            PersistencePresetUi.UBUNTU_WRITABLE to ubuntuWritable,
            PersistencePresetUi.UBUNTU_CASPER to ubuntuCasper,
            PersistencePresetUi.DEBIAN_KALI to debianKali,
            PersistencePresetUi.MX_LINUX to mxLinux,
            PersistencePresetUi.CUSTOM to custom,
        )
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
    val isoPathState = rememberSaveable(deviceIdentity, attachGeneration) {
        mutableStateOf(initialIso)
    }
    val presetIdState = rememberSaveable(deviceIdentity, attachGeneration) {
        mutableStateOf(PersistencePresetUi.UBUNTU_CASPER.id)
    }
    // The label follows the preset only while it is untouched or still equal to the
    // previous preset default; a manually typed label is never overwritten.
    val labelState = rememberSaveable(deviceIdentity, attachGeneration) {
        mutableStateOf(PersistencePresetUi.UBUNTU_CASPER.defaultLabel)
    }
    val labelAutoState = rememberSaveable(deviceIdentity, attachGeneration) {
        mutableStateOf(true)
    }
    val sizeTextState = rememberSaveable(deviceIdentity, attachGeneration) {
        mutableStateOf("1024")
    }
    // Changing the profile clears the confirmation acknowledgement for the new profile.
    val createConfState = rememberSaveable(presetIdState.value) { mutableStateOf(false) }
    // A manually edited .dat path survives ISO changes; only an empty or still-derived
    // path is recomputed from the newly chosen image.
    val datPathState = rememberSaveable(deviceIdentity, attachGeneration) {
        mutableStateOf(persistenceDatPath(initialIso))
    }
    val datAutoState = rememberSaveable(deviceIdentity, attachGeneration) {
        mutableStateOf(true)
    }
    val stepState = rememberSaveable(deviceIdentity, attachGeneration) { mutableStateOf(1) }
    val isoDialogState = rememberSaveable(deviceIdentity, attachGeneration) {
        mutableStateOf(false)
    }
    val isoDraftState = rememberSaveable(deviceIdentity, attachGeneration) {
        mutableStateOf("")
    }
    val datDialogState = rememberSaveable(deviceIdentity, attachGeneration) {
        mutableStateOf(false)
    }
    val datDraftState = rememberSaveable(deviceIdentity, attachGeneration) {
        mutableStateOf("")
    }
    val wizard = remember(
        isoPathState, presetIdState, labelState, labelAutoState, sizeTextState,
        createConfState, datPathState, datAutoState, stepState, isoDialogState,
        isoDraftState, datDialogState, datDraftState,
    ) {
        VentoyPersistenceWizardState(
            isoPathState, presetIdState, labelState, labelAutoState, sizeTextState,
            createConfState, datPathState, datAutoState, stepState, isoDialogState,
            isoDraftState, datDialogState, datDraftState,
        )
    }

    // Candidates and file picks can arrive after the first composition (stick scan or
    // picker return). Fill the default once they exist, but never overwrite a path the
    // user already selected, and keep the manual .dat path rule from the ISO dialog.
    LaunchedEffect(deviceIdentity, attachGeneration, pickedImage, imageCandidates) {
        if (wizard.isoPath.isNotBlank()) return@LaunchedEffect
        val previousDerived = persistenceDatPath(wizard.isoPath)
        val candidatePath = pickedImage?.takeIf(::isPersistenceImage)
            ?: imageCandidates.firstOrNull()?.path
            ?: return@LaunchedEffect
        wizard.isoPath = candidatePath
        if (wizard.isoDraft.isBlank()) wizard.isoDraft = candidatePath
        if (wizard.datAuto || wizard.datPath.isBlank() || wizard.datPath == previousDerived) {
            wizard.datPath = persistenceDatPath(candidatePath)
            wizard.datAuto = true
        }
    }

    val digest = state.ventoyIsoSha256[wizard.isoPath]
    val hashing = state.ventoyIsoHashingPath == wizard.isoPath
    var verifyShaOpen by rememberSaveable(deviceIdentity, attachGeneration, wizard.isoPath) {
        mutableStateOf(false)
    }
    val expectedSha = rememberSaveable(deviceIdentity, attachGeneration, wizard.isoPath) {
        mutableStateOf("")
    }
    val isoCandidates = imageCandidates

    val stepTitle = stringResource(
        when (wizard.step) {
            1 -> R.string.redesign_ventoy_persistence_step_iso
            2 -> R.string.redesign_ventoy_persistence_step_config
            else -> R.string.redesign_ventoy_persistence_step_review
        },
    )
    val stepSubtitle = stringResource(
        R.string.redesign_ventoy_persistence_step,
        wizard.step,
        stepTitle,
    )

    SectionCard(
        title = stringResource(R.string.redesign_ventoy_persistence_title),
        subtitle = stepSubtitle,
    ) {
        when (wizard.step) {
            1 -> PersistenceIsoStep(
                wizard = wizard,
                state = state,
                onIntent = onIntent,
                isoCandidates = isoCandidates,
                digest = digest,
                hashing = hashing,
                onOpenVerify = { verifyShaOpen = true },
            )
            2 -> PersistenceConfigStep(
                wizard = wizard,
                actionsEnabled = state.actionsEnabled,
            )
            else -> PersistenceReviewStep(
                wizard = wizard,
                state = state,
                onIntent = onIntent,
            )
        }
    }
    if (wizard.isoDialog) {
        PersistenceIsoDialog(
            wizard = wizard,
            state = state,
            isoCandidates = isoCandidates,
        )
    }
    if (wizard.datDialog) {
        PersistenceDatDialog(
            draftState = datDraftState,
            onConfirm = { value ->
                wizard.datPath = value
                wizard.datAuto = false
                wizard.datDialog = false
            },
            onDismiss = { wizard.datDialog = false },
        )
    }
    if (verifyShaOpen && digest != null) {
        ShaVerifyDialog(
            fileName = wizard.isoPath.substringAfterLast('/').substringAfterLast(':'),
            actual = digest,
            expectedState = expectedSha,
            onDismiss = { verifyShaOpen = false },
        )
    }
}

@Composable
private fun PersistenceIsoStep(
    wizard: VentoyPersistenceWizardState,
    state: AppUiState,
    onIntent: (UiIntent) -> Unit,
    isoCandidates: List<RawSourceCandidate>,
    digest: String?,
    hashing: Boolean,
    onOpenVerify: () -> Unit,
) {
    val context = LocalContext.current
    val retryLabel = stringResource(R.string.settings_retry)
    val copyShaLabel = stringResource(R.string.settings_ventoy_polish2_sha256_copy)
    val isoPath = wizard.isoPath
    val isoValid = isoPath.isNotBlank() && isPersistenceImage(isoPath)
    val isoRefusal = when {
        isoPath.isBlank() -> R.string.ui_ventoy_persistence_iso_required
        !isPersistenceImage(isoPath) -> R.string.ui_ventoy_persistence_iso_not_image
        else -> null
    }
    val blockingReason = isoRefusal?.let { stringResource(it) }
        ?: if (!state.actionsEnabled) {
            UiMessage.Key(UiMessageKey.WaitForOperation).localized()
        } else {
            null
        }
    PersistencePathRow(
        label = stringResource(R.string.ventoy_persistence_iso),
        value = isoPath.ifBlank { stringResource(R.string.polish6_not_selected) },
        action = stringResource(R.string.action_choose),
        enabled = state.actionsEnabled,
        onClick = {
            wizard.isoDraft = isoPath
            wizard.isoDialog = true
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
                    onClick = onOpenVerify,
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
            onClick = { wizard.step = 2 },
            enabled = state.actionsEnabled && isoValid,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(stringResource(R.string.redesign_ventoy_persistence_next))
        }
        if (blockingReason != null &&
            (isoPath.isNotBlank() || isoCandidates.isNotEmpty())
        ) {
            Text(
                text = blockingReason,
                style = MaterialTheme.typography.labelSmall,
                color = if (state.actionsEnabled && isoPath.isNotBlank()) {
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

@Composable
private fun PersistenceConfigStep(
    wizard: VentoyPersistenceWizardState,
    actionsEnabled: Boolean,
) {
    val focusManager = LocalFocusManager.current
    val preset = PersistencePresetUi.entries.firstOrNull { it.id == wizard.presetId }
        ?: PersistencePresetUi.UBUNTU_CASPER
    val label = wizard.label
    val sizeText = wizard.sizeText
    val labelValid = persistenceLabelFits(label)
    val size = sizeText.toIntOrNull()
    val sizeValid = size != null && size in 1 until 4096
    val configRefusal = when {
        label.isBlank() -> R.string.ui_ventoy_persistence_label_required
        !labelValid -> R.string.ui_ventoy_persistence_label_too_long
        !sizeValid -> R.string.ui_ventoy_persistence_size_invalid
        preset.needsPersistenceConf && !wizard.createConf ->
            R.string.ui_ventoy_persistence_conf_required
        else -> null
    }
    val blockingReason = configRefusal?.let { stringResource(it) }
        ?: if (!actionsEnabled) {
            UiMessage.Key(UiMessageKey.WaitForOperation).localized()
        } else {
            null
        }
    val presetOptions = rememberPersistencePresetOptions()
    CompactChoice(
        options = presetOptions,
        selected = preset,
        onSelect = { option ->
            val previousDefault = preset.defaultLabel
            val auto = wizard.labelAuto || wizard.label.isBlank() ||
                wizard.label == previousDefault
            wizard.labelAuto = auto
            wizard.presetId = option.id
            if (auto) wizard.label = option.defaultLabel
        },
        enabled = actionsEnabled,
        label = stringResource(R.string.redesign_ventoy_persistence_profile),
    )
    OutlinedTextField(
        value = label,
        onValueChange = {
            wizard.label = it
            wizard.labelAuto = false
        },
        label = { Text(stringResource(R.string.ventoy_persistence_label)) },
        singleLine = true,
        enabled = actionsEnabled,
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
        onValueChange = { value -> wizard.sizeText = value.filter(Char::isDigit) },
        label = { Text(stringResource(R.string.ventoy_persistence_size)) },
        singleLine = true,
        enabled = actionsEnabled,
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
                    value = wizard.createConf,
                    enabled = actionsEnabled,
                    role = Role.Checkbox,
                    onValueChange = { wizard.createConf = it },
                ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Checkbox(
                checked = wizard.createConf,
                onCheckedChange = null,
                enabled = actionsEnabled,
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
            onClick = { wizard.step = 1 },
            modifier = Modifier.heightIn(min = 48.dp),
        ) {
            Text(stringResource(R.string.settings_back))
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Button(
                onClick = { wizard.step = 3 },
                enabled = actionsEnabled && configRefusal == null,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(R.string.redesign_ventoy_persistence_next))
            }
            blockingReason?.let { reason ->
                Text(
                    text = reason,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (actionsEnabled) {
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

@Composable
private fun PersistenceReviewStep(
    wizard: VentoyPersistenceWizardState,
    state: AppUiState,
    onIntent: (UiIntent) -> Unit,
) {
    val isoPath = wizard.isoPath
    val preset = PersistencePresetUi.entries.firstOrNull { it.id == wizard.presetId }
        ?: PersistencePresetUi.UBUNTU_CASPER
    val label = wizard.label
    val sizeText = wizard.sizeText
    val datPath = wizard.datPath
    val size = sizeText.toIntOrNull()
    val labelValid = persistenceLabelFits(label)
    val datAbsolute = datPath.startsWith("/") && ".." !in datPath
    val sizeValid = size != null && size in 1 until 4096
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
        preset.needsPersistenceConf && !wizard.createConf ->
            R.string.ui_ventoy_persistence_conf_required
        else -> null
    }
    val canCreate = state.actionsEnabled && refusal == null && !spaceInsufficient
    val blockingReason = (refusal?.let { stringResource(it) } ?: spaceRefusalText)
        ?: if (!state.actionsEnabled) {
            UiMessage.Key(UiMessageKey.WaitForOperation).localized()
        } else {
            null
        }
    val notSelected = stringResource(R.string.polish6_not_selected)
    PersistenceSummaryRow(
        label = stringResource(R.string.ventoy_persistence_iso),
        value = isoPath.ifBlank { notSelected },
    )
    PersistenceSummaryRow(
        label = stringResource(R.string.redesign_ventoy_persistence_profile),
        value = persistencePresetLabel(preset),
    )
    PersistenceSummaryRow(
        label = stringResource(R.string.ventoy_persistence_label),
        value = label.ifBlank { notSelected },
    )
    PersistenceSummaryRow(
        label = stringResource(R.string.ventoy_persistence_size),
        value = size?.let {
            stringResource(R.string.redesign_ventoy_persistence_size_value, it)
        } ?: notSelected,
    )
    PersistencePathRow(
        label = stringResource(R.string.ventoy_persistence_dat),
        value = datPath.ifBlank { notSelected },
        action = stringResource(R.string.action_change),
        enabled = state.actionsEnabled,
        onClick = {
            wizard.datDraft = datPath
            wizard.datDialog = true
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
            onClick = { wizard.step = 2 },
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
                                createPersistenceConf = wizard.createConf,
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

@Composable
private fun PersistenceIsoDialog(
    wizard: VentoyPersistenceWizardState,
    state: AppUiState,
    isoCandidates: List<RawSourceCandidate>,
) {
    val isoDraft = wizard.isoDraft
    AppAlertDialog(
        onDismissRequest = { wizard.isoDialog = false },
        title = { AppDialogTitle(stringResource(R.string.ventoy_persistence_iso)) },
        text = {
            if (state.windowsIsoCandidates == null) {
                AppDialogScrollBody {
                    Text(
                        text = stringResource(R.string.ventoy_persistence_iso_loading),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            } else if (isoCandidates.isEmpty()) {
                AppDialogScrollBody {
                    Text(
                        text = stringResource(R.string.ventoy_persistence_iso_empty),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = AppDialogBodyMaxHeight),
                ) {
                    items(isoCandidates, key = { it.path }) { candidate ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .selectable(
                                    selected = candidate.path == isoDraft,
                                    role = Role.RadioButton,
                                    onClick = { wizard.isoDraft = candidate.path },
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
            AppDialogActionButton(
                text = stringResource(R.string.action_confirm),
                onClick = {
                    // Draft selection: Cancel must leave the current ISO untouched.
                    // Keep a manually entered .dat path; refresh only an empty or
                    // still-derived one.
                    val selected = wizard.isoDraft
                    val previousDerived = persistenceDatPath(wizard.isoPath)
                    wizard.isoPath = selected
                    if (wizard.datAuto || wizard.datPath.isBlank() ||
                        wizard.datPath == previousDerived
                    ) {
                        wizard.datPath = persistenceDatPath(selected)
                        wizard.datAuto = true
                    }
                    wizard.isoDialog = false
                },
                enabled = isoDraft.isNotBlank(),
            )
        },
        dismissButton = {
            AppDialogActionButton(
                text = stringResource(R.string.action_cancel),
                onClick = { wizard.isoDialog = false },
            )
        },
    )
}

@Composable
private fun PersistenceDatDialog(
    draftState: MutableState<String>,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val focusManager = LocalFocusManager.current
    val draft = draftState.value
    val trimmed = remember(draft) { draft.trim() }
    val hasError = trimmed.isNotEmpty() &&
        (!trimmed.startsWith("/") || ".." in trimmed)
    val valid = trimmed.isNotBlank() && trimmed.startsWith("/") && ".." !in trimmed
    AppAlertDialog(
        onDismissRequest = onDismiss,
        title = { AppDialogTitle(stringResource(R.string.ventoy_persistence_dat)) },
        text = {
            AppDialogScrollBody(maxHeight = 240.dp) {
                OutlinedTextField(
                    value = draft,
                    onValueChange = { draftState.value = it },
                    label = { Text(stringResource(R.string.ventoy_persistence_dat)) },
                    singleLine = true,
                    isError = hasError,
                    supportingText = if (hasError) {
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
            AppDialogActionButton(
                text = stringResource(R.string.action_confirm),
                onClick = { onConfirm(draftState.value.trim()) },
                enabled = valid,
            )
        },
        dismissButton = {
            AppDialogActionButton(
                text = stringResource(R.string.action_cancel),
                onClick = onDismiss,
            )
        },
    )
}

/** Compares the measured ISO digest with pasted hex or a `.sha256` file's contents. */
@Composable
private fun ShaVerifyDialog(
    fileName: String,
    actual: String,
    expectedState: MutableState<String>,
    onDismiss: () -> Unit,
) {
    val focusManager = LocalFocusManager.current
    val expected = expectedState.value
    val result = remember(expected, actual, fileName) {
        Sha256Matcher.compare(expected, actual, fileName)
    }
    AppAlertDialog(
        onDismissRequest = onDismiss,
        title = { AppDialogTitle(stringResource(R.string.ventoy_sha_verify_title)) },
        text = {
            AppDialogScrollBody(maxHeight = 360.dp, spacing = 10.dp) {
                Text(
                    text = stringResource(R.string.ventoy_sha_verify_body),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = expected,
                    onValueChange = { expectedState.value = it },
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
                    keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus() }),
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
                        val expectedLabel = stringResource(R.string.ventoy_sha_verify_expected_value)
                        val actualLabel = stringResource(R.string.ventoy_sha_verify_actual_value)
                        val expectedText = remember(expectedLabel, result.expected) {
                            "$expectedLabel\n${result.expected}"
                        }
                        val actualText = remember(actualLabel, result.actual) {
                            "$actualLabel\n${result.actual}"
                        }
                        Text(
                            text = expectedText,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = FontFamily.Monospace,
                            ),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = actualText,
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
            AppDialogActionButton(
                text = stringResource(R.string.action_close),
                onClick = onDismiss,
            )
        },
        dismissButton = if (expected.isNotEmpty()) {
            {
                AppDialogActionButton(
                    text = stringResource(R.string.ventoy_sha_verify_clear),
                    onClick = { expectedState.value = "" },
                )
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
