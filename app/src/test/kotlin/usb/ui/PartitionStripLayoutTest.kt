package usb.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PartitionStripLayoutTest {
    @Test
    fun nonScrollingStripFillsTheViewportExactly() {
        val widths = stripSegmentWidthsPx(
            spans = listOf(1_000uL, 3_000uL),
            interactive = listOf(false, false),
            totalSectors = 4_000uL,
            viewportPx = 101,
            minimumPx = 48,
        )
        assertEquals(101, widths.sum())
        assertEquals(listOf(26, 75), widths)
    }

    @Test
    fun remainderIsDistributedDeterministically() {
        val widths = stripSegmentWidthsPx(
            spans = listOf(1uL, 1uL, 1uL),
            interactive = listOf(false, false, false),
            totalSectors = 3uL,
            viewportPx = 10,
            minimumPx = 0,
        )
        assertEquals(10, widths.sum())
        assertEquals(listOf(4, 3, 3), widths)
    }

    @Test
    fun onlyInteractiveSegmentsGetTheTapFloor() {
        val widths = stripSegmentWidthsPx(
            spans = listOf(1uL, 999uL),
            interactive = listOf(true, false),
            totalSectors = 1_000uL,
            viewportPx = 1_000,
            minimumPx = 48,
        )
        assertEquals(48, widths[0])
        assertEquals(999, widths[1])
        assertTrue(widths.sum() >= 1_000)
    }

    @Test
    fun emptyStripHasNoWidths() {
        assertTrue(
            stripSegmentWidthsPx(
                spans = emptyList(),
                interactive = emptyList(),
                totalSectors = 10uL,
                viewportPx = 100,
                minimumPx = 48,
            ).isEmpty(),
        )
    }
}
