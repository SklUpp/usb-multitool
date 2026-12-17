package usb.ui


import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AlertDialogDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteScaffold
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteType
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.res.Configuration
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CollectionInfo
import androidx.compose.ui.semantics.CollectionItemInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.collectionInfo
import androidx.compose.ui.semantics.collectionItemInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.ui.NavDisplay
import androidx.activity.compose.BackHandler
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import usb.fs.FilesystemSpace
import usb.fs.FilesystemUsage
import usb.multitool.R
import java.util.Locale

/**
 * Four-tab shell over [AppUiState]. Talks only through [onIntent]; never opens USB.
 *
 * Layout contract:
 * - safe drawing insets bound the whole shell (targetSdk 36 draws edge to edge), so neither
 *   the header, the tabs, the active bar nor the log layer touches the system bars;
 * - top: one compact device header (also on Settings) whose title/subtitle surface is
 *   separate from the journal, status, language, theme and overflow controls (no
 *   max-height clipping). The subtitle keeps only capacity and table scheme; the serial
 *   lives in the overflow menu as a copyable item. There is no permanent idle status
 *   card. Transient status messages and operation outcomes appear as bottom snackbars
 *   with a journal action; long failures stay longer;
 * - bottom: the navigation bar. While an operation is running or queued a compact
 *   active-operation bar sits above the navigation bar (and as a bottom overlay over
 *   secondary routes) with operation label, state/progress facts and a thin progress
 *   track; tapping its body opens the status dialog and its Cancel button goes through
 *   the existing confirmation. It has no live region, so TalkBack is not spammed by
 *   progress ticks;
 * - middle: the active tab (weight 1, own scroll), always composed; a horizontal swipe
 *   selects the adjacent tab through the reducer and the content slides in the tab
 *   direction (RTL included). A child that consumes the drag keeps it; once the shell
 *   qualifies its own gesture it consumes the drag so a clickable row is not tapped, and
 *   a gesture starting in a system back edge is ignored. The full log screen is an opaque
 *   layer that covers the tab content; the header stays so the journal can close from
 *   it. While the journal is open the header log/more controls are omitted so focus
 *   stays inside the journal; the system bottom inset is guarded while it shows; the
 *   covered tab is marked invisible to accessibility but keeps its state;
 * While a Files pick session owns the screen the header, active bar, navigation bar and
 * log layer hide; the tab swipe stays off. The existing picker branch is still the tab
 * content with its own continue/back controls, and Back routes to the reducer cancel,
 * which refuses while a copy runs or a confirmation is open.
 * - Status details live in a centred dialog opened from the active bar or the header
 *   overflow menu whenever an operation or status message exists: title Status,
 *   operation name, compact status (≤2 lines), temporary operation journal in the shared
 *   journal format (no device-summary padding), two-step cancel when running; closing
 *   never cancels.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppShell(
    state: AppUiState,
    onIntent: (UiIntent) -> Unit,
    modifier: Modifier = Modifier,
    onPickImage: () -> Unit = {},
    /** Opens the system file picker for a phone-to-stick import of [WindowsImportKind]. */
    onPickWindowsFile: (WindowsImportKind, String?) -> Unit = { _, _ -> },
    /** Opens the phone picker for the pinned Files pick session (directory, session id). */
    onPickWindowsImage: (String, String) -> Unit = { _, _ -> },
    /** Opens OpenDocument for a read-only phone-side Ventoy settings import. */
    onPickVentoySettingsFile: () -> Unit = {},
    onRequestDownload: (FilesDownloadBinding) -> Unit = {},
    onRequestBatchDownload: (FilesBatchSelection) -> Unit = {},
    /** Opens OpenMultipleDocuments into the pinned current Files directory. */
    onRequestBatchUpload: () -> Unit = {},
    onRequestBatchUploadFolder: () -> Unit = {},
    onPickBackupFolder: () -> Unit = {},
    onPickRescueFile: () -> Unit = {},
    onPickRescueMap: () -> Unit = {},
    onPickRescueFolder: () -> Unit = {},
    onPickGptFile: () -> Unit = {},
    onStartRescueBackup: () -> Unit = {},
    onCreateGptCopy: () -> Unit = {},
    /** Live SAF grant predicate for Diagnostics create gates; Activity owns the check. */
    backupFolderGrantValid: () -> Boolean,
    /** Writes the redacted on-device trace to a user-chosen document (SAF). */
    onExportTrace: () -> Unit = {},
    /**
     * Optional high-frequency operation ticker. When supplied, the shell renders status
     * from this flow instead of [AppUiState.operation], so a 120 ms progress tick does not
     * have to rebuild the root state. Null keeps the plain state-driven behaviour.
     */
    progressFlow: StateFlow<OperationProgress?>? = null,
    /**
     * Full shell journal (rows tagged with the operation that produced them). The log
     * screen collects this flow directly so a periodic append recomposes only the
     * journal, not the shell or the active tab.
     */
    journalFlow: StateFlow<List<JournalEntry>>? = null,
    /** Android USB permission request; the Activity owns the real claim. */
    onRequestUsbPermission: () -> Unit = {},
    /** SAF CreateDocument for the SMART report; Activity owns the launcher. */
    onExportDiagnostics: (DiagnosticsExportFormat) -> Unit = {},
) {
    val baseContext = LocalContext.current
    // One PackageManager read per composition scope, not one per Settings recomposition.
    val installedVersion = remember { installedVersionName(baseContext) }
    val localizedContext = remember(baseContext, state.language) {
        createLocalizedContext(baseContext, state.language)
    }
    CompositionLocalProvider(
        LocalContext provides localizedContext,
        LocalResources provides localizedContext.resources,
        LocalAppNumberLocale provides state.numberLocale,
    ) {
    UsbMultitoolTheme(themeMode = state.themeMode) {
        // Navigation 3 back stack and return memory: one saveable owner holds the route
        // stack, the last real work tab and the tab/token that started a running operation.
        // MainTabs is the root; Settings, Logs, SMART, Ventoy plugins and the MOK guide are
        // real entries with predictive back. An unknown id restores the work shell.
        val navigation = rememberSaveable(saver = ShellNavigationMemorySaver) {
            ShellNavigationMemory()
        }
        var ventoySectionName by rememberSaveable { mutableStateOf(VentoySection.Install.name) }
        val ventoySection = remember(ventoySectionName) {
            VentoySection.entries.firstOrNull { it.name == ventoySectionName }
                ?: VentoySection.Install
        }
        val currentRoute = navigation.currentRoute
        val journalOpen = currentRoute == AppRoute.Logs
        val settingsOpen = currentRoute == AppRoute.Settings
        // Single source of truth: the Navigation 3 stack owns the Settings route while
        // AppUiState.tab owns the work tab. The visible tab is derived, never repaired.
        val activeTab = if (settingsOpen) ShellTab.Settings else state.tab
        // Only the shell root owns tab Back; every overlay route pops itself. Pick mode
        // also lives at the root, so its handler below is unaffected.
        val shellRouteActive = currentRoute == AppRoute.MainTabs
        val pickOpen = state.filesPickMode != null
        // Shell status details only exist while an operation or status message is present;
        // drop a stale open dialog when both disappear.
        var statusDialogOpen by rememberSaveable { mutableStateOf(false) }
        var runningExitDialog by rememberSaveable { mutableStateOf(false) }
        val hasStatusDetails = state.operation != null || state.statusMessage != null
        LaunchedEffect(hasStatusDetails) {
            if (!hasStatusDetails) statusDialogOpen = false
        }
        val operationLocked = state.deviceBusy
        val operationToken = state.operation?.token?.toString()
        var restoreLogFocus by remember { mutableStateOf(false) }
        // The only writer of the Settings route: header gear, detached scaffolds, and
        // any suite selection of Settings all come through this one push.
        val openSettings = remember(navigation) {
            { navigation.push(AppRoute.Settings) }
        }
        val onSelectTab = remember(onIntent, navigation, openSettings) {
            { tab: ShellTab ->
                if (tab == ShellTab.Settings) {
                    openSettings()
                } else {
                    // Selecting a work tab always returns to the shell root first; the
                    // reducer is the only writer of AppUiState.tab.
                    navigation.popToRoot()
                    onIntent(UiIntent.SelectTab(tab))
                }
            }
        }
        val openLog = remember(navigation) {
            {
                restoreLogFocus = true
                navigation.push(AppRoute.Logs)
            }
        }
        // The work tab stayed selected underneath the route, so Back only pops it.
        val popRoute = remember(navigation) {
            { navigation.pop() }
        }
        // One snackbar host owns all transient shell feedback. Sequence/token markers are
        // saveable so a rotation or process restore does not repeat a shown message.
        val snackbarHostState = remember { SnackbarHostState() }
        var lastStatusSnackbarSequence by rememberSaveable { mutableStateOf(Long.MIN_VALUE) }
        var lastTerminalSnackbarToken by rememberSaveable { mutableStateOf(0L) }
        val journalSnackbarAction = stringResource(R.string.log_screen_title)
        val standaloneStatus = newerStandaloneStatusMessage(state)
        val standaloneStatusText = standaloneStatus?.localized()
        val standaloneStatusIsError = standaloneStatus?.isErrorStatus() == true
        val terminalOperationToken = state.operation
            ?.takeIf { it.state.isTerminal() }
            ?.token
            ?.value
        val terminalSnackbar = rememberOperationOutcomeSnackbar(
            operation = state.operation,
            diskSectorSize = state.diskSectorSize,
            numberLocale = state.numberLocale,
        )
        LaunchedEffect(state.statusSequence) {
            val message = standaloneStatusText ?: return@LaunchedEffect
            val sequence = state.statusSequence
            if (sequence == lastStatusSnackbarSequence) return@LaunchedEffect
            lastStatusSnackbarSequence = sequence
            snackbarHostState.currentSnackbarData?.dismiss()
            val result = snackbarHostState.showSnackbar(
                message = message,
                actionLabel = journalSnackbarAction,
                withDismissAction = false,
                duration = if (standaloneStatusIsError) {
                    SnackbarDuration.Long
                } else {
                    SnackbarDuration.Short
                },
            )
            if (result == SnackbarResult.ActionPerformed &&
                navigation.currentRoute != AppRoute.Logs
            ) {
                openLog()
            }
        }
        LaunchedEffect(terminalOperationToken) {
            val outcome = terminalSnackbar ?: return@LaunchedEffect
            val token = terminalOperationToken ?: return@LaunchedEffect
            if (token == lastTerminalSnackbarToken) return@LaunchedEffect
            lastTerminalSnackbarToken = token
            snackbarHostState.currentSnackbarData?.dismiss()
            val result = snackbarHostState.showSnackbar(
                message = outcome.message,
                actionLabel = journalSnackbarAction,
                withDismissAction = false,
                duration = if (outcome.isError) {
                    SnackbarDuration.Long
                } else {
                    SnackbarDuration.Short
                },
            )
            if (result == SnackbarResult.ActionPerformed &&
                navigation.currentRoute != AppRoute.Logs
            ) {
                openLog()
            }
        }
        val requestEject = remember(onIntent) { { onIntent(UiIntent.RequestEject) } }
        val requestEjectRescan = remember(onIntent) { { onIntent(UiIntent.RequestEjectRescan) } }
        val readOnlyReturn = navigation.readOnlyReturn
        val shellTabsModel = remember(activeTab, operationLocked, readOnlyReturn) {
            ShellTabsModel(
                PrimaryShellTabs.map { tab ->
                    ShellTabEntry(
                        tab = tab,
                        enabled = !shellTabSwitchBlocked(
                            tab = tab,
                            selected = activeTab,
                            operationLocked = operationLocked,
                            readOnlyReturn = readOnlyReturn,
                        ),
                    )
                },
            )
        }
        LaunchedEffect(state.tab) {
            navigation.rememberVisibleTab(state.tab)
        }
        LaunchedEffect(operationLocked, operationToken) {
            navigation.trackOperation(operationLocked, operationToken, state.tab)
        }
        val compactHeight = LocalConfiguration.current.screenHeightDp < 480
        // Modal pick task owns Back: cancel routes through the reducer, and Back stays
        // inert while a copy runs or a confirmation is open (the reducer keeps the
        // picker and reports why). Journal/Settings handlers are disabled while pickOpen.
        BackHandler(enabled = shellRouteActive && pickOpen) {
            onIntent(UiIntent.CancelFilesPick)
        }
        BackHandler(
            enabled = shellRouteActive && !pickOpen && activeTab == ShellTab.Files &&
                state.filesScreen.currentPath != "/" && !operationLocked,
        ) {
            onIntent(UiIntent.NavigateUp)
        }
        BackHandler(
            enabled = shellRouteActive && !pickOpen && activeTab == ShellTab.Diagnostics,
        ) {
            if (!(operationLocked && navigation.operationOriginTab == ShellTab.Diagnostics)) {
                onIntent(UiIntent.SelectTab(navigation.lastWorkTab))
            }
        }
        // Back on a work tab while the device lane is locked would finish MainActivity and
        // let onCleared() kill the transfer. Offer an explicit cancel instead. Files at a
        // subfolder is included because its NavigateUp handler is disabled while locked;
        // Diagnostics only when it has no safe tab to return to (its own origin).
        BackHandler(
            enabled = shellRouteActive && !pickOpen && operationLocked && (
                activeTab == ShellTab.Files || activeTab == ShellTab.Partitions ||
                    activeTab == ShellTab.Ventoy ||
                    (activeTab == ShellTab.Diagnostics &&
                        navigation.operationOriginTab == ShellTab.Diagnostics)
                ),
        ) {
            runningExitDialog = true
        }
        LaunchedEffect(operationLocked) {
            if (!operationLocked) runningExitDialog = false
        }
        val logButtonFocus = remember { FocusRequester() }
        val logScreenFocus = remember { FocusRequester() }
        val focusManager = LocalFocusManager.current
        val haptic = LocalHapticFeedback.current
        var terminalHapticToken by rememberSaveable { mutableStateOf<Long?>(null) }
        var previousPresence by remember { mutableStateOf(state.presence) }
        LaunchedEffect(state.presence) {
            val previous = previousPresence
            val becameAvailable = usbContentAvailable(state.presence) &&
                !usbContentAvailable(previous)
            val becameUnavailable = !usbContentAvailable(state.presence) &&
                usbContentAvailable(previous)
            if (becameAvailable || becameUnavailable) {
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            }
            previousPresence = state.presence
        }
        LaunchedEffect(state.operation?.token, state.operation?.state) {
            val operation = state.operation ?: return@LaunchedEffect
            val token = operation.token.value
            val terminal = when (operation.state) {
                OperationState.Completed,
                OperationState.Failed,
                OperationState.Partial,
                OperationState.Cancelled,
                -> true
                OperationState.Queued,
                OperationState.Running,
                -> false
            }
            // Exactly one haptic per terminal result; Queued/Running never buzz, and the
            // token guard keeps ticks within the same state from repeating it.
            if (terminal && token != terminalHapticToken) {
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                terminalHapticToken = token
            }
        }
        LaunchedEffect(journalOpen, pickOpen) {
            if (journalOpen && !pickOpen) {
                // Clear focus before fencing the covered group, then focus the journal layer.
                focusManager.clearFocus(force = true)
                logScreenFocus.requestFocusIfAttached("log screen")
            } else if (restoreLogFocus && !pickOpen) {
                restoreLogFocus = false
                logButtonFocus.requestFocusIfAttached("log open button")
            } else if (pickOpen) {
                // Journal is hidden beneath the modal picker: drop any focus stuck
                // on the detached layer so keyboard traversal starts in the picker.
                focusManager.clearFocus(force = true)
            }
        }
        LaunchedEffect(pickOpen) {
            if (pickOpen) focusManager.clearFocus(force = true)
        }
        val expandedWidth = LocalConfiguration.current.screenWidthDp >= 600
        val suiteVisible = !pickOpen && currentRoute == AppRoute.MainTabs
        // The adaptive suite owns BottomBar/Rail selection; compact-height phones and
        // medium/expanded windows use the rail, everything else the bottom bar.
        val suiteType =
            if (compactHeight || expandedWidth) {
                NavigationSuiteType.NavigationRail
            } else {
                NavigationSuiteType.NavigationBar
            }
        val shellBody: @Composable () -> Unit = {
            val mainRoute = currentRoute == AppRoute.MainTabs
            val bottomSnackbarInset = suiteVisible &&
                suiteType != NavigationSuiteType.NavigationBar &&
                !(state.operation?.state == OperationState.Running ||
                    state.operation?.state == OperationState.Queued)
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .windowInsetsPadding(
                        WindowInsets.safeDrawing.only(
                            WindowInsetsSides.Horizontal + WindowInsetsSides.Top,
                        ),
                    )
                    .then(
                        if (suiteVisible) {
                            Modifier
                        } else {
                            // No suite bar means the system navigation inset belongs here.
                            Modifier.windowInsetsPadding(
                                WindowInsets.navigationBars.only(WindowInsetsSides.Bottom),
                            )
                        },
                    ),
            ) {
                // Settings owns a single TopAppBar and hides header; the picker owns the
                // whole screen.
                if (!pickOpen && !settingsOpen) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        ShellHeader(
                            device = state.device,
                            presence = state.presence,
                            partitionScheme = state.partitionScheme,
                            operationLocked = operationLocked,
                            ejectInFlight = state.ejectInFlight,
                            ejected = state.ejected,
                            journalOpen = journalOpen,
                            hasStatusDetails = hasStatusDetails,
                            logButtonFocus = logButtonFocus,
                            onOpenSettings = openSettings,
                            onOpenLog = openLog,
                            onOpenStatus = { statusDialogOpen = true },
                            onRequestEject = requestEject,
                            onRequestEjectRescan = requestEjectRescan,
                        )
                    }
                }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 12.dp)
                            .padding(top = 8.dp)
                            .focusProperties {
                                if (journalOpen) {
                                    onEnter = { cancelFocusChange() }
                                }
                            }
                            .focusGroup()
                            .then(
                                if (journalOpen) {
                                    Modifier.semantics(mergeDescendants = true) {
                                        hideFromAccessibility()
                                    }
                                } else {
                                    Modifier
                                },
                            ),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        ShellTabs(
                            state = state,
                            onIntent = onIntent,
                            onPickImage = onPickImage,
                            onPickWindowsFile = onPickWindowsFile,
                            onPickWindowsImage = onPickWindowsImage,
                            onPickVentoySettingsFile = onPickVentoySettingsFile,
                            onRequestDownload = onRequestDownload,
                            onRequestBatchDownload = onRequestBatchDownload,
                            onRequestBatchUpload = onRequestBatchUpload,
                            onRequestBatchUploadFolder = onRequestBatchUploadFolder,
                            onPickBackupFolder = onPickBackupFolder,
                            onPickRescueFile = onPickRescueFile,
                            onPickRescueMap = onPickRescueMap,
                            onPickRescueFolder = onPickRescueFolder,
                            onPickGptFile = onPickGptFile,
                            onStartRescueBackup = onStartRescueBackup,
                            onCreateGptCopy = onCreateGptCopy,
                            backupFolderGrantValid = backupFolderGrantValid,
                            onOpenSettings = openSettings,
                            onRequestUsbPermission = onRequestUsbPermission,
                            onOpenSmartDetails = {
                                navigation.push(AppRoute.SmartDetails)
                            },
                            onOpenVentoyPlugins = {
                                navigation.push(AppRoute.VentoyPlugins)
                            },
                            onOpenVentoyMokGuide = {
                                navigation.push(AppRoute.VentoyMokGuide)
                            },
                            ventoySection = ventoySection,
                            onVentoySectionChange = { ventoySectionName = it.name },
                            onExportDiagnostics = onExportDiagnostics,
                            versionName = installedVersion,
                            journalOpen = journalOpen,
                            progressFlow = progressFlow,
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth(),
                        )
                    }
                    // Main-route snackbars sit above the active bar (the Box ends where
                    // the bar starts) and above the navigation suite content bounds.
                    if (mainRoute) {
                        AppSnackbarHost(
                            hostState = snackbarHostState,
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .fillMaxWidth()
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                                .then(
                                    if (bottomSnackbarInset) {
                                        Modifier.windowInsetsPadding(
                                            WindowInsets.navigationBars.only(
                                                WindowInsetsSides.Bottom,
                                            ),
                                        )
                                    } else {
                                        Modifier
                                    },
                                ),
                        )
                    }
                }
                if (suiteVisible) {
                    LiveActiveOperationBar(
                        fallbackOperation = state.operation,
                        progressFlow = progressFlow,
                        diskSectorSize = state.diskSectorSize,
                        numberLocale = state.numberLocale,
                        onOpenDetails = { statusDialogOpen = true },
                        onRequestCancel = { runningExitDialog = true },
                        modifier = Modifier
                            .fillMaxWidth()
                            .then(
                                if (suiteType != NavigationSuiteType.NavigationBar) {
                                    Modifier.windowInsetsPadding(
                                        WindowInsets.navigationBars.only(
                                            WindowInsetsSides.Bottom,
                                        ),
                                    )
                                } else {
                                    Modifier
                                },
                            ),
                    )
                }
            }
        }
        Scaffold(
            modifier = modifier.fillMaxSize(),
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            containerColor = MaterialTheme.colorScheme.background,
        ) { contentPadding ->
        Box(modifier = Modifier.fillMaxSize().padding(contentPadding)) {
            val covered = currentRoute.overlaysShell() || pickOpen
            val shellModifier =
                if (covered) {
                    Modifier
                        .fillMaxSize()
                        .semantics(mergeDescendants = true) { hideFromAccessibility() }
                } else {
                    Modifier.fillMaxSize()
                }
            if (suiteVisible) {
                NavigationSuiteScaffold(
                    layoutType = suiteType,
                    navigationSuiteItems = {
                        shellTabsModel.entries.forEach { entry ->
                            item(
                                selected = activeTab == entry.tab,
                                onClick = { onSelectTab(entry.tab) },
                                enabled = entry.enabled,
                                icon = { TabIcon(entry.tab) },
                                label = {
                                    Text(
                                        text = entry.tab.title(),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                },
                                alwaysShowLabel = true,
                            )
                        }
                    },
                ) {
                    Box(modifier = shellModifier) { shellBody() }
                }
            } else {
                Box(modifier = shellModifier) { shellBody() }
            }
            // One Navigation 3 layer for every secondary destination. MainTabs renders
            // nothing, so the tab shell underneath stays composed and stateful.
            // Route editors own text fields; the shell Scaffold consumes window insets,
            // so the keyboard would otherwise cover them.
            val overlayActiveOperation = currentRoute.overlaysShell() &&
                state.operation?.let {
                    it.state == OperationState.Running || it.state == OperationState.Queued
                } == true
            NavDisplay(
                backStack = navigation.routes,
                onBack = popRoute,
                modifier = Modifier
                    .imePadding()
                    .then(
                        if (overlayActiveOperation) {
                            // Reserve the active-bar height so route content can scroll
                            // clear of it instead of being covered at the bottom edge.
                            Modifier.padding(bottom = 72.dp)
                        } else {
                            Modifier
                        },
                    ),
                entryProvider = entryProvider {
                    entry<AppRoute.MainTabs> { }
                    entry<AppRoute.Settings> {
                        Surface(
                            color = MaterialTheme.colorScheme.background,
                            modifier = Modifier
                                .fillMaxSize()
                                .windowInsetsPadding(WindowInsets.safeDrawing)
                                .pointerInput(Unit) { detectTapGestures { } },
                        ) {
                            Column(Modifier.fillMaxSize()) {
                                SettingsScreen(
                                    state = state,
                                    versionName = installedVersion,
                                    onIntent = onIntent,
                                    onBack = popRoute,
                                    themeMode = state.themeMode,
                                    onSelectThemeMode = { onIntent(UiIntent.SetThemeMode(it)) },
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    }
                    entry<AppRoute.Logs> {
                        // Collect only here: a journal append recomposes the log route,
                        // not the whole shell or the active tab underneath.
                        val lines = journalFlow?.collectAsState()?.value?.map { it.line } ?: emptyList()
                        Surface(
                            color = MaterialTheme.colorScheme.background,
                            modifier = Modifier
                                .fillMaxSize()
                                .windowInsetsPadding(WindowInsets.safeDrawing)
                                .pointerInput(Unit) { detectTapGestures { } },
                        ) {
                            LogScreen(
                                lines = lines,
                                focusRequester = logScreenFocus,
                                onBack = popRoute,
                                onIntent = onIntent,
                                onExportTrace = onExportTrace,
                            )
                        }
                    }
                    entry<AppRoute.SmartDetails> {
                        SmartDetailsRoute(
                            state = state,
                            onIntent = onIntent,
                            onBack = popRoute,
                            onExport = onExportDiagnostics,
                            modifier = Modifier.windowInsetsPadding(WindowInsets.safeDrawing),
                        )
                    }
                    entry<AppRoute.VentoyPlugins> {
                        VentoyPluginsRoute(
                            state = state,
                            onIntent = onIntent,
                            onBack = popRoute,
                            modifier = Modifier.windowInsetsPadding(WindowInsets.safeDrawing),
                        )
                    }
                    entry<AppRoute.VentoyMokGuide> {
                        VentoyMokGuideRoute(
                            onBack = popRoute,
                            modifier = Modifier.windowInsetsPadding(WindowInsets.safeDrawing),
                        )
                    }
                },
            )
            // A running operation and transient feedback stay visible and cancelable on
            // Settings/Logs/SMART/Plugins too; those routes cover the shell bar. Safe-area
            // padding keeps both above the system navigation bar.
            if (currentRoute.overlaysShell()) {
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .windowInsetsPadding(
                            WindowInsets.safeDrawing.only(
                                WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal,
                            ),
                        ),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    AppSnackbarHost(
                        hostState = snackbarHostState,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                    LiveActiveOperationBar(
                        fallbackOperation = state.operation,
                        progressFlow = progressFlow,
                        diskSectorSize = state.diskSectorSize,
                        numberLocale = state.numberLocale,
                        onOpenDetails = { statusDialogOpen = true },
                        onRequestCancel = { runningExitDialog = true },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }


        if (statusDialogOpen) {
            StatusDialog(
                state = state,
                fallbackOperation = state.operation,
                progressFlow = progressFlow,
                onIntent = onIntent,
                onDismiss = { statusDialogOpen = false },
                onOpenJournal = {
                    statusDialogOpen = false
                    if (navigation.currentRoute != AppRoute.Logs) openLog()
                },
            )
        }

        if (runningExitDialog) {
            RunningExitAlertDialog(
                fallbackOperation = state.operation,
                progressFlow = progressFlow,
                onCancelOperation = { token -> onIntent(UiIntent.CancelOperation(token)) },
                onDismiss = { runningExitDialog = false },
            )
        }

        DecisionHost(state = state, onIntent = onIntent)
    }
    }
}

}

/** One host for every modal decision, independent of the active tab. */
@Composable
private fun DecisionHost(state: AppUiState, onIntent: (UiIntent) -> Unit) {
    val decision = state.pendingDecision ?: return
    val generation = state.decisionGeneration
    when (decision) {
        is PendingDecision.Destructive ->
            DestructiveDecisionDialog(decision, generation, onIntent)
        is PendingDecision.EfiWrite ->
            EfiWriteDecisionDialog(decision.binding, state, generation, onIntent)
        is PendingDecision.WindowsUnlink -> {
            AppAlertDialog(
                onDismissRequest = { onIntent(UiIntent.DismissDecision) },
                title = { AppDialogTitle(stringResource(R.string.unattend_unlink)) },
                text = {
                    AppDialogScrollBody {
                        Text(
                            text = stringResource(R.string.unattend_unlink_confirm),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                },
                confirmButton = {
                    AppDialogActionButton(
                        text = stringResource(R.string.action_confirm),
                        onClick = { onIntent(UiIntent.ConfirmDecision(generation)) },
                        destructive = true,
                    )
                },
                dismissButton = {
                    AppDialogActionButton(
                        text = stringResource(R.string.action_cancel),
                        onClick = { onIntent(UiIntent.DismissDecision) },
                    )
                },
            )
        }
        is PendingDecision.IsoOverwrite ->
            ImportOverwriteDialog(
                proposal = decision.proposal,
                actionsEnabled = state.actionsReady,
                onReplace = { onIntent(UiIntent.ConfirmDecision(generation)) },
                onCancel = { onIntent(UiIntent.DismissDecision) },
            )
        is PendingDecision.VentoyApply ->
            VentoyApplyDecisionDialog(
                plan = decision.plan,
                actionsEnabled = state.actionsReady,
                onConfirm = { onIntent(UiIntent.ConfirmDecision(generation)) },
                onCancel = { onIntent(UiIntent.DismissDecision) },
            )
        is PendingDecision.DiskLayout ->
            LayoutConfirmDialog(
                confirmation = decision.confirmation,
                xmlName = decision.generation.xmlName,
                actionsEnabled = state.actionsReady,
                onConfirm = { _ -> onIntent(UiIntent.ConfirmDecision(generation)) },
                onDismiss = { onIntent(UiIntent.DismissDecision) },
            )
        is PendingDecision.BatchConflict ->
            BatchConflictDecisionDialog(decision.conflict, onIntent)
    }
}

/**
 * Exact staged control list frozen when the write confirmation opened. Confirm writes
 * that plan verbatim; dismiss only clears it. This is the single confirmation before
 * anything reaches the stick.
 */
@Composable
private fun VentoyApplyDecisionDialog(
    plan: UiEffect.ApplyVentoyControls,
    actionsEnabled: Boolean,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
) {
    val removeLabel = stringResource(R.string.action_remove)
    val destination = usb.ventoy.DEFAULT_VENTOY_CONFIG_PATH
    val wholeFile = remember(plan) {
        plan.source !is usb.ventoy.VentoySettingsSource.Default
    }
    val sourceLabel = remember(plan) { plan.source.label() }
    val (sets, removed) = remember(plan) {
        val removedCount = plan.settings.count { it.value == null }
        plan.settings.size - removedCount to removedCount
    }
    // Snapshot the exact settings once per plan; localizable values are resolved inside
    // the item scope below so the list stays virtualized and recomposition-safe.
    val rows = remember(plan) {
        plan.settings.map { it.key to it.value }
    }
    val destinationText = stringResource(R.string.ui_ventoy_apply_destination, destination)
    val wholeFileText = stringResource(R.string.dialog_ventoy_apply_whole_file_short)
    val sourceText = stringResource(R.string.ui_ventoy_apply_source, sourceLabel)
    val countsText = stringResource(R.string.ui_ventoy_apply_counts, sets, removed)
    AppAlertDialog(
        onDismissRequest = onCancel,
        title = { AppDialogTitle(stringResource(R.string.ui_ventoy_write_confirm_title)) },
        text = {
            // Bounded and virtualized: the exact rows can be dozens long, while the
            // confirm/cancel actions stay outside the list and always visible.
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = AppDialogBodyMaxHeight),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (wholeFile) {
                    item(key = "whole-file") {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            // Name what is written and where before the exact rows: a
                            // whole-document import replaces the destination file.
                            Text(
                                text = wholeFileText,
                                style = MaterialTheme.typography.bodySmall,
                            )
                            Text(
                                text = sourceText,
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = FontFamily.Monospace,
                                ),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                item(key = "destination") {
                    Text(
                        text = destinationText,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = FontFamily.Monospace,
                        ),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                item(key = "counts") {
                    Text(
                        text = countsText,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                if (plan.settings.isEmpty()) {
                    item(key = "no-rows") {
                        Text(
                            text = stringResource(R.string.ui_ventoy_apply_no_rows),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                itemsIndexed(
                    items = rows,
                    key = { index, _ -> "setting:$index" },
                    contentType = { _, _ -> "setting" },
                ) { _, (key, value) ->
                    Text(
                        text = "$key = ${controlValueText(key, value, removeLabel)}",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = FontFamily.Monospace,
                        ),
                    )
                }
            }
        },
        confirmButton = {
            AppDialogActionButton(
                text = stringResource(R.string.settings_apply_review_write),
                onClick = onConfirm,
                enabled = actionsEnabled,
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

/** Explicit acknowledgement and the unbypassable WIPE hold-off, keyed by generation. */
@Composable
private fun DestructiveDecisionDialog(
    decision: PendingDecision.Destructive,
    generation: Long,
    onIntent: (UiIntent) -> Unit,
) {
    // Explicit acknowledgement remains mandatory. Wipe also waits three seconds;
    // no hold gesture or text input can bypass this delay.
    // Only data-erasing actions need the explicit tick; a rename or a boot flag
    // confirmation stays a plain two-button dialog.
    val confirmation = decision.confirmation
    val ackRequired = remember(confirmation.action) {
        requiresExplicitAcknowledgement(confirmation.action)
    }
    val titleText = confirmationTitle(confirmation)
    val warningLines = confirmationLines(confirmation)
    val risk = remember(confirmation) { isDataLosingConfirmation(confirmation) }
    var acknowledged by remember(generation, ackRequired) {
        mutableStateOf(!ackRequired)
    }
    var wipeSecondsLeft by remember(generation) {
        mutableStateOf(if (confirmation.action == DestructiveAction.WIPE) 3 else 0)
    }
    LaunchedEffect(generation) {
        while (wipeSecondsLeft > 0) {
            delay(1_000L)
            wipeSecondsLeft = (wipeSecondsLeft - 1).coerceAtLeast(0)
        }
    }
    AppAlertDialog(
        onDismissRequest = { onIntent(UiIntent.DismissDecision) },
        title = { AppDialogTitle(titleText) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                // Long confirmations (a full rescue-restore warning at RU lengths) do
                // not fit the height-bounded dialog text slot. Scrolling the warning
                // keeps the acknowledgement row and both buttons permanently visible.
                // Virtualized: a long rescue/GPT/partition warning must not build every
                // row just because the dialog opened. Weighted child keeps the ack row
                // and buttons measured first.
                LazyColumn(
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .heightIn(max = 280.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    itemsIndexed(
                        items = warningLines,
                        key = { index, _ -> index },
                        contentType = { _, line -> if (line.monospace) "mono" else "text" },
                    ) { _, line ->
                        Text(
                            text = line.text,
                            style = if (line.monospace) {
                                MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = FontFamily.Monospace,
                                )
                            } else {
                                MaterialTheme.typography.bodyMedium
                            },
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                if (ackRequired) {
                    AppDialogAckRow(
                        checked = acknowledged,
                        onCheckedChange = { acknowledged = it },
                        label = stringResource(
                            if (confirmation.action == DestructiveAction.GPT_REPAIR) {
                                R.string.confirm_ack_repair
                            } else {
                                R.string.confirm_ack
                            },
                        ),
                    )
                }
            }
        },
        confirmButton = {
            val confirmEnabled = acknowledged && wipeSecondsLeft == 0
            AppDialogActionButton(
                text = if (wipeSecondsLeft > 0) {
                    stringResource(R.string.action_confirm_wait, wipeSecondsLeft)
                } else {
                    stringResource(R.string.action_confirm)
                },
                onClick = { onIntent(UiIntent.ConfirmDecision(generation)) },
                enabled = confirmEnabled,
                // Data loss reads as an error surface; GPT repair stays primary.
                destructive = risk,
                highRisk = risk,
                emphasized = true,
                // The hold-off rewrites this label every second.
                liveRegionMode = LiveRegionMode.Polite,
            )
        },
        dismissButton = {
            AppDialogActionButton(
                text = stringResource(R.string.action_cancel),
                onClick = { onIntent(UiIntent.DismissDecision) },
            )
        },
    )
}

@Composable
private fun EfiWriteDecisionDialog(
    binding: PartitionBinding,
    state: AppUiState,
    generation: Long,
    onIntent: (UiIntent) -> Unit,
) {
    val target = remember(state.partitions, binding.partitionId) {
        state.partitions.firstOrNull { it.id == binding.partitionId }
    }
    val valid = target != null && binding.matches(state) && target.readOnly &&
        state.actionsReady && state.tableValid && !state.partitionTableAmbiguous &&
        !state.partitionTableDamaged
    val targetName = remember(target, binding.partitionId) {
        target?.name?.ifBlank { target.id } ?: binding.partitionId
    }
    val startLba = remember(binding.startLba) { binding.startLba?.toString() ?: "?" }
    val sectorCount = remember(binding.sectorCount) {
        binding.sectorCount?.toString() ?: "?"
    }
    val body = stringResource(
        R.string.efi_confirm_body,
        targetName,
        binding.device.identity,
        startLba,
        sectorCount,
    )
    AppAlertDialog(
        onDismissRequest = { onIntent(UiIntent.DismissDecision) },
        title = { AppDialogTitle(stringResource(R.string.efi_confirm_title)) },
        text = {
            AppDialogScrollBody {
                Text(text = body, style = MaterialTheme.typography.bodyMedium)
            }
        },
        confirmButton = {
            AppDialogActionButton(
                text = stringResource(R.string.action_confirm),
                onClick = {
                    if (valid) onIntent(UiIntent.ConfirmDecision(generation))
                },
                enabled = valid,
            )
        },
        dismissButton = {
            AppDialogActionButton(
                text = stringResource(R.string.action_cancel),
                onClick = { onIntent(UiIntent.DismissDecision) },
            )
        },
    )
}

@Composable
private fun BatchConflictDecisionDialog(
    conflict: FilesConflict,
    onIntent: (UiIntent) -> Unit,
) {
    val replaceEnabled = remember(conflict) { !conflict.isDirectory }
    val pathDisplay = remember(conflict) { filesBatchConflictPathDisplay(conflict) }
    val bodyText = stringResource(R.string.import_overwrite_body)
    val message = remember(bodyText, pathDisplay) { "$bodyText\n$pathDisplay" }
    AppAlertDialog(
        onDismissRequest = { onIntent(UiIntent.DismissDecision) },
        iconContentColor = MaterialTheme.colorScheme.primary,
        title = { AppDialogTitle(stringResource(R.string.import_overwrite_title)) },
        text = {
            AppDialogScrollBody(maxHeight = 280.dp) {
                Text(text = message, style = MaterialTheme.typography.bodyMedium)
            }
        },
        confirmButton = {
            if (replaceEnabled) {
                AppDialogActionButton(
                    text = stringResource(R.string.import_overwrite_action),
                    onClick = {
                        onIntent(UiIntent.ResolveDecision(FilesConflictDecision.ReplaceFile))
                    },
                    destructive = true,
                )
            }
        },
        dismissButton = {
            AppDialogActionButton(
                text = stringResource(R.string.action_skip),
                onClick = {
                    onIntent(UiIntent.ResolveDecision(FilesConflictDecision.Skip))
                },
            )
            AppDialogActionButton(
                text = stringResource(R.string.action_cancel),
                onClick = { onIntent(UiIntent.DismissDecision) },
            )
        },
    )
}

/**
 * Installed `versionName`, read from [android.content.pm.PackageManager] instead of
 * `BuildConfig`: a sideloaded or repackaged APK then reports the version actually on the
 * device. The build enables no `buildConfig` field, and the manifest version stays the one
 * source. A read failure is logged and shows as "version unknown"; it never crashes.
 */
@Suppress("DEPRECATION") // versionName does not depend on PackageInfo flags.
private fun installedVersionName(context: Context): String? = runCatching {
    context.packageManager.getPackageInfo(context.packageName, 0).versionName
}.onFailure {
    android.util.Log.w("UsbMultitool", "installed version unavailable: ${it.message}")
}.getOrNull()?.takeIf { it.isNotBlank() }

/**
 * Requests focus, tolerating a target detached in the same frame.
 * [FocusRequester] has no public `isAttached` check, so only the documented
 * IllegalStateException is handled — and logged, not silently dropped, so unrelated
 * failures remain visible.
 */
private fun FocusRequester.requestFocusIfAttached(target: String) {
    try {
        requestFocus()
    } catch (error: IllegalStateException) {
        android.util.Log.d("UsbMultitool", "focus request for $target skipped: ${error.message}")
    }
}

/**
 * Apply half of [OperationAction]. Null colors resolve to [ButtonDefaults.buttonColors]
 * inside the composable because that factory is itself `@Composable`.
 */
internal data class OperationApply(
    val label: String,
    val enabled: Boolean,
    val onClick: () -> Unit,
    val colors: ButtonColors? = null,
)

/**
 * One button for Apply, Cancel, or Apply+Cancel. Cancel fences via
 * [OperationPresentation.cancelToken]; absent token + null apply emits nothing.
 */
@Composable
internal fun OperationAction(
    state: AppUiState,
    onIntent: (UiIntent) -> Unit,
    modifier: Modifier = Modifier,
    matchesTitle: (OperationTitle) -> Boolean = { true },
    applyButton: OperationApply? = null,
) {
    val token = OperationPresentation.cancelToken(
        progress = state.operation,
        // The active work tab is the owner; call sites no longer pass a copy of it.
        ownerTab = state.tab,
        matchesTitle = matchesTitle,
    )
    // Apply and Cancel share one slot. Hold the apply state briefly after dispatch:
    // a second tap must not hit the Cancel button that replaces it mid-transition.
    var starting by remember { mutableStateOf(false) }
    LaunchedEffect(token, starting) {
        if (starting) {
            delay(600)
            starting = false
        }
    }
    when {
        token != null && applyButton != null && starting -> {
            Button(
                onClick = {},
                enabled = false,
                modifier = modifier,
            ) { Text(stringResource(R.string.action_starting)) }
        }
        token != null && applyButton != null -> {
            Button(
                onClick = { onIntent(UiIntent.CancelOperation(token)) },
                modifier = modifier,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError,
                ),
            ) {
                Text(stringResource(R.string.action_cancel))
            }
        }
        token != null && applyButton == null -> {
            TextButton(
                onClick = { onIntent(UiIntent.CancelOperation(token)) },
                modifier = modifier.heightIn(min = 48.dp),
            ) {
                Text(
                    text = stringResource(R.string.action_cancel),
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
        token == null && applyButton != null -> {
            Button(
                onClick = applyButton.onClick,
                enabled = applyButton.enabled,
                modifier = modifier,
                colors = applyButton.colors ?: ButtonDefaults.buttonColors(),
            ) {
                Text(applyButton.label)
            }
        }
    }
}

enum class ActionListLayout { Column, Row }

/**
 * Shared action list for repeated action buttons / button pairs, laid out
 * vertically in a Column or horizontally in a Row.
 */
@Composable
internal fun ActionList(
    items: List<@Composable () -> Unit>,
    layout: ActionListLayout = ActionListLayout.Column,
    modifier: Modifier = Modifier,
    spacing: Dp = 8.dp,
) {
    if (layout == ActionListLayout.Column) {
        Column(
            modifier = modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(spacing),
        ) {
            items.forEach { it() }
        }
    } else {
        Row(
            modifier = modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(spacing),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            items.forEach { it() }
        }
    }
}

@Composable
private fun RunningExitAlertDialog(
    fallbackOperation: OperationProgress?,
    progressFlow: StateFlow<OperationProgress?>?,
    onCancelOperation: (usb.service.OperationToken) -> Unit,
    onDismiss: () -> Unit,
) {
    val liveOperation = rememberLiveOperation(fallbackOperation, progressFlow)
    val cancelable = OperationPresentation.isCancelable(liveOperation)
    AppAlertDialog(
        onDismissRequest = onDismiss,
        title = { AppDialogTitle(stringResource(R.string.operation_in_progress_title)) },
        text = {
            AppDialogScrollBody {
                Text(
                    text = stringResource(
                        if (cancelable) R.string.operation_in_progress_body
                        else R.string.operation_cannot_cancel_body,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        },
        confirmButton = {
            if (cancelable) {
                AppDialogActionButton(
                    text = stringResource(R.string.cancel_operation_confirm),
                    onClick = {
                        onDismiss()
                        liveOperation?.let { onCancelOperation(it.token) }
                    },
                    destructive = true,
                )
            } else {
                AppDialogActionButton(
                    text = stringResource(R.string.action_stay),
                    onClick = onDismiss,
                )
            }
        },
        dismissButton = if (cancelable) {
            {
                AppDialogActionButton(
                    text = stringResource(R.string.action_stay),
                    onClick = onDismiss,
                )
            }
        } else {
            null
        },
    )
}

/**
 * Minimal status details for the active operation: title, state, current progress and at
 * most the integrity/failure fact. The journal is a separate screen, never duplicated here.
 */
@Composable
private fun StatusDialog(
    state: AppUiState,
    fallbackOperation: OperationProgress?,
    /** High-frequency ticker value; status must not wait for a root-state rebuild. */
    progressFlow: StateFlow<OperationProgress?>?,
    onIntent: (UiIntent) -> Unit,
    onDismiss: () -> Unit,
    onOpenJournal: () -> Unit,
) {
    val op = rememberLiveOperation(fallbackOperation, progressFlow)
    val facts = rememberOperationStatusFacts(op, state.diskSectorSize, state.numberLocale)
    val cancelable = OperationPresentation.isCancelable(op)
    var cancelTarget by remember(op?.token) { mutableStateOf<OperationProgress?>(null) }
    val closeLabel = stringResource(R.string.shell_status_close)
    val journalLabel = stringResource(R.string.status_dialog_open_journal)
    val statusLine = state.statusMessage?.localized()
    val statusAlreadyShown = statusLine != null && facts?.result == statusLine
    val running = op?.state == OperationState.Running || op?.state == OperationState.Queued
    // Closing a finished operation retires it; a running one only hides the dialog so
    // the active bar and cancel action stay reachable.
    val closeAndRetire: () -> Unit = {
        op?.takeIf { it.state.isTerminal() }?.let { onIntent(UiIntent.OperationCleared(it.token)) }
        onDismiss()
    }
    AppAlertDialog(
        onDismissRequest = closeAndRetire,
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                AppDialogTitle(
                    text = facts?.name ?: stringResource(R.string.status_dialog_title),
                    maxLines = 2,
                )
                facts?.state?.let {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        text = {
            AppDialogScrollBody(
                maxHeight = 280.dp,
                spacing = 8.dp,
            ) {
                facts?.let { current ->
                    if (running) {
                        current.progress?.takeIf { it.isNotBlank() }?.let {
                            Text(
                                text = it,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                    current.readback?.takeIf { it.isNotBlank() }?.let {
                        Text(
                            text = it,
                            style = MaterialTheme.typography.bodySmall,
                            color = current.readbackTone.contentColor(),
                        )
                    }
                    current.result?.takeIf { it.isNotBlank() }?.let {
                        Text(
                            text = it,
                            style = MaterialTheme.typography.bodySmall,
                            color = current.resultTone.contentColor(),
                        )
                    }
                }
                if (!statusAlreadyShown && statusLine != null) {
                    Text(
                        text = statusLine,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        confirmButton = {
            if (cancelable && op != null) {
                AppDialogActionButton(
                    text = stringResource(R.string.action_cancel),
                    onClick = { cancelTarget = op },
                    destructive = true,
                )
            }
        },
        dismissButton = {
            AppDialogActionButton(
                text = journalLabel,
                onClick = {
                    closeAndRetire()
                    onOpenJournal()
                },
            )
            AppDialogActionButton(
                text = closeLabel,
                onClick = closeAndRetire,
            )
        },
    )
    cancelTarget?.let { target ->
        AppAlertDialog(
            onDismissRequest = { cancelTarget = null },
            title = { AppDialogTitle(stringResource(R.string.cancel_operation_title)) },
            text = {
                AppDialogScrollBody {
                    Text(
                        text = stringResource(
                            R.string.cancel_operation_body,
                            OperationPresentation.label(target.title),
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            },
            confirmButton = {
                AppDialogActionButton(
                    text = stringResource(R.string.cancel_operation_confirm),
                    onClick = {
                        cancelTarget = null
                        onIntent(UiIntent.CancelOperation(target.token))
                    },
                    destructive = true,
                )
            },
            dismissButton = {
                AppDialogActionButton(
                    text = stringResource(R.string.action_cancel),
                    onClick = { cancelTarget = null },
                )
            },
        )
    }
}

/**
 * Single styled host for shell feedback. Follows the app's surface tokens instead of the
 * default inverse-surface light slab, so transient messages never flash as a bright block
 * over the partition map or raw-write plan.
 */
@Composable
private fun AppSnackbarHost(
    hostState: SnackbarHostState,
    modifier: Modifier = Modifier,
) {
    SnackbarHost(hostState = hostState, modifier = modifier) { data ->
        Snackbar(
            snackbarData = data,
            modifier = Modifier.padding(4.dp),
            shape = RoundedCornerShape(12.dp),
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            contentColor = MaterialTheme.colorScheme.onSurface,
            actionContentColor = MaterialTheme.colorScheme.primary,
            dismissActionContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * One alert-dialog shell for the whole app. Callers supply only the slots and the few
 * attributes that actually differ; container, text colors, shape and elevation defaults
 * stay here so dialogs cannot drift apart surface by surface.
 */
@Composable
internal fun AppAlertDialog(
    onDismissRequest: () -> Unit,
    title: @Composable () -> Unit,
    text: @Composable () -> Unit,
    confirmButton: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    dismissButton: (@Composable () -> Unit)? = null,
    tonalElevation: Dp = 6.dp,
    iconContentColor: Color = AlertDialogDefaults.iconContentColor,
    properties: DialogProperties = DialogProperties(),
    icon: (@Composable () -> Unit)? = null,
) {
    AlertDialog(
        onDismissRequest = onDismissRequest,
        // Keep the dialog above the IME; nested imePadding call sites consume the same
        // insets and stay idempotent.
        modifier = modifier.imePadding(),
        properties = properties,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        iconContentColor = iconContentColor,
        titleContentColor = MaterialTheme.colorScheme.onSurface,
        textContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        tonalElevation = tonalElevation,
        shape = MaterialTheme.shapes.extraLarge,
        icon = icon,
        title = title,
        text = text,
        confirmButton = confirmButton,
        dismissButton = dismissButton,
    )
}

/**
 * Height-aware form dialog for long multi-field editors. Unlike the compact alert shell,
 * it keeps its title and action bar fixed while the body scrolls inside the measured
 * viewport: large font scales, IME and short screens cannot clip the title, labels or
 * confirm/cancel buttons. The surface height wraps short forms and caps at 92% of the
 * window for long ones.
 */
@Composable
private fun DialogChrome(
    onDismissRequest: () -> Unit,
    dismissOnClickOutside: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Dialog(
        onDismissRequest = onDismissRequest,
        properties = DialogProperties(
            dismissOnClickOutside = dismissOnClickOutside,
            usePlatformDefaultWidth = false,
        ),
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .imePadding()
                .padding(horizontal = 16.dp, vertical = 24.dp),
            contentAlignment = Alignment.Center,
        ) {
            val panelHeight = maxHeight * 0.92f
            Surface(
                modifier = modifier
                    .fillMaxWidth()
                    .heightIn(max = panelHeight),
                shape = MaterialTheme.shapes.extraLarge,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                tonalElevation = 6.dp,
            ) {
                Column(modifier = Modifier.fillMaxWidth(), content = content)
            }
        }
    }
}

@Composable
private fun DialogFooter(
    confirmButton: @Composable () -> Unit,
    dismissButton: (@Composable () -> Unit)?,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 12.dp, end = 12.dp, bottom = 8.dp),
        horizontalArrangement = Arrangement.End,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        dismissButton?.invoke()
        confirmButton()
    }
}

@Composable
internal fun AppFormDialog(
    onDismissRequest: () -> Unit,
    title: @Composable () -> Unit,
    confirmButton: @Composable () -> Unit,
    dismissButton: (@Composable () -> Unit)? = null,
    modifier: Modifier = Modifier,
    dismissOnClickOutside: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    DialogChrome(
        onDismissRequest = onDismissRequest,
        dismissOnClickOutside = dismissOnClickOutside,
        modifier = modifier,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 24.dp, end = 24.dp, top = 24.dp, bottom = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) { title() }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f, fill = false)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            content = content,
        )
        DialogFooter(confirmButton = confirmButton, dismissButton = dismissButton)
    }
}

/**
 * Bounded list dialog for long scrolling choice views: fixed title/header and action
 * bar, a lazy body that owns the remaining height and scroll state within the same
 * measured 92% window cap as [AppFormDialog]. Keeps long catalogs virtualized instead
 * of nesting a LazyColumn inside a scrolling column.
 */
@Composable
internal fun AppListDialog(
    onDismissRequest: () -> Unit,
    title: @Composable () -> Unit,
    confirmButton: @Composable () -> Unit,
    dismissButton: (@Composable () -> Unit)? = null,
    modifier: Modifier = Modifier,
    dismissOnClickOutside: Boolean = false,
    header: (@Composable ColumnScope.() -> Unit)? = null,
    content: LazyListScope.() -> Unit,
) {
    DialogChrome(
        onDismissRequest = onDismissRequest,
        dismissOnClickOutside = dismissOnClickOutside,
        modifier = modifier,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 24.dp, end = 24.dp, top = 24.dp, bottom = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            title()
            header?.invoke(this)
        }
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f, fill = false),
            contentPadding = PaddingValues(horizontal = 24.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            content = content,
        )
        DialogFooter(confirmButton = confirmButton, dismissButton = dismissButton)
    }
}

/**
 * Single-field name prompt shared by the Files and Partitions surfaces. The caller owns
 * the text, validation and confirm gating; only the dialog chrome and field layout live
 * here.
 */
@Composable
internal fun TextInputDialog(
    title: String,
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    confirmEnabled: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    error: Boolean = false,
    supportingText: String? = null,
    confirmLabel: String = stringResource(R.string.action_confirm),
) {
    AppAlertDialog(
        onDismissRequest = onDismiss,
        // An outside tap must not discard text the user already typed; back/cancel still dismiss.
        properties = DialogProperties(dismissOnClickOutside = value.isEmpty()),
        title = { AppDialogTitle(title) },
        text = {
            val focusRequester = remember { FocusRequester() }
            LaunchedEffect(Unit) { focusRequester.requestFocus() }
            AppDialogScrollBody(maxHeight = 240.dp) {
                OutlinedTextField(
                    value = value,
                    onValueChange = onValueChange,
                    label = { Text(label) },
                    singleLine = true,
                    isError = error,
                    supportingText = if (supportingText != null) {
                        { Text(supportingText) }
                    } else {
                        null
                    },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(
                        onDone = { if (confirmEnabled) onConfirm() },
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(focusRequester),
                )
            }
        },
        confirmButton = {
            AppDialogActionButton(
                text = confirmLabel,
                onClick = onConfirm,
                enabled = confirmEnabled,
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

/** One monospace journal row shared by the status dialog and the full log screen. */
@Composable
private fun JournalLine(
    row: JournalRow,
    modifier: Modifier = Modifier,
    dateLabel: String? = null,
) {
    val stampColor = MaterialTheme.colorScheme.onSurfaceVariant
    val levelColor = row.tone.contentColor()
    val levelLabel = stringResource(
        when (row.level) {
            JournalLevel.Error -> R.string.journal_level_error
            JournalLevel.Warning -> R.string.journal_level_warning
            JournalLevel.Success -> R.string.journal_level_success
            JournalLevel.Info -> R.string.journal_level_info
        },
    )
    val annotated = remember(row, stampColor, levelColor, levelLabel) {
        buildAnnotatedString {
            row.time?.let {
                withStyle(SpanStyle(color = stampColor)) { append(it) }
                append(FACT_SEPARATOR)
            }
            withStyle(SpanStyle(color = levelColor, fontWeight = FontWeight.Medium)) {
                append(levelLabel)
            }
            append(FACT_SEPARATOR)
            append(row.text)
        }
    }
    val rowStyle = MaterialTheme.typography.labelSmall.copy(
        fontFamily = FontFamily.Monospace,
        fontFeatureSettings = "tnum",
    )
    if (dateLabel == null) {
        Text(
            text = annotated,
            style = rowStyle,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = modifier,
        )
    } else {
        Column(
            modifier = modifier,
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = dateLabel,
                style = rowStyle.copy(fontWeight = FontWeight.Medium),
                color = stampColor,
            )
            Text(
                text = annotated,
                style = rowStyle,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}

internal enum class JournalLevel { Error, Warning, Success, Info }

/** One journal row: `yyyy-MM-dd HH:mm:ss, Level, text` or legacy `HH:mm:ss`, blanks omitted. */
internal data class JournalRow(
    val date: String?,
    val time: String?,
    val level: JournalLevel,
    val text: String,
    val tone: StatusTone,
)

private val JOURNAL_STAMP = Regex(
    "^\\[(?:([0-9]{4}-[0-9]{2}-[0-9]{2}) )?([0-9]{1,2}:[0-9]{2}:[0-9]{2})]\\s*(.*)$",
)

// Whole-word patterns, not substrings: "already" must not match "ready" and the
// classifier must not depend on a lowercased copy per row.
private val JOURNAL_ERROR_PATTERN = Regex(
    "\\b(?:failed|failure|error|errors|refused|denied|invalid|corrupt(?:ed|ion)?|cannot|unable|i/o)\\b",
    RegexOption.IGNORE_CASE,
)
private val JOURNAL_WARNING_PATTERN = Regex(
    "\\b(?:not\\s+verified|unverified|stale|cancel(?:l?ed|ing|s)?|partial|timeout|" +
        "timed\\s+out|busy|lost|warning|retry|skipped)\\b",
    RegexOption.IGNORE_CASE,
)
private val JOURNAL_SUCCESS_PATTERN = Regex(
    "\\b(?:verified|complete[ds]?|copied|success(?:ful(?:ly)?)?|succeeded|done|ready)\\b",
    RegexOption.IGNORE_CASE,
)

// ponytail: AppendLog carries no level, so the row infers one from the message words.
// Replace this classifier with a stored level as soon as that intent grows the field.
internal fun journalRow(line: String): JournalRow {
    val match = JOURNAL_STAMP.find(line.trim())
    val date = match?.groupValues?.get(1)?.takeIf { it.isNotEmpty() }
    val time = match?.groupValues?.get(2)
    val text = (match?.groupValues?.get(3) ?: line).trim()
    val tone = when {
        JOURNAL_ERROR_PATTERN.containsMatchIn(text) -> StatusTone.Error
        JOURNAL_WARNING_PATTERN.containsMatchIn(text) -> StatusTone.Warning
        JOURNAL_SUCCESS_PATTERN.containsMatchIn(text) -> StatusTone.Success
        else -> StatusTone.Neutral
    }
    return JournalRow(
        date = date,
        time = time,
        level = when (tone) {
            StatusTone.Error -> JournalLevel.Error
            StatusTone.Warning -> JournalLevel.Warning
            StatusTone.Success -> JournalLevel.Success
            StatusTone.Neutral -> JournalLevel.Info
        },
        text = text,
        tone = tone,
    )
}

/**
 * Full log screen: every entry, an explicit "copy all" (warned about paths and serials),
 * an export of the redacted on-device trace, and an immediate clear. Back leaves the
 * screen without touching the selected tab.
 */
@Composable
private fun LogScreen(
    lines: List<String>,
    focusRequester: FocusRequester,
    onBack: () -> Unit,
    onIntent: (UiIntent) -> Unit,
    onExportTrace: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val logPaneTitle = stringResource(R.string.log_screen_title)
    val snackbarHostState = remember { SnackbarHostState() }
    val snackbarScope = rememberCoroutineScope()
    var confirmCopy by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    val backText = stringResource(R.string.log_back)
    val copyLabel = stringResource(R.string.log_copy_all)
    val clearLabel = stringResource(R.string.log_clear)
    val exportLabel = stringResource(R.string.log_export_trace)
    val clearSnackbar = stringResource(R.string.log_clear_snackbar)
    val copySnackbar = stringResource(R.string.msg_log_copied)
    Box(modifier = modifier.fillMaxSize()) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp)
            .semantics {
                paneTitle = logPaneTitle
            },
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            IconButton(
                onClick = onBack,
                modifier = Modifier
                    .size(48.dp)
                    .focusRequester(focusRequester)
                    .semantics { contentDescription = backText },
            ) {
                GlyphIcon(
                    glyph = Glyph.ChevronLeft,
                    size = 20.dp,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                text = stringResource(R.string.log_title_count, lines.size),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .semantics { heading() },
            )
            IconButton(
                onClick = { confirmCopy = true },
                enabled = lines.isNotEmpty(),
                modifier = Modifier
                    .size(48.dp)
                    .semantics { contentDescription = copyLabel },
            ) {
                GlyphIcon(glyph = Glyph.Copy, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            IconButton(
                // The journal is the only copy of engine history; clear only on request.
                onClick = { confirmClear = true },
                enabled = lines.isNotEmpty(),
                modifier = Modifier
                    .size(48.dp)
                    .semantics { contentDescription = clearLabel },
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_delete_sweep_outlined),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            }
            IconButton(
                onClick = onExportTrace,
                modifier = Modifier
                    .size(48.dp)
                    .semantics { contentDescription = exportLabel },
            ) {
                GlyphIcon(glyph = Glyph.Download, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (lines.isEmpty()) {
            EmptyHint(stringResource(R.string.log_empty))
        } else {
            val logState = rememberLazyListState()
            LaunchedEffect(lines.size) {
                // Do not yank the reader back to the tail while they scroll up; append-
                // only lines still auto-follow when the last row is already visible.
                val lastVisible = logState.layoutInfo.visibleItemsInfo.lastOrNull()?.index
                if (lastVisible == null || lastVisible >= lines.lastIndex - 2) {
                    logState.animateScrollToItem(lines.lastIndex)
                }
            }
            LazyColumn(
                state = logState,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .semantics {
                        collectionInfo = CollectionInfo(
                            rowCount = lines.size,
                            columnCount = 1,
                        )
                    },
                contentPadding = PaddingValues(bottom = 16.dp),
            ) {
                items(
                    count = lines.size,
                    // Ring buffer: index is unique and stable for one snapshot.
                    key = { index -> index },
                    contentType = { "log-line" },
                ) { index ->
                    val line = lines[index]
                    val row = remember(line) { journalRow(line) }
                    val previousLine = if (index > 0) lines[index - 1] else null
                    val previousDate = remember(previousLine) {
                        previousLine?.let { journalRow(it).date }
                    }
                    JournalLine(
                        row = row,
                        dateLabel = row.date?.takeIf { it != previousDate },
                        modifier = Modifier.semantics {
                            collectionItemInfo = CollectionItemInfo(
                                rowIndex = index,
                                rowSpan = 1,
                                columnIndex = 0,
                                columnSpan = 1,
                            )
                        },
                    )
                }
            }
        }
    }
        AppSnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 8.dp),
        )
    }

    if (confirmClear) {
        AppAlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { AppDialogTitle(stringResource(R.string.log_clear_title)) },
            text = {
                AppDialogScrollBody {
                    Text(
                        text = stringResource(R.string.log_clear_body),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            },
            confirmButton = {
                AppDialogActionButton(
                    text = stringResource(R.string.log_clear),
                    onClick = {
                        confirmClear = false
                        onIntent(UiIntent.ClearLog)
                        snackbarScope.launch { snackbarHostState.showSnackbar(clearSnackbar) }
                    },
                    destructive = true,
                )
            },
            dismissButton = {
                AppDialogActionButton(
                    text = stringResource(R.string.action_cancel),
                    onClick = { confirmClear = false },
                )
            },
        )
    }

    if (confirmCopy) {
        AppAlertDialog(
            onDismissRequest = { confirmCopy = false },
            title = { AppDialogTitle(stringResource(R.string.log_copy_all)) },
            text = {
                AppDialogScrollBody {
                    Text(
                        text = stringResource(R.string.log_copy_warning),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            },
            confirmButton = {
                AppDialogActionButton(
                    text = stringResource(R.string.log_copy_confirm),
                    onClick = {
                        confirmCopy = false
                        val clipboard =
                            context.getSystemService(ClipboardManager::class.java)
                        clipboard?.setPrimaryClip(
                            ClipData.newPlainText("log", logClipboardText(lines)),
                        )
                        snackbarScope.launch { snackbarHostState.showSnackbar(copySnackbar) }
                    },
                )
            },
            dismissButton = {
                AppDialogActionButton(
                    text = stringResource(R.string.action_cancel),
                    onClick = { confirmCopy = false },
                )
            },
        )
    }
}

/** Applies [language] without touching the process-wide locale. */
private fun createLocalizedContext(base: Context, language: AppLanguage): Context {
    val tag = when (language) {
        AppLanguage.System -> return base
        AppLanguage.Russian -> "ru"
        AppLanguage.English -> "en"
    }
    val config = Configuration(base.resources.configuration)
    config.setLocale(Locale.forLanguageTag(tag))
    return base.createConfigurationContext(config)
}

/**
 * Real free space of [partition], or null unless a measured snapshot still describes this
 * exact attachment: same attach generation, device identity, start LBA, sector count, sector
 * size and filesystem. Reads the durable batch map first (via [partitionUsageSnapshot]), then
 * the legacy selected slot when its key still matches. A reformatted partition or a re-plugged
 * stick with the same model but no serial therefore reports "unavailable" instead of stale
 * numbers, and the table's free regions are never substituted here.
 */
internal fun AppUiState.filesystemSpace(partition: PartitionTab): FilesystemSpace? {
    val snapshot = partitionUsageSnapshot(partition) ?: return null
    return (snapshot.usage as? FilesystemUsage.Known)?.space
}

/**
 * Readable name of a document URI for a source row: percent-decoded, last path segment,
 * document-id prefixes removed. Never claims the file was written — it only names it.
 */
internal fun rawSourceName(uri: String?): String? = uri
    ?.let { runCatching { android.net.Uri.decode(it) }.getOrNull() }
    ?.substringAfterLast('/')
    ?.substringAfterLast(':')
    ?.takeIf { it.isNotBlank() }

/**
 * Section block: one surface carrying the uppercase heading, an optional one-line
 * subtitle, the optional trailing control and the content. The heading shares the
 * surface with what it names, so no label floats above an unrelated background.
 * The trailing control (help, badge) is centred on the heading line only — the
 * subtitle sits below that row, so a 48 dp help button cannot drift downward.
 * [titleColor] lets a screen use full-contrast onSurface without changing every block.
 */
@Composable
internal fun SectionCard(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    trailing: (@Composable () -> Unit)? = null,
    /** Overrides the muted section label; the default keeps the existing section styling. */
    titleColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainer,
    /** Header disclosure; primary sections stay open, dense/secondary ones can start closed. */
    collapsible: Boolean = true,
    initiallyExpanded: Boolean = true,
    /** Stable save key for expansion; defaults to [title] for backwards compatibility. */
    saveKey: Any? = title,
    content: @Composable ColumnScope.() -> Unit,
) {
    var expanded by rememberSaveable(saveKey, initiallyExpanded) {
        mutableStateOf(initiallyExpanded)
    }
    val expandLabel = stringResource(
        if (expanded) R.string.section_collapse else R.string.section_expand,
    )
    val expandState = stringResource(
        if (expanded) R.string.section_expanded else R.string.section_collapsed,
    )
    Card(
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(containerColor = containerColor),
        modifier = modifier.fillMaxWidth(),
    ) {
        val headerModifier = if (collapsible) {
            Modifier
                .clickable(role = Role.Button, onClickLabel = expandLabel) {
                    expanded = !expanded
                }
                .semantics { stateDescription = expandState }
        } else {
            Modifier
        }
        ListItem(
            modifier = headerModifier,
            headlineContent = {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = titleColor,
                    modifier = Modifier.semantics { heading() },
                )
            },
            supportingContent = subtitle?.let {
                {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            trailingContent = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    trailing?.invoke()
                    if (collapsible) {
                        GlyphIcon(
                            glyph = if (expanded) Glyph.ChevronUp else Glyph.ChevronDown,
                            size = 20.dp,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            },
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        )
        if (expanded || !collapsible) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                content()
            }
        }
    }
}

/**
 * Material 3 [TopAppBar] clips its content at a fixed 64 dp height. The shell header has
 * two text lines, and titles use larger type elsewhere, so grow the bar only as the user's
 * font scale needs it. At 100% the standard 64 dp is unchanged; at 200% 40 dp extra covers
 * both lines plus the bar's vertical content padding.
 */
@Composable
internal fun adaptiveTopAppBarHeight(): Dp {
    val fontScale = LocalDensity.current.fontScale
    return 64.dp + ((fontScale - 1f).coerceIn(0f, 1f) * 40f).dp
}

/**
 * Compact single-choice dropdown: one 48 dp row with the current value, full option list
 * on demand. Used where chips/segmented rows cost too much vertical space.
 */
@Composable
internal fun <T> CompactChoice(
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    label: String? = null,
) {
    var expanded by remember { mutableStateOf(false) }
    val chevronRotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        label = "choiceChevron",
    )
    val selectedLabel = options.firstOrNull { it.first == selected }?.second ?: "—"
    Box(modifier = modifier.fillMaxWidth()) {
        FilledTonalButton(
            onClick = { expanded = true },
            enabled = enabled,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                label?.let {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
                Text(
                    text = selectedLabel,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            GlyphIcon(
                glyph = Glyph.ChevronDown,
                size = 20.dp,
                modifier = Modifier.rotate(chevronRotation),
            )
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
            shadowElevation = 3.dp,
        ) {
            options.forEach { (value, text) ->
                val optionSelected = value == selected
                DropdownMenuItem(
                    text = { Text(text) },
                    onClick = {
                        expanded = false
                        onSelect(value)
                    },
                    modifier = Modifier.semantics { this.selected = optionSelected },
                    trailingIcon = if (optionSelected) {
                        {
                            GlyphIcon(
                                glyph = Glyph.Check,
                                size = 20.dp,
                                tint = MaterialTheme.colorScheme.primary,
                            )
                        }
                    } else {
                        null
                    },
                )
            }
        }
    }
}

@Composable
internal fun InfoRow(
    label: String,
    value: String,
    monospaceValue: Boolean = false,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
            softWrap = true,
        )
        Text(
            text = value,
            style = if (monospaceValue) {
                MaterialTheme.typography.bodySmall.copy(
                    fontFamily = FontFamily.Monospace,
                    fontFeatureSettings = "tnum",
                )
            } else {
                MaterialTheme.typography.bodySmall
            },
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.weight(1f),
            textAlign = TextAlign.End,
            softWrap = true,
        )
    }
}

@Composable
internal fun SwitchRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true,
    hint: String? = null,
    modifier: Modifier = Modifier,
) {
    ListItem(
        headlineContent = {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                color = if (enabled) {
                    MaterialTheme.colorScheme.onSurface
                } else {
                    MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                },
            )
        },
        supportingContent = hint?.let {
            {
                Text(
                    text = it,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (enabled) {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.38f)
                    },
                )
            }
        },
        trailingContent = { Switch(checked = checked, onCheckedChange = null, enabled = enabled) },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.small)
            .heightIn(min = 48.dp)
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            ),
    )
}

@Composable
internal fun EmptyHint(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/**
 * Shared detached-drive header: USB icon + title + OTG hint (permission text only for
 * PermissionRequired). Busy never renders here; callers gate on Absent/Disconnected.
 */
@Composable
internal fun UsbEmptyState(
    presence: DevicePresence,
    modifier: Modifier = Modifier,
    onRequestPermission: () -> Unit = {},
    onOpenSettings: () -> Unit = {},
    ejected: Boolean = false,
    onRescan: () -> Unit = {},
    onReconnect: () -> Unit = {},
) {
    Column(
        modifier = modifier.padding(vertical = 8.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        GlyphIcon(Glyph.Usb, size = 48.dp)
        Text(
            stringResource(if (ejected) R.string.usb_ejected_title else R.string.usb_empty_title),
            style = MaterialTheme.typography.titleMedium,
        )
        Text(
            stringResource(
                when {
                    ejected -> R.string.usb_ejected_hint
                    presence == DevicePresence.PermissionRequired -> R.string.usb_empty_permission
                    else -> R.string.usb_empty_otg
                },
            ),
            style = MaterialTheme.typography.bodyMedium,
        )
        if (!ejected && presence != DevicePresence.Disconnected) Surface(
            shape = MaterialTheme.shapes.medium,
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 12.dp),
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = stringResource(R.string.usb_empty_checklist_title),
                    style = MaterialTheme.typography.labelLarge,
                )
                listOf(
                    R.string.usb_empty_checklist_otg,
                    R.string.usb_empty_checklist_power,
                    R.string.usb_empty_checklist_android,
                ).forEach { line ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = "•",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.clearAndSetSemantics { },
                        )
                        Text(
                            text = stringResource(line),
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
                Text(
                    text = stringResource(R.string.usb_empty_filesystems),
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(
                    text = stringResource(R.string.usb_empty_bot_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (ejected) {
            Button(
                onClick = onRescan,
                modifier = Modifier.padding(top = 12.dp),
            ) {
                Text(stringResource(R.string.usb_ejected_rescan))
            }
        } else if (presence == DevicePresence.Disconnected) {
            // Re-plugging is not always possible; the host can release the claim now.
            Button(
                onClick = onReconnect,
                modifier = Modifier.padding(top = 12.dp),
            ) {
                Text(stringResource(R.string.files_reconnect_usb))
            }
        } else if (presence == DevicePresence.PermissionRequired) {
            Button(
                onClick = onRequestPermission,
                modifier = Modifier.padding(top = 12.dp),
            ) {
                Text(stringResource(R.string.usb_empty_grant))
            }
        } else {
            Button(
                onClick = onOpenSettings,
                modifier = Modifier.padding(top = 12.dp),
            ) {
                Text(stringResource(R.string.usb_empty_open_settings))
            }
        }
    }
}

/**
 * Full-screen detached-drive placeholder. Shell tabs center it in an empty slot; the
 * Ventoy screen uses [opaque] so a gone stick covers (and blocks) the mounted cards.
 * Scrollable on its own so large text never clips.
 */
@Composable
internal fun DetachedUsbScaffold(
    presence: DevicePresence,
    onRequestPermission: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
    opaque: Boolean = false,
    ejected: Boolean = false,
    onRescan: () -> Unit = {},
    onReconnect: () -> Unit = {},
    content: @Composable ColumnScope.() -> Unit = {},
) {
    val body: @Composable () -> Unit = {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState()),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                UsbEmptyState(
                    presence = presence,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                    onRequestPermission = onRequestPermission,
                    onOpenSettings = onOpenSettings,
                    ejected = ejected,
                    onRescan = onRescan,
                    onReconnect = onReconnect,
                )
                content()
            }
        }
    }
    if (opaque) {
        Surface(
            modifier = modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background,
        ) { body() }
    } else {
        Box(modifier = modifier.fillMaxSize()) { body() }
    }
}

/**
 * Presence-only hint: Busy names the running operation, every other state its own
 * attach/permission reason. [busyIsWait] keeps the Files list variant, which shows the
 * Busy presence text because its separate busy item already names the operation.
 */
@Composable
internal fun PresenceHint(
    presence: DevicePresence,
    modifier: Modifier = Modifier,
    busyIsWait: Boolean = true,
) {
    if (busyIsWait && presence == DevicePresence.Busy) {
        EmptyHint(UiMessage.Key(UiMessageKey.WaitForOperation).localized(), modifier)
    } else {
        EmptyHint(UiReducer.presenceMessage(presence).localized(), modifier)
    }
}

/**
 * Short always-visible hint plus an info button with the longer explanation. Used where
 * the short text alone could mislead (write-protection policy, partition boundaries).
 * Both strings come from resources and the icon keeps a 48 dp target.
 */
@Composable
internal fun InfoHint(
    text: String,
    infoTitle: String,
    infoText: String,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        InfoHelpButton(infoTitle = infoTitle, infoText = infoText)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun InfoHelpButton(infoTitle: String, infoText: String) {
    // No content means no affordance: never show an empty help button.
    if (infoText.isBlank()) return
    var showInfo by remember { mutableStateOf(false) }
    val closeLabel = stringResource(R.string.info_close)
    IconButton(
        onClick = { showInfo = true },
        modifier = Modifier
            .size(48.dp)
            .semantics { contentDescription = infoTitle },
    ) {
        // Material Symbols outlined "info" (google/material-design-icons,
        // src/action/info/materialiconsoutlined/24px.svg, Apache 2.0).
        Icon(
            painter = painterResource(R.drawable.ic_info_outlined),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
        )
    }
    if (showInfo) {
        ModalBottomSheet(
            onDismissRequest = { showInfo = false },
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            contentColor = MaterialTheme.colorScheme.onSurface,
            tonalElevation = 1.dp,
        ) {
            // Title and close stay fixed; only the body scrolls. The sheet is never
            // stretched by a fixed height when the text is short.
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 560.dp)
                    .padding(horizontal = 24.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = infoTitle,
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.semantics { heading() },
                )
                Column(
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val blocks = remember(infoText) { helpBlocks(infoText) }
                    blocks.forEach { block ->
                        Text(text = block)
                    }
                }
                FilledTonalButton(
                    onClick = { showInfo = false },
                    modifier = Modifier.align(Alignment.End).heightIn(min = 48.dp),
                ) { Text(closeLabel) }
            }
        }
    }
}

/** Small section badge; one implementation shared by every tab. */
@Composable
internal fun Badge(
    text: String,
    container: Color = MaterialTheme.colorScheme.secondaryContainer,
    content: Color = MaterialTheme.colorScheme.onSecondaryContainer,
) {
    Surface(
        shape = CircleShape,
        color = container,
    ) {
        Text(
            text = text,
            modifier = Modifier
                .widthIn(max = 160.dp)
                .padding(horizontal = 8.dp, vertical = 2.dp),
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            color = content,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * Decorative vector glyphs. Icon-only buttons must put their label in the button's semantics,
 * because [GlyphIcon] itself is not exposed to accessibility services.
 */
internal enum class Glyph {
    Folder,
    File,
    Iso,
    Usb,
    Shield,
    Info,
    Check,
    Scan,
    Copy,
    Gpt,
    Pulse,
    Plus,
    /** Up one level in the file browser. */
    ArrowUp,
    Refresh,
    FolderPlus,
    /** Downward transfer: fetch bytes or copy from the phone into the volume. */
    Download,
    /** Upward transfer: copy from the phone into the volume. */
    Upload,
    Pencil,
    /** Pencil over a line: rename or edit a label. */
    Edit,
    Trash,
    ChevronDown,
    ChevronUp,
    ChevronLeft,
    /** Magnifier: search or filter the current list. */
    Search,
    /** Three descending bars: change the list order. */
    Sort,
    /** Two crossing strokes: dismiss or clear. */
    Close,
    /** Filled square: cancel a running operation. */
    Stop,
    /** Three stacked lines: the in-app operation log. */
    Log,
    /** Overflow menu action. */
    More,
    /** Reveal a masked value. */
    Eye,
    /** Hide a revealed value. */
    EyeOff,
    /** Release bundled with the app. */
    Package,
    /** Release reported by the upstream server. */
    Cloud,
    /** Filled triangle: run the action now. */
    Play,
}

/** Maps the shell's legacy [Glyph] set onto the packaged Material Symbols vectors. */
private fun Glyph.appGlyph(): AppGlyph = when (this) {
    Glyph.Folder -> AppGlyph.Folder
    Glyph.File -> AppGlyph.File
    Glyph.Iso -> AppGlyph.Iso
    Glyph.Usb -> AppGlyph.Usb
    Glyph.Shield -> AppGlyph.Shield
    Glyph.Info -> AppGlyph.Info
    Glyph.Check -> AppGlyph.Check
    Glyph.Scan -> AppGlyph.Scan
    Glyph.Copy -> AppGlyph.Copy
    Glyph.Gpt -> AppGlyph.Table
    Glyph.Pulse -> AppGlyph.Pulse
    Glyph.Plus -> AppGlyph.Add
    Glyph.ArrowUp -> AppGlyph.ArrowUp
    Glyph.Refresh -> AppGlyph.Refresh
    Glyph.Sort -> AppGlyph.Sort
    Glyph.FolderPlus -> AppGlyph.NewFolder
    Glyph.Download -> AppGlyph.Download
    Glyph.Upload -> AppGlyph.Upload
    Glyph.Pencil -> AppGlyph.Edit
    Glyph.Edit -> AppGlyph.Edit
    Glyph.Trash -> AppGlyph.Delete
    Glyph.ChevronDown -> AppGlyph.ChevronDown
    Glyph.ChevronUp -> AppGlyph.ChevronUp
    Glyph.ChevronLeft -> AppGlyph.ChevronLeft
    Glyph.Search -> AppGlyph.Search
    Glyph.Close -> AppGlyph.Close
    Glyph.Stop -> AppGlyph.Stop
    Glyph.Log -> AppGlyph.List
    Glyph.More -> AppGlyph.MoreVert
    Glyph.Eye -> AppGlyph.Visibility
    Glyph.EyeOff -> AppGlyph.VisibilityOff
    Glyph.Package -> AppGlyph.Package
    Glyph.Cloud -> AppGlyph.Cloud
    Glyph.Play -> AppGlyph.Play
}

/** One packaged Material Symbols vector; the Canvas fallback is gone. */
@Composable
internal fun GlyphIcon(
    glyph: Glyph,
    modifier: Modifier = Modifier,
    tint: Color = LocalContentColor.current,
    size: Dp = 24.dp,
) {
    Icon(
        painter = painterResource(glyph.appGlyph().res),
        contentDescription = null,
        tint = tint,
        modifier = modifier.size(size),
    )
}
