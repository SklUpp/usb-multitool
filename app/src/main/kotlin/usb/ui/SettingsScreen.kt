package usb.ui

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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import usb.multitool.R

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SettingsScreen(
    state: AppUiState,
    versionName: String?,
    onIntent: (UiIntent) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    /** Four-state appearance mode; [onSelectThemeMode] persists the explicit choice. */
    themeMode: AppThemeMode,
    onSelectThemeMode: (AppThemeMode) -> Unit,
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
            if (state.deviceBusy) {
                Text(
                    text = stringResource(R.string.settings_performance_busy_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            SettingsPerformance(enabled = !state.deviceBusy)
            // The backup folder is chosen where backups run (Diagnostics) so the two
            // screens cannot disagree about the current grant.
            Md3SectionCard(
                title = stringResource(R.string.settings_about_title),
                initiallyExpanded = false,
            ) {
                val uriHandler = androidx.compose.ui.platform.LocalUriHandler.current
                Text(
                    text = versionName?.let { stringResource(R.string.app_version_label, it) }
                        ?: stringResource(R.string.app_version_unknown),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = stringResource(R.string.about_license),
                    style = MaterialTheme.typography.bodySmall,
                )
                androidx.compose.foundation.layout.Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    androidx.compose.material3.TextButton(
                        onClick = { uriHandler.openUri("https://www.gnu.org/licenses/gpl-3.0.html") },
                    ) { Text(stringResource(R.string.about_open_license)) }
                    androidx.compose.material3.TextButton(
                        onClick = { uriHandler.openUri("https://github.com/SklUpp/usb-multitool") },
                    ) { Text(stringResource(R.string.about_source)) }
                }
                Text(
                    text = stringResource(R.string.about_third_party),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = stringResource(R.string.about_privacy),
                    style = MaterialTheme.typography.bodySmall,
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
    themeMode: AppThemeMode,
    onSelectThemeMode: (AppThemeMode) -> Unit,
) {
    Md3SectionCard(title = stringResource(R.string.settings_appearance_title)) {
        // Four modes do not fit a segmented row at RU lengths; a dropdown keeps the
        // current mode readable and each option full width.
        ExposedChoiceDropdown(
            options = AppThemeMode.entries.map { it to themeModeLabel(it) },
            selected = themeMode,
            onSelect = onSelectThemeMode,
            label = stringResource(R.string.theme_label),
        )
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
private fun languageName(language: AppLanguage): String = when (language) {
    AppLanguage.System -> stringResource(R.string.language_system)
    AppLanguage.Russian -> stringResource(R.string.language_russian)
    AppLanguage.English -> stringResource(R.string.language_english)
}

@Composable
private fun themeModeLabel(mode: AppThemeMode): String = when (mode) {
    AppThemeMode.System -> stringResource(R.string.theme_system)
    AppThemeMode.Light -> stringResource(R.string.theme_light)
    AppThemeMode.Dark -> stringResource(R.string.theme_dark)
    // Product name, not prose: AMOLED is written the same in every supported locale.
    AppThemeMode.Amoled -> "AMOLED"
}

