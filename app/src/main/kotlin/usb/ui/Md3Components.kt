package usb.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import usb.multitool.R

/**
 * Every icon the shell renders, mapped one-to-one onto a Material Symbols Rounded vector in
 * `res/drawable/ic_sym_*.xml`. Keeping the resource on the enum means no screen draws an icon
 * with `Canvas`, and a glyph can never drift between tabs.
 */
internal enum class AppGlyph(@DrawableRes val res: Int) {
    Folder(R.drawable.ic_sym_folder),
    File(R.drawable.ic_sym_file),
    Iso(R.drawable.ic_sym_iso),
    Usb(R.drawable.ic_sym_usb),
    Shield(R.drawable.ic_sym_shield),
    Info(R.drawable.ic_sym_info),
    Check(R.drawable.ic_sym_check),
    Scan(R.drawable.ic_sym_scan),
    Copy(R.drawable.ic_sym_copy),
    Table(R.drawable.ic_sym_table),
    Pulse(R.drawable.ic_sym_pulse),
    Add(R.drawable.ic_sym_add),
    ArrowUp(R.drawable.ic_sym_arrow_up),
    Refresh(R.drawable.ic_sym_refresh),
    NewFolder(R.drawable.ic_sym_new_folder),
    Download(R.drawable.ic_sym_download),
    Edit(R.drawable.ic_sym_edit),
    Delete(R.drawable.ic_sym_delete),
    ChevronDown(R.drawable.ic_sym_chevron_down),
    ChevronUp(R.drawable.ic_sym_chevron_up),
    ChevronLeft(R.drawable.ic_sym_chevron_left),
    ChevronRight(R.drawable.ic_sym_chevron_right),
    Search(R.drawable.ic_sym_search),
    Close(R.drawable.ic_sym_close),
    Stop(R.drawable.ic_sym_stop),
    List(R.drawable.ic_sym_list),
    MoreVert(R.drawable.ic_sym_more_vert),
    Visibility(R.drawable.ic_sym_visibility),
    VisibilityOff(R.drawable.ic_sym_visibility_off),
    Package(R.drawable.ic_sym_package),
    Cloud(R.drawable.ic_sym_cloud),
    Play(R.drawable.ic_sym_play),
    Settings(R.drawable.ic_sym_settings),
    Warning(R.drawable.ic_sym_warning),
    Lock(R.drawable.ic_sym_lock),
    Upload(R.drawable.ic_sym_upload),
    Sort(R.drawable.ic_sym_sort),
    Filter(R.drawable.ic_sym_filter),
    Share(R.drawable.ic_sym_share),
    SwapHoriz(R.drawable.ic_sym_swap_horiz),
    Wrench(R.drawable.ic_sym_wrench),
}

/**
 * One Material 3 [Icon] for every app glyph. [contentDescription] is passed straight through:
 * icon-only buttons get their label here, decorative icons pass `null` and rely on the
 * surrounding text.
 */
@Composable
internal fun AppIcon(
    glyph: AppGlyph,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    tint: Color = LocalContentColor.current,
) {
    Icon(
        painter = painterResource(glyph.res),
        contentDescription = contentDescription,
        tint = tint,
        modifier = modifier,
    )
}

/**
 * Native M3 section card: a tonal [Card] whose header is a [ListItem] and whose body is the
 * caller's column. Replaces the hand-rolled `Surface` + padded `Column` blocks.
 */
@Composable
internal fun Md3SectionCard(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    trailing: (@Composable () -> Unit)? = null,
    /** Section-label ink; defaults to the muted surface variant like the shell convention. */
    titleColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainer,
    collapsible: Boolean = true,
    initiallyExpanded: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    // One card implementation for the whole app; this alias keeps the M3 call sites.
    SectionCard(
        title = title,
        modifier = modifier,
        subtitle = subtitle,
        trailing = trailing,
        titleColor = titleColor,
        containerColor = containerColor,
        collapsible = collapsible,
        initiallyExpanded = initiallyExpanded,
        content = content,
    )
}

/**
 * One selectable value option across keys, raw-write targets and verify modes. Selected state
 * is unmistakable: primary container fill, thicker primary border, bold label and a check icon.
 */
@Composable
internal fun ValueChoiceChip(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        enabled = enabled,
        label = {
            Text(
                text = label,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            )
        },
        leadingIcon = if (selected) {
            {
                AppIcon(
                    glyph = AppGlyph.Check,
                    contentDescription = null,
                    tint = if (enabled) {
                        MaterialTheme.colorScheme.onPrimaryContainer
                    } else {
                        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                    },
                    modifier = Modifier.size(18.dp),
                )
            }
        } else {
            null
        },
        colors = FilterChipDefaults.filterChipColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            labelColor = MaterialTheme.colorScheme.onSurfaceVariant,
            iconColor = MaterialTheme.colorScheme.onSurfaceVariant,
            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
            selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
            selectedLeadingIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
            disabledContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            disabledLabelColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f),
            disabledLeadingIconColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f),
            disabledSelectedContainerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
        ),
        border = BorderStroke(
            width = if (selected) 2.dp else 1.dp,
            color = when {
                !enabled -> MaterialTheme.colorScheme.outlineVariant
                selected -> MaterialTheme.colorScheme.primary
                else -> MaterialTheme.colorScheme.outline
            },
        ),
        modifier = modifier.heightIn(min = 48.dp),
    )
}

/**
 * Native M3 single-choice dropdown built on [ExposedDropdownMenuBox]. Replaces the custom
 * filled-button + chevron control while keeping the same option/label contract.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun <T> ExposedChoiceDropdown(
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    label: String? = null,
) {
    var expanded by remember { mutableStateOf(false) }
    val selectedLabel = options.firstOrNull { it.first == selected }?.second
        ?: stringResource(R.string.polish6_not_selected)
    ExposedDropdownMenuBox(
        expanded = expanded,
        onExpandedChange = { if (enabled) expanded = it },
        modifier = modifier.fillMaxWidth(),
    ) {
        OutlinedTextField(
            value = selectedLabel,
            onValueChange = {},
            readOnly = true,
            enabled = enabled,
            singleLine = true,
            label = label?.let { { Text(it, maxLines = 1, overflow = TextOverflow.Ellipsis) } },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
            modifier = Modifier
                .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable, enabled = enabled)
                .fillMaxWidth(),
        )
        ExposedDropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
        ) {
            options.forEach { (value, text) ->
                DropdownMenuItem(
                    text = { Text(text) },
                    onClick = {
                        expanded = false
                        onSelect(value)
                    },
                    // Announce which option is active; the menu itself has no other cue.
                    modifier = Modifier.semantics { this.selected = value == selected },
                    contentPadding = ExposedDropdownMenuDefaults.ItemContentPadding,
                )
            }
        }
    }
}

/** Default vertical budget for a scrolling dialog body; actions always stay visible. */
internal val AppDialogBodyMaxHeight: Dp = 320.dp

/**
 * One alert-dialog title: Material 3 headline style, bounded lines and heading semantics so
 * every confirmation reads the same and TalkBack lands on it.
 */
@Composable
internal fun AppDialogTitle(
    text: String,
    modifier: Modifier = Modifier,
    maxLines: Int = 3,
) {
    Text(
        text = text,
        style = MaterialTheme.typography.headlineSmall,
        color = MaterialTheme.colorScheme.onSurface,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier.semantics { heading() },
    )
}

/**
 * Bounded, vertically scrolling dialog body. Fact blocks scroll; the acknowledgement row
 * and action buttons outside it stay reachable at large font scales.
 */
@Composable
internal fun AppDialogScrollBody(
    modifier: Modifier = Modifier,
    maxHeight: Dp = AppDialogBodyMaxHeight,
    spacing: Dp = 8.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(max = maxHeight)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(spacing),
        content = content,
    )
}

/**
 * One dialog footer action: 48 dp touch target, neutral primary text, [destructive] error
 * ink and an optional filled error-container emphasis for the highest-risk confirmation.
 */
@Composable
internal fun AppDialogActionButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    destructive: Boolean = false,
    highRisk: Boolean = false,
    emphasized: Boolean = destructive || highRisk,
    liveRegionMode: LiveRegionMode? = null,
) {
    val colors = when {
        !enabled -> ButtonDefaults.textButtonColors(
            disabledContentColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f),
        )
        highRisk -> ButtonDefaults.textButtonColors(
            containerColor = MaterialTheme.colorScheme.errorContainer,
            contentColor = MaterialTheme.colorScheme.onErrorContainer,
        )
        destructive -> ButtonDefaults.textButtonColors(
            contentColor = MaterialTheme.colorScheme.error,
        )
        else -> ButtonDefaults.textButtonColors(
            contentColor = MaterialTheme.colorScheme.primary,
        )
    }
    TextButton(
        onClick = onClick,
        enabled = enabled,
        colors = colors,
        modifier = modifier.heightIn(min = 48.dp),
    ) {
        Text(
            text = text,
            fontWeight = if (emphasized) FontWeight.Bold else FontWeight.Normal,
            modifier = if (liveRegionMode != null) {
                Modifier.semantics { liveRegion = liveRegionMode }
            } else {
                Modifier
            },
        )
    }
}

/** Shared checkbox acknowledgement row used by destructive confirmations. */
@Composable
internal fun AppDialogAckRow(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(MaterialTheme.shapes.small)
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Checkbox,
                onValueChange = onCheckedChange,
            )
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Checkbox(
            checked = checked,
            onCheckedChange = null,
            enabled = enabled,
        )
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
        )
    }
}
