package usb.ui

import androidx.compose.animation.core.animateFloatAsState
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.provider.Settings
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
    /** Notified on every user toggle; lets hosts react (e.g. scroll the section into view). */
    onExpandedChange: ((Boolean) -> Unit)? = null,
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
                    onExpandedChange?.invoke(expanded)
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
    val selectedLabel = options.firstOrNull { it.first == selected }?.second
        ?: stringResource(R.string.polish6_not_selected)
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
                MaterialTheme.typography.bodySmall.monoTnum()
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

/** Canonical monospace value treatment shared by every numeric/path site. */
internal fun androidx.compose.ui.text.TextStyle.monoTnum(): androidx.compose.ui.text.TextStyle = copy(
    fontFamily = FontFamily.Monospace,
    fontWeight = FontWeight.SemiBold,
    fontFeatureSettings = "tnum",
)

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
                    style = MaterialTheme.typography.bodySmall,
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
        modifier = modifier.fillMaxWidth(),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** Centered icon-badge empty state shared by list screens; [action] sits under the text. */
@Composable
internal fun CenteredEmptyState(
    glyph: Glyph,
    text: String,
    modifier: Modifier = Modifier,
    action: @Composable () -> Unit = {},
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
        ) {
            GlyphIcon(
                glyph = glyph,
                size = 24.dp,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(12.dp),
            )
        }
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        action()
    }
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
    reconnectEnabled: Boolean = true,
) {
    val context = LocalContext.current
    Column(
        modifier = modifier.padding(vertical = 8.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        GlyphIcon(Glyph.Usb, size = 48.dp)
        Text(
            stringResource(if (ejected) R.string.usb_ejected_title else R.string.usb_empty_title),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.semantics { heading() },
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
                ).forEach { line ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        GlyphIcon(
                            glyph = Glyph.Check,
                            size = 16.dp,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(top = 3.dp),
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
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        GlyphIcon(
                            glyph = Glyph.Warning,
                            size = 18.dp,
                            tint = MaterialTheme.colorScheme.error,
                        )
                        Text(
                            text = stringResource(R.string.usb_empty_bot_note),
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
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
                enabled = reconnectEnabled,
                modifier = Modifier.padding(top = 12.dp),
            ) {
                Text(stringResource(R.string.files_reconnect_usb))
            }
        } else if (presence == DevicePresence.PermissionRequired) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Button(
                    onClick = onRequestPermission,
                    modifier = Modifier.padding(top = 12.dp),
                ) {
                    Text(stringResource(R.string.usb_empty_grant))
                }
                Text(
                    text = stringResource(R.string.usb_empty_permission_denied_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp),
                )
                TextButton(
                    onClick = {
                        val intent = Intent(
                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.fromParts("package", context.packageName, null),
                        )
                        try {
                            context.startActivity(intent)
                        } catch (_: ActivityNotFoundException) {
                            context.startActivity(Intent(Settings.ACTION_SETTINGS))
                        }
                    },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.usb_empty_app_settings))
                }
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
    reconnectEnabled: Boolean = true,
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
                    reconnectEnabled = reconnectEnabled,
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
                    style = MaterialTheme.typography.headlineSmall,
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
                        Text(text = block, style = MaterialTheme.typography.bodyMedium)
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
    /** Warning triangle: unsupported-transport and caution notices. */
    Warning,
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
    Glyph.Warning -> AppGlyph.Warning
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
