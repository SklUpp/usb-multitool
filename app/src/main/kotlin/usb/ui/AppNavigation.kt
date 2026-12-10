package usb.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.navigation3.runtime.NavKey
import usb.multitool.R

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
 * Multi-drive chip: only rendered when more than one BOT drive (or a queued second drive)
 * exists. Selection is refused while an operation owns the active drive.
 */
@Composable
internal fun DeviceSwitcher(
    state: AppUiState,
    onSelectUsbDevice: (String) -> Unit,
    onDismissNotice: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val drives = state.attachedDevices
    val notice = state.secondDriveNotice
    if (drives.size <= 1 && notice == null) return
    var expanded by remember { mutableStateOf(false) }
    val activeKey = state.device?.deviceKey ?: state.device?.identity
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(bottom = 4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box(modifier = Modifier.fillMaxWidth()) {
            FilledTonalButton(
                onClick = { expanded = true },
                enabled = !state.deviceBusy,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = stringResource(R.string.device_selector_title) + ": " +
                        (state.device?.label ?: "—") + " · " +
                        stringResource(R.string.device_selector_count, drives.size),
                    maxLines = 1,
                )
            }
            DropdownMenu(
                expanded = expanded,
                onDismissRequest = { expanded = false },
                containerColor = MaterialTheme.colorScheme.surfaceContainer,
            ) {
                drives.forEach { drive ->
                    DropdownMenuItem(
                        text = {
                            Text(
                                drive.identity.displayName(LocalAppNumberLocale.current),
                                maxLines = 1,
                            )
                        },
                        enabled = drive.deviceKey != activeKey && drive.botSupported,
                        onClick = {
                            expanded = false
                            onSelectUsbDevice(drive.deviceKey)
                        },
                    )
                }
            }
        }
        notice?.let {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.second_drive_attached),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = onDismissNotice) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        }
    }
}

/** Theme mode chooser rendered inside the Settings route. */
@Composable
internal fun ThemeModeChooser(
    state: AppUiState,
    onIntent: (UiIntent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val modes = listOf(
        AppThemeMode.System to R.string.theme_mode_system,
        AppThemeMode.Dark to R.string.theme_mode_dark,
        AppThemeMode.Light to R.string.theme_mode_light,
        AppThemeMode.Amoled to R.string.theme_mode_amoled,
    )
    Column(modifier = modifier.fillMaxWidth()) {
        Text(
            text = stringResource(R.string.theme_mode_label),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.semantics { heading() },
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            modes.forEach { (mode, label) ->
                FilledTonalButton(
                    onClick = { onIntent(UiIntent.SetThemeMode(mode)) },
                    enabled = state.themeMode != mode,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(stringResource(label), maxLines = 1)
                }
            }
        }
    }
}

/** Shared secondary-route top bar: title, back, no status-bar inset (shell already pads). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RouteTopAppBar(
    title: String,
    onBack: () -> Unit,
) {
    val backLabel = stringResource(R.string.settings_back)
    TopAppBar(
        title = { Text(title) },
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
    val rows = result?.attributeRows().orEmpty()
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
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    EmptyHint(stringResource(R.string.smart_export_empty))
                    FilledTonalButton(
                        onClick = { onIntent(UiIntent.StartSmartRead) },
                        enabled = state.actionsEnabled,
                    ) { Text(stringResource(R.string.diagnostics_smart)) }
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(rows, key = { it.id + it.name }) { row ->
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(
                                    MaterialTheme.colorScheme.surfaceContainer,
                                    MaterialTheme.shapes.small,
                                )
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(row.name, style = MaterialTheme.typography.labelMedium)
                            Text(
                                text = row.value,
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    fontFamily = FontFamily.Monospace,
                                ),
                            )
                            row.status?.let {
                                Text(
                                    text = it,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                    item(key = "export") {
                        FilledTonalButton(
                            onClick = { exportOpen = true },
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text(stringResource(R.string.smart_export_title)) }
                    }
                }
            }
        }
    }
    if (exportOpen) {
        DiagnosticsExportDialog(
            onDismiss = { exportOpen = false },
            onExport = { format ->
                exportOpen = false
                onExport(format)
            },
        )
    }
}

/** Three-format export choice; the Activity owns the SAF CreateDocument launcher. */
@Composable
internal fun DiagnosticsExportDialog(
    onDismiss: () -> Unit,
    onExport: (DiagnosticsExportFormat) -> Unit = {},
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.smart_export_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                DiagnosticsExportFormat.entries.forEach { format ->
                    TextButton(
                        onClick = {
                            onExport(format)
                            onDismiss()
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            when (format) {
                                DiagnosticsExportFormat.Txt -> stringResource(R.string.smart_export_txt)
                                DiagnosticsExportFormat.Json -> stringResource(R.string.smart_export_json)
                                DiagnosticsExportFormat.Csv -> stringResource(R.string.smart_export_csv)
                            },
                        )
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}

/** Secure Boot MOK enrollment guide; static, non-destructive, no disk access. */
@Composable
internal fun VentoyMokGuideRoute(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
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
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = stringResource(R.string.ventoy_mok_intro),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    text = stringResource(R.string.ventoy_mok_step_1),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    text = stringResource(R.string.ventoy_mok_step_2),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    text = stringResource(R.string.ventoy_mok_step_3),
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontFamily = FontFamily.Monospace,
                    ),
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

/**
 * Extended ventoy.json plugin draft. Editing is local state; Apply hands the draft to the
 * reducer. Persistence is a host seam (Pipe 3 Ventoy writer) and never implicit here.
 */
@Composable
internal fun VentoyPluginsRoute(
    state: AppUiState,
    onIntent: (UiIntent) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var theme by rememberSaveable { mutableStateOf(state.ventoyPlugins.theme) }
    var menuAlias by rememberSaveable { mutableStateOf(state.ventoyPlugins.menuAlias) }
    var autoMemdisk by rememberSaveable { mutableStateOf(state.ventoyPlugins.autoMemdisk) }
    var injection by rememberSaveable { mutableStateOf(state.ventoyPlugins.injection) }
    var saved by rememberSaveable { mutableStateOf(false) }
    Surface(
        color = MaterialTheme.colorScheme.background,
        modifier = modifier.fillMaxSize(),
    ) {
        Column(Modifier.fillMaxSize()) {
            RouteTopAppBar(
                title = stringResource(R.string.ventoy_plugins_title),
                onBack = onBack,
            )
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                OutlinedTextField(
                    value = theme,
                    onValueChange = { theme = it; saved = false },
                    label = { Text(stringResource(R.string.ventoy_plugins_theme)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = menuAlias,
                    onValueChange = { menuAlias = it; saved = false },
                    label = { Text(stringResource(R.string.ventoy_plugins_menu_alias)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                ) {
                    Text(
                        text = stringResource(R.string.ventoy_plugins_auto_memdisk),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f),
                    )
                    Switch(
                        checked = autoMemdisk,
                        onCheckedChange = { autoMemdisk = it; saved = false },
                        role = Role.Switch,
                    )
                }
                OutlinedTextField(
                    value = injection,
                    onValueChange = { injection = it; saved = false },
                    label = { Text(stringResource(R.string.ventoy_plugins_injection)) },
                    singleLine = false,
                    minLines = 3,
                    modifier = Modifier.fillMaxWidth(),
                )
                FilledTonalButton(
                    onClick = {
                        onIntent(
                            UiIntent.SetVentoyPlugins(
                                VentoyPluginSettings(
                                    theme = theme.trim(),
                                    menuAlias = menuAlias.trim(),
                                    autoMemdisk = autoMemdisk,
                                    injection = injection.trim(),
                                ),
                            ),
                        )
                        saved = true
                    },
                    enabled = state.actionsEnabled,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(stringResource(R.string.ventoy_plugins_save))
                }
                if (saved) {
                    Text(
                        text = stringResource(R.string.ventoy_plugins_saved),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }
    }
}
