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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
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
import androidx.compose.ui.unit.Density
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
 *   overflow menu whenever an operation or a non-idle status message exists: title Status,
 *   operation name, compact status (≤2 lines), temporary operation journal in the shared
 *   journal format (no device-summary padding), two-step cancel when running; closing
 *   never cancels.
 */
/**
 * Whether the status-details entry point exists. A bare idle "Ready" message is not
 * a status worth opening: it must not make the header entry clickable into a dialog
 * that only repeats it. Any operation, or any other status message, qualifies.
 */
internal fun shellHasStatusDetails(state: AppUiState): Boolean {
    if (state.operation != null) return true
    val message = state.statusMessage ?: return false
    return (message as? UiMessage.Key)?.key != UiMessageKey.Ready
}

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
    // One snackbar host owns all transient shell feedback. Sequence/token markers are
    // saveable so a rotation or process restore does not repeat a shown message.
    val snackbarHostState = remember { SnackbarHostState() }
    val shellScope = rememberCoroutineScope()
    val shellSnackbar = remember(shellScope, snackbarHostState) {
        { message: String ->
            shellScope.launch { snackbarHostState.showSnackbar(message) }
            Unit
        }
    }
    CompositionLocalProvider(
        LocalContext provides localizedContext,
        LocalResources provides localizedContext.resources,
        LocalAppNumberLocale provides state.numberLocale,
        LocalAppSnackbar provides shellSnackbar,
    ) {
    UsbMultitoolTheme(themeMode = state.themeMode) {
        // Navigation 3 back stack and return memory: one saveable owner holds the route
        // stack, the last real work tab and the tab/token that started a running operation.
        // MainTabs is the root; Settings, Logs, SMART, Ventoy plugins and the MOK guide are
        // real entries with predictive back. An unknown id restores the work shell.
        val navigation = rememberSaveable(key = "shell_navigation", saver = ShellNavigationMemorySaver) {
            ShellNavigationMemory()
        }
        // Process-death reconcile: the tab handle is the primary source, but when it
        // fell back to the Files default while the saver restored another work tab,
        // the saver's tab wins once. Runs before the rememberVisibleTab effect below.
        LaunchedEffect(Unit) {
            if (navigation.wasRestored &&
                state.tab == ShellTab.Files &&
                navigation.lastWorkTab != ShellTab.Files &&
                navigation.lastWorkTab.isWorkTab
            ) {
                onIntent(UiIntent.SelectTab(navigation.lastWorkTab))
            }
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
        val hasStatusDetails = shellHasStatusDetails(state)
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
        var lastStatusSnackbarSequence by rememberSaveable { mutableStateOf(Long.MIN_VALUE) }
        var lastTerminalSnackbarToken by rememberSaveable { mutableStateOf(0L) }
        val journalSnackbarAction = stringResource(R.string.log_screen_title)
        val grantSnackbarAction = stringResource(R.string.snackbar_action_grant)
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
            val nextStep = standaloneNextStep(standaloneStatus)
            val result = snackbarHostState.showSnackbar(
                message = message,
                actionLabel = if (nextStep == StandaloneNextStep.GrantPermission) {
                    grantSnackbarAction
                } else {
                    journalSnackbarAction
                },
                withDismissAction = false,
                duration = if (standaloneStatusIsError) {
                    SnackbarDuration.Long
                } else {
                    SnackbarDuration.Short
                },
            )
            if (result == SnackbarResult.ActionPerformed) {
                when (nextStep) {
                    StandaloneNextStep.GrantPermission -> onRequestUsbPermission()
                    StandaloneNextStep.Journal ->
                        if (navigation.currentRoute != AppRoute.Logs) openLog()
                }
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
            // Exactly one haptic per terminal result; Queued/Running never buzz, and the
            // token guard keeps ticks within the same state from repeating it.
            // Success/cancelled get a light tick; failure/partial keep the strong buzz
            // so the outcome is distinguishable without looking at the screen.
            val feedback = when (operation.state) {
                OperationState.Completed,
                OperationState.Cancelled,
                -> HapticFeedbackType.TextHandleMove
                OperationState.Failed,
                OperationState.Partial,
                -> HapticFeedbackType.LongPress
                OperationState.Queued,
                OperationState.Running,
                -> null
            }
            if (feedback != null && token != terminalHapticToken) {
                haptic.performHapticFeedback(feedback)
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
                            onShowSnackbar = { message ->
                                shellScope.launch { snackbarHostState.showSnackbar(message) }
                            },
                        )
                    }
                }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentAlignment = Alignment.TopCenter,
                ) {
                    Column(
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .fillMaxHeight()
                            .widthIn(max = 840.dp)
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
                                    // Fixed-height bar: cap the label font scale so
                                    // text does not clip at system fontScale 2.0.
                                    val density = LocalDensity.current
                                    CompositionLocalProvider(
                                        LocalDensity provides Density(
                                            density.density,
                                            navigationTabLabelFontScale(density.fontScale),
                                        ),
                                    ) {
                                        Text(
                                            text = entry.tab.title(),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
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
                        val journalEntries = journalFlow?.collectAsStateWithLifecycle()?.value ?: emptyList()
                        Surface(
                            color = MaterialTheme.colorScheme.background,
                            modifier = Modifier
                                .fillMaxSize()
                                .windowInsetsPadding(WindowInsets.safeDrawing)
                                .pointerInput(Unit) { detectTapGestures { } },
                        ) {
                            LogScreen(
                                entries = journalEntries,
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
                        decision.imagePaths.forEach { path ->
                            Text(
                                text = path,
                                style = MaterialTheme.typography.labelSmall.monoTnum(),
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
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
                deviceIdentity = state.device?.identity,
                actionsEnabled = state.actionsReady,
                onReplace = { onIntent(UiIntent.ConfirmDecision(generation)) },
                onCancel = { onIntent(UiIntent.DismissDecision) },
            )
        is PendingDecision.VentoyApply ->
            VentoyApplyDecisionDialog(
                plan = decision.plan,
                deviceIdentity = state.device?.identity,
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
    deviceIdentity: String?,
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
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                if (deviceIdentity != null) {
                    item(key = "device-identity") {
                        Text(
                            text = deviceIdentity,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                item(key = "destination") {
                    Text(
                        text = destinationText,
                            style = MaterialTheme.typography.labelSmall,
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
                        style = MaterialTheme.typography.labelSmall.monoTnum(),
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
                        .heightIn(max = AppDialogBodyMaxHeight),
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
                                MaterialTheme.typography.labelSmall.monoTnum()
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
    val unknownLabel = stringResource(R.string.ui_polish7_unknown)
    val startLba = remember(binding.startLba, unknownLabel) { binding.startLba?.toString() ?: unknownLabel }
    val sectorCount = remember(binding.sectorCount, unknownLabel) {
        binding.sectorCount?.toString() ?: unknownLabel
    }
    val body = stringResource(
        R.string.efi_confirm_body,
        targetName,
        binding.device.identity,
        startLba,
        sectorCount,
    )
    // AppFormDialog owns the scrolling body inside the adaptive 92% panel: a long
    // device identity or partition name at a large font scale scrolls instead of
    // pushing the actions off a short window.
    AppFormDialog(
        onDismissRequest = { onIntent(UiIntent.DismissDecision) },
        dismissOnClickOutside = true,
        title = { AppDialogTitle(stringResource(R.string.efi_confirm_title)) },
        confirmButton = {
            AppDialogActionButton(
                text = stringResource(R.string.action_confirm),
                onClick = {
                    if (valid) onIntent(UiIntent.ConfirmDecision(generation))
                },
                enabled = valid,
                destructive = true,
            )
        },
        dismissButton = {
            AppDialogActionButton(
                text = stringResource(R.string.action_cancel),
                onClick = { onIntent(UiIntent.DismissDecision) },
            )
        },
    ) {
        Text(text = body, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun BatchConflictDecisionDialog(
    conflict: FilesConflict,
    onIntent: (UiIntent) -> Unit,
) {
    val replaceEnabled = remember(conflict) { !conflict.isDirectory && conflict.replaceFileAvailable }
    val pathDisplay = remember(conflict) { filesBatchConflictPathDisplay(conflict) }
    val bodyText = stringResource(R.string.import_overwrite_body)
    val replaceHintText = stringResource(R.string.files_saf_replace_unavailable_hint)
    val message =
        remember(bodyText, pathDisplay, replaceHintText, conflict) {
            if (conflict.replaceFileAvailable) {
                "$bodyText\n$pathDisplay"
            } else {
                "$bodyText\n$pathDisplay\n$replaceHintText"
            }
        }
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
 * Hosted by [AppListDialog] so the panel height adapts to the window (92% cap, footer
 * always visible) instead of a fixed-height alert body that can leave the screen on
 * short landscape windows.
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
    val statusLine = state.statusMessage?.localized()
    val statusAlreadyShown = statusLine != null && facts?.result == statusLine
    val running = op?.state == OperationState.Running || op?.state == OperationState.Queued
    // Closing a finished operation retires it; a running one only hides the dialog so
    // the active bar and cancel action stay reachable.
    val closeAndRetire: () -> Unit = {
        op?.takeIf { it.state.isTerminal() }?.let { onIntent(UiIntent.OperationCleared(it.token)) }
        onDismiss()
    }
    AppListDialog(
        onDismissRequest = closeAndRetire,
        dismissOnClickOutside = true,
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
                text = closeLabel,
                onClick = closeAndRetire,
            )
        },
    ) {
        facts?.let { current ->
            if (running) {
                current.progress?.takeIf { it.isNotBlank() }?.let { progress ->
                    item(key = "progress") {
                        Text(
                            text = progress,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            // TalkBack hears the spoken ETA, not the clock digits.
                            modifier = Modifier.clearAndSetSemantics {
                                contentDescription = current.progressSpoken ?: progress
                            },
                        )
                    }
                }
            }
            current.readback?.takeIf { it.isNotBlank() }?.let { readback ->
                item(key = "readback") {
                    Text(
                        text = readback,
                        style = MaterialTheme.typography.bodySmall,
                        color = current.readbackTone.contentColor(),
                    )
                }
            }
            current.result?.takeIf { it.isNotBlank() }?.let { result ->
                item(key = "result") {
                    Text(
                        text = result,
                        style = MaterialTheme.typography.bodySmall,
                        color = current.resultTone.contentColor(),
                    )
                }
            }
        }
        if (!statusAlreadyShown && statusLine != null) {
            item(key = "status") {
                Text(
                    text = statusLine,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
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
            shape = MaterialTheme.shapes.medium,
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            contentColor = MaterialTheme.colorScheme.onSurface,
            actionContentColor = MaterialTheme.colorScheme.primary,
            dismissActionContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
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
    val rowStyle = MaterialTheme.typography.labelSmall.monoTnum()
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
    entries: List<JournalEntry>,
    focusRequester: FocusRequester,
    onBack: () -> Unit,
    onIntent: (UiIntent) -> Unit,
    onExportTrace: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val lines = remember(entries) { entries.map { it.line } }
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
                    .semantics { heading(); liveRegion = LiveRegionMode.Polite },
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
                    // Clearing the whole journal is destructive even though it only
                    // opens a confirmation: keep the error accent outside the dialog.
                    tint = if (lines.isNotEmpty()) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.38f)
                    },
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
                    // Stable id survives ring-buffer head drops; index would rebind rows.
                    key = { index -> entries[index].id },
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
                val logClipLabel = stringResource(R.string.clipboard_log_label)
                AppDialogActionButton(
                    text = stringResource(R.string.log_copy_confirm),
                    onClick = {
                        confirmCopy = false
                        val clipboard =
                            context.getSystemService(ClipboardManager::class.java)
                        clipboard?.setPrimaryClip(
                            ClipData.newPlainText(logClipLabel, logClipboardText(lines)),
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
