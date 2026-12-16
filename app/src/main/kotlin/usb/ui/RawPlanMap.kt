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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.unit.dp
import usb.partition.RawObjectKind
import usb.partition.RawRangeGeometry
import usb.partition.RawRangeObject
import usb.partition.RawSchemeProblem
import usb.partition.SchemeTrust
import usb.multitool.R

/**
 * Full-width map of the medium: object classes, the chosen start and the derived range.
 * Tapping or dragging the track moves the start; the numeric field remains exact and this
 * map only proposes a start clamped to the disk and snapped to partition boundaries.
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
    val serviceColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.55f)
    val trackColor = MaterialTheme.colorScheme.surfaceContainerLow
    val freeColor = MaterialTheme.colorScheme.surfaceContainer
    val dividerColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.8f)
    val thumbFill = MaterialTheme.colorScheme.surfaceContainerHighest

    val partitionLabels = remember(geometry) {
        geometry.objects
            .filter { it.kind == RawObjectKind.Partition }
            .withIndex()
            .associate { (index, obj) -> obj to (index + 1) }
    }
    val segments = remember(geometry, disk) { rawMapSegments(geometry.objects, disk) }
    val boundarySnapPoints = remember(geometry) { geometry.snapPoints }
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
                                overlap.overlapSectors.toLong(),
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
    val snapTolerancePx = with(density) { SNAP_DISTANCE_DP.dp.toPx() }
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .height(MAP_HEIGHT_DP.dp),
    ) {
        val widthPx = constraints.maxWidth.toFloat().coerceAtLeast(1f)
        val toleranceLba = ((snapTolerancePx / widthPx) * disk.toDouble())
            .toULong()
            .coerceAtLeast(1UL)
        fun snappedStartFor(x: Float): ULong {
            val fraction = (x / widthPx).coerceIn(0f, 1f)
            val raw = (disk.toDouble() * fraction)
                .toULong()
                .coerceAtMost(maxStart)
            val snap = snapPoints.minByOrNull { point ->
                if (point >= raw) point - raw else raw - point
            }
            val candidate = snap?.takeIf { point ->
                (if (point >= raw) point - raw else raw - point) <= toleranceLba
            } ?: raw
            return candidate.coerceAtMost(maxStart)
        }
        val currentFraction = if (maxStart == 0UL) {
            0f
        } else {
            (startLba.coerceAtMost(maxStart).toDouble() / maxStart.toDouble()).toFloat()
        }
        val gestureModifier = if (enabled) {
            Modifier.pointerInput(disk, maxStart, snapPoints, widthPx, toleranceLba) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    currentOnStartChange(snappedStartFor(down.position.x))
                    down.consume()
                    horizontalDrag(down.id) { change ->
                        change.consume()
                        currentOnStartChange(snappedStartFor(change.position.x))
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
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .then(gestureModifier)
                .then(semanticsModifier),
        ) {
            val trackHeight = TRACK_HEIGHT_DP.dp.toPx()
            val trackTop = (size.height - trackHeight) / 2f
            val trackRadius = trackHeight / 2f
            val trackPath = Path().apply {
                addRoundRect(
                    RoundRect(
                        left = 0f,
                        top = trackTop,
                        right = size.width,
                        bottom = trackTop + trackHeight,
                        radiusX = trackRadius,
                        radiusY = trackRadius,
                    ),
                )
            }
            val startX = (size.width * (startLba.toDouble() / disk.toDouble()).toFloat())
                .coerceIn(0f, size.width)
            val endX = sectorCount?.let { count ->
                (size.width * ((startLba + count).toDouble() / disk.toDouble()).toFloat())
                    .coerceIn(0f, size.width)
            }
            clipPath(trackPath) {
                drawRect(
                    color = trackColor,
                    topLeft = Offset(0f, trackTop),
                    size = Size(size.width, trackHeight),
                )
                var x = 0f
                segments.forEach { segment ->
                    val segmentWidth =
                        size.width * (segment.sectorCount.toDouble() / disk.toDouble()).toFloat()
                    val color = when {
                        segment.rawObjects.isEmpty() -> freeColor
                        segment.rawObjects.any {
                            it.kind == RawObjectKind.TableArea ||
                                it.kind == RawObjectKind.BootArea
                        } -> serviceColor
                        else -> partitionColor
                    }
                    drawRect(
                        color = color,
                        topLeft = Offset(x, trackTop),
                        size = Size(segmentWidth.coerceAtLeast(0f), trackHeight),
                    )
                    x += segmentWidth
                }
                if (endX != null && endX > startX) {
                    drawRect(
                        color = rangeColor.copy(alpha = 0.32f),
                        topLeft = Offset(startX, trackTop),
                        size = Size(endX - startX, trackHeight),
                    )
                }
                var boundaryX = 0f
                segments.forEachIndexed { index, segment ->
                    boundaryX += size.width *
                        (segment.sectorCount.toDouble() / disk.toDouble()).toFloat()
                    if (index < segments.lastIndex) {
                        drawLine(
                            color = dividerColor,
                            start = Offset(boundaryX, trackTop),
                            end = Offset(boundaryX, trackTop + trackHeight),
                            strokeWidth = 1.dp.toPx(),
                        )
                    }
                }
            }
            if (endX != null && endX > startX) {
                drawLine(
                    color = rangeColor.copy(alpha = 0.65f),
                    start = Offset(endX, trackTop + 4.dp.toPx()),
                    end = Offset(endX, trackTop + trackHeight - 4.dp.toPx()),
                    strokeWidth = 1.5.dp.toPx(),
                )
            }
            val lineTop = trackTop
            val lineBottom = trackTop + trackHeight
            drawLine(
                color = rangeColor,
                start = Offset(startX, lineTop),
                end = Offset(startX, lineBottom),
                strokeWidth = 2.dp.toPx(),
            )
            val thumbRadius = THUMB_RADIUS_DP.dp.toPx()
            val thumbCenter = Offset(
                startX.coerceIn(thumbRadius, (size.width - thumbRadius).coerceAtLeast(thumbRadius)),
                size.height / 2f,
            )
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
    }
}

private data class RawMapSegment(
    val startLba: ULong,
    val sectorCount: ULong,
    val rawObjects: List<RawRangeObject>,
)

private fun rawMapSegments(objects: List<RawRangeObject>, disk: ULong): List<RawMapSegment> {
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

private const val MAP_HEIGHT_DP = 56
private const val TRACK_HEIGHT_DP = 34
private const val THUMB_RADIUS_DP = 9.5f
private const val SNAP_DISTANCE_DP = 10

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
