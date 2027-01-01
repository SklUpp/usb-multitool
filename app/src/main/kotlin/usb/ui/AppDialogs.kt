package usb.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AlertDialogDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import usb.multitool.R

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
        // Single IME owner for alert dialogs: callers must not add their own
        // imePadding to the modifier, or the inset is applied twice.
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
