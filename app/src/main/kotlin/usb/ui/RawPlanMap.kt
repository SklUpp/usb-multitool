package usb.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import usb.multitool.R
import usb.partition.RawObjectKind
import usb.partition.RawRangeGeometry
import usb.partition.RawRangeObject
import usb.partition.RawSchemeProblem
import usb.partition.SchemeTrust
import kotlin.math.abs

/**
 * Full-width map of the medium: object classes, the chosen start and the derived range.
 * Tapping the track moves the start; there is no pan, zoom or drag handle, so the map can
 * never hide content outside the viewport or lag behind a moving thumb. The numeric start
 * field remains exact and this map only proposes a start already clamped to [disk].
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RawPlanMap(
    geometry: RawRangeGeometry,
    startLba: ULong,
    sectorCount: ULong?,
    onStartChange: (ULong) -> Unit,
    modifier: Modifier = Modifier,
) {
    val disk = geometry.diskSectorCount
    if (disk == 0UL) return
    val confirmed = geometry.trust is SchemeTrust.Confirmed
    val count = sectorCount?.takeIf { it in 1UL..disk }
    val currentOnChange by rememberUpdatedState(onStartChange)
    val overlaps = count?.let { geometry.overlaps(startLba, it) }.orEmpty()
    val rangeColor = MaterialTheme.colorScheme.primary
    val partitionColor = MaterialTheme.colorScheme.tertiary.copy(alpha = 0.55f)
    val bootColor = MaterialTheme.colorScheme.secondary.copy(alpha = 0.70f)
    val tableColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)
    val trackColor = MaterialTheme.colorScheme.surfaceContainerLowest
    val freeColor = MaterialTheme.colorScheme.surfaceContainerHigh

    val partitionLabels = remember(geometry) {
        geometry.objects
            .filter { it.kind == RawObjectKind.Partition }
            .withIndex()
            .associate { (index, obj) -> obj to (index + 1) }
    }
    val segments = remember(geometry, disk) { rawMapSegments(geometry.objects, disk) }
    val hasPartition = geometry.objects.any { it.kind == RawObjectKind.Partition }
    val hasBoot = geometry.objects.any { it.kind == RawObjectKind.BootArea }
    val hasTable = geometry.objects.any { it.kind == RawObjectKind.TableArea }
    val hasFree = segments.any { it.rawObjects.isEmpty() }
    val derivedEnd = count?.let { startLba + it - 1UL }
    val spoken = if (derivedEnd != null) {
        stringResource(
            R.string.raw_map_summary,
            startLba.toLong(),
            count?.toLong() ?: 0L,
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
            spoken = spoken,
            onStartChange = currentOnChange,
            partitionColor = partitionColor,
            bootColor = bootColor,
            tableColor = tableColor,
            trackColor = trackColor,
            freeColor = freeColor,
            rangeColor = rangeColor,
        )
        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (count != null) {
                LegendItem(rangeColor, stringResource(R.string.raw_map_legend_range))
            }
            if (hasPartition) {
                LegendItem(partitionColor, stringResource(R.string.raw_map_legend_partition))
            }
            if (hasBoot) {
                LegendItem(bootColor, stringResource(R.string.raw_map_legend_boot))
            }
            if (hasTable) {
                LegendItem(tableColor, stringResource(R.string.raw_map_legend_table))
            }
            if (hasFree) {
                LegendItem(freeColor, stringResource(R.string.partitions_strip_free))
            }
        }
        if (overlaps.isNotEmpty()) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp),
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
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
    spoken: String,
    onStartChange: (ULong) -> Unit,
    partitionColor: Color,
    bootColor: Color,
    tableColor: Color,
    trackColor: Color,
    freeColor: Color,
    rangeColor: Color,
) {
    if (disk == 0UL || segments.isEmpty()) return
    val density = LocalDensity.current
    val maxStart = if (sectorCount == null || sectorCount >= disk) 0UL else disk - sectorCount
    val snapPoints = remember(segments, maxStart) {
        segments.map { it.startLba }.filter { it <= maxStart }
    }
    val tapToleranceLba = with(density) {
        (TAP_SNAP_DP.dp.toPx() / 1f).toDouble()
    }
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .height(MAP_HEIGHT_DP.dp)
            .clip(RoundedCornerShape(10.dp)),
    ) {
        val widthPx = constraints.maxWidth.toFloat().coerceAtLeast(1f)
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .semantics { contentDescription = spoken }
                .pointerInput(disk, maxStart, snapPoints, widthPx, 0) {
                    detectTapGestures { offset ->
                        val fraction = (offset.x / widthPx).coerceIn(0f, 1f)
                        val raw = (disk.toDouble() * fraction)
                            .toULong()
                            .coerceAtMost(maxStart)
                        val tolerance = (tapToleranceLba / widthPx * disk.toDouble())
                            .toULong()
                            .coerceAtLeast(1UL)
                        val snap = snapPoints.minByOrNull { point ->
                            if (point >= raw) point - raw else raw - point
                        }
                        val candidate = snap?.takeIf { point ->
                            (if (point >= raw) point - raw else raw - point) <= tolerance
                        } ?: raw
                        onStartChange(candidate.coerceAtMost(maxStart))
                    }
                },
        ) {
            var x = 0f
            segments.forEach { segment ->
                val segmentWidth =
                    size.width * (segment.sectorCount.toDouble() / disk.toDouble()).toFloat()
                val color = when {
                    segment.rawObjects.isEmpty() -> freeColor
                    segment.rawObjects.any { it.kind == RawObjectKind.TableArea } -> tableColor
                    segment.rawObjects.any { it.kind == RawObjectKind.BootArea } -> bootColor
                    else -> partitionColor
                }
                drawRect(
                    color = color,
                    topLeft = Offset(x, 0f),
                    size = Size(segmentWidth.coerceAtLeast(0f), size.height),
                )
                x += segmentWidth
            }
            if (x < size.width) {
                drawRect(
                    color = trackColor,
                    topLeft = Offset(x, 0f),
                    size = Size(size.width - x, size.height),
                )
            }
            val startX = size.width * (startLba.toDouble() / disk.toDouble()).toFloat()
            if (sectorCount != null) {
                val endX = size.width *
                    ((startLba + sectorCount).toDouble() / disk.toDouble()).toFloat()
                drawRect(
                    color = rangeColor.copy(alpha = 0.28f),
                    topLeft = Offset(startX.coerceIn(0f, size.width), 0f),
                    size = Size(
                        (endX - startX).coerceIn(0f, size.width),
                        size.height,
                    ),
                )
            }
            drawRect(
                color = rangeColor,
                topLeft = Offset((startX - 1.dp.toPx() / 2f).coerceIn(0f, size.width - 1f), 0f),
                size = Size(2.dp.toPx(), size.height),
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

private val MAP_HEIGHT_DP = 44
private const val TAP_SNAP_DP = 10

@Composable
private fun LegendItem(color: Color, label: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Box(
            modifier = Modifier
                .size(10.dp)
                .background(color, RoundedCornerShape(2.dp))
                .border(
                    1.dp,
                    MaterialTheme.colorScheme.outline,
                    RoundedCornerShape(2.dp),
                ),
        )
        Text(text = label, style = MaterialTheme.typography.labelSmall)
    }
}
