package usb.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
    var scsiChunkKib by remember {
        mutableStateOf(
            prefs.getInt(
                PerformancePreferences.KEY_SCSI_CHUNK_KIB,
                TransferTuning.DEFAULT_SCSI_CHUNK_KIB,
            ).coerceIn(TransferTuning.MIN_SCSI_CHUNK_KIB, TransferTuning.MAX_SCSI_CHUNK_KIB),
        )
    }
    var jniCapKib by remember {
        mutableStateOf(
            prefs.getInt(
                PerformancePreferences.KEY_JNI_CAP_KIB,
                TransferTuning.DEFAULT_JNI_CAP_KIB,
            ).coerceIn(TransferTuning.MIN_JNI_CAP_KIB, TransferTuning.MAX_JNI_CAP_KIB),
        )
    }
    var rescueCheckpointMib by remember {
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

    val resetDescription = stringResource(R.string.diagnostics_reset_default)
    fun saveValues() = PerformancePreferences.save(
        context,
        scsiChunkKib = scsiChunkKib,
        jniCapKib = jniCapKib,
        rescueCheckpointMib = rescueCheckpointMib,
    )
    // Performance knobs are an expert surface: keep the card one line tall until asked.
    // SectionCard owns the collapsible header (whole row + chevron + semantics).
    Md3SectionCard(
        title = stringResource(R.string.diagnostics_perf_title),
        subtitle = stringResource(R.string.diagnostics_perf_subtitle),
        initiallyExpanded = false,
    ) {
        PerfSlider(
            title = stringResource(R.string.diagnostics_perf_scsi_title),
            hint = stringResource(R.string.diagnostics_perf_scsi_help_body),
            value = scsiChunkKib,
            range = TransferTuning.MIN_SCSI_CHUNK_KIB..TransferTuning.MAX_SCSI_CHUNK_KIB,
            step = TransferTuning.SCSI_CHUNK_STEP_KIB,
            valueLabel = stringResource(R.string.diagnostics_perf_value_kib, scsiChunkKib),
            defaultValue = TransferTuning.DEFAULT_SCSI_CHUNK_KIB,
            resetDescription = resetDescription,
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
            defaultValue = TransferTuning.DEFAULT_JNI_CAP_KIB,
            resetDescription = resetDescription,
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
            defaultValue = TransferTuning.DEFAULT_RESCUE_CHECKPOINT_MIB,
            resetDescription = resetDescription,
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
    defaultValue: Int,
    resetDescription: String,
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
                    fontWeight = FontWeight.SemiBold,
                    // Value Text carries "$title: $valueLabel"; title stays visual-only.
                    modifier = Modifier.clearAndSetSemantics { },
                )
                // Value sits under the title so long titles and units never collide.
                Text(
                    text = valueLabel,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.semantics {
                        contentDescription = "$title: $valueLabel"
                    },
                )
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
        if (value != defaultValue) {
            TextButton(
                onClick = onReset,
                enabled = enabled,
                modifier = Modifier
                    .align(Alignment.End)
                    .heightIn(min = 48.dp)
                    .semantics { contentDescription = resetContentDescription },
            ) {
                Text(resetDescription)
            }
        }
    }
}
