package usb.ui

import android.content.Context
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import java.util.Locale
import kotlinx.coroutines.flow.StateFlow
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.systemGestures
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.size
import usb.multitool.R

/** App-language locale for visible size/rate labels; US default keeps previews deterministic. */
internal val LocalAppNumberLocale = staticCompositionLocalOf { Locale.US }

/** Shared transient feedback channel owned by AppShell's SnackbarHost. */
internal val LocalAppSnackbar = staticCompositionLocalOf<(String) -> Unit> { {} }

internal fun reducedMotionEnabled(context: Context): Boolean = runCatching {
    Settings.Global.getFloat(
        context.contentResolver,
        Settings.Global.ANIMATOR_DURATION_SCALE,
        1f,
    ) == 0f
}.getOrDefault(false)

/** Live [reducedMotionEnabled] value: follows developer/accessibility changes at runtime. */
@Composable
internal fun rememberReducedMotion(context: Context): Boolean {
    var reduced by remember(context) { mutableStateOf(reducedMotionEnabled(context)) }
    DisposableEffect(context) {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                reduced = reducedMotionEnabled(context)
            }
        }
        runCatching {
            context.contentResolver.registerContentObserver(
                Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE),
                false,
                observer,
            )
        }
        onDispose {
            runCatching { context.contentResolver.unregisterContentObserver(observer) }
        }
    }
    return reduced
}


/**
 * Which tab may render its content. An open Files pick session stays mounted even when the
 * stick disappears: the reducer still owns exit/cancel, and hiding it would strand the
 * session behind a disabled header with no visible close control.
 */
@Composable
internal fun ShellTabs(
    state: AppUiState,
    onIntent: (UiIntent) -> Unit,
    onPickImage: () -> Unit,
    onPickWindowsFile: (WindowsImportKind, String?) -> Unit,
    onPickWindowsImage: (String, String) -> Unit,
    onPickVentoySettingsFile: () -> Unit,
    onRequestDownload: (FilesDownloadBinding) -> Unit,
    onRequestBatchDownload: (FilesBatchSelection) -> Unit,
    onRequestBatchUpload: () -> Unit,
    onRequestBatchUploadFolder: () -> Unit,
    onPickBackupFolder: () -> Unit,
    onPickRescueFile: () -> Unit,
    onPickRescueMap: () -> Unit,
    onPickRescueFolder: () -> Unit,
    onPickGptFile: () -> Unit,
    onStartRescueBackup: () -> Unit,
    onCreateGptCopy: () -> Unit,
    backupFolderGrantValid: () -> Boolean,
    onOpenSettings: () -> Unit,
    onRequestUsbPermission: () -> Unit = {},
    onOpenSmartDetails: () -> Unit = {},
    onOpenVentoyPlugins: () -> Unit = {},
    onOpenVentoyMokGuide: () -> Unit = {},
    ventoySection: VentoySection = VentoySection.Install,
    onVentoySectionChange: (VentoySection) -> Unit = {},
    onExportDiagnostics: (DiagnosticsExportFormat) -> Unit = {},
    versionName: String?,
    journalOpen: Boolean,
    /** Live operation samples for tab widgets that trend bytes (Ventoy download). */
    progressFlow: StateFlow<OperationProgress?>? = null,
    modifier: Modifier = Modifier,
) {
    val tabStateHolder = rememberSaveableStateHolder()
    val pickOpen = state.filesPickMode != null
    val context = LocalContext.current
    val reducedMotion = rememberReducedMotion(context)

    Box(modifier = modifier.fillMaxSize()) {
        AnimatedContent(
            targetState = state.tab,
            modifier = Modifier.fillMaxSize(),
            // Tab bodies are heavy full-screen trees; fading would keep the outgoing
            // tab composed for the animation. Swap immediately with no size animation.
            transitionSpec = {
                ContentTransform(
                    targetContentEnter = EnterTransition.None,
                    initialContentExit = ExitTransition.None,
                    sizeTransform = null,
                )
            },
            label = "tab",
        ) { target ->
            // P2: BeginFilesPick flips tab to Files and the previous tab is swapped
            // out immediately: no second full-screen tab is kept composed, so no
            // pointer, focus, semantics, gestures, or already-running handlers can
            // leak. The incoming Files picker stays interactive.
            if (pickOpen && target != ShellTab.Files) {
                Box(modifier = Modifier.fillMaxSize()) {
                }
            } else {
                // Nested presence transition: tab switches fade above;
                // USB attach/detach fades the empty state within the same tab.
                val visible = shellTabContentVisible(target, state.presence, pickOpen)
                AnimatedContent(
                    targetState = visible,
                    transitionSpec = {
                        if (reducedMotion) {
                            EnterTransition.None togetherWith ExitTransition.None
                        } else {
                            fadeIn(tween(120)) togetherWith fadeOut(tween(90))
                        }
                    },
                    label = "presence",
                ) { showContent ->
                    if (!showContent) {
                        DetachedUsbScaffold(
                            presence = state.presence,
                            onRequestPermission = onRequestUsbPermission,
                            onOpenSettings = onOpenSettings,
                            modifier = Modifier.fillMaxSize(),
                            ejected = state.ejected,
                            onRescan = { onIntent(UiIntent.RequestEjectRescan) },
                            onReconnect = { onIntent(UiIntent.ReconnectUsbVolume) },
                            reconnectEnabled = !state.reconnectInFlight,
                        )
                    } else {
                        tabStateHolder.SaveableStateProvider(target.name) {
                        when (target) {
                            ShellTab.Files -> FilesScreen(
                                state = state,
                                onIntent = onIntent,
                                journalOpen = journalOpen,
                                modifier = Modifier.fillMaxSize(),
                                onRequestDownload = onRequestDownload,
                                onRequestBatchDownload = onRequestBatchDownload,
                                onRequestBatchUpload = onRequestBatchUpload,
                                onRequestBatchUploadFolder = onRequestBatchUploadFolder,
                                onRequestDeviceImage = onPickWindowsImage,
                            )
                            ShellTab.Ventoy -> VentoyScreen(
                                state = state,
                                onIntent = onIntent,
                                modifier = Modifier.fillMaxSize(),
                                section = ventoySection,
                                onSectionChange = onVentoySectionChange,
                                onPickWindowsFile = onPickWindowsFile,
                                onPickVentoySettingsFile = onPickVentoySettingsFile,
                                onRequestUsbPermission = onRequestUsbPermission,
                                onOpenPlugins = onOpenVentoyPlugins,
                                onOpenMokGuide = onOpenVentoyMokGuide,
                                onOpenSettings = onOpenSettings,
                            )
                            ShellTab.Partitions -> PartitionsScreen(
                                state = state,
                                onIntent = onIntent,
                                modifier = Modifier.fillMaxSize(),
                                onPickImage = onPickImage,
                            )
                            ShellTab.Diagnostics -> DiagnosticsScreen(
                                state = state,
                                onIntent = onIntent,
                                modifier = Modifier.fillMaxSize(),
                                onPickBackupFolder = onPickBackupFolder,
                                onPickRescueFile = onPickRescueFile,
                                onPickRescueMap = onPickRescueMap,
                                onPickRescueFolder = onPickRescueFolder,
                                onPickGptFile = onPickGptFile,
                                onStartRescueBackup = onStartRescueBackup,
                                onCreateGptCopy = onCreateGptCopy,
                                backupFolderGrantValid = backupFolderGrantValid,
                                onOpenSmartDetails = onOpenSmartDetails,
                                onExportDiagnostics = onExportDiagnostics,
                            )
                            // Settings is a Navigation 3 route, never tab content.
                            ShellTab.Settings -> Unit
                        }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Font scale applied to navigation-bar labels. The bar keeps a fixed height, so at
 * system fontScale 2.0 full-size labels clip; capping the label's effective scale
 * keeps icon plus label inside the bar while staying legible. Pure for unit tests.
 */
internal fun navigationTabLabelFontScale(fontScale: Float): Float =
    fontScale.coerceIn(0.85f, 1.3f)

@Composable
internal fun ShellTab.title(): String =
    when (this) {
        ShellTab.Files -> stringResource(R.string.tab_files)
        ShellTab.Ventoy -> stringResource(R.string.tab_ventoy)
        ShellTab.Partitions -> stringResource(R.string.tab_partitions)
        ShellTab.Diagnostics -> stringResource(R.string.tab_diagnostics)
        ShellTab.Settings -> stringResource(R.string.settings_title_screen)
    }

@Composable
internal fun TabIcon(tab: ShellTab) {
    // Provided vector icons keep their transparency and follow the theme content color;
    // the NavigationBarItem label already exposes the tab name to accessibility services.
    Icon(
        painter = painterResource(
            when (tab) {
                ShellTab.Files -> R.drawable.ic_sym_folder
                ShellTab.Ventoy -> R.drawable.ic_sym_usb
                ShellTab.Partitions -> R.drawable.ic_sym_table
                ShellTab.Diagnostics -> R.drawable.ic_tab_diagnostics
                ShellTab.Settings -> R.drawable.ic_theme
            },
        ),
        contentDescription = null,
        tint = LocalContentColor.current,
        modifier = Modifier.size(24.dp),
    )
}
