package usb.ui

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import usb.multitool.R

/** One source chooser for all config/image files. Caller closes state before callbacks. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ConfigSourceSheet(
    title: String,
    onStick: () -> Unit,
    onPhone: () -> Unit,
    onDismiss: () -> Unit,
    defaultPath: String? = null,
    onDefault: (() -> Unit)? = null,
    stickEnabled: Boolean = true,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        tonalElevation = 1.dp,
    ) {
        // Stable keys and a ceiling keep the sheet usable at fontScale 2.0 and let the
        // list stay lazy if more sources appear later.
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 420.dp),
            contentPadding = PaddingValues(bottom = 24.dp),
        ) {
            item(key = "title") {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleLarge,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .padding(horizontal = 24.dp, vertical = 8.dp)
                        .semantics { heading() },
                )
            }
            if (defaultPath != null && onDefault != null) {
                item(key = "default") {
                    PopupChoiceBlock(enabled = stickEnabled, onClick = onDefault) {
                        ListItem(
                            headlineContent = { Text(stringResource(R.string.config_use_default)) },
                            supportingContent = {
                                Text(
                                    text = defaultPath,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                            leadingContent = {
                                Icon(
                                    painterResource(R.drawable.ic_pick_file_usb_duotone),
                                    contentDescription = null,
                                )
                            },
                            colors = androidx.compose.material3.ListItemDefaults.colors(
                                containerColor = androidx.compose.ui.graphics.Color.Transparent,
                            ),
                        )
                    }
                }
            }
            item(key = "stick") {
                PopupChoiceBlock(enabled = stickEnabled, onClick = onStick) {
                    ListItem(
                        headlineContent = { Text(stringResource(R.string.raw_choose_stick)) },
                        supportingContent = if (stickEnabled) null else {
                            { Text(stringResource(R.string.ventoy_pick_stick_unavailable)) }
                        },
                        leadingContent = {
                            Icon(painterResource(R.drawable.ic_pick_file_usb_duotone), contentDescription = null)
                        },
                        colors = androidx.compose.material3.ListItemDefaults.colors(
                            containerColor = androidx.compose.ui.graphics.Color.Transparent,
                        ),
                    )
                }
            }
            item(key = "phone") {
                PopupChoiceBlock(onClick = onPhone) {
                    ListItem(
                        headlineContent = { Text(stringResource(R.string.raw_choose_phone)) },
                        leadingContent = {
                            Icon(painterResource(R.drawable.ic_pick_file_phone_duotone), contentDescription = null)
                        },
                        colors = androidx.compose.material3.ListItemDefaults.colors(
                            containerColor = androidx.compose.ui.graphics.Color.Transparent,
                        ),
                    )
                }
            }
        }
    }
}
