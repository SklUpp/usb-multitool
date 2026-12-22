package usb.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.runtime.toMutableStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.navigation3.runtime.NavKey
import usb.multitool.R
import usb.ventoy.VentoySettingsSource

/**
 * Navigation 3 destination keys. [MainTabs] is the work shell; every other key is a real
 * back-stack entry with predictive back handled by [androidx.navigation3.ui.NavDisplay].
 */
sealed interface AppRoute : NavKey {
    data object MainTabs : AppRoute
    data object Settings : AppRoute
    data object Logs : AppRoute
    data object SmartDetails : AppRoute
    data object VentoyPlugins : AppRoute
    data object VentoyMokGuide : AppRoute
}

/** Stable id for [rememberSaveable] persistence of the navigation stack. */
internal fun AppRoute.persistenceId(): String = when (this) {
    AppRoute.MainTabs -> "main"
    AppRoute.Settings -> "settings"
    AppRoute.Logs -> "logs"
    AppRoute.SmartDetails -> "smart"
    AppRoute.VentoyPlugins -> "ventoy_plugins"
    AppRoute.VentoyMokGuide -> "ventoy_mok"
}

/** Inverse of [persistenceId]; unknown ids are dropped on restore. */
internal fun appRouteFromPersistenceId(id: String): AppRoute? = when (id) {
    "main" -> AppRoute.MainTabs
    "settings" -> AppRoute.Settings
    "logs" -> AppRoute.Logs
    "smart" -> AppRoute.SmartDetails
    "ventoy_plugins" -> AppRoute.VentoyPlugins
    "ventoy_mok" -> AppRoute.VentoyMokGuide
    else -> null
}

/** True when [route] must cover the tab shell and hide the navigation suite. */
internal fun AppRoute.overlaysShell(): Boolean = this != AppRoute.MainTabs

/** Push [route] once; re-selecting the current top is a no-op. */
internal fun MutableList<AppRoute>.openRoute(route: AppRoute) {
    if (lastOrNull() == route) return
    add(route)
}

/** Pop one route; the root [AppRoute.MainTabs] is never removed. */
internal fun MutableList<AppRoute>.popRoute() {
    if (size > 1) removeAt(lastIndex)
}

/**
 * Pop every overlay back to the work shell. Selecting a work tab never leaves a route
 * beneath it, so the back stack has exactly one root when tab content is visible.
 */
internal fun MutableList<AppRoute>.popToRootRoute() {
    while (size > 1) removeAt(lastIndex)
}

/**
 * One saveable owner of the shell's return memory: the Navigation 3 back stack, the last
 * real work tab, and the tab/token pair that started a running operation. Saving them
 * together keeps system Back, the Diagnostics return and operation-status restore from
 * disagreeing across configuration change and process death.
 */
@Stable
internal class ShellNavigationMemory(
    routes: List<AppRoute> = listOf(AppRoute.MainTabs),
    initialLastWorkTab: ShellTab = ShellTab.Files,
    initialOperationOriginTab: ShellTab? = null,
    initialOperationOriginToken: String? = null,
    /** True only for instances rebuilt by [ShellNavigationMemorySaver] after process death. */
    val wasRestored: Boolean = false,
) {
    /** Navigation 3 stack. Always non-empty; [AppRoute.MainTabs] stays at the root. */
    val routes: SnapshotStateList<AppRoute> = routes.toMutableStateList()

    /** Last work tab the user actually browsed; Diagnostics is a read-only detour. */
    var lastWorkTab by mutableStateOf(initialLastWorkTab)
        private set

    var operationOriginTab by mutableStateOf(initialOperationOriginTab)
        private set

    var operationOriginToken by mutableStateOf(initialOperationOriginToken)
        private set

    val currentRoute: AppRoute
        get() = routes.lastOrNull() ?: AppRoute.MainTabs

    /**
     * Return target while a read-only screen is open: the running operation's origin wins,
     * otherwise the last browsed work tab.
     */
    val readOnlyReturn: ShellTab
        get() = operationOriginTab ?: lastWorkTab

    fun push(route: AppRoute) {
        routes.openRoute(route)
    }

    fun pop() {
        routes.popRoute()
    }

    fun popToRoot() {
        routes.popToRootRoute()
    }

    /** Files, Ventoy and Partitions are return points; Diagnostics and Settings are not. */
    fun rememberVisibleTab(tab: ShellTab) {
        if (tab == ShellTab.Files || tab == ShellTab.Ventoy || tab == ShellTab.Partitions) {
            lastWorkTab = tab
        }
    }

    /**
     * One origin rule: clearing happens only once the device is unlocked, a new operation
     * token adopts the visible tab, and an already-restored origin survives a recreated
     * composition until a different token arrives.
     */
    fun trackOperation(locked: Boolean, token: String?, visibleTab: ShellTab) {
        if (!locked) {
            operationOriginTab = null
            operationOriginToken = null
            return
        }
        if (token == null || token == operationOriginToken) return
        if (operationOriginToken != null || operationOriginTab == null) {
            operationOriginTab = visibleTab
        }
        operationOriginToken = token
    }
}

/** Saver for [ShellNavigationMemory]; empty strings mean "absent". */
internal val ShellNavigationMemorySaver = listSaver<ShellNavigationMemory, String>(
    save = { memory ->
        listOf(
            memory.lastWorkTab.name,
            memory.operationOriginTab?.name.orEmpty(),
            memory.operationOriginToken.orEmpty(),
        ) + memory.routes.map { it.persistenceId() }
    },
    restore = { values ->
        ShellNavigationMemory(
            routes = values.drop(3)
                .mapNotNull { appRouteFromPersistenceId(it) }
                .ifEmpty { listOf(AppRoute.MainTabs) },
            initialLastWorkTab = values.getOrNull(0)
                ?.let(::workTabFromName) ?: ShellTab.Files,
            initialOperationOriginTab = values.getOrNull(1)?.let(::workTabFromName),
            initialOperationOriginToken = values.getOrNull(2)?.takeIf { it.isNotEmpty() },
            wasRestored = true,
        )
    },
)

private fun workTabFromName(name: String?): ShellTab? =
    ShellTab.entries.firstOrNull { it.name == name && it.isWorkTab }

/** Shared secondary-route top bar: title, back, no status-bar inset (shell already pads). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RouteTopAppBar(
    title: String,
    onBack: () -> Unit,
) {
    val backLabel = stringResource(R.string.settings_back)
    TopAppBar(
        title = {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.semantics { heading() },
            )
        },
        // Long route titles (SMART, plugins, MOK) must not clip at large font scales.
        expandedHeight = adaptiveTopAppBarHeight(),
        navigationIcon = {
            IconButton(
                onClick = onBack,
                modifier = Modifier
                    .size(48.dp)
                    .semantics { contentDescription = backLabel },
            ) { GlyphIcon(Glyph.ChevronLeft) }
        },
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = MaterialTheme.colorScheme.surface,
        ),
        windowInsets = WindowInsets(0, 0, 0, 0),
    )
}

/**
 * SMART full table. Summary facts come from [AppUiState.smartResult]; Pipe 3 may feed raw
 * ATA rows through `SmartOutcome.attributeRows(extra)` when its telemetry exposes them.
 */
@Composable
internal fun SmartDetailsRoute(
    state: AppUiState,
    onIntent: (UiIntent) -> Unit,
    onBack: () -> Unit,
    onExport: (DiagnosticsExportFormat) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    var exportOpen by rememberSaveable { mutableStateOf(false) }
    val result = state.smartResult
    val rows = remember(result) { result?.attributeRows().orEmpty() }
    val healthSummary = remember(result) { result?.healthSummary() }
    Surface(
        color = MaterialTheme.colorScheme.background,
        modifier = modifier.fillMaxSize(),
    ) {
        Column(Modifier.fillMaxSize()) {
            RouteTopAppBar(
                title = stringResource(R.string.smart_full_table_title),
                onBack = onBack,
            )
            if (rows.isEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(
                        12.dp,
                        Alignment.CenterVertically,
                    ),
                ) {
                    AppIcon(
                        glyph = AppGlyph.Table,
                        contentDescription = null,
                        modifier = Modifier.size(40.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = stringResource(R.string.smart_export_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                    FilledTonalButton(
                        onClick = { onIntent(UiIntent.StartSmartRead) },
                        enabled = state.actionsEnabled,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
                    ) { Text(stringResource(R.string.smart_read_start)) }
                    if (!state.actionsEnabled) {
                        Text(
                            text = smartDisabledActionReason(state),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(
                        start = 16.dp,
                        end = 16.dp,
                        top = 12.dp,
                        bottom = 24.dp,
                    ),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    healthSummary?.let { summary ->
                        item(key = "smart-health-summary", contentType = "summary") {
                            SmartHealthSummaryCard(summary)
                        }
                    }
                    items(
                        rows,
                        key = { it.id + it.name },
                        contentType = { "smart-attribute" },
                    ) { row ->
                        Surface(
                            shape = MaterialTheme.shapes.small,
                            color = MaterialTheme.colorScheme.surfaceContainer,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text(
                                    text = smartRowLabel(row),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Text(
                                    text = smartAttributeValue(row),
                                    style = MaterialTheme.typography.bodyMedium.copy(
                                        fontFamily = FontFamily.Monospace,
                                    ),
                                )
                                row.note?.takeIf { it.isNotBlank() }?.let { note ->
                                    Text(
                                        text = note,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                row.status?.let {
                                    Text(
                                        text = smartStatusLabel(it),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                    item(key = "export") {
                        FilledTonalButton(
                            onClick = { exportOpen = true },
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp),
                        ) { Text(stringResource(R.string.smart_export_title)) }
                    }
                }
            }
        }
    }
    if (exportOpen) {
        DiagnosticsExportDialog(
            onDismiss = { exportOpen = false },
            titleRes = R.string.smart_export_title,
            onExport = { format ->
                exportOpen = false
                onExport(format)
            },
        )
    }
}

@Composable
private fun SmartHealthSummaryCard(summary: SmartHealthSummary) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = stringResource(R.string.smart_health_title),
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.semantics { heading() },
            )
            summary.temperatureCelsius?.let { celsius ->
                SmartHealthRow(
                    label = stringResource(R.string.smart_health_temperature),
                    value = stringResource(
                        R.string.smart_health_temperature_value,
                        celsius,
                    ),
                )
            }
            summary.powerOnHours?.let { hours ->
                SmartHealthRow(
                    label = stringResource(R.string.smart_health_hours),
                    value = stringResource(R.string.smart_health_hours_value, hours),
                )
            }
            summary.remainingLifePercent?.let { percent ->
                SmartHealthRow(
                    label = stringResource(R.string.smart_health_life),
                    value = stringResource(R.string.smart_health_life_value, percent),
                )
            }
            if (summary.criticalCount > 0) {
                SmartHealthRow(
                    label = stringResource(R.string.smart_health_critical),
                    value = summary.criticalCount.toString(),
                    color = MaterialTheme.colorScheme.error,
                )
            }
            if (summary.warningCount > 0) {
                SmartHealthRow(
                    label = stringResource(R.string.smart_health_warnings),
                    value = summary.warningCount.toString(),
                    color = MaterialTheme.colorScheme.tertiary,
                )
            }
            if (summary.criticalCount == 0 && summary.warningCount == 0) {
                Text(
                    text = stringResource(R.string.smart_health_normal),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}

@Composable
private fun SmartHealthRow(
    label: String,
    value: String,
    color: Color = MaterialTheme.colorScheme.onSurface,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            color = color,
        )
    }
}

/** Why the SMART read action is off right now; presence alone would say "Ready" after eject/busy. */
@Composable
private fun smartDisabledActionReason(state: AppUiState): String = when {
    state.ejectInFlight || state.deviceBusy ->
        UiMessage.Key(UiMessageKey.WaitForOperation).localized()
    state.ejected ->
        UiMessage.Key(UiMessageKey.EjectRescanRequired).localized()
    else -> UiReducer.presenceMessage(state.presence).localized()
}

/**
 * One export chooser for diagnostics and SMART tables. The Activity owns the SAF
 * CreateDocument launcher; this dialog only picks the format.
 */
@Composable
internal fun DiagnosticsExportDialog(
    onDismiss: () -> Unit,
    titleRes: Int = R.string.vd_diag_export_title,
    onExport: (DiagnosticsExportFormat) -> Unit = {},
) {
    var format by remember { mutableStateOf(DiagnosticsExportFormat.Txt) }
    val txtLabel = stringResource(R.string.smart_export_txt)
    val jsonLabel = stringResource(R.string.smart_export_json)
    val csvLabel = stringResource(R.string.smart_export_csv)
    val options = remember(txtLabel, jsonLabel, csvLabel) {
        listOf(
            DiagnosticsExportFormat.Txt to txtLabel,
            DiagnosticsExportFormat.Json to jsonLabel,
            DiagnosticsExportFormat.Csv to csvLabel,
        )
    }
    val selectedLabel = when (format) {
        DiagnosticsExportFormat.Txt -> txtLabel
        DiagnosticsExportFormat.Json -> jsonLabel
        DiagnosticsExportFormat.Csv -> csvLabel
    }
    val warningText = stringResource(
        if (format == DiagnosticsExportFormat.Txt) {
            R.string.vd_diag_export_serial_warning
        } else {
            R.string.vd_diag_export_warning_plain
        },
    )
    val confirmLabel = stringResource(
        R.string.vd_diag_export_confirm_format,
        selectedLabel,
    )
    AppAlertDialog(
        onDismissRequest = onDismiss,
        title = { AppDialogTitle(stringResource(titleRes)) },
        text = {
            AppDialogScrollBody(maxHeight = 360.dp, spacing = 12.dp) {
                CompactChoice(
                    options = options,
                    selected = format,
                    onSelect = { format = it },
                )
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        AppIcon(
                            glyph = AppGlyph.Warning,
                            contentDescription = null,
                            modifier = Modifier.size(20.dp),
                            tint = MaterialTheme.colorScheme.tertiary,
                        )
                        Text(
                            text = warningText,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        },
        confirmButton = {
            AppDialogActionButton(
                text = confirmLabel,
                onClick = {
                    onExport(format)
                    onDismiss()
                },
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

private const val VentoyMokCertPath = "VTOYEFI/ENROLL_THIS_KEY_IN_MOKMANAGER.cer"

@Composable
private fun MokStepCard(text: String) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
        )
    }
}

/** Secure Boot MOK enrollment guide; static, non-destructive, no disk access. */
@Composable
internal fun VentoyMokGuideRoute(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val copyPathLabel = stringResource(R.string.ventoy_mok_copy_path)
    Surface(
        color = MaterialTheme.colorScheme.background,
        modifier = modifier.fillMaxSize(),
    ) {
        Column(Modifier.fillMaxSize()) {
            RouteTopAppBar(
                title = stringResource(R.string.ventoy_mok_title),
                onBack = onBack,
            )
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                SelectionContainer {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(
                            text = stringResource(R.string.ventoy_mok_intro),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        MokStepCard(stringResource(R.string.ventoy_mok_step_1))
                        MokStepCard(stringResource(R.string.ventoy_mok_step_2))
                        MokStepCard(stringResource(R.string.ventoy_mok_step_3))
                        Surface(
                            shape = MaterialTheme.shapes.medium,
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text(
                                    text = stringResource(R.string.dialog_mok_note_heading),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.semantics { heading() },
                                )
                                Text(
                                    text = stringResource(R.string.ventoy_mok_note),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 14.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.settings_routes_mok_path_label),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            SelectionContainer {
                                Text(
                                    text = VentoyMokCertPath,
                                    style = MaterialTheme.typography.bodyMedium.copy(
                                        fontFamily = FontFamily.Monospace,
                                    ),
                                )
                            }
                        }
                        val mokPathClipLabel = stringResource(R.string.settings_routes_mok_path_label)
                        IconButton(
                            onClick = {
                                context.getSystemService(ClipboardManager::class.java)
                                    ?.setPrimaryClip(
                                        ClipData.newPlainText(
                                            mokPathClipLabel,
                                            VentoyMokCertPath,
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
                                .semantics { contentDescription = copyPathLabel },
                        ) {
                            GlyphIcon(
                                glyph = Glyph.Copy,
                                size = 20.dp,
                                tint = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Snapshot state for the plugin editor, held in one stable object so a keystroke only
 * invalidates the edited section and the save bar instead of the whole route column.
 */
@Stable
private class VentoyPluginDraftState(
    private val themeFileState: MutableState<String>,
    private val menuAliasImageState: MutableState<String>,
    private val menuAliasLabelState: MutableState<String>,
    private val autoMemdiskImageState: MutableState<String>,
    private val injectionImageState: MutableState<String>,
    private val injectionArchiveState: MutableState<String>,
    private val removeThemeState: MutableState<Boolean>,
    private val removeMenuAliasState: MutableState<Boolean>,
    private val removeAutoMemdiskState: MutableState<Boolean>,
    private val removeInjectionState: MutableState<Boolean>,
    private val baselineState: MutableState<VentoyPluginSettings>,
) {
    var themeFile by themeFileState
    var menuAliasImage by menuAliasImageState
    var menuAliasLabel by menuAliasLabelState
    var autoMemdiskImage by autoMemdiskImageState
    var injectionImage by injectionImageState
    var injectionArchive by injectionArchiveState
    var removeTheme by removeThemeState
    var removeMenuAlias by removeMenuAliasState
    var removeAutoMemdisk by removeAutoMemdiskState
    var removeInjection by removeInjectionState
    var savedBaseline by baselineState

    val draft: VentoyPluginSettings by derivedStateOf {
        VentoyPluginSettings(
            themeFile = themeFile.trim(),
            menuAliasImage = menuAliasImage.trim(),
            menuAliasLabel = menuAliasLabel.trim(),
            autoMemdiskImage = autoMemdiskImage.trim(),
            injectionImage = injectionImage.trim(),
            injectionArchive = injectionArchive.trim(),
            removeTheme = removeTheme,
            removeMenuAlias = removeMenuAlias,
            removeAutoMemdisk = removeAutoMemdisk,
            removeInjection = removeInjection,
        )
    }
    val draftEmpty: Boolean by derivedStateOf { draft.isEmpty }
    val menuAliasHalfFilled: Boolean by derivedStateOf {
        !removeMenuAlias && menuAliasImage.isBlank() != menuAliasLabel.isBlank()
    }
    val injectionHalfFilled: Boolean by derivedStateOf {
        !removeInjection && injectionImage.isBlank() != injectionArchive.isBlank()
    }
    val removesAnySection: Boolean by derivedStateOf {
        removeTheme || removeMenuAlias || removeAutoMemdisk || removeInjection
    }
    val draftDirty: Boolean by derivedStateOf { draft != savedBaseline }
}

/**
 * Extended ventoy.json plugin editor. Save emits [UiEffect.SaveVentoyPlugins]; the host merges
 * the filled sections into `/ventoy/ventoy.json` and leaves every other key untouched.
 */
@Composable
internal fun VentoyPluginsRoute(
    state: AppUiState,
    onIntent: (UiIntent) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // Drafts belong to one stick: a detach/attach must not carry values typed for stick A
    // into a save on stick B, where the fields are non-blank and prefill would skip them.
    val draftKey = state.device?.attachGeneration
    val themeFileState = rememberSaveable(draftKey) {
        mutableStateOf(state.ventoyPlugins.themeFile)
    }
    val menuAliasImageState = rememberSaveable(draftKey) {
        mutableStateOf(state.ventoyPlugins.menuAliasImage)
    }
    val menuAliasLabelState = rememberSaveable(draftKey) {
        mutableStateOf(state.ventoyPlugins.menuAliasLabel)
    }
    val autoMemdiskImageState = rememberSaveable(draftKey) {
        mutableStateOf(state.ventoyPlugins.autoMemdiskImage)
    }
    val injectionImageState = rememberSaveable(draftKey) {
        mutableStateOf(state.ventoyPlugins.injectionImage)
    }
    val injectionArchiveState = rememberSaveable(draftKey) {
        mutableStateOf(state.ventoyPlugins.injectionArchive)
    }
    val removeThemeState = rememberSaveable(draftKey) { mutableStateOf(false) }
    val removeMenuAliasState = rememberSaveable(draftKey) { mutableStateOf(false) }
    val removeAutoMemdiskState = rememberSaveable(draftKey) { mutableStateOf(false) }
    val removeInjectionState = rememberSaveable(draftKey) { mutableStateOf(false) }
    // Saved draft baseline: starts from state.ventoyPlugins, then tracks each file read
    // and successful Save so Back only prompts when the visible draft really changed.
    val baselineState = remember(draftKey) {
        mutableStateOf(
            state.ventoyPlugins.copy(
                removeTheme = false,
                removeMenuAlias = false,
                removeAutoMemdisk = false,
                removeInjection = false,
            ),
        )
    }
    val draftState = remember(
        themeFileState, menuAliasImageState, menuAliasLabelState,
        autoMemdiskImageState, injectionImageState, injectionArchiveState,
        removeThemeState, removeMenuAliasState, removeAutoMemdiskState,
        removeInjectionState, baselineState,
    ) {
        VentoyPluginDraftState(
            themeFileState, menuAliasImageState, menuAliasLabelState,
            autoMemdiskImageState, injectionImageState, injectionArchiveState,
            removeThemeState, removeMenuAliasState, removeAutoMemdiskState,
            removeInjectionState, baselineState,
        )
    }
    var removeConfirmOpen by remember { mutableStateOf(false) }
    var discardConfirm by remember(draftKey) { mutableStateOf(false) }
    // The host always edits the default /ventoy/ventoy.json; a custom global settings
    // source must not look as if these fields belong to it.
    val editsDefaultFile = state.ventoySettingsSource == VentoySettingsSource.Default
    val sections = state.ventoyPluginSections
    val sectionsLoaded =
        sections != null && !state.ventoyPluginSectionsLoading &&
            state.ventoyPluginSectionsError == null
    // Keys = attachment and cache epoch only; the reducer ignores a second load while one
    // is in flight, and a save/detach bumps the epoch so the editor re-reads by itself.
    val pluginDevice = state.device
    LaunchedEffect(
        state.presence,
        pluginDevice?.identity,
        pluginDevice?.attachGeneration,
        state.ventoyCacheEpoch,
    ) {
        if (state.presence == DevicePresence.Ready && pluginDevice != null) {
            onIntent(UiIntent.LoadVentoyPluginSections)
        }
    }
    // Prefill only empty drafts so a re-read never overwrites what the user typed. The
    // revision key makes an unchanged file's re-read fill blanks again.
    LaunchedEffect(state.ventoyPluginSectionsRevision) {
        val loaded = sections ?: return@LaunchedEffect
        // After a successful deletion the re-read has no such section: drop the flag so the
        // fields become editable again instead of staying disabled for the visit.
        // A deleted section is gone from the re-read; clear both the flag and the stale
        // draft value, otherwise the next Save silently writes the section back.
        if (!loaded.hasTheme) {
            if (draftState.removeTheme) draftState.themeFile = ""
            draftState.removeTheme = false
        }
        if (loaded.menuAlias.isEmpty()) {
            if (draftState.removeMenuAlias) {
                draftState.menuAliasImage = ""
                draftState.menuAliasLabel = ""
            }
            draftState.removeMenuAlias = false
        }
        if (loaded.autoMemdisk.isEmpty()) {
            if (draftState.removeAutoMemdisk) draftState.autoMemdiskImage = ""
            draftState.removeAutoMemdisk = false
        }
        if (loaded.injection.isEmpty()) {
            if (draftState.removeInjection) {
                draftState.injectionImage = ""
                draftState.injectionArchive = ""
            }
            draftState.removeInjection = false
        }
        if (draftState.themeFile.isBlank()) draftState.themeFile = loaded.themeFile.orEmpty()
        loaded.menuAlias.firstOrNull()?.let { alias ->
            if (draftState.menuAliasImage.isBlank()) draftState.menuAliasImage = alias.imagePath
            if (draftState.menuAliasLabel.isBlank()) draftState.menuAliasLabel = alias.alias
        }
        loaded.autoMemdisk.firstOrNull()?.let { image ->
            if (draftState.autoMemdiskImage.isBlank()) draftState.autoMemdiskImage = image
        }
        loaded.injection.firstOrNull()?.let { injection ->
            if (draftState.injectionImage.isBlank()) draftState.injectionImage = injection.imagePath
            if (draftState.injectionArchive.isBlank()) {
                draftState.injectionArchive = injection.archivePath
            }
        }
        draftState.savedBaseline = VentoyPluginSettings(
            themeFile = loaded.themeFile.orEmpty().trim(),
            menuAliasImage = loaded.menuAlias.firstOrNull()?.imagePath.orEmpty().trim(),
            menuAliasLabel = loaded.menuAlias.firstOrNull()?.alias.orEmpty().trim(),
            autoMemdiskImage = loaded.autoMemdisk.firstOrNull().orEmpty().trim(),
            injectionImage = loaded.injection.firstOrNull()?.imagePath.orEmpty().trim(),
            injectionArchive = loaded.injection.firstOrNull()?.archivePath.orEmpty().trim(),
        )
    }
    val draftDirty = draftState.draftDirty
    fun requestBack() {
        if (draftState.draftDirty) discardConfirm = true else onBack()
    }
    fun submitSave() {
        val submitted = draftState.draft
        // The reducer makes this draft the saved baseline; mirror it locally so Back
        // stays quiet until the post-save re-read refreshes the file baseline.
        draftState.savedBaseline = submitted
        onIntent(UiIntent.SaveVentoyPlugins(submitted))
    }
    BackHandler(enabled = draftDirty && !discardConfirm) {
        discardConfirm = true
    }
    val reloadLabel = stringResource(R.string.vd_plugins_reload)
    Surface(
        color = MaterialTheme.colorScheme.background,
        modifier = modifier.fillMaxSize(),
    ) {
        Column(Modifier.fillMaxSize()) {
            RouteTopAppBar(
                title = stringResource(R.string.ventoy_plugins_title),
                onBack = ::requestBack,
            )
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = stringResource(R.string.vd_plugins_intro),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (!editsDefaultFile) {
                    Text(
                        text = stringResource(R.string.vd_plugins_source_guard),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            when {
                                state.ventoyPluginSectionsError != null -> Text(
                                    text = stringResource(
                                        R.string.vd_plugins_read_failed,
                                        state.ventoyPluginSectionsError,
                                    ),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error,
                                )
                                state.ventoyPluginSectionsLoading -> Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(16.dp),
                                        strokeWidth = 2.dp,
                                    )
                                    Text(
                                        text = stringResource(R.string.vd_plugins_read_loading),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                                sections != null -> {
                                    Text(
                                        text = stringResource(
                                            R.string.vd_plugins_existing,
                                            sections.themeFile?.takeIf { it.isNotBlank() }
                                                ?: stringResource(R.string.polish6_no_theme),
                                            sections.menuAlias.size,
                                            sections.autoMemdisk.size,
                                            sections.injection.size,
                                        ),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Text(
                                        text = stringResource(R.string.vd_plugins_prefill_note),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                // Busy keeps the summary above and re-reads after the operation
                                // bumps the epoch; only a stick that cannot be read says so.
                                isUsbDetached(state.presence) ||
                                    pluginDevice == null ||
                                    state.presence == DevicePresence.PermissionRequired -> Text(
                                    text = stringResource(R.string.vd_plugins_not_ready),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                else -> Text(
                                    text = stringResource(R.string.vd_plugins_read_loading),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        IconButton(
                            onClick = { onIntent(UiIntent.LoadVentoyPluginSections) },
                            enabled = !state.ventoyPluginSectionsLoading,
                            modifier = Modifier
                                .size(48.dp)
                                .semantics { contentDescription = reloadLabel },
                        ) {
                            GlyphIcon(glyph = Glyph.Refresh, size = 20.dp)
                        }
                    }
                }
                PluginThemeSection(draftState, sections)
                PluginMenuAliasSection(draftState, sections)
                PluginAutoMemdiskSection(draftState, sections)
                PluginInjectionSection(draftState, sections)
            }
            HorizontalDivider(
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
            )
            PluginSaveBar(
                draftState = draftState,
                actionsEnabled = state.actionsEnabled,
                editsDefaultFile = editsDefaultFile,
                sectionsLoaded = sectionsLoaded,
                onSave = {
                    if (draftState.removesAnySection) removeConfirmOpen = true
                    else submitSave()
                },
            )
        }
    }
    if (removeConfirmOpen) {
        PluginRemoveConfirmDialog(
            draftState = draftState,
            onDismiss = { removeConfirmOpen = false },
            onConfirm = {
                removeConfirmOpen = false
                submitSave()
            },
        )
    }
    if (discardConfirm) {
        PluginDiscardConfirmDialog(
            onDiscard = {
                discardConfirm = false
                onBack()
            },
            onStay = { discardConfirm = false },
        )
    }
}

@Composable
private fun PluginThemeSection(
    draftState: VentoyPluginDraftState,
    sections: VentoyPluginSectionsUi?,
) {
    val focusManager = LocalFocusManager.current
    val themeFile = draftState.themeFile
    val removeTheme = draftState.removeTheme
    SectionCard(
        title = stringResource(R.string.settings_routes_plugins_theme_title),
        subtitle = stringResource(R.string.settings_routes_plugins_theme_desc),
        collapsible = false,
    ) {
        OutlinedTextField(
            value = themeFile,
            onValueChange = { draftState.themeFile = it },
            label = { Text(stringResource(R.string.ventoy_plugins_theme)) },
            singleLine = true,
            enabled = !removeTheme,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
            keyboardActions = KeyboardActions(
                onNext = { focusManager.moveFocus(FocusDirection.Down) },
            ),
            modifier = Modifier.fillMaxWidth(),
        )
        if (removeTheme || sections?.hasTheme == true) {
            SwitchRow(
                label = stringResource(R.string.vd_plugins_remove_theme),
                checked = removeTheme,
                onCheckedChange = { draftState.removeTheme = it },
            )
        }
    }
}

@Composable
private fun PluginMenuAliasSection(
    draftState: VentoyPluginDraftState,
    sections: VentoyPluginSectionsUi?,
) {
    val focusManager = LocalFocusManager.current
    val menuAliasImage = draftState.menuAliasImage
    val menuAliasLabel = draftState.menuAliasLabel
    val removeMenuAlias = draftState.removeMenuAlias
    val halfFilled = draftState.menuAliasHalfFilled
    SectionCard(
        title = stringResource(R.string.ventoy_plugins_menu_alias),
        subtitle = stringResource(R.string.settings_routes_plugins_menu_alias_desc),
        collapsible = false,
    ) {
        OutlinedTextField(
            value = menuAliasImage,
            onValueChange = { draftState.menuAliasImage = it },
            label = { Text(stringResource(R.string.vd_plugins_menu_alias_image_label)) },
            placeholder = { Text(stringResource(R.string.ventoy_plugins_image_hint)) },
            isError = halfFilled,
            supportingText = if (halfFilled) {
                { Text(stringResource(R.string.vd_plugins_menu_alias_half)) }
            } else {
                null
            },
            singleLine = true,
            enabled = !removeMenuAlias,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
            keyboardActions = KeyboardActions(
                onNext = { focusManager.moveFocus(FocusDirection.Down) },
            ),
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = menuAliasLabel,
            onValueChange = { draftState.menuAliasLabel = it },
            label = { Text(stringResource(R.string.vd_plugins_menu_alias_text_label)) },
            placeholder = { Text(stringResource(R.string.ventoy_plugins_label_hint)) },
            isError = halfFilled,
            singleLine = true,
            enabled = !removeMenuAlias,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
            keyboardActions = KeyboardActions(
                onNext = { focusManager.moveFocus(FocusDirection.Down) },
            ),
            modifier = Modifier.fillMaxWidth(),
        )
        if (removeMenuAlias || sections?.menuAlias.orEmpty().isNotEmpty()) {
            val count = sections?.menuAlias.orEmpty().size
            SwitchRow(
                label = stringResource(R.string.vd_plugins_remove_menu_alias, count),
                checked = removeMenuAlias,
                onCheckedChange = { draftState.removeMenuAlias = it },
            )
        }
    }
}

@Composable
private fun PluginAutoMemdiskSection(
    draftState: VentoyPluginDraftState,
    sections: VentoyPluginSectionsUi?,
) {
    val focusManager = LocalFocusManager.current
    val autoMemdiskImage = draftState.autoMemdiskImage
    val removeAutoMemdisk = draftState.removeAutoMemdisk
    SectionCard(
        title = stringResource(R.string.settings_routes_plugins_auto_memdisk_title),
        subtitle = stringResource(R.string.settings_routes_plugins_auto_memdisk_desc),
        collapsible = false,
    ) {
        OutlinedTextField(
            value = autoMemdiskImage,
            onValueChange = { draftState.autoMemdiskImage = it },
            label = { Text(stringResource(R.string.vd_plugins_auto_memdisk_image_label)) },
            placeholder = { Text(stringResource(R.string.ventoy_plugins_image_hint)) },
            singleLine = true,
            enabled = !removeAutoMemdisk,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
            keyboardActions = KeyboardActions(
                onNext = { focusManager.moveFocus(FocusDirection.Down) },
            ),
            modifier = Modifier.fillMaxWidth(),
        )
        if (removeAutoMemdisk || sections?.autoMemdisk.orEmpty().isNotEmpty()) {
            val count = sections?.autoMemdisk.orEmpty().size
            SwitchRow(
                label = stringResource(R.string.vd_plugins_remove_auto_memdisk, count),
                checked = removeAutoMemdisk,
                onCheckedChange = { draftState.removeAutoMemdisk = it },
            )
        }
    }
}

@Composable
private fun PluginInjectionSection(
    draftState: VentoyPluginDraftState,
    sections: VentoyPluginSectionsUi?,
) {
    val focusManager = LocalFocusManager.current
    val injectionImage = draftState.injectionImage
    val injectionArchive = draftState.injectionArchive
    val removeInjection = draftState.removeInjection
    val halfFilled = draftState.injectionHalfFilled
    SectionCard(
        title = stringResource(R.string.ventoy_plugins_injection),
        subtitle = stringResource(R.string.settings_routes_plugins_injection_desc),
        collapsible = false,
    ) {
        OutlinedTextField(
            value = injectionImage,
            onValueChange = { draftState.injectionImage = it },
            label = { Text(stringResource(R.string.vd_plugins_injection_image_label)) },
            placeholder = { Text(stringResource(R.string.ventoy_plugins_image_hint)) },
            isError = halfFilled,
            supportingText = if (halfFilled) {
                { Text(stringResource(R.string.vd_plugins_injection_half)) }
            } else {
                null
            },
            singleLine = true,
            enabled = !removeInjection,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
            keyboardActions = KeyboardActions(
                onNext = { focusManager.moveFocus(FocusDirection.Down) },
            ),
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = injectionArchive,
            onValueChange = { draftState.injectionArchive = it },
            label = { Text(stringResource(R.string.vd_plugins_injection_archive_label)) },
            placeholder = { Text(stringResource(R.string.ventoy_plugins_archive_hint)) },
            isError = halfFilled,
            singleLine = true,
            enabled = !removeInjection,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus() }),
            modifier = Modifier.fillMaxWidth(),
        )
        if (removeInjection || sections?.injection.orEmpty().isNotEmpty()) {
            val count = sections?.injection.orEmpty().size
            SwitchRow(
                label = stringResource(R.string.vd_plugins_remove_injection, count),
                checked = removeInjection,
                onCheckedChange = { draftState.removeInjection = it },
            )
        }
    }
}

@Composable
private fun PluginSaveBar(
    draftState: VentoyPluginDraftState,
    actionsEnabled: Boolean,
    editsDefaultFile: Boolean,
    sectionsLoaded: Boolean,
    onSave: () -> Unit,
) {
    val blockedByHalfField = draftState.menuAliasHalfFilled || draftState.injectionHalfFilled
    val draftEmpty = draftState.draftEmpty
    val draftDirty = draftState.draftDirty
    val saveEnabled = actionsEnabled && editsDefaultFile && sectionsLoaded &&
        !draftEmpty && !blockedByHalfField
    val saveDisabledReason = when {
        !editsDefaultFile ->
            stringResource(R.string.settings_routes_plugins_save_disabled_custom_source)
        !actionsEnabled ->
            stringResource(R.string.settings_routes_plugins_save_disabled_device)
        !sectionsLoaded ->
            stringResource(R.string.settings_routes_plugins_save_disabled_not_read)
        blockedByHalfField ->
            stringResource(R.string.settings_routes_plugins_save_disabled_half)
        draftEmpty ->
            stringResource(R.string.settings_routes_plugins_save_disabled_empty)
        else -> null
    }
    // Save stays visible above the keyboard; a disabled button always names why.
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (saveDisabledReason != null) {
                Text(
                    text = saveDisabledReason,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (blockedByHalfField) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            } else if (draftDirty) {
                Text(
                    text = stringResource(R.string.settings_routes_plugins_dirty),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            // A group that is half filled would silently drop one side in ventoy.json;
            // name the missing half in the field's supporting text and keep Save
            // disabled instead of guessing.
            FilledTonalButton(
                onClick = onSave,
                enabled = saveEnabled,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.ventoy_plugins_save))
            }
        }
    }
}

@Composable
private fun PluginRemoveConfirmDialog(
    draftState: VentoyPluginDraftState,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    val removeTheme = draftState.removeTheme
    val removeMenuAlias = draftState.removeMenuAlias
    val removeAutoMemdisk = draftState.removeAutoMemdisk
    val removeInjection = draftState.removeInjection
    val themeLabel = stringResource(R.string.vd_plugins_section_theme)
    val menuAliasLabel = stringResource(R.string.vd_plugins_section_menu_alias)
    val autoMemdiskLabel = stringResource(R.string.vd_plugins_section_auto_memdisk)
    val injectionLabel = stringResource(R.string.vd_plugins_section_injection)
    val removedText = remember(
        removeTheme, removeMenuAlias, removeAutoMemdisk, removeInjection,
        themeLabel, menuAliasLabel, autoMemdiskLabel, injectionLabel,
    ) {
        buildList {
            if (removeTheme) add(themeLabel)
            if (removeMenuAlias) add(menuAliasLabel)
            if (removeAutoMemdisk) add(autoMemdiskLabel)
            if (removeInjection) add(injectionLabel)
        }.joinToString(", ")
    }
    AppAlertDialog(
        onDismissRequest = onDismiss,
        title = { AppDialogTitle(stringResource(R.string.vd_plugins_remove_confirm_title)) },
        text = {
            AppDialogScrollBody {
                Text(
                    text = stringResource(
                        R.string.vd_plugins_remove_confirm_text,
                        removedText,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        },
        confirmButton = {
            AppDialogActionButton(
                text = stringResource(R.string.vd_plugins_remove_confirm_action),
                onClick = onConfirm,
                destructive = true,
            )
        },
        dismissButton = {
            AppDialogActionButton(
                text = stringResource(R.string.vd_plugins_remove_cancel),
                onClick = onDismiss,
            )
        },
    )
}

@Composable
private fun PluginDiscardConfirmDialog(
    onDiscard: () -> Unit,
    onStay: () -> Unit,
) {
    AppAlertDialog(
        onDismissRequest = onStay,
        title = { AppDialogTitle(stringResource(R.string.editor_discard_title)) },
        text = {
            AppDialogScrollBody {
                Text(
                    text = stringResource(R.string.editor_discard_body),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        },
        confirmButton = {
            AppDialogActionButton(
                text = stringResource(R.string.editor_discard_confirm),
                onClick = onDiscard,
                destructive = true,
            )
        },
        dismissButton = {
            AppDialogActionButton(
                text = stringResource(R.string.editor_discard_stay),
                onClick = onStay,
            )
        },
    )
}

@Composable
private fun smartAttributeValue(row: SmartAttributeRow): String {
    val current = row.current ?: return row.value
    val worst = row.worst ?: current
    val threshold = row.threshold
    return if (threshold != null) {
        stringResource(R.string.smart_attr_value_threshold, current, worst, threshold)
    } else {
        stringResource(R.string.smart_attr_value, current, worst)
    }
}

/** Localized label for the fixed SMART summary rows; raw ATA rows keep the catalog label. */
@Composable
private fun smartRowLabel(row: SmartAttributeRow): String {
    val res = when (row.id) {
        "model" -> R.string.smart_row_model
        "serial" -> R.string.smart_row_serial
        "firmware" -> R.string.smart_row_firmware
        "availability" -> R.string.smart_row_availability
        "attributes" -> R.string.smart_row_attributes
        "reallocated" -> R.string.smart_row_reallocated
        "checksum" -> R.string.smart_row_checksum
        "detail" -> R.string.smart_row_detail
        else -> return row.name
    }
    return stringResource(res)
}

@Composable
private fun smartStatusLabel(status: String): String = when (status) {
    "Normal" -> stringResource(R.string.smart_status_normal)
    "Warning" -> stringResource(R.string.smart_status_warning)
    "Critical" -> stringResource(R.string.smart_status_critical)
    else -> status
}
