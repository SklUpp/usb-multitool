package usb.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

/**
 * Rounded choice plate used by bottom-sheet and dialog option lists.
 *
 * The plate is a tonal [Card] driven by `selectable`/`toggleable`, so selection, ripple and
 * the screen-reader state come from the same Material semantics instead of a hand-built
 * clickable [androidx.compose.material3.Surface] plus manual semantics.
 */
@Composable
internal fun PopupChoiceBlock(
    selected: Boolean = false,
    enabled: Boolean = true,
    role: Role = Role.Button,
    onClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val toggleableRole = role == Role.Checkbox || role == Role.Switch
    val interaction = when {
        onClick == null -> Modifier
        toggleableRole -> Modifier.toggleable(
            value = selected,
            enabled = enabled,
            role = role,
            onValueChange = { onClick() },
        )
        // Only an actual choice publishes selected state; plain action rows must not be
        // announced as "not selected" by TalkBack.
        role == Role.RadioButton -> Modifier.selectable(
            selected = selected,
            enabled = enabled,
            role = role,
            onClick = onClick,
        )
        else -> Modifier.clickable(
            enabled = enabled,
            role = role,
            onClick = onClick,
        )
    }
    Card(
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(
            containerColor = when {
                !enabled -> MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.45f)
                selected -> MaterialTheme.colorScheme.secondaryContainer
                else -> MaterialTheme.colorScheme.surfaceContainerHigh
            },
            contentColor = if (selected) {
                MaterialTheme.colorScheme.onSecondaryContainer
            } else {
                MaterialTheme.colorScheme.onSurface
            },
        ),
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .clip(MaterialTheme.shapes.large)
            .then(interaction),
    ) {
        content()
    }
}
