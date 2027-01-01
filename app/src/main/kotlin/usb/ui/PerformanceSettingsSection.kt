package usb.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import usb.device.TransferTuning
import usb.diagnostics.PerformancePreferences
import usb.multitool.R
/**
 * Diagnostics performance knobs. Values live in SharedPreferences and are pushed into
 * [TransferTuning] on release; every operation snapshots them when it starts, so moving
 * a slider never resizes an in-flight transfer.
 */
@Composable
internal fun PerformanceSettingsSection(enabled: Boolean = true) {
    val context = LocalContext.current
    val prefs = remember { PerformancePreferences.prefs(context) }
    val haptic = LocalHapticFeedback.current
    var scsiChunkKib by rememberSaveable {
        mutableStateOf(
            prefs.getInt(
                PerformancePreferences.KEY_SCSI_CHUNK_KIB,
                TransferTuning.DEFAULT_SCSI_CHUNK_KIB,
            ).coerceIn(TransferTuning.MIN_SCSI_CHUNK_KIB, TransferTuning.MAX_SCSI_CHUNK_KIB),
        )
    }
    var jniCapKib by rememberSaveable {
        mutableStateOf(
            prefs.getInt(
                PerformancePreferences.KEY_JNI_CAP_KIB,
                TransferTuning.DEFAULT_JNI_CAP_KIB,
            ).coerceIn(TransferTuning.MIN_JNI_CAP_KIB, TransferTuning.MAX_JNI_CAP_KIB),
        )
    }
    var rescueCheckpointMib by rememberSaveable {
        mutableStateOf(
            prefs.getInt(
                PerformancePreferences.KEY_RESCUE_CHECKPOINT_MIB,
                TransferTuning.DEFAULT_RESCUE_CHECKPOINT_MIB,
            ).coerceIn(
                TransferTuning.MIN_RESCUE_CHECKPOINT_MIB,
                TransferTuning.MAX_RESCUE_CHECKPOINT_MIB,
            ),
        )
    }

    fun saveValues() = PerformancePreferences.save(
        context,
        scsiChunkKib = scsiChunkKib,
        jniCapKib = jniCapKib,
        rescueCheckpointMib = rescueCheckpointMib,
    )
    // Performance knobs are an expert surface: keep the card one line tall until asked.
    // SectionCard owns the collapsible header (whole row + chevron + semantics).
    SectionCard(
        title = stringResource(R.string.diagnostics_perf_title),
        initiallyExpanded = false,
        saveKey = "settings-performance",
    ) {
        PerfSlider(
            title = stringResource(R.string.diagnostics_perf_scsi_title),
            hint = stringResource(R.string.diagnostics_perf_scsi_help_body),
            value = scsiChunkKib,
            range = TransferTuning.MIN_SCSI_CHUNK_KIB..TransferTuning.MAX_SCSI_CHUNK_KIB,
            step = TransferTuning.SCSI_CHUNK_STEP_KIB,
            valueLabel = stringResource(R.string.diagnostics_perf_value_kib, scsiChunkKib),
            minLabel = stringResource(
                R.string.diagnostics_p3_perf_min,
                stringResource(R.string.diagnostics_perf_value_kib, TransferTuning.MIN_SCSI_CHUNK_KIB),
            ),
            maxLabel = stringResource(
                R.string.diagnostics_p3_perf_max,
                stringResource(R.string.diagnostics_perf_value_kib, TransferTuning.MAX_SCSI_CHUNK_KIB),
            ),
            defaultValue = TransferTuning.DEFAULT_SCSI_CHUNK_KIB,
            enabled = enabled,
            onValueChange = { scsiChunkKib = it },
            onValueChangeFinished = { saveValues() },
            onReset = {
                if (scsiChunkKib != TransferTuning.DEFAULT_SCSI_CHUNK_KIB) {
                    scsiChunkKib = TransferTuning.DEFAULT_SCSI_CHUNK_KIB
                    saveValues()
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                }
            },
        )
        HorizontalDivider(
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
        )
        PerfSlider(
            title = stringResource(R.string.diagnostics_perf_jni_title),
            hint = stringResource(R.string.diagnostics_perf_jni_help_body),
            value = jniCapKib,
            range = TransferTuning.MIN_JNI_CAP_KIB..TransferTuning.MAX_JNI_CAP_KIB,
            step = TransferTuning.JNI_CAP_STEP_KIB,
            valueLabel = stringResource(R.string.diagnostics_perf_value_kib, jniCapKib),
            minLabel = stringResource(
                R.string.diagnostics_p3_perf_min,
                stringResource(R.string.diagnostics_perf_value_kib, TransferTuning.MIN_JNI_CAP_KIB),
            ),
            maxLabel = stringResource(
                R.string.diagnostics_p3_perf_max,
                stringResource(R.string.diagnostics_perf_value_kib, TransferTuning.MAX_JNI_CAP_KIB),
            ),
            defaultValue = TransferTuning.DEFAULT_JNI_CAP_KIB,
            enabled = enabled,
            onValueChange = { jniCapKib = it },
            onValueChangeFinished = { saveValues() },
            onReset = {
                if (jniCapKib != TransferTuning.DEFAULT_JNI_CAP_KIB) {
                    jniCapKib = TransferTuning.DEFAULT_JNI_CAP_KIB
                    saveValues()
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                }
            },
        )
        HorizontalDivider(
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
        )
        PerfSlider(
            title = stringResource(R.string.diagnostics_perf_rescue_title),
            hint = stringResource(R.string.diagnostics_perf_rescue_help_body),
            value = rescueCheckpointMib,
            range =
                TransferTuning.MIN_RESCUE_CHECKPOINT_MIB..TransferTuning.MAX_RESCUE_CHECKPOINT_MIB,
            step = TransferTuning.RESCUE_CHECKPOINT_STEP_MIB,
            valueLabel = stringResource(R.string.diagnostics_perf_value_mib, rescueCheckpointMib),
            minLabel = stringResource(
                R.string.diagnostics_p3_perf_min,
                stringResource(
                    R.string.diagnostics_perf_value_mib,
                    TransferTuning.MIN_RESCUE_CHECKPOINT_MIB,
                ),
            ),
            maxLabel = stringResource(
                R.string.diagnostics_p3_perf_max,
                stringResource(
                    R.string.diagnostics_perf_value_mib,
                    TransferTuning.MAX_RESCUE_CHECKPOINT_MIB,
                ),
            ),
            defaultValue = TransferTuning.DEFAULT_RESCUE_CHECKPOINT_MIB,
            enabled = enabled,
            onValueChange = { rescueCheckpointMib = it },
            onValueChangeFinished = { saveValues() },
            onReset = {
                if (rescueCheckpointMib != TransferTuning.DEFAULT_RESCUE_CHECKPOINT_MIB) {
                    rescueCheckpointMib = TransferTuning.DEFAULT_RESCUE_CHECKPOINT_MIB
                    saveValues()
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                }
            },
        )
    }
}

@Composable
private fun PerfSlider(
    title: String,
    hint: String,
    value: Int,
    range: IntRange,
    step: Int,
    valueLabel: String,
    minLabel: String,
    maxLabel: String,
    defaultValue: Int,
    enabled: Boolean,
    onValueChange: (Int) -> Unit,
    onValueChangeFinished: () -> Unit,
    onReset: () -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    var lastHapticValue by remember { mutableStateOf(value) }
    LaunchedEffect(value) {
        lastHapticValue = value
    }
    val resetContentDescription =
        stringResource(R.string.settings_routes_perf_reset_desc, title)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    // Value Text carries the localized "title: value" pair; title stays visual-only.
                    modifier = Modifier.clearAndSetSemantics { },
                )
                val valueA11y = stringResource(
                    R.string.settings_perf_value_a11y,
                    title,
                    valueLabel,
                )
                // Value sits under the title so long titles and units never collide.
                Text(
                    text = valueLabel,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.semantics {
                        contentDescription = valueA11y
                    },
                )
            }
            if (value != defaultValue) {
                IconButton(
                    onClick = onReset,
                    enabled = enabled,
                    modifier = Modifier.semantics {
                        contentDescription = resetContentDescription
                    },
                ) {
                    GlyphIcon(
                        glyph = Glyph.Refresh,
                        size = 20.dp,
                        tint = if (enabled) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                        },
                    )
                }
            }
            InfoHelpButton(infoTitle = title, infoText = hint)
        }
        Slider(
            value = value.toFloat(),
            onValueChange = {
                val snapped = (it.toInt() / step) * step
                if (snapped != lastHapticValue) {
                    lastHapticValue = snapped
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                }
                onValueChange(snapped)
            },
            onValueChangeFinished = onValueChangeFinished,
            enabled = enabled,
            valueRange = range.first.toFloat()..range.last.toFloat(),
            // No tick marks: snapping and haptics still step by [step].
            modifier = Modifier
                .fillMaxWidth()
                .semantics { contentDescription = title },
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = minLabel,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = maxLabel,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
