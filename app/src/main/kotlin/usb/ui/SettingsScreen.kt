package usb.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import usb.multitool.R

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SettingsScreen(
    state: AppUiState,
    versionName: String?,
    onIntent: (UiIntent) -> Unit,
    onBack: () -> Unit,
    onPickBackupFolder: () -> Unit,
    modifier: Modifier = Modifier,
    /**
     * Optional four-state appearance mode. When both this and [onSelectThemeMode] are supplied
     * the screen renders a segmented picker; otherwise it keeps the legacy dark/light toggle
     * driven by [UiIntent.ToggleTheme].
     */
    themeMode: AppThemeMode? = null,
    onSelectThemeMode: ((AppThemeMode) -> Unit)? = null,
) {
    Column(modifier = modifier.fillMaxSize()) {
        val backLabel = stringResource(R.string.settings_back)
        TopAppBar(
            expandedHeight = adaptiveTopAppBarHeight(),
            title = { Text(stringResource(R.string.settings_title_screen)) },
            navigationIcon = {
                IconButton(
                    onClick = onBack,
                    modifier = Modifier
                        .size(48.dp)
                        .semantics { contentDescription = backLabel },
                ) { AppIcon(AppGlyph.ChevronLeft, contentDescription = null) }
            },
            colors = TopAppBarDefaults.topAppBarColors(
                containerColor = MaterialTheme.colorScheme.surface,
            ),
            // Scaffold already applied safeDrawing; a second status-bar inset would gap
            // the title below the main DeviceHeader.
            windowInsets = WindowInsets(0, 0, 0, 0),
        )
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SettingsAppearance(
                state = state,
                onIntent = onIntent,
                themeMode = themeMode,
                onSelectThemeMode = onSelectThemeMode,
            )
            SettingsPerformance(enabled = !state.deviceBusy)
            SettingsBackups(
                state = state,
                onPickBackupFolder = onPickBackupFolder,
            )
            Md3SectionCard(title = stringResource(R.string.settings_about_title)) {
                Text(
                    text = versionName?.let { stringResource(R.string.app_version_label, it) }
                        ?: stringResource(R.string.app_version_unknown),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsAppearance(
    state: AppUiState,
    onIntent: (UiIntent) -> Unit,
    themeMode: AppThemeMode?,
    onSelectThemeMode: ((AppThemeMode) -> Unit)?,
) {
    Md3SectionCard(title = stringResource(R.string.settings_appearance_title)) {
        if (themeMode != null && onSelectThemeMode != null) {
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                val modes = AppThemeMode.entries
                modes.forEachIndexed { index, mode ->
                    SegmentedButton(
                        selected = mode == themeMode,
                        onClick = { onSelectThemeMode(mode) },
                        shape = SegmentedButtonDefaults.itemShape(index = index, count = modes.size),
                        label = {
                            Text(
                                text = themeModeLabel(mode),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                    )
                }
            }
        } else {
            SettingRow(
                label = stringResource(R.string.theme_label),
                value = themeLabel(state.darkTheme),
                onClick = { onIntent(UiIntent.ToggleTheme) },
            )
        }
        ExposedChoiceDropdown(
            options = AppLanguage.entries.map { it to languageName(it) },
            selected = state.language,
            onSelect = { onIntent(UiIntent.SetLanguage(it)) },
            label = stringResource(R.string.language_label),
        )
    }
}

@Composable
private fun SettingsPerformance(enabled: Boolean) {
    PerformanceSettingsSection(enabled = enabled)
}

@Composable
private fun SettingsBackups(
    state: AppUiState,
    onPickBackupFolder: () -> Unit,
) {
    Md3SectionCard(title = stringResource(R.string.diagnostics_backups_title)) {
        Text(
            text = state.backupFolderUri?.let(::normalizedRestorePath)
                ?: stringResource(R.string.diagnostics_backup_folder_none),
            style = MaterialTheme.typography.bodyMedium,
            softWrap = true,
            color = if (state.backupFolderUri != null && !state.backupFolderUsable) {
                MaterialTheme.colorScheme.error
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
        )
        if (state.backupFolderUri != null && !state.backupFolderUsable) {
            Text(
                text = stringResource(R.string.msg_backup_folder_permission_lost),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
        SettingRow(
            label = stringResource(
                if (state.backupFolderUri == null) R.string.diagnostics_pick_folder
                else R.string.diagnostics_change_folder,
            ),
            value = "",
            onClick = onPickBackupFolder,
        )
    }
}

@Composable
private fun SettingRow(
    label: String,
    value: String,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    ListItem(
        headlineContent = {
            Text(text = label, softWrap = true)
        },
        trailingContent = if (value.isNotBlank()) {
            {
                Text(
                    text = value,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.End,
                    softWrap = true,
                )
            }
        } else {
            null
        },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.small)
            .then(
                if (enabled) {
                    Modifier.clickable(role = Role.Button, onClick = onClick)
                } else {
                    Modifier
                },
            ),
    )
}

@Composable
private fun languageName(language: AppLanguage): String = when (language) {
    AppLanguage.System -> stringResource(R.string.language_system)
    AppLanguage.Russian -> stringResource(R.string.language_russian)
    AppLanguage.English -> stringResource(R.string.language_english)
}

@Composable
private fun themeModeLabel(mode: AppThemeMode): String = when (mode) {
    AppThemeMode.System -> stringResource(R.string.language_system)
    AppThemeMode.Light -> stringResource(R.string.theme_light)
    AppThemeMode.Dark -> stringResource(R.string.theme_dark)
    // Product name, not prose: AMOLED is written the same in every supported locale.
    AppThemeMode.Amoled -> "AMOLED"
}

@Composable
private fun themeLabel(darkTheme: Boolean): String =
    if (darkTheme) stringResource(R.string.theme_dark) else stringResource(R.string.theme_light)
