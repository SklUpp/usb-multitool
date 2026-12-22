package usb.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import usb.partition.RawObjectKind
import usb.partition.RawRangeGeometry
import usb.partition.RawRangeObject
import usb.partition.RawSchemeProblem
import usb.partition.SchemeTrust
import usb.multitool.R

/**
 * Full-width map of the medium: object classes, the chosen start and the derived range.
 * Tiny objects keep a minimum visual slice so table/boot metadata and narrow partitions
 * never disappear; pointer, semantics and drawing all share the same piecewise mapping
 * between visual x and true LBA. The numeric field remains authoritative.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RawPlanMap(
    geometry: RawRangeGeometry,
    startLba: ULong,
    sectorCount: ULong?,
    onStartChange: (ULong) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val disk = geometry.diskSectorCount
    if (disk == 0UL) return
    val confirmed = geometry.trust is SchemeTrust.Confirmed
    val count = sectorCount?.takeIf { it in 1UL..disk }
    val overlaps = count?.let { geometry.overlaps(startLba, it) }.orEmpty()
    val rangeColor = MaterialTheme.colorScheme.primary
    val partitionColor = MaterialTheme.colorScheme.secondaryContainer
    val serviceColor = MaterialTheme.colorScheme.tertiaryContainer
    val trackColor = MaterialTheme.colorScheme.surfaceContainerLow
    val freeColor = MaterialTheme.colorScheme.surfaceContainerHighest
    val dividerColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.85f)
    val thumbFill = MaterialTheme.colorScheme.surfaceContainerLow

    val partitionLabels = remember(geometry) {
        geometry.objects
            .filter { it.kind == RawObjectKind.Partition }
            .withIndex()
            .associate { (index, obj) -> obj to (index + 1) }
    }
    val segments = remember(geometry, disk) { rawMapSegments(geometry.objects, disk) }
    val boundarySnapPoints = remember(geometry) { geometry.snapPoints }
    val sectorsPerMib = remember(geometry.sectorSize) {
        rawMapSectorsPerMib(geometry.sectorSize)
    }
    val hasPartition = geometry.objects.any { it.kind == RawObjectKind.Partition }
    val hasService = geometry.objects.any {
        it.kind == RawObjectKind.BootArea || it.kind == RawObjectKind.TableArea
    }
    val hasFree = segments.any { it.rawObjects.isEmpty() }
    val derivedEnd = count?.let { startLba + it - 1UL }
    val spoken = if (derivedEnd != null) {
        stringResource(
            R.string.raw_map_summary,
            startLba.toLong(),
            count.toLong(),
            overlaps.size,
        )
    } else {
        stringResource(R.string.raw_map_summary_start_only, startLba.toLong())
    }

    Column(modifier = modifier.fillMaxWidth()) {
        RawMapTrack(
            segments = segments,
            disk = disk,
            startLba = startLba,
            sectorCount = count,
            boundarySnapPoints = boundarySnapPoints,
            sectorsPerMib = sectorsPerMib,
            partitionLabels = partitionLabels,
            spoken = spoken,
            enabled = enabled,
            onStartChange = onStartChange,
            partitionColor = partitionColor,
            serviceColor = serviceColor,
            trackColor = trackColor,
            freeColor = freeColor,
            dividerColor = dividerColor,
            thumbFill = thumbFill,
            rangeColor = rangeColor,
        )
        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (count != null) {
                LegendItem(rangeColor, stringResource(R.string.raw_map_legend_range))
            }
            if (hasPartition) {
                LegendItem(partitionColor, stringResource(R.string.raw_map_legend_partition))
            }
            if (hasService) {
                LegendItem(serviceColor, stringResource(R.string.raw_map_legend_service))
            }
            if (hasFree) {
                LegendItem(freeColor, stringResource(R.string.partitions_strip_free))
            }
        }
        if (overlaps.isNotEmpty()) {
            Surface(
                shape = MaterialTheme.shapes.small,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp),
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = stringResource(R.string.raw_map_overlaps_title),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                    overlaps.forEach { overlap ->
                        val target = overlap.target
                        val label = target.name ?: when (target.kind) {
                            RawObjectKind.Partition ->
                                stringResource(
                                    R.string.raw_map_object_partition,
                                    partitionLabels.getValue(target),
                                )
                            RawObjectKind.BootArea -> stringResource(R.string.raw_map_object_boot)
                            RawObjectKind.TableArea -> stringResource(R.string.raw_map_object_table)
                        }
                        Text(
                            text = stringResource(
                                R.string.raw_map_overlap_line,
                                label,
                                target.startLba.toLong(),
                                (target.startLba + target.sectorCount - 1UL).toLong(),
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }
        }
        if (!geometry.metadataComplete) {
            val metadataNote = when (geometry.metadataProblem) {
                RawSchemeProblem.HybridAmbiguous -> R.string.raw_map_metadata_hybrid
                RawSchemeProblem.GptBackupMetadataUnknown -> R.string.raw_map_metadata_backup_unknown
                null -> R.string.raw_map_metadata_incomplete
                else -> R.string.raw_map_metadata_backup_unknown
            }
            Text(
                text = stringResource(metadataNote),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
        if (!confirmed) {
            Text(
                text = stringResource(R.string.raw_map_scheme_untrusted),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}

@Composable
private fun RawMapTrack(
    segments: List<RawMapSegment>,
    disk: ULong,
    startLba: ULong,
    sectorCount: ULong?,
    boundarySnapPoints: List<ULong>,
    sectorsPerMib: ULong?,
    partitionLabels: Map<RawRangeObject, Int>,
    spoken: String,
    enabled: Boolean,
    onStartChange: (ULong) -> Unit,
    partitionColor: Color,
    serviceColor: Color,
    trackColor: Color,
    freeColor: Color,
    dividerColor: Color,
    thumbFill: Color,
    rangeColor: Color,
) {
    if (disk == 0UL || segments.isEmpty()) return
    val density = LocalDensity.current
    val currentOnStartChange by rememberUpdatedState(onStartChange)
    val maxStart = when {
        sectorCount == null -> if (disk > 1UL) disk - 1UL else 0UL
        sectorCount >= disk -> 0UL
        else -> disk - sectorCount
    }
    val snapPoints = remember(boundarySnapPoints, maxStart) {
        (boundarySnapPoints + 0UL + maxStart)
            .filter { it <= maxStart }
            .distinct()
            .sorted()
    }
    val gridPoints = remember(disk, sectorsPerMib) {
        rawMapGridPoints(disk, sectorsPerMib, RAW_MAP_GRID_MAX_TICKS)
    }
    val snapTolerancePx = with(density) { SNAP_DISTANCE_DP.dp.toPx() }
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .height(MAP_HEIGHT_DP.dp),
    ) {
        val widthPx = constraints.maxWidth.toFloat().coerceAtLeast(1f)
        val widthDpFloat = maxWidth.value
        val fractions = remember(segments, widthDpFloat) {
            allocateSegmentFractions(
                spans = segments.map { it.sectorCount },
                availableWidthDp = widthDpFloat,
                minSegmentDp = PARTITION_MIN_SEGMENT_WIDTH_DP,
            )
        }
        val startFractions = remember(fractions) {
            var accumulated = 0f
            fractions.map { fraction ->
                val start = accumulated
                accumulated += fraction
                start
            }
        }
        val startsDp = remember(startFractions, widthDpFloat) {
            startFractions.map { it * widthDpFloat }
        }
        val widthsDp = remember(fractions, widthDpFloat) {
            fractions.map { it * widthDpFloat }
        }
        fun snappedStartFor(x: Float): ULong = rawMapSnapStart(
            x = x,
            widthPx = widthPx,
            segments = segments,
            fractions = fractions,
            maxStart = maxStart,
            boundarySnapPoints = snapPoints,
            sectorsPerMib = sectorsPerMib,
            tolerancePx = snapTolerancePx,
        )
        val currentFraction = (
            rawMapLbaToX(
                startLba.coerceAtMost(disk),
                widthPx.coerceAtLeast(1f),
                segments,
                fractions,
            ) / widthPx.coerceAtLeast(1f)
            ).coerceIn(0f, 1f)
        // Same magnet feedback as the create-range slider: a tick on entering a
        // boundary snap point, silent while dragging along it.
        val magnetHaptic = LocalHapticFeedback.current
        var snapHit by remember { mutableStateOf(false) }
        fun applyDrag(x: Float) {
            val value = snappedStartFor(x)
            val hit = value in snapPoints
            if (hit != snapHit) {
                snapHit = hit
                if (hit) magnetHaptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            }
            currentOnStartChange(value)
        }
        val gestureModifier = if (enabled) {
            Modifier.pointerInput(
                disk,
                maxStart,
                snapPoints,
                segments,
                fractions,
                widthPx,
                snapTolerancePx,
                sectorsPerMib,
            ) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    applyDrag(down.position.x)
                    down.consume()
                    horizontalDrag(down.id) { change ->
                        change.consume()
                        applyDrag(change.position.x)
                    }
                }
            }
        } else {
            Modifier
        }
        val semanticsModifier = Modifier.semantics {
            contentDescription = spoken
            if (!enabled) disabled()
            progressBarRangeInfo = ProgressBarRangeInfo(
                current = currentFraction,
                range = 0f..1f,
                steps = 0,
            )
            if (enabled) {
                setProgress { value ->
                    currentOnStartChange(
                        snappedStartFor(value.coerceIn(0f, 1f) * widthPx),
                    )
                    true
                }
            }
        }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .then(gestureModifier)
                .then(semanticsModifier),
        ) {
            Canvas(Modifier.fillMaxSize()) {
                val trackHeight = TRACK_HEIGHT_DP.dp.toPx()
                val trackTop = TRACK_TOP_DP.dp.toPx()
                val trackBottom = trackTop + trackHeight
                val trackRadius = trackHeight / 2f
                val trackPath = Path().apply {
                    addRoundRect(
                        RoundRect(
                            left = 0f,
                            top = trackTop,
                            right = size.width,
                            bottom = trackBottom,
                            radiusX = trackRadius,
                            radiusY = trackRadius,
                        ),
                    )
                }
                val startClampedLba = startLba.coerceAtMost(disk)
                val startX = rawMapLbaToX(
                    startClampedLba,
                    size.width,
                    segments,
                    fractions,
                )
                val endLbaExclusive = sectorCount?.let { count ->
                    if (startClampedLba > ULong.MAX_VALUE - count) {
                        disk
                    } else {
                        (startClampedLba + count).coerceAtMost(disk)
                    }
                }
                val endX = endLbaExclusive?.let { endLba ->
                    rawMapLbaToX(endLba, size.width, segments, fractions)
                }
                val clampedStartX = startX.coerceIn(0f, size.width)
                val clampedEndX = endX?.coerceIn(0f, size.width)
                clipPath(trackPath) {
                    drawRect(
                        color = trackColor,
                        topLeft = Offset(0f, trackTop),
                        size = Size(size.width, trackHeight),
                    )
                    var accumulated = 0f
                    segments.forEachIndexed { index, segment ->
                        val left = size.width * accumulated
                        accumulated += fractions.getOrElse(index) { 0f }
                        val right = if (index == segments.lastIndex) {
                            size.width
                        } else {
                            size.width * accumulated
                        }
                        val width = (right - left).coerceAtLeast(0f)
                        if (width > 0f) {
                            val fill = when {
                                segment.rawObjects.any {
                                    it.kind == RawObjectKind.TableArea ||
                                        it.kind == RawObjectKind.BootArea
                                } -> serviceColor
                                segment.rawObjects.isNotEmpty() -> {
                                    val ordinal = segment.rawObjects
                                        .mapNotNull { partitionLabels[it] }
                                        .minOrNull()
                                    if (ordinal != null && ordinal % 2 == 0) {
                                        partitionColor.copy(alpha = 0.72f)
                                    } else {
                                        partitionColor
                                    }
                                }
                                else -> freeColor
                            }
                            drawRect(
                                color = fill,
                                topLeft = Offset(left, trackTop),
                                size = Size(width, trackHeight),
                            )
                        }
                    }
                    if (clampedEndX != null && clampedEndX > clampedStartX) {
                        drawRect(
                            color = rangeColor.copy(alpha = 0.30f),
                            topLeft = Offset(clampedStartX, trackTop),
                            size = Size(clampedEndX - clampedStartX, trackHeight),
                        )
                    }
                    // 1 MiB grid ticks (coarsened when the disk would be too dense),
                    // drawn as short marks along the bottom edge of the track.
                    val gridTop = trackBottom - 5.dp.toPx()
                    val gridBottom = trackBottom - 1.dp.toPx()
                    gridPoints.forEach { gridLba ->
                        val gx = rawMapLbaToX(gridLba, size.width, segments, fractions)
                        drawLine(
                            color = dividerColor.copy(alpha = 0.55f),
                            start = Offset(gx, gridTop),
                            end = Offset(gx, gridBottom),
                            strokeWidth = 1.dp.toPx(),
                        )
                    }
                    // Object boundaries, centred on the true visual edge.
                    accumulated = 0f
                    segments.forEachIndexed { index, _ ->
                        accumulated += fractions.getOrElse(index) { 0f }
                        if (index < segments.lastIndex) {
                            val boundaryX = size.width * accumulated
                            drawLine(
                                color = dividerColor,
                                start = Offset(boundaryX, trackTop),
                                end = Offset(boundaryX, trackBottom),
                                strokeWidth = 1.5.dp.toPx(),
                            )
                        }
                    }
                    if (clampedEndX != null && clampedEndX > clampedStartX) {
                        drawLine(
                            color = rangeColor.copy(alpha = 0.85f),
                            start = Offset(clampedEndX, trackTop + 3.dp.toPx()),
                            end = Offset(clampedEndX, trackBottom - 3.dp.toPx()),
                            strokeWidth = 2.dp.toPx(),
                        )
                    }
                    drawLine(
                        color = rangeColor,
                        start = Offset(clampedStartX, trackTop),
                        end = Offset(clampedStartX, trackBottom),
                        strokeWidth = 2.5.dp.toPx(),
                    )
                }
                // Snap targets above the track: one tick per partition boundary/limit,
                // with the nearest active target highlighted in the range colour.
                snapPoints.forEach { point ->
                    val sx = rawMapLbaToX(point, size.width, segments, fractions)
                    drawLine(
                        color = dividerColor,
                        start = Offset(sx, trackTop - 5.dp.toPx()),
                        end = Offset(sx, trackTop),
                        strokeWidth = 1.dp.toPx(),
                    )
                }
                // Lit only on an exact boundary hit: a nearest-point highlight would
                // jump to a new target on every swipe and read as "restarting".
                val activeSnap = snapPoints.firstOrNull { it == startClampedLba }
                if (activeSnap != null) {
                    val ax = rawMapLbaToX(activeSnap, size.width, segments, fractions)
                    drawLine(
                        color = rangeColor,
                        start = Offset(ax, trackTop - 8.dp.toPx()),
                        end = Offset(ax, trackTop),
                        strokeWidth = 2.dp.toPx(),
                    )
                    val radius = 2.5.dp.toPx()
                    drawCircle(
                        color = rangeColor,
                        radius = radius,
                        center = Offset(
                            ax.coerceIn(radius, (size.width - radius).coerceAtLeast(radius)),
                            trackTop - 9.dp.toPx(),
                        ),
                    )
                }
                val centerY = trackTop + trackHeight / 2f
                val thumbRadius = THUMB_RADIUS_DP.dp.toPx()
                // End marker: a tall rounded pill, visually distinct from the start thumb.
                if (endX != null) {
                    val halfWidth = 4.5.dp.toPx()
                    val markerHeight = 20.dp.toPx()
                    val endHandleX = endX.coerceIn(
                        halfWidth,
                        (size.width - halfWidth).coerceAtLeast(halfWidth),
                    )
                    val markerTop = centerY - markerHeight / 2f
                    drawRoundRect(
                        color = thumbFill,
                        topLeft = Offset(endHandleX - halfWidth, markerTop),
                        size = Size(halfWidth * 2f, markerHeight),
                        cornerRadius = CornerRadius(3.dp.toPx()),
                    )
                    drawRoundRect(
                        color = rangeColor,
                        topLeft = Offset(endHandleX - halfWidth, markerTop),
                        size = Size(halfWidth * 2f, markerHeight),
                        cornerRadius = CornerRadius(3.dp.toPx()),
                        style = Stroke(width = 2.dp.toPx()),
                    )
                    drawLine(
                        color = rangeColor,
                        start = Offset(endHandleX, centerY - 4.dp.toPx()),
                        end = Offset(endHandleX, centerY + 4.dp.toPx()),
                        strokeWidth = 1.5.dp.toPx(),
                    )
                }
                // Start thumb drawn last so it remains reachable at every zoom/width.
                val thumbCenterX = startX.coerceIn(
                    thumbRadius,
                    (size.width - thumbRadius).coerceAtLeast(thumbRadius),
                )
                val thumbCenter = Offset(thumbCenterX, centerY)
                drawCircle(
                    color = rangeColor.copy(alpha = 0.18f),
                    radius = thumbRadius + 7.dp.toPx(),
                    center = thumbCenter,
                )
                drawCircle(
                    color = thumbFill,
                    radius = thumbRadius,
                    center = thumbCenter,
                )
                drawCircle(
                    color = rangeColor,
                    radius = thumbRadius,
                    center = thumbCenter,
                    style = Stroke(width = 2.5.dp.toPx()),
                )
                drawCircle(
                    color = rangeColor,
                    radius = 3.dp.toPx(),
                    center = thumbCenter,
                )
            }
            // Partition ordinals/names sit below the track so handles never cover them.
            segments.forEachIndexed { index, segment ->
                val partitionObject = segment.rawObjects
                    .firstOrNull { it.kind == RawObjectKind.Partition }
                    ?: return@forEachIndexed
                val labelWidthDp = widthsDp[index]
                if (labelWidthDp < RAW_MAP_LABEL_MIN_WIDTH_DP) return@forEachIndexed
                val ordinal = partitionLabels[partitionObject] ?: 0
                val name = partitionObject.name?.trim()?.takeIf { it.isNotEmpty() }
                val text = if (labelWidthDp >= RAW_MAP_LABEL_WIDE_WIDTH_DP && name != null) {
                    name
                } else {
                    if (ordinal > 0) ordinal.toString() else name?.take(1).orEmpty()
                }
                if (text.isEmpty()) return@forEachIndexed
                Box(
                    modifier = Modifier
                        .offset(x = startsDp[index].dp, y = TRACK_LABEL_TOP_DP.dp)
                        .width(labelWidthDp.dp)
                        .height(TRACK_LABEL_HEIGHT_DP.dp)
                        .padding(horizontal = 1.dp)
                        .clearAndSetSemantics {},
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = text,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        softWrap = false,
                    )
                }
            }
        }
    }
}

internal data class RawMapSegment(
    val startLba: ULong,
    val sectorCount: ULong,
    val rawObjects: List<RawRangeObject>,
)

internal fun rawMapSegments(objects: List<RawRangeObject>, disk: ULong): List<RawMapSegment> {
    if (disk == 0UL) return emptyList()
    val clipped = objects.asSequence()
        .filter { it.startLba < disk && it.sectorCount > 0UL }
        .map { objectInDisk -> objectInDisk to minOf(objectInDisk.endLbaExclusive, disk) }
        .filter { (objectInDisk, end) -> end > objectInDisk.startLba }
        .toList()
    val boundaries = sortedSetOf<ULong>().apply {
        add(0UL)
        add(disk)
        clipped.forEach { (objectInDisk, end) ->
            add(objectInDisk.startLba)
            add(end)
        }
    }.toList()
    return boundaries.zipWithNext().mapNotNull { (start, end) ->
        if (end <= start) return@mapNotNull null
        val covered = clipped
            .filter { (objectInDisk, objectEnd) -> objectInDisk.startLba < end && objectEnd > start }
            .map { it.first }
        RawMapSegment(start, end - start, covered)
    }
}

/**
 * Converts segment spans into visual width fractions. Small nonzero segments keep at
 * least [minSegmentDp] (capped by available width / segment count) while larger spans
 * still absorb the remaining proportional width. Zero or absent available width falls
 * back to equal fractions. Shared by the partition strip and raw-write map.
 */
internal fun allocateSegmentFractions(
    spans: List<ULong>,
    availableWidthDp: Float,
    minSegmentDp: Float = 24f,
): List<Float> {
    val count = spans.size
    if (count == 0) return emptyList()
    if (!availableWidthDp.isFinite() || availableWidthDp <= 0f || minSegmentDp <= 0f) {
        return List(count) { 1f / count }
    }
    val effectiveMin = minOf(minSegmentDp.toDouble(), availableWidthDp.toDouble() / count)
    val assigned = MutableList(count) { 0.0 }
    val active = (0 until count).toMutableList()
    var remaining = availableWidthDp.toDouble()
    while (active.isNotEmpty()) {
        val activeSpan = active.sumOf { spans[it].coerceAtLeast(1UL).toDouble() }
        val underMin = active.filter { index ->
            val proportional = remaining *
                (spans[index].coerceAtLeast(1UL).toDouble() / activeSpan)
            proportional < effectiveMin
        }
        if (underMin.isEmpty()) break
        underMin.forEach { index ->
            assigned[index] = effectiveMin
            remaining -= effectiveMin
        }
        active.removeAll(underMin.toSet())
        if (remaining <= 0.0) {
            active.forEach { assigned[it] = 0.0 }
            active.clear()
        }
    }
    if (active.isNotEmpty()) {
        val activeSpan = active.sumOf { spans[it].coerceAtLeast(1UL).toDouble() }
        active.forEach { index ->
            assigned[index] = remaining *
                (spans[index].coerceAtLeast(1UL).toDouble() / activeSpan)
        }
    } else {
        val leftover = availableWidthDp.toDouble() - assigned.sum()
        if (leftover > 0.0) {
            val add = leftover / count
            for (index in 0 until count) assigned[index] += add
        }
    }
    val total = assigned.sum()
    if (total <= 0.0) return List(count) { 1f / count }
    return assigned.map { (it / total).toFloat() }
}

/** Sectors per whole MiB for [sectorSize], or null when it cannot express one. */
internal fun rawMapSectorsPerMib(sectorSize: Int): ULong? {
    if (sectorSize <= 0) return null
    val mib = 1024 * 1024
    return if (mib % sectorSize == 0) (mib / sectorSize).toULong() else null
}

/** Smallest power-of-two MiB grid step keeping at most roughly [maxTicks] marks. */
internal fun rawMapGridStepMib(totalMib: ULong, maxTicks: Int): ULong {
    if (totalMib == 0UL || maxTicks <= 0) return 0UL
    val limit = totalMib / maxTicks.toULong()
    var step = 1UL
    while (step <= limit && step <= ULong.MAX_VALUE / 2UL) {
        step *= 2UL
    }
    return step
}

/** Interior 1 MiB grid marks in true LBAs; sparse enough for drawing on any disk size. */
internal fun rawMapGridPoints(
    diskSectorCount: ULong,
    sectorsPerMib: ULong?,
    maxTicks: Int,
): List<ULong> {
    val perMib = sectorsPerMib ?: return emptyList()
    if (perMib == 0UL || diskSectorCount == 0UL || maxTicks <= 0) return emptyList()
    val totalMib = diskSectorCount / perMib
    val stepMib = rawMapGridStepMib(totalMib, maxTicks)
    if (stepMib == 0UL) return emptyList()
    val points = ArrayList<ULong>(maxTicks)
    var mib = stepMib
    while (mib < totalMib) {
        if (mib > ULong.MAX_VALUE / perMib) break
        val sectors = mib * perMib
        if (sectors > 0UL && sectors < diskSectorCount) points += sectors
        if (points.size >= maxTicks) break
        if (mib > totalMib - stepMib) break
        mib += stepMib
    }
    return points
}

private fun rawMapSegmentEnd(segment: RawMapSegment): ULong {
    val span = segment.sectorCount
    return if (segment.startLba > ULong.MAX_VALUE - span) {
        ULong.MAX_VALUE
    } else {
        segment.startLba + span
    }
}

/** Piecewise visual x (pixels) for a true [lba] through the allocated segments. */
internal fun rawMapLbaToX(
    lba: ULong,
    widthPx: Float,
    segments: List<RawMapSegment>,
    fractions: List<Float>,
): Float {
    if (!widthPx.isFinite() || widthPx <= 0f || segments.isEmpty() || fractions.isEmpty()) {
        return 0f
    }
    if (lba <= segments.first().startLba) return 0f
    if (lba >= rawMapSegmentEnd(segments.last())) return widthPx
    var accumulated = 0.0
    for (index in segments.indices) {
        val segment = segments[index]
        val widthFraction = fractions.getOrElse(index) { 0f }
            .coerceAtLeast(0f)
            .toDouble()
        val start = segment.startLba
        val span = segment.sectorCount.coerceAtLeast(1UL)
        val end = rawMapSegmentEnd(segment)
        if (lba < start) {
            return (accumulated * widthPx.toDouble())
                .toFloat()
                .coerceIn(0f, widthPx)
        }
        if (lba <= end) {
            val ratio = if (lba == end) {
                1.0
            } else {
                ((lba - start).toDouble() / span.toDouble()).coerceIn(0.0, 1.0)
            }
            val x = (accumulated + widthFraction * ratio) * widthPx.toDouble()
            return x.toFloat().coerceIn(0f, widthPx)
        }
        accumulated += widthFraction
    }
    return (accumulated * widthPx.toDouble()).toFloat().coerceIn(0f, widthPx)
}

/** True LBA for a visual x (pixels) through the allocated segments. */
internal fun rawMapXToLba(
    x: Float,
    widthPx: Float,
    segments: List<RawMapSegment>,
    fractions: List<Float>,
): ULong {
    if (segments.isEmpty() || fractions.isEmpty()) return 0UL
    val safeWidth = if (widthPx.isFinite() && widthPx > 0f) widthPx else 1f
    val fraction = if (x.isNaN()) {
        0.0
    } else {
        (x.toDouble() / safeWidth.toDouble()).coerceIn(0.0, 1.0)
    }
    if (fraction <= 0.0) return segments.first().startLba
    if (fraction >= 1.0) return rawMapSegmentEnd(segments.last())
    var accumulated = 0.0
    for (index in segments.indices) {
        val segment = segments[index]
        val widthFraction = fractions.getOrElse(index) { 0f }
            .coerceAtLeast(0f)
            .toDouble()
        val start = segment.startLba
        val span = segment.sectorCount.coerceAtLeast(1UL)
        val end = rawMapSegmentEnd(segment)
        if (widthFraction <= 0.0) {
            if (fraction <= accumulated) return start
            continue
        }
        if (fraction <= accumulated + widthFraction) {
            val ratio = ((fraction - accumulated) / widthFraction).coerceIn(0.0, 1.0)
            if (ratio <= 0.0) return start
            if (ratio >= 1.0) return end
            val offset = (ratio * span.toDouble()).toULong()
            return if (start > ULong.MAX_VALUE - offset) ULong.MAX_VALUE else start + offset
        }
        accumulated += widthFraction
    }
    return rawMapSegmentEnd(segments.last())
}

/**
 * Maps a tap/drag x through the piecewise visual allocation, then magnetically snaps to
 * start/end/partition boundaries, falling back to the nearest whole MiB grid point when
 * one is within [tolerancePx] in visual space. Always clamped to [maxStart].
 */
internal fun rawMapSnapStart(
    x: Float,
    widthPx: Float,
    segments: List<RawMapSegment>,
    fractions: List<Float>,
    maxStart: ULong,
    boundarySnapPoints: List<ULong>,
    sectorsPerMib: ULong?,
    tolerancePx: Float,
): ULong {
    val safeWidth = if (widthPx.isFinite() && widthPx > 0f) widthPx else 1f
    val clampedX = if (x.isNaN()) 0f else x.coerceIn(0f, safeWidth)
    val raw = rawMapXToLba(clampedX, safeWidth, segments, fractions).coerceAtMost(maxStart)
    if (segments.isEmpty() || fractions.isEmpty()) return raw
    val tolerance = if (tolerancePx.isFinite() && tolerancePx > 0f) tolerancePx else 0f
    val boundaryCandidates = (boundarySnapPoints.asSequence() + sequenceOf(0UL, maxStart))
        .filter { it <= maxStart }
        .distinct()
        .toList()
    var bestPoint: ULong? = null
    var bestDistance = Float.MAX_VALUE
    for (point in boundaryCandidates) {
        val pointX = rawMapLbaToX(point, safeWidth, segments, fractions)
        val distance = kotlin.math.abs(pointX - clampedX)
        if (distance <= tolerance && distance < bestDistance) {
            bestDistance = distance
            bestPoint = point
        }
    }
    if (bestPoint != null) return bestPoint.coerceAtMost(maxStart)
    if (sectorsPerMib != null && sectorsPerMib > 0UL) {
        val remainder = raw % sectorsPerMib
        val down = raw - remainder
        val upDistance = if (remainder == 0UL) 0UL else sectorsPerMib - remainder
        val up = if (raw <= ULong.MAX_VALUE - upDistance) raw + upDistance else down
        var gridPoint: ULong? = null
        var gridDistance = Float.MAX_VALUE
        for (point in listOf(down, up).distinct()) {
            if (point > maxStart) continue
            val pointX = rawMapLbaToX(point, safeWidth, segments, fractions)
            val distance = kotlin.math.abs(pointX - clampedX)
            if (distance <= tolerance && distance < gridDistance) {
                gridDistance = distance
                gridPoint = point
            }
        }
        if (gridPoint != null) return gridPoint.coerceAtMost(maxStart)
    }
    return raw.coerceAtMost(maxStart)
}

private const val MAP_HEIGHT_DP = 88
private const val TRACK_TOP_DP = 16
private const val TRACK_HEIGHT_DP = 36
private const val TRACK_LABEL_TOP_DP = 56
private const val TRACK_LABEL_HEIGHT_DP = 20
private const val THUMB_RADIUS_DP = 9.5f
private const val SNAP_DISTANCE_DP = 16
internal const val PARTITION_MIN_SEGMENT_WIDTH_DP = 36f
private const val RAW_MAP_LABEL_MIN_WIDTH_DP = 20f
private const val RAW_MAP_LABEL_WIDE_WIDTH_DP = 48f
private const val RAW_MAP_GRID_MAX_TICKS = 24

@Composable
private fun LegendItem(color: Color, label: String) {
    Row(
        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            modifier = Modifier
                .size(10.dp)
                .background(color, RoundedCornerShape(3.dp))
                .border(
                    1.dp,
                    MaterialTheme.colorScheme.outlineVariant,
                    RoundedCornerShape(3.dp),
                ),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
