package usb.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import usb.multitool.R

private const val GplLicenseUrl = "https://www.gnu.org/licenses/gpl-3.0.html"
private const val SourceCodeUrl = "https://github.com/SklUpp/usb-multitool"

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
        RouteTopAppBar(
            title = stringResource(R.string.settings_title_screen),
            onBack = onBack,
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
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.settings_performance_busy_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
            PerformanceSettingsSection(enabled = !state.deviceBusy)
            val debuggable = (androidx.compose.ui.platform.LocalContext.current.applicationInfo.flags and
                android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0
            if (debuggable) {
                SectionCard(title = stringResource(R.string.settings_demo_title)) {
                    SwitchRow(
                        label = stringResource(R.string.settings_demo_enable),
                        checked = state.demoMode,
                        onCheckedChange = { onIntent(UiIntent.SetDemoMode(it)) },
                        enabled = !state.deviceBusy,
                        hint = stringResource(R.string.settings_demo_hint),
                    )
                }
            }
            // The backup folder is chosen where backups run (Diagnostics) so the two
            // screens cannot disagree about the current grant.
            SectionCard(
                title = stringResource(R.string.settings_about_title),
                initiallyExpanded = false,
            ) {
                val uriHandler = androidx.compose.ui.platform.LocalUriHandler.current
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = versionName?.let { stringResource(R.string.app_version_label, it) }
                            ?: stringResource(R.string.app_version_unknown),
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Text(
                        text = stringResource(R.string.about_license),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    AboutLinkRow(
                        label = stringResource(R.string.about_open_license),
                        onClick = { uriHandler.openUri(GplLicenseUrl) },
                    )
                    AboutLinkRow(
                        label = stringResource(R.string.about_source),
                        onClick = { uriHandler.openUri(SourceCodeUrl) },
                    )
                }
                HorizontalDivider(
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                )
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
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
}

@Composable
private fun SettingsAppearance(
    state: AppUiState,
    onIntent: (UiIntent) -> Unit,
    themeMode: AppThemeMode,
    onSelectThemeMode: (AppThemeMode) -> Unit,
) {
    SectionCard(title = stringResource(R.string.settings_appearance_title)) {
        // Four modes do not fit a segmented row at RU lengths; a dropdown keeps the
        // current mode readable and each option full width.
        ExposedChoiceDropdown(
            options = AppThemeMode.entries.map { it to themeModeLabel(it) },
            selected = themeMode,
            onSelect = onSelectThemeMode,
            label = stringResource(R.string.theme_label),
            enabled = !state.deviceBusy,
        )
        ExposedChoiceDropdown(
            options = AppLanguage.entries.map { it to languageName(it) },
            selected = state.language,
            onSelect = { onIntent(UiIntent.SetLanguage(it)) },
            label = stringResource(R.string.language_label),
            enabled = !state.deviceBusy,
        )
    }
}

/** Full-width tonal link row: one link per line, readable at long RU labels. */
@Composable
private fun AboutLinkRow(
    label: String,
    onClick: () -> Unit,
) {
    val shape = MaterialTheme.shapes.small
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
                .clickable(role = Role.Button, onClick = onClick)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
        }
    }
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

