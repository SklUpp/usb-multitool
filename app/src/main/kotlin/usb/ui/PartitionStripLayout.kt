package usb.ui

import kotlin.math.ceil
import kotlin.math.floor

/**
 * Whole-pixel widths for the partition strip.
 *
 * Independent dp rounding leaves 1px seams between bands and can overflow the viewport;
 * this distributes the rounding remainder so the non-scrolling strip fills [viewportPx]
 * exactly, while scrolling strips keep `ceil(rawTotal)` and never clip the last band.
 * Only [interactive] segments get [minimumPx]; gaps and non-creatable free slivers keep
 * their proportional width.
 */
internal fun stripSegmentWidthsPx(
    spans: List<ULong>,
    interactive: List<Boolean>,
    totalSectors: ULong,
    viewportPx: Int,
    minimumPx: Int,
): List<Int> {
    require(spans.size == interactive.size) { "spans and interactive must align" }
    if (spans.isEmpty()) return emptyList()
    require(totalSectors > 0uL) { "total sectors must be positive" }
    val viewport = viewportPx.coerceAtLeast(0)
    val raw = DoubleArray(spans.size) { index ->
        val proportional = viewport.toDouble() * spans[index].toDouble() / totalSectors.toDouble()
        if (interactive[index]) maxOf(proportional, minimumPx.toDouble()) else proportional
    }
    val rawSum = raw.sum()
    val scaled = if (rawSum < viewport && rawSum > 0.0) {
        val scale = viewport / rawSum
        DoubleArray(raw.size) { raw[it] * scale }
    } else {
        raw
    }
    val target = if (rawSum < viewport) viewport else ceil(scaled.sum()).toInt()
    val widths = IntArray(scaled.size) { floor(scaled[it]).toInt() }
    var remainder = target - widths.sum()
    var cursor = 0
    while (remainder > 0 && widths.isNotEmpty()) {
        widths[cursor % widths.size]++
        cursor++
        remainder--
    }
    return widths.toList()
}
