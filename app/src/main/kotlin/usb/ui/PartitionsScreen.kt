package usb.ui

import usb.formatBinarySize
import usb.fs.FilesystemId
import usb.fs.FormatCatalog
import usb.fs.VolumeLabel
import usb.partition.PartitionName
import usb.partition.TableScheme

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.RadioButton
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import kotlin.math.ceil
import kotlin.math.floor
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.zIndex
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import usb.image.RangeProbeAttachment
import usb.image.RangeProbeFinding
import usb.partition.RawObjectKind
import usb.partition.RawRangePlan
import usb.partition.RawRangeProblem
import usb.partition.RawRangeWarning
import usb.partition.RawWritePlan
import usb.multitool.R

/** Small pull toward MiB/partition boundaries; the slider still steps whole MiB. */
private const val MAGNET_THRESHOLD_MIB = 0.8f

/**
 * Partitions tab: layout strip + list, sticky selector, selected facts, compact
 * GPT/MBR capsule beside the Layout title, and two-phase sector write. Backup GPT
 * repair/restore stays on Diagnostics (Backup GPT copy), not on this tab.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun PartitionsScreen(
    state: AppUiState,
    onIntent: (UiIntent) -> Unit,
    modifier: Modifier = Modifier,
    onPickImage: () -> Unit = {},
) {
    var createRegion by remember(state.device, state.freeRegions) { mutableStateOf<FreeRegionUi?>(null) }
    var sectorCount by remember { mutableStateOf("") }
    var startLbaInput by remember { mutableStateOf("") }
    var startMibInput by remember { mutableStateOf("") }
    var endMibInput by remember { mutableStateOf("") }
    var sizeMibInput by remember { mutableStateOf("") }
    var createName by remember { mutableStateOf("") }
    var createLabel by remember { mutableStateOf("") }
    var createFormatId by remember { mutableStateOf<FilesystemId?>(state.selectedFormatId) }
    var createExactRangeOpen by remember { mutableStateOf(false) }
    var renameTargetId by remember { mutableStateOf<String?>(null) }
    var renameBinding by remember { mutableStateOf<PartitionBinding?>(null) }
    var renameText by remember { mutableStateOf("") }
    var labelTargetId by remember { mutableStateOf<String?>(null) }
    var labelBinding by remember { mutableStateOf<PartitionBinding?>(null) }
    var labelText by remember { mutableStateOf("") }
    var filesystemMenuTarget by remember { mutableStateOf<PartitionBinding?>(null) }
    var actionsSheetOpen by remember(
        state.device?.identity,
        state.device?.attachGeneration,
        state.selectedPartitionId,
    ) {
        mutableStateOf(false)
    }
    val partitionGeometryKey = state.partitions.map { it.id to (it.startLba to it.sectorCount) }
    // Raw image writing is whole-device semantics; the chart and confirmation still
    // make the overwritten range explicit before anything is submitted.
    var initializeScheme by remember(state.device, state.partitionScheme, partitionGeometryKey) {
        mutableStateOf(PartitionScheme.Gpt)
    }
    val namesSupported = state.partitionScheme?.let { PartitionName.supported(it) } == true
    // Whole-MiB-aligned start of every free region; the create dialog picks among them.
    val creatableRegions = remember(state.freeRegions, state.diskSectorSize) {
        val align = mibAlignSectors(state.diskSectorSize) ?: return@remember emptyList()
        state.freeRegions.mapNotNull { region ->
            val skip = (align - region.startLba % align) % align
            if (skip > region.sectorCount) return@mapNotNull null
            val remaining = region.sectorCount - skip
            if (remaining >= align) {
                Triple(region, region.startLba + skip, remaining)
            } else {
                null
            }
        }
    }
    fun openCreate(region: FreeRegionUi, start: ULong, sectors: ULong) {
        // The dialog works in whole MiB; a sub-MiB tail stays free.
        val align = mibAlignSectors(state.diskSectorSize) ?: 1UL
        createRegion = region
        startLbaInput = start.toString()
        val alignedCount = (sectors / align) * align
        sectorCount = alignedCount.toString()
        createName = ""
        createLabel = ""
        createFormatId = state.selectedFormatId
        createExactRangeOpen = false
        val firstAligned = region.startLba + if (region.startLba % align == 0UL) 0UL else align - region.startLba % align
        val startMib = if (start >= firstAligned) (start - firstAligned) / align else 0UL
        val sizeMib = alignedCount / align
        val endMib = startMib + sizeMib
        startMibInput = startMib.toString()
        endMibInput = endMib.toString()
        sizeMibInput = sizeMib.toString()
    }
    createRegion?.let { region ->
        // Same precondition as UiReducer.RequestCreatePartition: whole MiB alignment.
        val alignSectors = mibAlignSectors(state.diskSectorSize)
        val regionFits = region.startLba <= ULong.MAX_VALUE - region.sectorCount
        val regionEnd = if (regionFits) region.startLba + region.sectorCount else ULong.MAX_VALUE
        val firstAligned = alignSectors?.let { align ->
            region.startLba + if (region.startLba % align == 0UL) 0UL else align - region.startLba % align
        }
        /**
         * Writes one coherent MiB range into every field: LBA start/count plus the
         * region-relative start/end/size. A preset or slider tap therefore clears a
         * stale invalid value instead of leaving the fields disagreeing.
         */
        fun applyRangeMib(startMib: ULong, endMib: ULong) {
            val align = alignSectors ?: return
            val base = firstAligned ?: return
            if (endMib <= startMib) return
            val selection = PartitionRangeMath.sectorsFor(
                firstAligned = base,
                regionEnd = regionEnd,
                startMib = startMib,
                endMib = endMib,
                sectorsPerMib = align,
            )
            if (selection != null) {
                startLbaInput = selection.first.toString()
                sectorCount = selection.second.toString()
            } else {
                startLbaInput = if (startMib <= (ULong.MAX_VALUE - base) / align) {
                    (base + startMib * align).toString()
                } else {
                    base.toString()
                }
                sectorCount = "0"
            }
            startMibInput = startMib.toString()
            endMibInput = endMib.toString()
            sizeMibInput = (endMib - startMib).toString()
        }
        val parsedStart = startLbaInput.toULongOrNull()
        val parsedCount = sectorCount.toULongOrNull()
        val isAligned = alignSectors != null && parsedStart != null &&
            alignSectors > 0UL && parsedStart % alignSectors == 0UL
        val inRegion = parsedStart != null && firstAligned != null &&
            parsedStart >= firstAligned && parsedStart < regionEnd
        val fits = inRegion && parsedStart != null && parsedCount != null && parsedCount > 0UL &&
            parsedCount <= regionEnd - parsedStart &&
            parsedStart <= ULong.MAX_VALUE - (parsedCount - 1UL)
        val formatId = createFormatId
        val formatSupportsLabel = formatId != null && FormatCatalog.supportsVolumeLabel(formatId)
        val nameProblem = createName.trim().takeIf { it.isNotEmpty() }?.let { PartitionName.problem(it) }
        val labelProblem = createLabel.trim().takeIf { it.isNotEmpty() }?.let { raw ->
            formatId?.let { VolumeLabel.problem(raw, it) }
        }
        val extraValid = (!namesSupported || nameProblem == null) &&
            (createLabel.isBlank() || (formatSupportsLabel && labelProblem == null))
        // Slider positions are whole MiB offsets; the authoritative bound stays ULong.
        val availableMib =
            if (alignSectors != null && firstAligned != null && firstAligned < regionEnd) {
                PartitionRangeMath.availableMib(regionEnd - firstAligned, alignSectors)
            } else {
                0UL
            }
        val startOffsetSectors =
            if (alignSectors != null && firstAligned != null && parsedStart != null &&
                parsedStart >= firstAligned && (parsedStart - firstAligned) % alignSectors == 0UL
            ) {
                parsedStart - firstAligned
            } else {
                null
            }
        val endOffsetSectors =
            if (startOffsetSectors != null && parsedStart != null && parsedCount != null &&
                parsedCount > 0UL && parsedStart <= ULong.MAX_VALUE - (parsedCount - 1UL)
            ) {
                startOffsetSectors + parsedCount
            } else {
                null
            }
        val sliderStart =
            if (alignSectors != null && startOffsetSectors != null) {
                startOffsetSectors / alignSectors
            } else {
                0UL
            }
        val sliderEnd =
            if (alignSectors != null && endOffsetSectors != null) {
                (endOffsetSectors / alignSectors).coerceAtLeast(sliderStart)
            } else {
                sliderStart
            }
        // The slider is shown only while the typed geometry is MiB-aligned: a fabricated
        // 0..max range would claim boundaries the fields do not hold.
        val sliderVisible =
            alignSectors != null && firstAligned != null && startOffsetSectors != null &&
            availableMib >= 1UL && sliderStart <= availableMib && sliderEnd <= availableMib

        val parsedStartMib = startMibInput.toULongOrNull()
        val parsedEndMib = endMibInput.toULongOrNull()
        val parsedSizeMib = sizeMibInput.toULongOrNull()
        val maxSizeMib = if (availableMib > sliderStart) availableMib - sliderStart else 0UL
        // Presets are always offered: a preset tap restores a coherent range after a
        // half-typed custom value, so the shortcut row must not depend on slider state.
        val createPresets = createSizePresets(
            availableMib = availableMib,
            maxSizeMib = maxSizeMib,
        )
        val selectedPresetSize = createPresets
            .firstOrNull { it.sizeMib == parsedSizeMib && startOffsetSectors != null }
            ?.sizeMib
        val startMibProblem = when {
            startMibInput.isNotBlank() && parsedStartMib == null ->
                stringResource(R.string.partitions_create_error_out_of_bounds, availableMib.toLong())
            parsedStartMib != null && parsedStartMib > availableMib ->
                stringResource(R.string.partitions_create_error_out_of_bounds, availableMib.toLong())
            parsedStartMib != null && parsedEndMib != null && parsedStartMib > parsedEndMib ->
                stringResource(R.string.partitions_create_start_error_greater_than_end)
            else -> null
        }
        val endMibProblem = when {
            endMibInput.isNotBlank() && parsedEndMib == null ->
                stringResource(R.string.partitions_create_error_out_of_bounds, availableMib.toLong())
            parsedEndMib != null && parsedEndMib > availableMib ->
                stringResource(R.string.partitions_create_error_out_of_bounds, availableMib.toLong())
            parsedStartMib != null && parsedEndMib != null && parsedEndMib <= parsedStartMib ->
                stringResource(R.string.partitions_create_end_error_less_than_start)
            else -> null
        }
        val sizeProblem = when {
            sizeMibInput.isNotBlank() && parsedSizeMib == null ->
                stringResource(R.string.partitions_create_error_size, maxSizeMib.toLong())
            parsedSizeMib != null && (parsedSizeMib == 0UL || parsedSizeMib > maxSizeMib) ->
                stringResource(R.string.partitions_create_error_size, maxSizeMib.toLong())
            else -> null
        }
        // The confirm action submits LBA/count, so the visible fields must describe exactly
        // that geometry; a half-applied text edit must never create a different range.
        val sizeMatchesLba = parsedSizeMib != null && parsedStartMib != null && parsedEndMib != null &&
            parsedEndMib > parsedStartMib &&
            parsedEndMib - parsedStartMib == parsedSizeMib &&
            parsedSizeMib == sliderEnd - sliderStart
        val mibInputsValid = startMibProblem == null && endMibProblem == null &&
            sizeProblem == null && sizeMatchesLba &&
            parsedStartMib == sliderStart && parsedEndMib == sliderEnd &&
            sliderEnd > sliderStart
        val valid = regionFits && isAligned && fits && extraValid && mibInputsValid &&
            availableMib >= 1UL
        // The confirm button alone would leave the user guessing; field errors cover only
        // single inputs, so the dialog states the blocking condition that spans them.
        val blockedReason = when {
            !state.actionsEnabled -> stringResource(R.string.partitions_create_reason_disabled)
            !state.partitionTableRecognized ->
                stringResource(R.string.partitions_create_reason_table)
            !regionFits || !isAligned || firstAligned == null || alignSectors == null ->
                stringResource(R.string.partitions_create_reason_range)
            !fits -> stringResource(R.string.partitions_create_reason_range)
            availableMib < 1UL || firstAligned >= regionEnd ->
                stringResource(R.string.partitions_create_reason_no_space)
            !sliderVisible || !mibInputsValid ->
                stringResource(R.string.partitions_create_reason_disagreement)
            !extraValid -> stringResource(
                if (nameProblem != null) R.string.partitions_create_reason_name
                else R.string.partitions_create_reason_label,
            )
            else -> null
        }

        AppAlertDialog(
            onDismissRequest = { createRegion = null },
            modifier = Modifier.imePadding(),
            tonalElevation = 6.dp,
            title = {
                Text(
                    stringResource(R.string.partitions_create_title),
                    modifier = Modifier.semantics { heading() },
                )
            },
            text = {
                Column(
                    modifier = Modifier
                        .heightIn(max = 520.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (creatableRegions.isNotEmpty()) {
                        CompactChoice(
                            options = creatableRegions.map { (candidate, candidateStart, candidateSectors) ->
                                candidate to (lbaRangeLabel(candidateStart, candidateSectors) ?: "—")
                            },
                            selected = region,
                            onSelect = { chosen ->
                                creatableRegions.firstOrNull { it.first == chosen }?.let {
                                    openCreate(it.first, it.second, it.third)
                                }
                            },
                            label = stringResource(R.string.partitions_region_label),
                            enabled = state.actionsEnabled,
                        )
                    }
                    if (alignSectors == null || firstAligned == null || firstAligned >= regionEnd) {
                        Text(
                            text = if (alignSectors == null || firstAligned == null) {
                                stringResource(
                                    R.string.partitions_create_free_sectors,
                                    region.sectorCount.toLong(),
                                    state.diskSectorSize,
                                )
                            } else {
                                stringResource(R.string.partitions_create_no_aligned_space)
                            },
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = FontFamily.Monospace,
                                fontFeatureSettings = "tnum",
                            ),
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    if (alignSectors != null && firstAligned != null) {
                        val mibSectors = alignSectors
                        val regionBase = firstAligned
                        fun absLbaForMibOffset(offsetMib: ULong): ULong? =
                            if (offsetMib <= (ULong.MAX_VALUE - regionBase) / mibSectors) {
                                regionBase + offsetMib * mibSectors
                            } else {
                                null
                            }
                        val freeEndInclusive = if (availableMib > 0UL) {
                            absLbaForMibOffset(availableMib)
                                ?.takeIf { it > regionBase }
                                ?.minus(1UL)
                                ?: regionBase
                        } else {
                            regionBase
                        }
                        Text(
                            text = stringResource(
                                R.string.partitions_create_free_line,
                                formatMibSize(
                                    availableMib,
                                    mibSectors,
                                    state.diskSectorSize,
                                    state.numberLocale,
                                ),
                                formatGroupedULong(availableMib),
                                formatGroupedULong(regionBase),
                                formatGroupedULong(freeEndInclusive),
                            ),
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontFamily = FontFamily.Monospace,
                                fontFeatureSettings = "tnum",
                            ),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.semantics {
                                liveRegion = LiveRegionMode.Polite
                            },
                        )
                        Text(
                            text = stringResource(
                                R.string.partitions_create_basis_hint,
                                formatGroupedULong(regionBase),
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        val sizeAbsRange = if (parsedStart != null && parsedCount != null &&
                            parsedCount > 0UL &&
                            parsedStart <= ULong.MAX_VALUE - (parsedCount - 1UL)
                        ) {
                            stringResource(
                                R.string.partitions_create_abs_range,
                                formatGroupedULong(parsedStart),
                                formatGroupedULong(parsedStart + parsedCount - 1UL),
                            )
                        } else {
                            null
                        }
                        val maxMibFloat = availableMib.toFloat()
                        val safeStart = sliderStart.toFloat()
                        val safeEnd = sliderEnd.toFloat()
                        val partitionSizesMib = state.partitions.mapNotNull { part ->
                            part.sectorCount?.div(mibSectors)?.takeIf { it > 0UL }
                        }
                        val baseMagnetPoints = remember(availableMib, mibSectors, regionBase) {
                            PartitionRangeMath.snapPoints(
                                availableMib = availableMib,
                                firstAligned = regionBase,
                                sectorsPerMib = mibSectors,
                            )
                        }
                        // Size magnets are relative to the opposite thumb: moving the
                        // start keeps the end fixed, moving the end keeps the start fixed.
                        val startMagnetPoints = baseMagnetPoints +
                            PartitionRangeMath.sizePointsBelow(sliderEnd, partitionSizesMib)
                        val endMagnetPoints = baseMagnetPoints +
                            PartitionRangeMath.sizePointsAbove(
                                sliderStart,
                                availableMib,
                                partitionSizesMib,
                            )
                        val magnetHaptic = LocalHapticFeedback.current
                        var lastStartMagnet by remember { mutableStateOf<ULong?>(null) }
                        var lastEndMagnet by remember { mutableStateOf<ULong?>(null) }
                        val startLba = regionBase + sliderStart * mibSectors
                        val endLba = (regionBase + sliderEnd * mibSectors).let {
                            if (it > regionBase) it - 1UL else it
                        }
                        val rangeA11y = stringResource(R.string.partitions_range_a11y)
                        val rangeState = stringResource(
                            R.string.partitions_range_a11y_state,
                            sliderStart.toLong(),
                            startLba.toLong(),
                            sliderEnd.toLong(),
                            endLba.toLong(),
                            (sliderEnd - sliderStart).toLong(),
                        )
                        val rangeSizeMib = if (sliderEnd > sliderStart) {
                            sliderEnd - sliderStart
                        } else {
                            0UL
                        }
                        val partitionSizeLabel = formatMibSize(
                            rangeSizeMib,
                            mibSectors,
                            state.diskSectorSize,
                            state.numberLocale,
                        )
                        val previewA11y = stringResource(
                            R.string.partitions_create_preview_a11y,
                            partitionSizeLabel,
                            formatMibSize(
                                availableMib,
                                mibSectors,
                                state.diskSectorSize,
                                state.numberLocale,
                            ),
                        )
                        val sizeSummary = stringResource(
                            R.string.partitions_create_size_summary,
                            partitionSizeLabel,
                            rangeSizeMib.toLong(),
                            startLba.toLong(),
                            endLba.toLong(),
                        )
                        fun applySizeMib(sizeMib: ULong) {
                            if (sizeMib == 0UL || sizeMib > maxSizeMib) return
                            val startMib = startOffsetSectors?.div(mibSectors) ?: 0UL
                            if (startMib + sizeMib > availableMib) return
                            applyRangeMib(startMib, startMib + sizeMib)
                        }
                        fun applyPresetSize(sizeMib: ULong) {
                            val range = applyCreateSizePreset(
                                availableMib = availableMib,
                                currentStartMib = startOffsetSectors?.div(mibSectors),
                                requestedSizeMib = sizeMib,
                            ) ?: return
                            applyRangeMib(range.startMib, range.endMib)
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (sliderVisible) {
                            CreateRangePreviewStrip(
                                beforeMib = sliderStart,
                                partitionMib = rangeSizeMib,
                                afterMib = if (availableMib > sliderEnd) {
                                    availableMib - sliderEnd
                                } else {
                                    0UL
                                },
                                description = previewA11y,
                            )
                            Text(
                                text = sizeSummary,
                                style = MaterialTheme.typography.labelMedium.copy(
                                    fontFamily = FontFamily.Monospace,
                                    fontFeatureSettings = "tnum",
                                ),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            RangeSlider(
                                value = safeStart..safeEnd,
                                onValueChange = { range ->
                                    // Whole MiB first; a small magnet only for live region
                                    // boundaries and existing partition sizes, with haptics
                                    // as the signal that the thumb was pulled.
                                    val startMagnet = PartitionRangeMath.nearestMagnet(
                                        position = range.start,
                                        maxMib = availableMib,
                                        snapPoints = startMagnetPoints,
                                        thresholdMib = MAGNET_THRESHOLD_MIB,
                                    )
                                    val endMagnet = PartitionRangeMath.nearestMagnet(
                                        position = range.endInclusive,
                                        maxMib = availableMib,
                                        snapPoints = endMagnetPoints,
                                        thresholdMib = MAGNET_THRESHOLD_MIB,
                                    )
                                    if (startMagnet != null && startMagnet != lastStartMagnet) {
                                        magnetHaptic.performHapticFeedback(
                                            HapticFeedbackType.TextHandleMove,
                                        )
                                    }
                                    if (endMagnet != null && endMagnet != lastEndMagnet) {
                                        magnetHaptic.performHapticFeedback(
                                            HapticFeedbackType.TextHandleMove,
                                        )
                                    }
                                    lastStartMagnet = startMagnet
                                    lastEndMagnet = endMagnet
                                    val snapStart =
                                        (startMagnet ?: PartitionRangeMath.snapToMib(
                                            range.start,
                                            availableMib,
                                        )).coerceAtMost(
                                            if (availableMib > 1UL) availableMib - 1UL else 0UL,
                                        )
                                    val snapEnd =
                                        (endMagnet ?: PartitionRangeMath.snapToMib(
                                            range.endInclusive,
                                            availableMib,
                                        )).coerceAtLeast(snapStart + 1UL)
                                            .coerceAtMost(availableMib)
                                    val selection = PartitionRangeMath.sectorsFor(
                                        firstAligned = regionBase,
                                        regionEnd = regionEnd,
                                        startMib = snapStart,
                                        endMib = snapEnd,
                                        sectorsPerMib = mibSectors,
                                    )
                                    if (selection != null) {
                                        startLbaInput = selection.first.toString()
                                        sectorCount = selection.second.toString()
                                    } else {
                                        startLbaInput =
                                            (regionBase + snapStart * mibSectors).toString()
                                        sectorCount = "0"
                                    }
                                    startMibInput = snapStart.toString()
                                    endMibInput = snapEnd.toString()
                                    sizeMibInput = (snapEnd - snapStart).toString()
                                },
                                valueRange = 0f..maxMibFloat,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .semantics {
                                        contentDescription = rangeA11y
                                        stateDescription = rangeState
                                    },
                            )
                            }
                            OutlinedTextField(
                                value = sizeMibInput,
                                onValueChange = { input ->
                                    sizeMibInput = input
                                    input.toULongOrNull()?.let { applySizeMib(it) }
                                },
                                modifier = Modifier.fillMaxWidth(),
                                label = {
                                    Text(stringResource(R.string.partitions_create_size_basis))
                                },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(
                                    keyboardType = KeyboardType.Number,
                                    imeAction = ImeAction.Done,
                                ),
                                isError = sizeProblem != null,
                                supportingText = {
                                    val message = sizeProblem ?: sizeAbsRange
                                    if (message != null) Text(message)
                                },
                            )
                            TextButton(
                                onClick = { createExactRangeOpen = !createExactRangeOpen },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    text = stringResource(R.string.partitions_create_exact_range),
                                    modifier = Modifier.weight(1f),
                                )
                                GlyphIcon(
                                    glyph = if (createExactRangeOpen) {
                                        Glyph.ChevronUp
                                    } else {
                                        Glyph.ChevronDown
                                    },
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                            if (createExactRangeOpen) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    OutlinedTextField(
                                        value = startMibInput,
                                        onValueChange = { input ->
                                            startMibInput = input
                                            val s = input.toULongOrNull()
                                            val e = parsedEndMib
                                            if (s != null && e != null && s < e && e <= availableMib) {
                                                val selection = PartitionRangeMath.sectorsFor(
                                                    firstAligned = regionBase,
                                                    regionEnd = regionEnd,
                                                    startMib = s,
                                                    endMib = e,
                                                    sectorsPerMib = mibSectors,
                                                )
                                                if (selection != null) {
                                                    startLbaInput = selection.first.toString()
                                                    sectorCount = selection.second.toString()
                                                    sizeMibInput = (e - s).toString()
                                                }
                                            }
                                        },
                                        modifier = Modifier.weight(1f),
                                        label = {
                                            Text(stringResource(R.string.partitions_create_start_basis))
                                        },
                                        singleLine = true,
                                        keyboardOptions = KeyboardOptions(
                                            keyboardType = KeyboardType.Number,
                                            imeAction = ImeAction.Next,
                                        ),
                                        isError = startMibProblem != null,
                                        supportingText = {
                                            val message = startMibProblem ?: parsedStartMib?.let { mib ->
                                                absLbaForMibOffset(mib)?.let { lba ->
                                                    stringResource(
                                                        R.string.partitions_create_abs_start,
                                                        formatGroupedULong(lba),
                                                    )
                                                }
                                            }
                                            if (message != null) Text(message)
                                        },
                                    )
                                    OutlinedTextField(
                                        value = endMibInput,
                                        onValueChange = { input ->
                                            endMibInput = input
                                            val e = input.toULongOrNull()
                                            val s = parsedStartMib
                                            if (e != null && s != null && e > s && e <= availableMib) {
                                                val selection = PartitionRangeMath.sectorsFor(
                                                    firstAligned = regionBase,
                                                    regionEnd = regionEnd,
                                                    startMib = s,
                                                    endMib = e,
                                                    sectorsPerMib = mibSectors,
                                                )
                                                if (selection != null) {
                                                    startLbaInput = selection.first.toString()
                                                    sectorCount = selection.second.toString()
                                                    sizeMibInput = (e - s).toString()
                                                }
                                            }
                                        },
                                        modifier = Modifier.weight(1f),
                                        label = {
                                            Text(stringResource(R.string.partitions_create_end_basis))
                                        },
                                        singleLine = true,
                                        keyboardOptions = KeyboardOptions(
                                            keyboardType = KeyboardType.Number,
                                            imeAction = ImeAction.Done,
                                        ),
                                        isError = endMibProblem != null,
                                        supportingText = {
                                            val message = endMibProblem ?: parsedEndMib
                                                ?.takeIf { mib -> mib > 0UL }
                                                ?.let { mib ->
                                                absLbaForMibOffset(mib)?.let { exclusive ->
                                                    stringResource(
                                                        R.string.partitions_create_abs_end,
                                                        formatGroupedULong(
                                                            exclusive - 1UL,
                                                        ),
                                                    )
                                                }
                                            }
                                            if (message != null) Text(message)
                                        },
                                    )
                                }
                            }
                            if (createPresets.isNotEmpty()) {
                                FlowRow(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    createPresets.forEach { preset ->
                                        val presetLabel = when (preset.kind) {
                                            CreateSizePresetKind.Max -> stringResource(
                                                R.string.partitions_create_preset_max,
                                            )
                                            CreateSizePresetKind.Half -> stringResource(
                                                R.string.partitions_create_preset_half,
                                            )
                                            CreateSizePresetKind.Quarter -> stringResource(
                                                R.string.partitions_create_preset_quarter,
                                            )
                                            CreateSizePresetKind.Gib -> stringResource(
                                                R.string.partitions_create_preset_gib,
                                                (preset.sizeMib / 1024UL).toInt(),
                                            )
                                        }
                                        // Max/50%/25% show the resulting size; a GiB chip is
                                        // already the size, so a second label would repeat it.
                                        val presetText = if (preset.kind == CreateSizePresetKind.Gib) {
                                            presetLabel
                                        } else {
                                            stringResource(
                                                R.string.partitions_create_preset_size,
                                                presetLabel,
                                                formatMibSize(
                                                    preset.sizeMib,
                                                    mibSectors,
                                                    state.diskSectorSize,
                                                    state.numberLocale,
                                                ),
                                            )
                                        }
                                        FilterChip(
                                            selected = selectedPresetSize == preset.sizeMib,
                                            onClick = { applyPresetSize(preset.sizeMib) },
                                            label = { Text(presetText) },
                                            enabled = state.actionsEnabled,
                                        )
                                    }
                                }
                            }
                        }
                    }
                    Column(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (namesSupported) {
                            OutlinedTextField(
                                value = createName,
                                onValueChange = { createName = it.take(PartitionName.MAX_UTF16_UNITS * 2) },
                                label = { Text(stringResource(R.string.partitions_name_label)) },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                                isError = nameProblem != null,
                                supportingText = {
                                    Text(
                                        if (nameProblem != null) {
                                            stringResource(R.string.ui_partitions_name_invalid)
                                        } else {
                                            stringResource(R.string.partitions_name_support)
                                        },
                                    )
                                },
                            )
                        }
                        CompactChoice<FilesystemId?>(
                            options = listOf<Pair<FilesystemId?, String>>(
                                null to stringResource(R.string.partitions_create_no_format),
                            ) + FormatCatalog.supportedFormatIds().map {
                                it to FormatCatalog.label(it)
                            },
                            selected = createFormatId,
                            onSelect = {
                                if (it == null) createLabel = ""
                                createFormatId = it
                            },
                            label = stringResource(R.string.partitions_create_format_label),
                            enabled = state.actionsEnabled,
                        )
                        if (formatSupportsLabel) {
                            OutlinedTextField(
                                value = createLabel,
                                onValueChange = {
                                    createLabel = it.take(
                                        formatId?.let { id -> VolumeLabel.maxChars(id) }
                                            ?: VolumeLabel.MAX_CHARS,
                                    )
                                },
                                label = { Text(stringResource(R.string.partitions_volume_label_label)) },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                                isError = labelProblem != null,
                                supportingText = {
                                    Text(
                                        if (labelProblem != null) {
                                            stringResource(R.string.ui_partitions_label_invalid)
                                        } else {
                                            stringResource(R.string.partitions_volume_label_support)
                                        },
                                    )
                                },
                            )
                        }
                    }
                    blockedReason?.let { reason ->
                        Text(
                            text = reason,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.semantics {
                                liveRegion = LiveRegionMode.Polite
                            },
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = valid && state.actionsEnabled,
                    onClick = {
                        onIntent(
                            UiIntent.RequestCreatePartition(
                                startLba = parsedStart!!,
                                sectorCount = parsedCount!!,
                                name = createName.trim().takeIf { namesSupported && it.isNotEmpty() },
                                formatId = createFormatId,
                                volumeLabel = if (formatSupportsLabel) createLabel.trim() else "",
                            ),
                        )
                        createRegion = null
                    },
                ) { Text(stringResource(R.string.partitions_create_action_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { createRegion = null }) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }

    val renameTarget = renameBinding?.takeIf { it.matches(state) }
        ?.let { binding -> state.partitions.firstOrNull { it.id == binding.partitionId } }
    LaunchedEffect(renameBinding, renameTarget) {
        if (renameBinding != null && renameTarget == null) {
            renameTargetId = null
            renameBinding = null
        }
    }
    if (renameTarget != null) {
        val newName = renameText.trim()
        val nameOk = newName.isNotEmpty() && PartitionName.problem(newName) == null
        TextInputDialog(
            title = stringResource(R.string.partitions_rename_title),
            label = stringResource(R.string.partitions_new_name),
            value = renameText,
            onValueChange = { renameText = it.take(PartitionName.MAX_UTF16_UNITS * 2) },
            confirmEnabled = state.actionsEnabled && nameOk && newName != renameTarget.name,
            error = renameText.isNotBlank() && !nameOk,
            supportingText = stringResource(R.string.partitions_name_support),
            onConfirm = {
                onIntent(
                    UiIntent.RequestRenamePartition(
                        name = newName,
                        target = renameBinding,
                    ),
                )
                renameTargetId = null
                renameBinding = null
            },
            onDismiss = { renameTargetId = null; renameBinding = null },
        )
    }

    val labelTarget = labelBinding?.takeIf { it.matches(state) }
        ?.let { binding -> state.partitions.firstOrNull { it.id == binding.partitionId } }
    val labelFs = labelTarget?.filesystemId
    LaunchedEffect(labelBinding, labelTarget, labelFs) {
        if (labelBinding != null && (labelTarget == null || labelFs == null)) {
            labelTargetId = null
            labelBinding = null
        }
    }
    if (labelTarget != null && labelFs != null) {
        val newLabel = labelText.trim()
        val labelOk = newLabel.isNotEmpty() && newLabel != labelTarget.volumeLabel &&
            VolumeLabel.problem(newLabel, labelFs) == null
        TextInputDialog(
            title = stringResource(R.string.partitions_rename_label_title),
            label = stringResource(R.string.partitions_new_label),
            value = labelText,
            onValueChange = { labelText = it.take(VolumeLabel.maxChars(labelFs)) },
            confirmEnabled = state.actionsEnabled && labelOk,
            error = labelText.isNotBlank() && !labelOk,
            supportingText = stringResource(R.string.partitions_volume_label_support),
            onConfirm = {
                onIntent(
                    UiIntent.RequestRenameVolumeLabel(
                        label = newLabel,
                        target = labelBinding,
                    ),
                )
                labelTargetId = null
                labelBinding = null
            },
            onDismiss = { labelTargetId = null; labelBinding = null },
        )
    }


    val selected = state.selectedPartition()
    val orderedPartitions = remember(state.partitions) {
        state.partitions.sortedWith(
            compareBy<PartitionTab> { it.startLba ?: ULong.MAX_VALUE }.thenBy { it.id },
        )
    }
    val currentScheme = state.partitionScheme?.toPartitionScheme()
    val schemeBlocked = state.partitionTableAmbiguous || state.partitionTableDamaged || !state.tableValid
    val blockedHint = writeBlockHint(state)
    val latestState by rememberUpdatedState(state)
    val listState = rememberLazyListState()
    var sourceSheetOpen by remember(
        state.device?.identity,
        state.device?.attachGeneration,
        state.selectedPartitionId,
    ) { mutableStateOf(false) }
    LaunchedEffect(state.actionsEnabled, sourceSheetOpen) {
        if (!state.actionsEnabled) sourceSheetOpen = false
    }
    // A stale target keeps the sheet open so it can explain the change; only a device
    // swap drops the request outright.
    LaunchedEffect(state.device?.identity, state.device?.attachGeneration) {
        filesystemMenuTarget = null
    }

    Box(modifier = modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            state = listState,
            contentPadding = PaddingValues(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // Same per-screen hint as Files and Ventoy: while the USB lane is locked the
            // partition actions are disabled, and without this line the screen looks broken.
            val blockedReason: UiMessage? = when {
                state.ejectInFlight -> UiMessage.Key(UiMessageKey.WaitForOperation)
                state.ejected -> UiMessage.Key(UiMessageKey.EjectRescanRequired)
                state.presence != DevicePresence.Ready ->
                    if (state.deviceBusy) {
                        UiMessage.Key(UiMessageKey.WaitForOperation)
                    } else {
                        UiReducer.presenceMessage(state.presence)
                    }
                state.deviceBusy -> UiMessage.Key(UiMessageKey.WaitForOperation)
                else -> null
            }
            blockedReason?.let { reason ->
                item(key = "busy-hint", contentType = "hint") {
                    EmptyHint(reason.localized())
                }
            }
            item(key = "layout-card", contentType = "layout") {
            SectionCard(
                title = stringResource(R.string.partitions_layout_title),
                subtitle = diskGeometry(state)?.let { geometry ->
                    val partitionCount = pluralStringResource(
                        R.plurals.partitions_count_label,
                        state.partitions.size,
                        state.partitions.size,
                    )
                    val specialCount = state.partitions.count { it.special }
                    val countLabel = stringResource(
                        R.string.partitions_layout_count_with_special,
                        partitionCount,
                        pluralStringResource(
                            R.plurals.partitions_layout_special_count,
                            specialCount,
                            specialCount,
                        ),
                    )
                    stringResource(
                        R.string.partitions_layout_subtitle,
                        stringResource(
                            R.string.partitions_layout_mib,
                            geometry.exactMib,
                        ),
                        formatGroupedULong(0UL),
                        formatGroupedULong(geometry.lastLbaInclusive),
                        countLabel,
                    )
                },
                titleColor = MaterialTheme.colorScheme.onSurface,
                trailing = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        val needsInitialize = !state.partitionTableRecognized &&
                            state.partitionTableRecognition !=
                            usb.partition.TableRecognition.SUPERFLOPPY &&
                            state.tableValid && !state.partitionTableAmbiguous
                        val capsuleTarget = currentScheme?.let {
                            if (it == PartitionScheme.Gpt) PartitionScheme.Mbr
                            else PartitionScheme.Gpt
                        }
                        val capsuleScheme = currentScheme?.toTableScheme()?.name
                        if (!needsInitialize && capsuleScheme != null && capsuleTarget != null) {
                            val targetName = capsuleTarget.toTableScheme().name
                            val capsuleA11y = stringResource(
                                R.string.partitions_scheme_capsule_a11y,
                                capsuleScheme,
                                targetName,
                            )
                            Surface(
                                shape = MaterialTheme.shapes.small,
                                color = MaterialTheme.colorScheme.surfaceContainerHighest,
                                modifier = Modifier
                                    .wrapContentWidth()
                                    .heightIn(min = 48.dp)
                                    .semantics { contentDescription = capsuleA11y }
                                    .clickable(
                                        enabled = state.actionsEnabled && !schemeBlocked,
                                        role = Role.Button,
                                        onClick = {
                                            onIntent(
                                                UiIntent.RequestInitializePartitionTable(capsuleTarget),
                                            )
                                        },
                                    )
                                    .alpha(if (state.actionsEnabled && !schemeBlocked) 1f else 0.38f),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Text(
                                        text = capsuleScheme,
                                        style = MaterialTheme.typography.labelLarge.copy(
                                            fontFamily = FontFamily.Monospace,
                                        ),
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                    )
                                    Text(
                                        text = stringResource(R.string.partitions_scheme_arrow),
                                        style = MaterialTheme.typography.labelLarge,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Surface(
                                        shape = MaterialTheme.shapes.extraSmall,
                                        color = MaterialTheme.colorScheme.errorContainer,
                                    ) {
                                        Text(
                                            text = targetName,
                                            style = MaterialTheme.typography.labelLarge.copy(
                                                fontFamily = FontFamily.Monospace,
                                            ),
                                            color = MaterialTheme.colorScheme.onErrorContainer,
                                            maxLines = 1,
                                            modifier = Modifier.padding(
                                                horizontal = 8.dp,
                                                vertical = 4.dp,
                                            ),
                                        )
                                    }
                                }
                            }
                        }
                        InfoHelpButton(
                            infoTitle = stringResource(R.string.partitions_scheme_help_title_next),
                            infoText = stringResource(R.string.partitions_scheme_help_text_next),
                        )
                    }
                },
            ) {
                // The capsule is a one-tap destructive scheme change; say so where it is
                // seen instead of relying on the confirmation dialog alone.
                if (state.tableValid && !state.partitionTableAmbiguous &&
                    state.partitionTableRecognized && currentScheme != null
                ) {
                    Text(
                        text = stringResource(R.string.partitions_create_capsule_erases),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.semantics {
                            liveRegion = LiveRegionMode.Polite
                        },
                    )
                }
                if (!state.partitionTableRecognized &&
                    state.partitionTableRecognition != usb.partition.TableRecognition.SUPERFLOPPY &&
                    !state.partitionTableAmbiguous
                ) {
                    val segmentHaptic = LocalHapticFeedback.current
                    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                        listOf(PartitionScheme.Gpt, PartitionScheme.Mbr).forEachIndexed { index, scheme ->
                            SegmentedButton(
                                selected = initializeScheme == scheme,
                                onClick = {
                                    if (initializeScheme != scheme) {
                                        initializeScheme = scheme
                                        segmentHaptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    }
                                },
                                enabled = state.actionsEnabled,
                                shape = SegmentedButtonDefaults.itemShape(index = index, count = 2),
                            ) {
                                Text(scheme.toTableScheme().name)
                            }
                        }
                    }
                    Button(
                        onClick = {
                            onIntent(UiIntent.RequestInitializePartitionTable(initializeScheme))
                        },
                        enabled = state.actionsEnabled && !state.partitionTableDamaged,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(stringResource(R.string.partitions_scheme_initialize_action))
                    }
                } else {
                    // GPT/MBR converter lives in the section trailing row (wrap-content).
                }

                if (!state.tableValid) {
                    Text(
                        text = state.statusMessage?.localized()
                            ?: stringResource(R.string.partitions_corrupt),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.semantics {
                            liveRegion = LiveRegionMode.Polite
                        },
                    )
                }
                if (state.partitionTableDamaged) {
                    Text(
                        text = stringResource(R.string.partitions_gpt_primary_damaged_body),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.semantics {
                            liveRegion = LiveRegionMode.Polite
                        },
                    )
                    Text(
                        text = stringResource(R.string.partitions_gpt_recovery_diagnostics_hint),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                if (state.partitions.isEmpty()) {
                    EmptyHint(
                        if (!state.tableValid) {
                            stringResource(R.string.partitions_create_blocked_corrupt)
                        } else {
                            stringResource(R.string.partitions_create_first)
                        },
                    )
                }
                if (state.partitions.isNotEmpty() || state.freeRegions.any { it.sectorCount > 0UL }) {
                    val canCreateFree = remember(
                        state.actionsEnabled,
                        state.tableValid,
                        state.partitionTableRecognized,
                        state.partitionTableDamaged,
                        creatableRegions,
                    ) {
                        { region: FreeRegionUi ->
                            state.actionsEnabled && state.tableValid &&
                                state.partitionTableRecognized &&
                                !state.partitionTableDamaged &&
                                creatableRegions.any { it.first == region }
                        }
                    }
                    PartitionSelectStrip(
                        state = state,
                        canCreateFree = canCreateFree,
                        onSelectPartition = { id ->
                            onIntent(UiIntent.SelectPartition(id))
                        },
                        onSelectFree = { region ->
                            if (state.tableValid && !state.partitionTableDamaged) {
                                creatableRegions.firstOrNull { it.first == region }
                                    ?.let { openCreate(it.first, it.second, it.third) }
                            }
                        },
                    )
                    val overlaps = remember(state.partitions) {
                        overlappingPartitions(state.partitions)
                    }
                    if (overlaps.isNotEmpty()) {
                        Text(
                            text = stringResource(R.string.partitions_overlap_heading),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.semantics {
                                heading()
                                liveRegion = LiveRegionMode.Polite
                            },
                        )
                        overlaps.forEach { (first, second, sectors) ->
                            Text(
                                text = stringResource(
                                    R.string.partitions_overlap_line,
                                    first.name.ifBlank { first.id },
                                    second.name.ifBlank { second.id },
                                    sectors.toLong(),
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                }

                Box {
                    PartitionDropdown(
                        partitions = orderedPartitions,
                        selectedId = (selected ?: orderedPartitions.firstOrNull())?.id,
                        writeAccessOf = state::partitionWriteAccess,
                        usageOf = state::partitionUsageSnapshot,
                        phaseOf = state::partitionUsagePhase,
                        sectorSize = state.diskSectorSize,
                        enabled = state.actionsEnabled,
                        onSelect = { onIntent(UiIntent.SelectPartition(it)) },
                        showLba = true,
                    )
                }
                Button(
                    onClick = {
                        creatableRegions.firstOrNull()?.let {
                            openCreate(it.first, it.second, it.third)
                        }
                    },
                    enabled = state.actionsEnabled && state.tableValid &&
                        state.partitionTableRecognized &&
                        !state.partitionTableDamaged && creatableRegions.isNotEmpty(),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(stringResource(R.string.partitions_create_action))
                }
                if (state.tableValid && !state.partitionTableRecognized) {
                    Text(
                        text = stringResource(R.string.partitions_create_unrecognized),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                } else if (state.tableValid && state.partitionTableDamaged) {
                    Text(
                        text = stringResource(R.string.partitions_create_reason_damaged),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                } else if (state.tableValid && state.partitionTableRecognized &&
                    creatableRegions.isEmpty()
                ) {
                    Text(
                        text = stringResource(R.string.partitions_create_reason_no_space),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
            }
            }

            selected?.let { live ->
                item(key = "selected-partition-card", contentType = "selected") {
                SelectedPartitionCard(
                    state = state,
                    selected = live,
                    blockedHint = blockedHint,
                    showBlockedHint = !(
                        live.readOnly && live.displayEfi &&
                            !state.partitionTableAmbiguous &&
                            !state.partitionTableDamaged &&
                            state.tableValid
                    ),
                    onActions = { actionsSheetOpen = true },
                )
                }
            }

            item(key = "raw-write-card", contentType = "raw-write") {
                RawWriteSection(
                    state = state,
                    onIntent = onIntent,
                    onSourceSheetOpen = { sourceSheetOpen = true },
                )
            }
        }
        PinnedPartitionOverlay(
            selected = selected,
            partitions = orderedPartitions,
            listState = listState,
            state = state,
            onIntent = onIntent,
        )
    }

    PartitionFormatSheet(
        state = state,
        selected = state.partitions.firstOrNull { it.id == filesystemMenuTarget?.partitionId },
        target = filesystemMenuTarget,
        latestState = latestState,
        onDismiss = { filesystemMenuTarget = null },
        onIntent = onIntent,
    )
    RawSourceSheet(
        state = state,
        open = sourceSheetOpen,
        onDismiss = { sourceSheetOpen = false },
        onPickImage = onPickImage,
        onIntent = onIntent,
    )
    val selectedForActions = state.selectedPartition()
    if (actionsSheetOpen && selectedForActions != null) {
        SelectedPartitionActionsSheet(
            state = state,
            selected = selectedForActions,
            blockedHint = blockedHint,
            namesSupported = namesSupported,
            onDismiss = { actionsSheetOpen = false },
            onIntent = onIntent,
            onRename = { part ->
                state.device?.let { device ->
                    renameTargetId = part.id
                    renameBinding = PartitionBinding(
                        device = device,
                        partitionId = part.id,
                        startLba = part.startLba,
                        sectorCount = part.sectorCount,
                    )
                    renameText = part.name
                }
                actionsSheetOpen = false
            },
            onLabel = { part ->
                state.device?.let { device ->
                    labelTargetId = part.id
                    labelBinding = PartitionBinding(
                        device = device,
                        partitionId = part.id,
                        startLba = part.startLba,
                        sectorCount = part.sectorCount,
                    )
                    labelText = part.volumeLabel.orEmpty()
                }
                actionsSheetOpen = false
            },
            onFilesystemMenu = {
                filesystemMenuTarget = it
                actionsSheetOpen = false
            },
        )
    }
}


@Composable
private fun BoxScope.PinnedPartitionOverlay(
    selected: PartitionTab?,
    partitions: List<PartitionTab>,
    listState: LazyListState,
    state: AppUiState,
    onIntent: (UiIntent) -> Unit,
) {
    // The pinned copy appears only after the Layout card has scrolled completely above
    // the viewport; the card itself still owns the selector while visible. Keying off
    // layoutInfo avoids the busy-hint item shifting the index.
    val pinnedVisible by remember(selected != null) {
        derivedStateOf {
            if (selected == null) return@derivedStateOf false
            val visible = listState.layoutInfo.visibleItemsInfo
            visible.isNotEmpty() && visible.none { it.key == "layout-card" }
        }
    }
    AnimatedVisibility(
        visible = pinnedVisible,
        enter = fadeIn(tween(140)) + expandVertically(tween(220), expandFrom = Alignment.Top) +
            slideInVertically(tween(220)) { -it / 3 },
        exit = fadeOut(tween(120)) +
            shrinkVertically(tween(160), shrinkTowards = Alignment.Top) +
            slideOutVertically(tween(160)) { -it / 3 },
        modifier = Modifier
            .align(Alignment.TopCenter)
            .zIndex(2f),
    ) {
        selected?.let { live ->
            PartitionDropdown(
                partitions = partitions,
                selectedId = live.id,
                writeAccessOf = state::partitionWriteAccess,
                usageOf = state::partitionUsageSnapshot,
                phaseOf = state::partitionUsagePhase,
                sectorSize = state.diskSectorSize,
                enabled = state.actionsEnabled,
                onSelect = { onIntent(UiIntent.SelectPartition(it)) },
                showLba = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 8.dp),
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PartitionFormatSheet(
    state: AppUiState,
    selected: PartitionTab?,
    target: PartitionBinding?,
    latestState: AppUiState,
    onDismiss: () -> Unit,
    onIntent: (UiIntent) -> Unit,
) {
    if (target == null) return
    val stale = !target.matches(latestState)
    val targetName = selected?.name?.ifBlank { selected.id } ?: target.partitionId
    var formatChoice by remember(target) {
        mutableStateOf(
            selected?.filesystemId
                ?.takeIf { it in FormatCatalog.supportedFormatIds() }
                ?: state.selectedFormatId,
        )
    }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        contentColor = MaterialTheme.colorScheme.onSurface,
        tonalElevation = 1.dp,
        shape = MaterialTheme.shapes.extraLarge,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(bottom = 16.dp),
        ) {
            Text(
                text = stringResource(
                    R.string.partitions_format_sheet_title_named,
                    targetName,
                ),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier
                    .padding(horizontal = 24.dp, vertical = 8.dp)
                    .semantics { heading() },
            )
            if (stale) {
                Text(
                    text = stringResource(R.string.partitions_format_stale),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier
                        .padding(horizontal = 24.dp, vertical = 4.dp)
                        .semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
            Column(modifier = Modifier.selectableGroup()) {
                FormatCatalog.supportedFormatIds().forEach { formatId ->
                    val formatSelected = formatChoice == formatId
                    PopupChoiceBlock(
                        selected = formatSelected,
                        enabled = state.actionsEnabled && !stale,
                        role = Role.RadioButton,
                        onClick = {
                            formatChoice = formatId
                        },
                    ) {
                        ListItem(
                            headlineContent = {
                                Text(FormatCatalog.label(formatId))
                            },
                            supportingContent = {
                                Text(formatDescription(formatId))
                            },
                            leadingContent = {
                                RadioButton(
                                    selected = formatSelected,
                                    onClick = null,
                                )
                            },
                            colors = ListItemDefaults.colors(
                                containerColor = Color.Transparent,
                            ),
                        )
                    }
                }
            }
            Button(
                onClick = {
                    val chosen = formatChoice ?: return@Button
                    // Re-check at the tap: the binding may have gone stale while the
                    // sheet stayed open, and a stale target must never submit.
                    if (!stale && target.matches(latestState)) {
                        onDismiss()
                        onIntent(UiIntent.SelectFormatFilesystem(chosen))
                        onIntent(UiIntent.RequestDestructive(DestructiveAction.FORMAT_PARTITION))
                    } else {
                        onDismiss()
                    }
                },
                enabled = state.actionsEnabled && formatChoice != null && !stale,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp, vertical = 8.dp)
                    .heightIn(min = 48.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                ),
            ) {
                Text(stringResource(R.string.partitions_actions_format))
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RawSourceSheet(
    state: AppUiState,
    open: Boolean,
    onDismiss: () -> Unit,
    onPickImage: () -> Unit,
    onIntent: (UiIntent) -> Unit,
) {
    if (!open) return
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        contentColor = MaterialTheme.colorScheme.onSurface,
        tonalElevation = 1.dp,
        shape = MaterialTheme.shapes.extraLarge,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 420.dp)
                .verticalScroll(rememberScrollState())
                .padding(bottom = 16.dp),
        ) {
            Text(
                text = stringResource(R.string.partitions_raw_pick_image),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier
                    .padding(horizontal = 24.dp, vertical = 8.dp)
                    .semantics { heading() },
            )
            PopupChoiceBlock(
                onClick = {
                    onDismiss()
                    onPickImage()
                },
            ) {
                ListItem(
                    headlineContent = {
                        Text(stringResource(R.string.partitions_raw_source_phone))
                    },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                )
            }
            PopupChoiceBlock(
                onClick = {
                    onDismiss()
                    onIntent(
                        UiIntent.BeginFilesPick(
                            purpose = FilesPickPurpose.RawSource,
                            returnTab = ShellTab.Partitions,
                            target = FilesPickTarget.File,
                            // A Files-tab whole-disk synthetic volume is not a table
                            // partition; never pin its id into a pick binding.
                            partitionId = state.selectedPartition()?.id,
                        ),
                    )
                },
            ) {
                ListItem(
                    headlineContent = {
                        Text(stringResource(R.string.partitions_raw_source_stick))
                    },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SelectedPartitionCard(
    state: AppUiState,
    selected: PartitionTab,
    blockedHint: String?,
    showBlockedHint: Boolean = true,
    onActions: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    SectionCard(
        title = stringResource(R.string.partitions_selected_title),
        titleColor = MaterialTheme.colorScheme.onSurface,
        trailing = {
            InfoHelpButton(
                infoTitle = stringResource(R.string.partitions_info_help_title),
                infoText = listOf(
                    stringResource(R.string.partitions_info_help_text),
                    stringResource(R.string.partitions_vtoyefi_role_derived),
                ).joinToString("\n\n"),
            )
        },
        modifier = modifier,
    ) {
        FilledTonalButton(
            onClick = onActions,
            enabled = state.actionsEnabled,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(stringResource(R.string.partitions_actions_open))
        }
        if (showBlockedHint) {
            blockedHint?.let { hint ->
                Text(
                    text = hint,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        FactRow(
            label = stringResource(R.string.partitions_info_name_label),
            value = selected.name.ifBlank { "—" },
        )
        FactRow(
            label = stringResource(R.string.partitions_volume_label_label),
            value = selected.volumeLabel?.ifBlank { "—" } ?: "—",
        )
        if (selected.filesystemId == FilesystemId.EXT) {
            Text(
                text = stringResource(R.string.partitions_volume_label_ext_format_only),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        FactRow(
            label = stringResource(R.string.partitions_filesystem_label),
            value = selected.filesystemLabel.ifEmpty { "—" },
        )
        val sectorBytes = state.diskSectorSize.coerceAtLeast(1).toULong()
        selected.sectorCount?.let { sectors ->
            val byteCap = Long.MAX_VALUE.toULong() / sectorBytes
            val bytes = sectors.coerceAtMost(byteCap) * sectorBytes
            FactRow(
                label = stringResource(R.string.ui_partitions_info_size),
                value = formatBinarySize(bytes.toLong(), state.numberLocale),
            )
        }
        val infoStart = selected.startLba
        val infoSectors = selected.sectorCount
        if (infoStart != null && infoSectors != null && infoSectors > 0UL) {
            FactRow(
                label = stringResource(R.string.partitions_lba_label),
                value = stringResource(
                    R.string.partitions_info_lba_range_value,
                    infoStart.toLong(),
                    (infoStart + infoSectors - 1UL).toLong(),
                ),
            )
        }
        FactRow(
            label = stringResource(R.string.partitions_info_type_label),
            value = stringResource(
                if (selected.displayEfi) R.string.partitions_info_type_efi
                else R.string.partitions_info_type_data,
            ),
        )
        if (selected.displayEfi && selected.readOnly) {
            FactRow(
                label = stringResource(R.string.efi_allow_writes),
                value = stringResource(
                    if (state.isEfiWriteAllowed(selected)) R.string.answer_yes
                    else R.string.answer_no,
                ),
            )
        }
        FactRow(
            label = stringResource(R.string.bootable_label),
            value = stringResource(
                if (selected.displayBootable) R.string.answer_yes else R.string.answer_no,
            ),
        )
    }
}

/**
 * Grouped actions for the selected partition. Keeps the Partitions screen from stacking
 * every destructive and metadata control as a separate always-visible card.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SelectedPartitionActionsSheet(
    state: AppUiState,
    selected: PartitionTab,
    blockedHint: String?,
    namesSupported: Boolean,
    onDismiss: () -> Unit,
    onIntent: (UiIntent) -> Unit,
    onRename: (PartitionTab) -> Unit,
    onLabel: (PartitionTab) -> Unit,
    onFilesystemMenu: (PartitionBinding?) -> Unit,
) {
    val binding = state.device?.let { device ->
        PartitionBinding(
            device = device,
            partitionId = selected.id,
            startLba = selected.startLba,
            sectorCount = selected.sectorCount,
        )
    }
    val geometryKnown = selected.startLba != null && selected.sectorCount != null
    val editable = state.actionsEnabled && state.tableValid &&
        !state.partitionTableDamaged && !state.partitionTableAmbiguous && blockedHint == null
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        contentColor = MaterialTheme.colorScheme.onSurface,
        tonalElevation = 1.dp,
        shape = MaterialTheme.shapes.extraLarge,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(bottom = 24.dp),
        ) {
            Text(
                text = stringResource(R.string.partitions_actions_title),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier
                    .padding(horizontal = 24.dp, vertical = 8.dp)
                    .semantics { heading() },
            )
            Text(
                text = selected.name.ifBlank { selected.id },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp),
            )
            // Reasons are computed once: disabled rows explain the block inline instead
            // of leaving greyed-out labels with no cause. `blockedHint` is the reducer's
            // own write-block message (read-only partition, ambiguous layout, ...).
            val commonReason = when {
                !state.actionsEnabled -> when {
                    state.deviceBusy ->
                        stringResource(R.string.partitions_actions_reason_busy)
                    state.presence != DevicePresence.Ready ->
                        UiReducer.presenceMessage(state.presence).localized()
                    else -> stringResource(R.string.partitions_create_reason_disabled)
                }
                !state.tableValid -> stringResource(R.string.partitions_actions_reason_table)
                state.partitionTableDamaged ->
                    stringResource(R.string.partitions_actions_reason_damaged)
                state.partitionTableAmbiguous ->
                    stringResource(R.string.partitions_actions_reason_ambiguous)
                else -> null
            }
            val accessReason = commonReason ?: blockedHint
            val geometryReason = commonReason ?: if (!geometryKnown) {
                stringResource(R.string.partitions_actions_reason_geometry)
            } else {
                null
            }
            val labelFs = selected.filesystemId
            PartitionActionRow(
                label = stringResource(R.string.partitions_actions_format),
                enabled = editable && binding != null,
                reason = accessReason,
                destructive = true,
                onClick = { onFilesystemMenu(binding) },
            )
            PartitionActionRow(
                label = stringResource(R.string.partitions_actions_rename),
                enabled = editable && geometryKnown && !selected.readOnly && namesSupported,
                reason = accessReason ?: when {
                    !geometryKnown -> stringResource(R.string.partitions_actions_reason_geometry)
                    selected.readOnly -> stringResource(R.string.partitions_actions_reason_read_only)
                    !namesSupported -> stringResource(R.string.partitions_actions_reason_names)
                    else -> null
                },
                onClick = { onRename(selected) },
            )
            PartitionActionRow(
                label = stringResource(R.string.partitions_actions_label),
                enabled = editable && labelFs != null &&
                    FormatCatalog.supportsVolumeLabelRename(labelFs),
                reason = accessReason ?: if (labelFs == null ||
                    !FormatCatalog.supportsVolumeLabelRename(labelFs)
                ) {
                    stringResource(R.string.partitions_actions_reason_no_label)
                } else {
                    null
                },
                onClick = { onLabel(selected) },
            )
            PartitionActionRow(
                label = stringResource(R.string.partitions_actions_role),
                enabled = editable && geometryKnown && !selected.isVtoyEfiRole &&
                    state.isEfiWriteAllowed(selected),
                reason = accessReason ?: when {
                    !geometryKnown ->
                        stringResource(R.string.partitions_actions_reason_geometry)
                    selected.isVtoyEfiRole ->
                        stringResource(R.string.partitions_actions_reason_vtoyefi)
                    !state.isEfiWriteAllowed(selected) ->
                        stringResource(R.string.partitions_actions_reason_efi_write)
                    else -> null
                },
                onClick = {
                    if (binding != null) {
                        onIntent(
                            UiIntent.RequestSetPartitionRole(
                                role = if (selected.isEfiType) PartitionRole.Data else PartitionRole.Efi,
                                target = binding,
                            ),
                        )
                    }
                    onDismiss()
                },
            )
            PartitionActionRow(
                label = stringResource(R.string.partitions_actions_bootable) + ": " +
                    stringResource(
                        if (selected.displayBootable) R.string.answer_yes else R.string.answer_no,
                    ),
                enabled = editable && geometryKnown && !selected.isVtoyEfiRole,
                reason = accessReason ?: when {
                    !geometryKnown ->
                        stringResource(R.string.partitions_actions_reason_geometry)
                    selected.isVtoyEfiRole ->
                        stringResource(R.string.partitions_actions_reason_vtoyefi)
                    else -> null
                },
                onClick = {
                    if (binding != null) {
                        onIntent(
                            UiIntent.RequestSetPartitionBootable(
                                bootable = !selected.bootable,
                                target = binding,
                            ),
                        )
                    }
                    onDismiss()
                },
            )
            if (selected.displayEfi && selected.readOnly) {
                val switchEnabled = state.actionsEnabled && state.tableValid &&
                    !state.partitionTableDamaged && !state.partitionTableAmbiguous &&
                    geometryKnown && binding != null
                // The ESP is read-only precisely because the switch is off; requiring
                // `editable` here would make the switch unreachable forever, so the
                // switch explains only table/geometry blocks, not the read-only state.
                PartitionActionRow(
                    label = stringResource(R.string.partitions_actions_efi_write) + ": " +
                        stringResource(
                            if (state.isEfiWriteAllowed(selected)) {
                                R.string.answer_yes
                            } else {
                                R.string.answer_no
                            },
                        ),
                    enabled = switchEnabled,
                    reason = geometryReason,
                    onClick = {
                        val target = binding
                        if (target != null) {
                            onIntent(
                                if (state.isEfiWriteAllowed(selected)) {
                                    UiIntent.SetVtoyEfiWritable(selected.id, false)
                                } else {
                                    UiIntent.RequestSetVtoyEfiWritable(target)
                                },
                            )
                        }
                        onDismiss()
                    },
                )
            }
            if (selected.filesystemId == FilesystemId.EXFAT) {
                PartitionActionRow(
                    label = stringResource(R.string.partitions_actions_exfat_check),
                    enabled = state.actionsEnabled,
                    reason = commonReason,
                    onClick = {
                        onIntent(UiIntent.RunExfatCheck(selected.id))
                        onDismiss()
                    },
                )
            }
            PartitionActionRow(
                label = stringResource(R.string.partitions_actions_delete),
                enabled = editable,
                reason = accessReason,
                destructive = true,
                onClick = {
                    onIntent(UiIntent.RequestDestructive(DestructiveAction.DELETE_PARTITION))
                    onDismiss()
                },
            )
        }
    }
}

/**
 * One sheet row plus its inline block reason. Keeping the reason text in the same
 * column as the button makes a disabled action explain itself instead of relying on
 * the single top-level hint.
 */
@Composable
private fun PartitionActionRow(
    label: String,
    enabled: Boolean,
    reason: String?,
    onClick: () -> Unit,
    destructive: Boolean = false,
) {
    TextButton(
        onClick = onClick,
        enabled = enabled,
        colors = if (destructive) {
            ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
        } else {
            ButtonDefaults.textButtonColors()
        },
        modifier = Modifier.fillMaxWidth(),
    ) { Text(label) }
    if (!enabled && reason != null) {
        Text(
            text = reason,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 24.dp),
        )
    }
}

@Composable
private fun FactRow(
    label: String,
    value: String,
) {
    ListItem(
        headlineContent = {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        supportingContent = {
            Text(
                text = value,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp),
    )
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun RawWriteSection(
    state: AppUiState,
    onIntent: (UiIntent) -> Unit,
    onSourceSheetOpen: () -> Unit,
) {
    val rawName = state.stagedRawImageLabel
        ?: state.imageName?.takeIf { it.isNotBlank() }
        ?: rawSourceName(state.imageUri)
    val rawStaged = state.stagedRawImagePath != null
    val hasImage = rawName != null
    var expanded by rememberSaveable { mutableStateOf(false) }
    SectionCard(
        title = stringResource(R.string.partitions_raw_write_title),
        subtitle = null,
        trailing = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                InfoHelpButton(
                    infoTitle = stringResource(R.string.partitions_raw_info_title),
                    infoText = listOf(
                        stringResource(R.string.partitions_raw_write_subtitle),
                        stringResource(R.string.partitions_raw_overwrite_note),
                        stringResource(R.string.raw_write_not_partition_note),
                        stringResource(R.string.raw_map_snap_hint),
                        stringResource(R.string.raw_write_help_examples),
                    ).joinToString("\n\n"),
                )
                val toggleLabel = stringResource(
                    if (expanded) R.string.partitions_raw_write_collapse
                    else R.string.partitions_raw_write_expand,
                )
                IconButton(
                    onClick = { expanded = !expanded },
                    modifier = Modifier.semantics { contentDescription = toggleLabel },
                ) {
                    GlyphIcon(
                        glyph = if (expanded) Glyph.ChevronUp else Glyph.ChevronDown,
                        size = 20.dp,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
    ) {
        if (expanded) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (!hasImage) {
                Text(
                    text = stringResource(R.string.wave4_file_not_selected),
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontFamily = FontFamily.Monospace,
                    ),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Button(
                    onClick = onSourceSheetOpen,
                    enabled = state.actionsEnabled,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.partitions_raw_pick_image))
                }
            } else {
                val sourceBytes = state.rawWriteDecodedBytes()
                val numberLocale = state.numberLocale
                val sizeLabel = when {
                    sourceBytes != null && sourceBytes >= 0L ->
                        DeviceIdentity.formatCapacity(sourceBytes.toULong(), numberLocale)
                    state.stagedRawImageSizeBytes != null ->
                        DeviceIdentity.formatCapacity(
                            state.stagedRawImageSizeBytes!!.toULong(),
                            numberLocale,
                        )
                    else -> "—"
                }
                val sectorSize = state.diskSectorSize.coerceAtLeast(1)
                val sourceSectors = sourceBytes?.takeIf { it > 0L }?.let {
                    ((it + sectorSize - 1L) / sectorSize)
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = rawName.orEmpty(),
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        (state.stagedRawImagePath ?: state.imageUri)?.let { path ->
                            Text(
                                text = normalizedRestorePath(path),
                                style = MaterialTheme.typography.bodySmall.copy(
                                    fontFamily = FontFamily.Monospace,
                                ),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Text(
                            text = buildString {
                                append(sizeLabel)
                                if (sourceSectors != null) {
                                    append(", ")
                                    append(
                                        stringResource(
                                            R.string.partitions_raw_source_sectors,
                                            sourceSectors,
                                        ),
                                    )
                                }
                            },
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = FontFamily.Monospace,
                                fontFeatureSettings = "tnum",
                            ),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    val clearA11y = stringResource(R.string.partitions_raw_clear_image_a11y)
                    IconButton(
                        onClick = {
                            if (rawStaged) {
                                onIntent(UiIntent.ClearStagedRawImage(deleteFile = true))
                            } else {
                                onIntent(UiIntent.SetImage(uri = null))
                            }
                        },
                        enabled = state.operation?.state != OperationState.Running &&
                            state.operation?.state != OperationState.Queued,
                        modifier = Modifier.semantics { contentDescription = clearA11y },
                    ) {
                        GlyphIcon(glyph = Glyph.Close)
                    }
                }

                val selected = state.selectedPartition()

                val geometry = state.rawGeometry
                val rawAlignSectors = mibAlignSectors(state.diskSectorSize) ?: 1UL
                val rawSectorSize = (state.rawGeometry?.sectorSize ?: state.diskSectorSize)
                    .takeIf { it > 0 }
                val defaultTarget = when {
                    selected?.startLba != null -> RawTarget.Selected
                    state.freeRegions.any { it.sectorCount > 0UL } -> RawTarget.Free
                    else -> RawTarget.Custom
                }
                val defaultStartLba = when (defaultTarget) {
                    RawTarget.WholeDisk -> 0UL
                    RawTarget.Selected -> selected?.startLba ?: 0UL
                    RawTarget.Free ->
                        state.freeRegions.firstOrNull { it.sectorCount > 0UL }?.startLba ?: 0UL
                    RawTarget.Custom -> 0UL
                }
                val defaultAlignedStart =
                    PartitionRangeMath.alignUp(defaultStartLba, rawAlignSectors)
                var customStart by rememberSaveable(
                    state.device?.identity,
                    state.device?.attachGeneration,
                    state.selectedPartitionId,
                    state.imageUri,
                    state.stagedRawImagePath,
                ) { mutableStateOf(defaultAlignedStart.toString()) }
                var customStartMib by rememberSaveable(
                    state.device?.identity,
                    state.device?.attachGeneration,
                    state.selectedPartitionId,
                    state.imageUri,
                    state.stagedRawImagePath,
                ) {
                    mutableStateOf(
                        rawSectorSize?.let { formatMibInput(defaultAlignedStart, it) }.orEmpty(),
                    )
                }
                var rawTargetName by rememberSaveable(
                    state.device?.identity,
                    state.device?.attachGeneration,
                    state.selectedPartitionId,
                    state.imageUri,
                    state.stagedRawImagePath,
                ) { mutableStateOf(defaultTarget.name) }
                var rawUnitName by rememberSaveable(
                    state.device?.identity,
                    state.device?.attachGeneration,
                    state.selectedPartitionId,
                    state.imageUri,
                    state.stagedRawImagePath,
                ) { mutableStateOf(RawStartUnit.Lba.name) }
                val rawTarget = RawTarget.valueOf(rawTargetName)
                val rawUnit = RawStartUnit.valueOf(rawUnitName)
                fun setRawStart(lba: ULong) {
                    val aligned = PartitionRangeMath.alignUp(lba, rawAlignSectors)
                    customStart = aligned.toString()
                    customStartMib = rawSectorSize?.let { formatMibInput(aligned, it) }.orEmpty()
                }
                fun chooseRawTarget(target: RawTarget) {
                    rawTargetName = target.name
                    when (target) {
                        RawTarget.WholeDisk -> setRawStart(0UL)
                        RawTarget.Selected -> setRawStart(selected?.startLba ?: 0UL)
                        RawTarget.Free -> setRawStart(
                            state.freeRegions.firstOrNull { it.sectorCount > 0UL }?.startLba ?: 0UL,
                        )
                        RawTarget.Custom -> Unit
                    }
                }
                val typedCustomStart = customStart.trim().toULongOrNull()
                val alignedCustomStart = typedCustomStart?.let { value ->
                    PartitionRangeMath.alignUp(value, rawAlignSectors)
                }
                val mibValue = customStartMib
                val typedMib = mibValue.replace(',', '.').toBigDecimalOrNull()
                val mibError = mibValue.isNotBlank() &&
                    (typedMib == null ||
                        rawSectorSize == null ||
                        typedMib < java.math.BigDecimal.ZERO ||
                        rawStartLbaFromMib(mibValue, rawSectorSize) == null)
                Text(
                    text = stringResource(R.string.partitions_raw_target_label),
                    style = MaterialTheme.typography.bodySmall,
                )
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    FilterChip(
                        selected = rawTarget == RawTarget.WholeDisk,
                        onClick = { chooseRawTarget(RawTarget.WholeDisk) },
                        enabled = state.actionsEnabled,
                        label = { Text(stringResource(R.string.partitions_raw_target_whole_disk)) },
                    )
                    FilterChip(
                        selected = rawTarget == RawTarget.Selected,
                        onClick = { chooseRawTarget(RawTarget.Selected) },
                        enabled = state.actionsEnabled && selected?.startLba != null,
                        label = { Text(stringResource(R.string.partitions_raw_target_selected)) },
                    )
                    FilterChip(
                        selected = rawTarget == RawTarget.Free,
                        onClick = { chooseRawTarget(RawTarget.Free) },
                        enabled = state.actionsEnabled &&
                            state.freeRegions.any { it.sectorCount > 0UL },
                        label = { Text(stringResource(R.string.partitions_raw_target_free)) },
                    )
                }
                if (rawTarget == RawTarget.WholeDisk || alignedCustomStart == 0UL) {
                    Text(
                        text = stringResource(R.string.raw_write_whole_disk_warning),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = if (rawUnit == RawStartUnit.Lba) customStart else customStartMib,
                        onValueChange = { text ->
                            rawTargetName = RawTarget.Custom.name
                            if (rawUnit == RawStartUnit.Lba) {
                                val digits = text.filter { ch -> ch.isDigit() }
                                customStart = digits
                                customStartMib = digits.toULongOrNull()?.let { typed ->
                                    PartitionRangeMath.alignUp(typed, rawAlignSectors)
                                }?.let { aligned ->
                                    rawSectorSize?.let { size -> formatMibInput(aligned, size) }
                                }.orEmpty()
                            } else {
                                val normalized = text
                                    .filter { ch -> ch.isDigit() || ch == '.' || ch == ',' }
                                    .replace(',', '.')
                                customStartMib = normalized
                                // An empty or unparsable MiB field must disarm the draft
                                // instead of keeping the previously armed LBA.
                                customStart = rawSectorSize
                                    ?.let { rawStartLbaFromMib(normalized, it) }
                                    ?.toString()
                                    .orEmpty()
                            }
                        },
                        label = {
                            Text(
                                stringResource(
                                    if (rawUnit == RawStartUnit.Lba) {
                                        R.string.raw_write_start_label
                                    } else {
                                        R.string.raw_write_start_mib_label
                                    },
                                ),
                            )
                        },
                        singleLine = true,
                        isError = if (rawUnit == RawStartUnit.Lba) {
                            customStart.isNotBlank() && customStart.toULongOrNull() == null
                        } else {
                            mibError
                        },
                        supportingText = {
                            val message = when {
                                rawUnit == RawStartUnit.Lba &&
                                    customStart.isNotBlank() &&
                                    customStart.toULongOrNull() == null ->
                                    stringResource(R.string.partitions_raw_field_lba_invalid)
                                rawUnit == RawStartUnit.Mib && mibError ->
                                    stringResource(R.string.partitions_raw_field_mib_invalid)
                                alignedCustomStart != null &&
                                    alignedCustomStart != typedCustomStart ->
                                    stringResource(
                                        R.string.raw_write_start_aligned,
                                        alignedCustomStart.toLong(),
                                    )
                                else -> null
                            }
                            if (message != null) Text(message)
                        },
                        keyboardOptions = KeyboardOptions(
                            keyboardType = if (rawUnit == RawStartUnit.Lba) {
                                KeyboardType.Number
                            } else {
                                KeyboardType.Decimal
                            },
                            imeAction = ImeAction.Done,
                        ),
                        keyboardActions = KeyboardActions(
                            onDone = {
                                alignedCustomStart?.let { setRawStart(it) }
                            },
                        ),
                        modifier = Modifier.weight(1f),
                    )
                    FilterChip(
                        selected = rawUnit == RawStartUnit.Lba,
                        onClick = {
                            if (rawUnit != RawStartUnit.Lba) {
                                (alignedCustomStart ?: typedCustomStart)?.let { lba -> setRawStart(lba) }
                                rawUnitName = RawStartUnit.Lba.name
                            }
                        },
                        enabled = state.actionsEnabled,
                        label = { Text(stringResource(R.string.partitions_raw_unit_lba)) },
                    )
                    FilterChip(
                        selected = rawUnit == RawStartUnit.Mib,
                        onClick = {
                            if (rawUnit != RawStartUnit.Mib) {
                                (alignedCustomStart ?: typedCustomStart)?.let { lba -> setRawStart(lba) }
                                rawUnitName = RawStartUnit.Mib.name
                            }
                        },
                        enabled = state.actionsEnabled && rawSectorSize != null,
                        label = { Text(stringResource(R.string.partitions_raw_unit_mib)) },
                    )
                }
                geometry?.let { liveGeometry ->
                    RawPlanMap(
                        geometry = liveGeometry,
                        startLba = alignedCustomStart ?: 0UL,
                        sectorCount = sourceSectors?.toULong(),
                        onStartChange = { started ->
                            rawTargetName = RawTarget.Custom.name
                            customStart = started.toString()
                            rawSectorSize?.let { size ->
                                customStartMib = formatMibInput(started, size)
                            }
                        },
                    )
                }
                val draftStart: ULong? = alignedCustomStart
                val plan = geometry?.let { live ->
                    draftStart?.let { RawRangePlan.planFromSourceSize(it, sourceBytes, live) }
                }
                val planRange = (plan as? RawWritePlan.Ready)?.range
                val planProblems =
                    ((plan as? RawWritePlan.Rejected)?.problems ?: emptySet())
                        .filterNot { sourceBytes == null && it == RawRangeProblem.SourceSizeUnknown }
                        .toSet()
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (state.rawSizeMeasuring) {
                    Text(
                        text = stringResource(R.string.raw_write_size_measuring),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    TextButton(onClick = { onIntent(UiIntent.CancelRawSourceMeasurement) }) {
                        Text(stringResource(R.string.raw_write_cancel_measure))
                    }
                } else if (state.rawMeasurementWaitingForPrevious) {
                    Text(
                        text = stringResource(R.string.raw_write_size_waiting_previous),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    TextButton(onClick = { onIntent(UiIntent.CancelRawSourceMeasurement) }) {
                        Text(stringResource(R.string.raw_write_cancel_measure))
                    }
                } else if (state.rawMeasurementPending) {
                    Text(
                        text = stringResource(R.string.raw_write_size_waiting),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else if (state.rawDecodedSizeError != null || state.rawDecodedErrorKind != null) {
                    val text = when (state.rawDecodedErrorKind) {
                        RawMeasureError.Busy -> stringResource(R.string.raw_write_error_busy)
                        RawMeasureError.CloseCapacity ->
                            stringResource(R.string.raw_write_error_close_capacity)
                        RawMeasureError.Failed, null ->
                            stringResource(R.string.raw_write_size_measure_failed)
                    }
                    Text(
                        text = text,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                } else if (sourceBytes == null) {
                    Text(
                        text = stringResource(R.string.raw_write_problem_source_unknown),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                if (sourceBytes == null &&
                    !state.rawSizeMeasuring &&
                    !state.rawMeasurementPending &&
                    !state.rawMeasurementWaitingForPrevious
                ) {
                    TextButton(
                        onClick = { onIntent(UiIntent.RetryRawSourceMeasurement) },
                        enabled = state.actionsEnabled,
                    ) {
                        Text(stringResource(R.string.settings_retry))
                    }
                }
                if (geometry != null && planRange != null) {
                    val attachment = state.device?.let {
                        RangeProbeAttachment(
                            identity = it.identity,
                            attachGeneration = it.attachGeneration,
                        )
                    }
                    val probe = state.rangeProbe
                    val probeFresh = attachment != null && probe != null && probe.matches(
                        planRange,
                        geometry.diskSectorCount,
                        geometry.sectorSize,
                        attachment,
                    )
                    TextButton(
                        onClick = {
                            onIntent(
                                UiIntent.RequestRangeProbe(
                                    planRange.startLba,
                                    planRange.sectorCount,
                                ),
                            )
                        },
                        enabled = state.actionsEnabled,
                    ) {
                        Text(stringResource(R.string.raw_probe_action))
                    }
                    if (probeFresh && probe != null) {
                        Text(
                            text = when (probe.finding) {
                                RangeProbeFinding.DataPresent -> stringResource(
                                    R.string.raw_probe_data_present,
                                    probe.dataSectors,
                                    probe.sampledSectors.size,
                                )
                                RangeProbeFinding.NoDataInSamples -> stringResource(
                                    R.string.raw_probe_no_data_sampled,
                                    probe.sampledSectors.size,
                                )
                                RangeProbeFinding.Unknown ->
                                    stringResource(R.string.raw_probe_unknown)
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

                var rawAdvancedOpen by rememberSaveable(
                    state.imageUri,
                    state.stagedRawImagePath,
                ) { mutableStateOf(false) }
                TextButton(
                    onClick = { rawAdvancedOpen = !rawAdvancedOpen },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = stringResource(R.string.partitions_raw_advanced_title),
                        modifier = Modifier.weight(1f),
                    )
                    GlyphIcon(
                        glyph = if (rawAdvancedOpen) Glyph.ChevronUp else Glyph.ChevronDown,
                        modifier = Modifier.size(18.dp),
                    )
                }
                if (rawAdvancedOpen) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = stringResource(R.string.raw_verify_mode_label),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        listOf(
                            RawVerifyMode.Full to R.string.raw_verify_mode_full,
                            RawVerifyMode.Quick to R.string.raw_verify_mode_quick,
                            RawVerifyMode.None to R.string.raw_verify_mode_none,
                        ).forEach { (mode, label) ->
                            FilterChip(
                                selected = state.rawVerifyMode == mode,
                                onClick = { onIntent(UiIntent.SetRawVerifyMode(mode)) },
                                enabled = state.actionsEnabled,
                                label = { Text(stringResource(label)) },
                            )
                        }
                    }
                    var expectedShaInput by rememberSaveable(
                        state.imageUri,
                        state.stagedRawImagePath,
                        state.rawExpectedSha256,
                    ) { mutableStateOf(state.rawExpectedSha256.orEmpty()) }
                    OutlinedTextField(
                        value = expectedShaInput,
                        onValueChange = { text ->
                            val filtered = text
                                .filter { it.isDigit() || it in 'a'..'f' || it in 'A'..'F' }
                                .take(64)
                                .lowercase(java.util.Locale.US)
                            expectedShaInput = filtered
                            onIntent(UiIntent.SetRawExpectedSha256(filtered))
                        },
                        label = { Text(stringResource(R.string.raw_expected_sha_label)) },
                        placeholder = { Text(stringResource(R.string.raw_expected_sha_hint)) },
                        singleLine = true,
                        isError = expectedShaInput.isNotEmpty() && expectedShaInput.length != 64,
                        supportingText = {
                            if (expectedShaInput.isNotEmpty() && expectedShaInput.length != 64) {
                                Text(stringResource(R.string.raw_expected_sha_invalid))
                            }
                        },
                        enabled = state.actionsEnabled && state.rawVerifyMode != RawVerifyMode.None,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                }
                if (geometry == null) {
                    EmptyHint(
                        stringResource(R.string.raw_write_geometry_unavailable),
                        modifier = Modifier.semantics {
                            liveRegion = LiveRegionMode.Polite
                        },
                    )
                } else {

                    val rangeAssessment = planRange?.let { range ->
                        assessRawRange(
                            state = state,
                            geometry = geometry,
                            rangeStart = range.startLba,
                            rangeCount = range.sectorCount,
                            selected = selected,
                            wholeDisk = range.startLba == 0UL,
                        )
                    }

                    planRange?.let { range ->
                        val end = range.startLba + range.sectorCount - 1UL
                        val sectorSize = geometry.sectorSize
                        val startMibText = formatMibDecimal(range.startLba, sectorSize)
                        val endMibText = formatMibDecimal(end + 1UL, sectorSize)
                        val startLbaText = formatGroupedULong(range.startLba)
                        val endLbaText = formatGroupedULong(end)
                        val countText = formatGroupedULong(range.sectorCount)
                        val monoFacts = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontFeatureSettings = "tnum",
                        )
                        // One line carries both units; the map and the input fields
                        // already repeat the start, so per-unit rows only added noise.
                        Text(
                            text = stringResource(
                                R.string.partitions_raw_binding,
                                startLbaText,
                                endLbaText,
                                countText,
                                startMibText,
                                endMibText,
                            ),
                            style = monoFacts,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        // The destructive dialog repeats this, but the decision starts
                        // here: name the drive and the exact byte count up front.
                        state.device?.let { device -> device.displayName(state.numberLocale) }?.let { name ->
                            Text(
                                text = stringResource(
                                    R.string.partitions_raw_confirm_target,
                                    name,
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        val sectorBytes = sectorSize.coerceAtLeast(1).toULong()
                        if (range.sectorCount <= ULong.MAX_VALUE / sectorBytes) {
                            val writeBytes = range.sectorCount * sectorBytes
                            Text(
                                text = stringResource(
                                    R.string.partitions_raw_confirm_bytes,
                                    formatBinarySize(
                                        writeBytes.coerceAtMost(Long.MAX_VALUE.toULong()).toLong(),
                                        state.numberLocale,
                                    ),
                                    formatGroupedULong(writeBytes),
                                ),
                                style = monoFacts,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        rangeAssessment?.message?.let { warning ->
                            Text(
                                text = warning,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (rangeAssessment.ok) {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                } else {
                                    MaterialTheme.colorScheme.error
                                },
                                modifier = if (rangeAssessment.ok) {
                                    Modifier
                                } else {
                                    Modifier.semantics {
                                        liveRegion = LiveRegionMode.Polite
                                    }
                                },
                            )
                        }
                    }

                    planProblems.forEach { problem ->
                        Text(
                            text = stringResource(
                                when (problem) {
                                    RawRangeProblem.EmptyRange -> R.string.raw_write_problem_empty
                                    RawRangeProblem.BeyondEndOfDisk -> R.string.raw_write_problem_beyond_disk
                                    RawRangeProblem.RangeTooLarge -> R.string.raw_write_problem_too_large
                                    RawRangeProblem.SourceLargerThanRange ->
                                        R.string.raw_write_problem_source_larger
                                    RawRangeProblem.SourceSizeUnknown ->
                                        R.string.raw_write_problem_source_unknown
                                    RawRangeProblem.SourceEmpty ->
                                        R.string.raw_write_problem_source_empty
                                    RawRangeProblem.SourceSizeOverflow ->
                                        R.string.raw_write_problem_source_overflow
                                },
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.semantics {
                                liveRegion = LiveRegionMode.Polite
                            },
                        )
                    }
                    if (plan is RawWritePlan.Ready) {
                        plan.warnings.forEach { warning ->
                            when (warning) {
                                is RawRangeWarning.UnalignedStart -> Text(
                                    text = stringResource(
                                        R.string.raw_write_warning_unaligned,
                                        warning.startLba.toLong(),
                                        warning.alignmentSectors.toLong(),
                                    ),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                is RawRangeWarning.SchemeNotTrusted -> Text(
                                    text = stringResource(R.string.raw_write_warning_scheme),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                is RawRangeWarning.MetadataCoverageUnknown -> Text(
                                    text = stringResource(R.string.raw_map_metadata_incomplete),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                // The map above already lists every covered object with
                                // the same LBAs; printing them again duplicated the block.
                                is RawRangeWarning.OverlapsObjects -> Unit
                            }
                        }
                    }

                    // The draft start is aligned before planning, so this is a guard for
                    // any future plan source; an unaligned ready range must not reach the
                    // confirmation merely because the map warned about it.
                    val unalignedPlan = (plan as? RawWritePlan.Ready)?.warnings
                        ?.any { it is RawRangeWarning.UnalignedStart } == true
                    val writeEnabled = state.actionsEnabled && planRange != null &&
                        planProblems.isEmpty() &&
                        rangeAssessment?.ok == true && !unalignedPlan
                    val unalignedReason = if (unalignedPlan) {
                        stringResource(R.string.partitions_raw_write_reason_unaligned)
                    } else {
                        null
                    }
                    val busyReason = if (!state.actionsEnabled) {
                        when {
                            state.deviceBusy -> stringResource(
                                R.string.partitions_raw_write_reason_busy,
                            )
                            state.presence != DevicePresence.Ready ->
                                UiReducer.presenceMessage(state.presence).localized()
                            else -> stringResource(R.string.partitions_raw_write_reason_busy)
                        }
                    } else {
                        null
                    }
                    val rangeReason = if (draftStart == null) {
                        stringResource(R.string.partitions_raw_write_reason_start)
                    } else {
                        // A rejected plan already lists its own problem (empty range,
                        // too large, ...) in the error block above.
                        null
                    }
                    val sourceReason = if (sourceBytes == null &&
                        !state.rawSizeMeasuring &&
                        !state.rawMeasurementPending &&
                        !state.rawMeasurementWaitingForPrevious
                    ) {
                        stringResource(R.string.partitions_raw_write_reason_source)
                    } else {
                        null
                    }
                    val blockedReasons = listOfNotNull(
                        unalignedReason,
                        busyReason,
                        rangeReason,
                        sourceReason,
                    )
                    if (!writeEnabled && blockedReasons.isNotEmpty()) {
                        Text(
                            text = stringResource(R.string.partitions_raw_write_blocked_heading),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.semantics {
                                liveRegion = LiveRegionMode.Polite
                            },
                        )
                        blockedReasons.forEach { reason ->
                            Text(
                                text = reason,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                    }

                    OperationAction(
                        state = state,
                        onIntent = onIntent,
                                                applyButton = OperationApply(
                            label = stringResource(R.string.partitions_raw_write_sectors),
                            enabled = writeEnabled,
                            onClick = {
                                draftStart?.let { start ->
                                    onIntent(UiIntent.RequestRawWrite(start))
                                }
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.errorContainer,
                                contentColor = MaterialTheme.colorScheme.onErrorContainer,
                            ),
                        ),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    )
                }
            }
        }

    }
}
}

private enum class RawTarget { WholeDisk, Selected, Free, Custom }

private enum class RawStartUnit { Lba, Mib }

private data class RawRangeAssessment(
    val ok: Boolean,
    val outOfDisk: Boolean,
    val roEfiBlocked: Boolean,
    val message: String?,
)

@Composable
private fun assessRawRange(
    state: AppUiState,
    geometry: usb.partition.RawRangeGeometry,
    rangeStart: ULong,
    rangeCount: ULong,
    selected: PartitionTab?,
    wholeDisk: Boolean,
): RawRangeAssessment {
    if (rangeCount == 0UL || rangeStart > ULong.MAX_VALUE - rangeCount) {
        return RawRangeAssessment(
            ok = false,
            outOfDisk = true,
            roEfiBlocked = false,
            message = stringResource(R.string.partitions_raw_range_out),
        )
    }
    val rangeEnd = rangeStart + rangeCount
    if (rangeEnd > geometry.diskSectorCount) {
        return RawRangeAssessment(
            ok = false,
            outOfDisk = true,
            roEfiBlocked = false,
            message = stringResource(R.string.partitions_raw_range_out),
        )
    }
    val overlaps = geometry.overlaps(rangeStart, rangeCount)
    val touchesTableOrBoot = overlaps.any {
        it.target.kind == RawObjectKind.TableArea || it.target.kind == RawObjectKind.BootArea
    }
    val touchesLba0 = rangeStart == 0UL
    val partitionHits = overlaps.filter { it.target.kind == RawObjectKind.Partition }
    val selectedStart = selected?.startLba
    val selectedCount = selected?.sectorCount
    val selectedEnd =
        if (selectedStart != null && selectedCount != null &&
            selectedStart <= ULong.MAX_VALUE - selectedCount
        ) {
            selectedStart + selectedCount
        } else {
            null
        }
    val onlySelected = selectedStart != null && selectedEnd != null &&
        rangeStart >= selectedStart && rangeEnd <= selectedEnd &&
        partitionHits.isNotEmpty() &&
        partitionHits.all {
            it.target.startLba == selectedStart &&
                it.target.endLbaExclusive == selectedEnd
        } &&
        !touchesTableOrBoot
    val insideFree = partitionHits.isEmpty() && !touchesTableOrBoot && !touchesLba0
    // Whole-disk raw write necessarily replaces the table and boot sectors; the
    // destructive confirmation is the gate, not a range veto that made the chip inert.
    val refinedOk = wholeDisk || insideFree || onlySelected

    var roEfiBlocked = false
    if (!wholeDisk) {
        for (hit in partitionHits) {
            val part = state.partitions.firstOrNull { p ->
                p.startLba == hit.target.startLba && p.sectorCount == hit.target.sectorCount
            } ?: continue
            val access = state.partitionWriteAccess(part)
            val readOnly = access == PartitionWriteAccess.ReadOnly ||
                access == PartitionWriteAccess.DriverReadOnly || part.readOnly
            if (readOnly && !state.isEfiWriteAllowed(part)) {
                roEfiBlocked = true
                break
            }
        }
    }

    val message = when {
        wholeDisk -> stringResource(R.string.partitions_raw_range_whole_disk)
        roEfiBlocked -> stringResource(R.string.partitions_raw_range_ro_efi)
        // The map lists the covered objects; this line still names the reason the
        // Write button is unavailable instead of leaving it silently disabled.
        !refinedOk -> stringResource(R.string.partitions_raw_range_touches_protected)
        else -> stringResource(R.string.partitions_raw_range_ok)
    }
    return RawRangeAssessment(
        ok = refinedOk && !roEfiBlocked,
        outOfDisk = false,
        roEfiBlocked = roEfiBlocked,
        message = message,
    )
}

/**
 * Exact LBA overview: proportional widths follow diskSectorCount with
 * leading/internal/trailing gaps. Segments label themselves only when wide enough;
 * tiny segments stay selectable in the partition list and dropdown.
 * Invalid geometry shows a localized reason instead of a map.
 */
private data class StripSegment(
    val partition: PartitionTab? = null,
    val free: FreeRegionUi? = null,
    val gapStart: ULong? = null,
    val gapSectorCount: ULong? = null,
)

private data class StripGeometry(
    val valid: Boolean,
    val segments: List<StripSegment>,
)

private data class StripVisibility(
    val special: Boolean,
    val reserved: Boolean,
    val partition: Boolean,
    val free: Boolean,
    val gap: Boolean,
)

private data class StripWidths(
    val widths: List<Dp>,
    val contentWidth: Dp,
)
private fun segmentStart(segment: StripSegment): ULong =
    segment.partition?.startLba ?: segment.free?.startLba ?: segment.gapStart ?: 0UL

private fun segmentSpan(segment: StripSegment): ULong =
    segment.partition?.sectorCount ?: segment.free?.sectorCount ?: segment.gapSectorCount ?: 0UL
private fun segmentEnd(segment: StripSegment): ULong =
    segmentStart(segment).let { start ->
        val span = segmentSpan(segment)
        if (start > ULong.MAX_VALUE - span) ULong.MAX_VALUE else start + span
    }

/** Exact pairwise intersections of live partitions, using their exclusive end LBAs. */
private fun overlappingPartitions(
    partitions: List<PartitionTab>,
): List<Triple<PartitionTab, PartitionTab, ULong>> {
    data class Range(val partition: PartitionTab, val start: ULong, val end: ULong)
    val ranges = partitions.mapNotNull { partition ->
        val start = partition.startLba ?: return@mapNotNull null
        val count = partition.sectorCount?.takeIf { it > 0UL } ?: return@mapNotNull null
        if (start > ULong.MAX_VALUE - count) return@mapNotNull null
        Range(partition, start, start + count)
    }.sortedBy { it.start }
    val result = mutableListOf<Triple<PartitionTab, PartitionTab, ULong>>()
    for (i in ranges.indices) {
        for (j in i + 1 until ranges.size) {
            val first = ranges[i]
            val second = ranges[j]
            if (second.start >= first.end) break
            val overlapStart = maxOf(first.start, second.start)
            val overlapEnd = minOf(first.end, second.end)
            if (overlapEnd > overlapStart) {
                result += Triple(
                    first.partition,
                    second.partition,
                    overlapEnd - overlapStart,
                )
            }
        }
    }
    return result
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PartitionSelectStrip(
    state: AppUiState,
    canCreateFree: (FreeRegionUi) -> Boolean,
    onSelectPartition: (String) -> Unit,
    onSelectFree: (FreeRegionUi) -> Unit,
) {
    val diskSectorCount = state.device?.capacityBytes
        ?.div(state.diskSectorSize.coerceAtLeast(1).toULong())
        ?.takeIf { it > 0UL }
        ?: return
    val geometry = remember(state.partitions, state.freeRegions, diskSectorCount) {
        val partitions = state.partitions
            .filter { (it.sectorCount ?: 0uL) > 0uL }
            .sortedWith(compareBy<PartitionTab> { it.startLba ?: ULong.MAX_VALUE }.thenBy { it.id })
        val sourceSegments = buildList {
            partitions.forEach { add(StripSegment(partition = it)) }
            state.freeRegions.filter { it.sectorCount > 0UL }.forEach { add(StripSegment(free = it)) }
        }.sortedWith(compareBy { segmentStart(it) })
        val valid = sourceSegments.zipWithNext().all { (a, b) ->
            segmentEnd(a) >= segmentStart(a) && segmentEnd(a) <= segmentStart(b)
        } && sourceSegments.all {
            segmentStart(it) <= diskSectorCount && segmentEnd(it) >= segmentStart(it) &&
                segmentEnd(it) <= diskSectorCount
        }
        val segments = if (valid) {
            buildList {
                var cursor = 0UL
                sourceSegments.forEach { segment ->
                    val start = segmentStart(segment)
                    if (start > cursor) {
                        add(StripSegment(gapStart = cursor, gapSectorCount = start - cursor))
                    }
                    add(segment)
                    cursor = segmentEnd(segment)
                }
                if (diskSectorCount > cursor) {
                    add(StripSegment(gapStart = cursor, gapSectorCount = diskSectorCount - cursor))
                }
            }
        } else emptyList()
        StripGeometry(valid, segments)
    }
    val segments = geometry.segments
    if (!geometry.valid) {
        Text(
            text = stringResource(R.string.partitions_strip_geometry_unavailable),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
        return
    }
    if (segments.isEmpty()) return
    val selectedFill = MaterialTheme.colorScheme.primary
    val selectedContent = MaterialTheme.colorScheme.onPrimary
    val selectedBorder = MaterialTheme.colorScheme.onSurface
    // Container roles stay legible in both themes without turning the strip into a row
    // of near-black alpha blocks. Selected remains the sole full-primary fill.
    val partitionFill = MaterialTheme.colorScheme.primaryContainer
    val partitionInk = MaterialTheme.colorScheme.onPrimaryContainer
    val specialFill = MaterialTheme.colorScheme.tertiaryContainer
    val specialInk = MaterialTheme.colorScheme.onTertiaryContainer
    val reservedFill = MaterialTheme.colorScheme.secondaryContainer
    val reservedInk = MaterialTheme.colorScheme.onSecondaryContainer
    val freeFill = MaterialTheme.colorScheme.surfaceContainerHighest
    val freeInk = MaterialTheme.colorScheme.onSurfaceVariant
    val gapFill = MaterialTheme.colorScheme.surfaceContainer
    val gapInk = MaterialTheme.colorScheme.onSurfaceVariant
    val dividerColor = MaterialTheme.colorScheme.surfaceContainer
    val outlineVariant = MaterialTheme.colorScheme.outlineVariant
    val stripShape = RoundedCornerShape(10.dp)
    val visibility = remember(segments) {
        var special = false
        var reserved = false
        var partition = false
        var free = false
        var gap = false
        for (segment in segments) {
            val p = segment.partition
            if (p != null) {
                if (p.special) special = true
                if (p.reserved) reserved = true
                if (!p.special && !p.reserved) partition = true
            }
            if (segment.free != null) free = true
            if (segment.gapSectorCount != null) gap = true
        }
        StripVisibility(special, reserved, partition, free, gap)
    }
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .clip(stripShape)
            .border(1.dp, outlineVariant, stripShape),
    ) {
        // Keep tiny partitions selectable without hiding larger proportions. When the
        // minimum widths no longer fit, the strip scrolls instead of collapsing to pixels.
        val density = LocalDensity.current
        val strip = remember(segments, maxWidth, canCreateFree, density) {
            val viewportPx = with(density) { maxWidth.roundToPx() }
            val minimumPx = with(density) { 48.dp.roundToPx() }
            val widthsPx = stripSegmentWidthsPx(
                spans = segments.map(::segmentSpan),
                interactive = segments.map { segment ->
                    segment.partition != null ||
                        (segment.free != null && canCreateFree(segment.free))
                },
                totalSectors = diskSectorCount,
                viewportPx = viewportPx,
                minimumPx = minimumPx,
            )
            StripWidths(
                widths = with(density) { widthsPx.map { it.toDp() } },
                contentWidth = with(density) { widthsPx.sum().toDp() },
            )
        }
        val widths = strip.widths
        val contentWidth = strip.contentWidth
        val stripScroll = rememberScrollState()
        LaunchedEffect(
            state.selectedPartitionId,
            widths,
            contentWidth,
            maxWidth,
            stripScroll.maxValue,
        ) {
            // Widths can shrink when partitions change; a stale scroll offset would then
            // draw the strip shifted past the left edge.
            if (stripScroll.value > stripScroll.maxValue) {
                stripScroll.scrollTo(stripScroll.maxValue)
            }
            val selectedId = state.selectedPartitionId ?: return@LaunchedEffect
            if (contentWidth <= maxWidth) return@LaunchedEffect
            val index = segments.indexOfFirst { it.partition?.id == selectedId }
            if (index < 0) return@LaunchedEffect
            val before = widths.take(index).fold(0.dp) { total, width -> total + width }
            // Reveal the selection with the least movement. Centring it pushed the start
            // of the strip (and the selected border near an edge) off-screen on open.
            val (beforePx, widthPx, viewportPx) = with(density) {
                Triple(before.toPx(), widths[index].toPx(), maxWidth.toPx())
            }
            val current = stripScroll.value.toFloat()
            val target = when {
                beforePx < current -> beforePx
                beforePx + widthPx > current + viewportPx -> beforePx + widthPx - viewportPx
                else -> return@LaunchedEffect
            }
            stripScroll.animateScrollTo(target.toInt().coerceIn(0, stripScroll.maxValue))
        }
        val sectorBytes = state.diskSectorSize.coerceAtLeast(1).toULong()
        fun sizeLabel(segment: StripSegment): String {
            val maxSectors = Long.MAX_VALUE.toULong() / sectorBytes
            val bytes = segmentSpan(segment).coerceAtMost(maxSectors) * sectorBytes
            return formatBinarySize(bytes.toLong(), state.numberLocale)
        }
        Row(
            modifier = Modifier
                .then(
                    if (contentWidth > maxWidth) {
                        Modifier.horizontalScroll(stripScroll, overscrollEffect = null)
                    } else {
                        Modifier
                    },
                )
                .width(contentWidth)
                .heightIn(min = 52.dp)
                .selectableGroup(),
        ) {
            segments.forEachIndexed { index, segment ->
                val partition = segment.partition
                val free = segment.free
                val isSelected =
                    partition != null && partition.id == state.selectedPartitionId
                val freeCreatable = free != null && canCreateFree(free)
                val fill = when {
                    partition != null && isSelected -> selectedFill
                    partition != null && partition.special -> specialFill
                    partition != null && partition.reserved -> reservedFill
                    partition != null -> partitionFill
                    free != null -> freeFill
                    else -> gapFill
                }
                val ink = when {
                    partition != null && isSelected -> selectedContent
                    partition != null && partition.special -> specialInk
                    partition != null && partition.reserved -> reservedInk
                    partition != null -> partitionInk
                    free != null -> freeInk
                    else -> gapInk
                }
                val segmentWidth = widths[index]
                val segmentSizeLabel = sizeLabel(segment)
                val description = when {
                    partition != null -> buildString {
                        append(
                            stringResource(
                                R.string.partitions_strip_item_a11y_name,
                                partition.name.ifBlank { partition.id },
                            ),
                        )
                        // Colour alone must not carry the special/reserved distinction.
                        if (partition.special) {
                            append(", ")
                            append(stringResource(R.string.partitions_strip_legend_special))
                        }
                        if (partition.reserved) {
                            append(", ")
                            append(stringResource(R.string.partitions_strip_legend_reserved))
                        }
                        append(", ")
                        append(segmentSizeLabel)
                        append(", ")
                        append(partition.filesystemLabel)
                    }
                    free != null && freeCreatable -> stringResource(
                        R.string.partitions_strip_free_tap_a11y,
                        segmentSizeLabel,
                    )
                    free != null -> stringResource(R.string.partitions_strip_free)
                    else -> stringResource(R.string.partitions_strip_unallocated)
                }
                Box(
                    modifier = Modifier
                        .width(segmentWidth)
                        .fillMaxHeight()
                        .background(fill)
                        .then(
                            when {
                                isSelected -> Modifier.border(2.dp, selectedBorder)
                                // Free space and gaps share the container family; a hairline
                                // keeps the actionable free span distinct without color alone.
                                free != null -> Modifier.border(1.dp, outlineVariant)
                                else -> Modifier
                            },
                        )
                        .then(
                            when {
                                partition != null -> Modifier.selectable(
                                    selected = isSelected,
                                    enabled = state.actionsEnabled,
                                    role = Role.RadioButton,
                                    onClick = { onSelectPartition(partition.id) },
                                )
                                free != null && freeCreatable -> Modifier.clickable(
                                    enabled = state.actionsEnabled,
                                    role = Role.Button,
                                    onClick = { onSelectFree(free) },
                                )
                                else -> Modifier.clearAndSetSemantics { }
                            },
                        )
                        .semantics { contentDescription = description },
                ) {
                    if (index > 0) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.CenterStart)
                                .width(1.dp)
                                .fillMaxHeight()
                                .background(dividerColor),
                        )
                    }
                    if (partition != null && segmentWidth >= 56.dp) {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = 4.dp),
                            verticalArrangement = Arrangement.Center,
                        ) {
                            Text(
                                text = partition.name.ifBlank { partition.id },
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = ink,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = partition.filesystemLabel.ifEmpty { segmentSizeLabel },
                                style = MaterialTheme.typography.labelSmall,
                                color = ink,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    if (free != null &&
                        ((freeCreatable && segmentWidth >= 44.dp) || segmentWidth >= 76.dp)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = 2.dp),
                            verticalArrangement = Arrangement.Center,
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            if (freeCreatable) {
                                Text(
                                    text = "+",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.Bold,
                                    color = ink,
                                    maxLines = 1,
                                )
                            }
                            if (segmentWidth >= 76.dp) {
                                Text(
                                    text = segmentSizeLabel,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = ink,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        StripLegend(
            color = selectedFill,
            label = stringResource(R.string.partitions_strip_legend_selected),
        )
        if (visibility.special) {
            StripLegend(
                color = specialFill,
                label = stringResource(R.string.partitions_strip_legend_special),
            )
        }
        if (visibility.reserved) {
            StripLegend(
                color = reservedFill,
                label = stringResource(R.string.partitions_strip_legend_reserved),
            )
        }
        if (visibility.partition) {
            StripLegend(
                color = partitionFill,
                label = stringResource(R.string.partitions_strip_legend_partition),
            )
        }
        if (visibility.free) {
            StripLegend(
                color = freeFill,
                label = stringResource(R.string.partitions_strip_free),
            )
        }
        if (visibility.gap) {
            StripLegend(
                color = gapFill,
                label = stringResource(R.string.partitions_strip_unallocated),
            )
        }
    }
}

@Composable
private fun CreateRangePreviewStrip(
    beforeMib: ULong,
    partitionMib: ULong,
    afterMib: ULong,
    description: String,
) {
    val freeColor = MaterialTheme.colorScheme.surfaceContainerHighest
    val partitionColor = MaterialTheme.colorScheme.primary
    val shape = RoundedCornerShape(6.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(20.dp)
            .clip(shape)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, shape)
            .semantics { contentDescription = description },
        horizontalArrangement = Arrangement.spacedBy(1.dp),
    ) {
        if (beforeMib > 0UL) {
            Box(
                modifier = Modifier
                    .weight(beforeMib.toFloat())
                    .fillMaxHeight()
                    .background(freeColor),
            )
        }
        if (partitionMib > 0UL) {
            Box(
                modifier = Modifier
                    .weight(partitionMib.toFloat())
                    .fillMaxHeight()
                    .background(partitionColor),
            )
        }
        if (afterMib > 0UL) {
            Box(
                modifier = Modifier
                    .weight(afterMib.toFloat())
                    .fillMaxHeight()
                    .background(freeColor),
            )
        }
    }
}

@Composable
private fun StripLegend(
    color: Color,
    label: String,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            modifier = Modifier
                .size(14.dp)
                .background(color, RoundedCornerShape(4.dp))
                .border(
                    1.dp,
                    MaterialTheme.colorScheme.outlineVariant,
                    RoundedCornerShape(4.dp),
                ),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}
// PAR/RAW matrix: layout title, sorted LBA rows, proportional unlabeled map segments,
// pinned selection, GPT/MBR warning actions, create-in-list, EFI policy, bound editors,
// derived raw end, overlap list, probe and dual source pickers are wired above.






/** Size in bytes from the live table, or null when the geometry cannot express it. */
private fun partitionSizeBytes(state: AppUiState, partition: PartitionTab): ULong? =
    partitionSizeBytes(partition, state.diskSectorSize)

/** Free/size line shared with the fixed partition picker. */
@Composable
private fun partitionUsageLabel(state: AppUiState, partition: PartitionTab): String =
    filesystemUsageText(
        snapshot = state.partitionUsageSnapshot(partition),
        phase = state.partitionUsagePhase(partition),
        totalBytes = partitionSizeBytes(state, partition),
    ) ?: "—"

/**
 * "LBA start–end · count sectors" (or another [templateId] shape) for one exact range, or
 * null when the geometry is unknown or the end LBA would overflow. The end is
 * start + count - 1, never a guess. [templateId] is a string resource id.
 */
@Composable
internal fun lbaRangeLabel(
    start: ULong?,
    count: ULong?,
    templateId: Int = R.string.partitions_lba_range,
): String? {
    if (start == null || count == null || count == 0UL) return null
    if (start > ULong.MAX_VALUE - (count - 1UL)) return null
    return stringResource(
        templateId,
        start.toLong(),
        (start + count - 1UL).toLong(),
        count.toLong(),
    )
}

/** Sectors per whole MiB, or null when the logical sector size cannot express it. */
private fun mibAlignSectors(sectorSize: Int): ULong? =
    if (sectorSize > 0 && (1024 * 1024) % sectorSize == 0) {
        ((1024 * 1024) / sectorSize).toULong()
    } else {
        null
    }

/** Binary size for a whole-MiB span; clamps instead of overflowing Long. */
private fun formatMibSize(
    mib: ULong,
    sectorsPerMib: ULong,
    sectorSize: Int,
    locale: java.util.Locale,
): String {
    val sectorBytes = sectorSize.coerceAtLeast(1).toULong()
    val longMax = Long.MAX_VALUE.toULong()
    val bytesPerMib = if (sectorsPerMib > longMax / sectorBytes) {
        longMax
    } else {
        sectorsPerMib * sectorBytes
    }
    if (bytesPerMib == 0UL) return formatBinarySize(0L, locale)
    val maxMib = longMax / bytesPerMib
    return formatBinarySize((mib.coerceAtMost(maxMib) * bytesPerMib).toLong(), locale)
}


/** Disk size and total LBA count for the Layout card; null when geometry is unknown. */
private data class DiskGeometry(
    val sizeLabel: String,
    val exactMib: String,
    val totalSectors: ULong,
    val lastLbaInclusive: ULong,
)

/** Size and block/LBA totals only: the layout card no longer claims used vs free space. */
private fun diskGeometry(state: AppUiState): DiskGeometry? {
    if (state.diskSectorSize <= 0) return null
    val sectorSize = state.diskSectorSize.toULong()
    val totalBytes = state.device?.capacityBytes ?: 0UL
    if (sectorSize == 0UL || totalBytes == 0UL) return null
    val totalSectors = totalBytes / sectorSize
    if (totalSectors == 0UL) return null
    val exactMib = java.math.BigDecimal(totalBytes.toString())
        .divide(java.math.BigDecimal.valueOf(1024L * 1024L))
        .stripTrailingZeros()
        .toPlainString()
    return DiskGeometry(
        sizeLabel = DeviceIdentity.formatCapacity(totalBytes, state.numberLocale),
        exactMib = exactMib,
        totalSectors = totalSectors,
        lastLbaInclusive = totalSectors - 1UL,
    )
}

/** Locale-aware grouping for LBA / MiB counts shown in layout and raw binding. */
// Composition-thread cache: one formatter per locale instead of one per row per tick.
// ponytail: single-threaded Compose callers only; move to ThreadLocal if reused off-main.
private var groupedIntegerLocale: java.util.Locale? = null
private var groupedIntegerFormat: java.text.NumberFormat? = null

private fun formatGroupedULong(value: ULong): String {
    val locale = java.util.Locale.getDefault()
    val format = groupedIntegerFormat
        ?.takeIf { groupedIntegerLocale == locale }
        ?: java.text.NumberFormat.getIntegerInstance(locale).also {
            groupedIntegerLocale = locale
            groupedIntegerFormat = it
        }
    return format.format(java.math.BigInteger(value.toString()))
}

private fun formatMibDecimal(lba: ULong, sectorSize: Int): String {
    val bytes = java.math.BigDecimal(lba.toString())
        .multiply(java.math.BigDecimal.valueOf(sectorSize.toLong()))
    return bytes
        .divide(java.math.BigDecimal.valueOf(1024L * 1024L), 2, java.math.RoundingMode.HALF_UP)
        .stripTrailingZeros()
        .toPlainString()
}

/** Editable MiB text keeps sector-level resolution, unlike the two-decimal fact pills. */
private fun formatMibInput(lba: ULong, sectorSize: Int): String {
    val bytes = java.math.BigDecimal(lba.toString())
        .multiply(java.math.BigDecimal.valueOf(sectorSize.toLong()))
    return bytes
        .divide(java.math.BigDecimal.valueOf(1024L * 1024L), 6, java.math.RoundingMode.HALF_UP)
        .stripTrailingZeros()
        .toPlainString()
}

/**
 * Whole-MiB start for a typed MiB value. Fractional input rounds up so the marker never
 * lands before the number the user typed; null means zero sector size or overflow.
 */
internal fun rawStartLbaFromMib(text: String, sectorSize: Int): ULong? {
    val mib = text.replace(',', '.').toBigDecimalOrNull() ?: return null
    if (mib < java.math.BigDecimal.ZERO) return null
    val perMib = mibAlignSectors(sectorSize) ?: return null
    val whole = mib
        .setScale(0, java.math.RoundingMode.CEILING)
        .toBigInteger()
    if (whole.bitLength() >= 64) return null
    val value = whole.toLong().toULong()
    return if (value <= ULong.MAX_VALUE / perMib) value * perMib else null
}


/** Explanation for a blocked destructive action, or null when allowed. */
@Composable
private fun writeBlockHint(state: AppUiState): String? =
    // Keep the reducer guard for format/delete/label. Callers hide only the
    // duplicate EFI RO caption via showBlockedHint; other causes stay visible.
    UiReducer.writeBlockMessage(state)?.localized()


/** One-line engine summary shown under the filesystem label in the format sheet. */
@Composable
private fun formatDescription(id: FilesystemId): String = stringResource(
    when (id) {
        FilesystemId.FAT -> R.string.partitions_format_fat_desc
        FilesystemId.EXFAT -> R.string.partitions_format_exfat_desc
        FilesystemId.EXT -> R.string.partitions_format_ext_desc
        FilesystemId.NTFS -> R.string.partitions_format_ntfs_desc
        FilesystemId.ISO -> R.string.partitions_format_iso_desc
    },
)
