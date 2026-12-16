package usb.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import usb.partition.RawObjectKind
import usb.partition.RawRangeObject

class RawStripGeometryTest {
    private fun segment(
        start: ULong,
        count: ULong,
        objects: List<RawRangeObject> = emptyList(),
    ) = RawMapSegment(start, count, objects)

    @Test
    fun allocationKeepsTinySpansVisibleAndLargeSpansProportional() {
        val fractions = allocateSegmentFractions(
            spans = listOf(1UL, 100_000UL, 1UL),
            availableWidthDp = 300f,
            minSegmentDp = 24f,
        )
        assertEquals(3, fractions.size)
        val widths = fractions.map { it * 300f }
        assertTrue("first tiny segment must keep minimum width", widths[0] >= 23.9f)
        assertTrue("last tiny segment must keep minimum width", widths[2] >= 23.9f)
        assertTrue("large segment absorbs remaining width", widths[1] > 200f)
        assertEquals(300.0, widths.sum().toDouble(), 0.05)
    }

    @Test
    fun allocationCapsMinimumWidthWhenSegmentsAreDense() {
        val spans = List(100) { 1UL }
        val fractions = allocateSegmentFractions(
            spans = spans,
            availableWidthDp = 100f,
            minSegmentDp = 24f,
        )
        assertEquals(100, fractions.size)
        assertEquals(1.0, fractions.sum().toDouble(), 0.001)
        assertTrue(fractions.all { it > 0.009f && it < 0.011f })
    }

    @Test
    fun segmentsAndAllocationKeepMetadataAndTinyPartitionVisible() {
        val objects = listOf(
            RawRangeObject(0UL, 34UL, null, RawObjectKind.TableArea),
            RawRangeObject(34UL, 1UL, "TINY", RawObjectKind.Partition),
            RawRangeObject(35UL, 10_000UL, "BIG", RawObjectKind.Partition),
        )
        val segments = rawMapSegments(objects, 10_035UL)
        assertEquals(3, segments.size)
        assertEquals(listOf(34UL, 1UL, 10_000UL), segments.map { it.sectorCount })
        val fractions = allocateSegmentFractions(
            spans = segments.map { it.sectorCount },
            availableWidthDp = 330f,
            minSegmentDp = 22f,
        )
        val widths = fractions.map { it * 330f }
        assertTrue(widths[0] >= 21.9f)
        assertTrue(widths[1] >= 21.9f)
        // The one-sector partition spans its allocated visual slice, not a hairline.
        val tinyStartX = rawMapLbaToX(34UL, 330f, segments, fractions)
        val tinyEndX = rawMapLbaToX(35UL, 330f, segments, fractions)
        assertTrue(tinyEndX - tinyStartX >= 21.9f)
    }

    @Test
    fun piecewiseXAndLbaMappingInvertAcrossSegments() {
        val segments = listOf(
            segment(0UL, 1_000UL),
            segment(1_000UL, 9_000UL),
        )
        val fractions = listOf(0.5f, 0.5f)
        val width = 400f
        assertEquals(0.0, rawMapLbaToX(0UL, width, segments, fractions).toDouble(), 0.01)
        assertEquals(200.0, rawMapLbaToX(1_000UL, width, segments, fractions).toDouble(), 0.01)
        assertEquals(400.0, rawMapLbaToX(10_000UL, width, segments, fractions).toDouble(), 0.01)
        // 1000 sectors into the 9000-sector second half: half of its 200 px width.
        assertEquals(200.0 + 200.0 / 9.0, rawMapLbaToX(2_000UL, width, segments, fractions).toDouble(), 0.05)
        // x=100 -> fraction 0.25 -> half of the first visual half -> LBA 500.
        assertEquals(500UL, rawMapXToLba(100f, width, segments, fractions))
        // x=300 -> fraction 0.75 -> half of the second visual half -> LBA 5500.
        assertEquals(5_500UL, rawMapXToLba(300f, width, segments, fractions))
        assertEquals(1_000UL, rawMapXToLba(200f, width, segments, fractions))
        assertEquals(10_000UL, rawMapXToLba(400f, width, segments, fractions))

        val objects = listOf(
            RawRangeObject(0UL, 2048UL, null, RawObjectKind.TableArea),
            RawRangeObject(2048UL, 2UL, "EFI", RawObjectKind.Partition),
            RawRangeObject(2050UL, 126_974UL, "DATA", RawObjectKind.Partition),
        )
        val allocated = rawMapSegments(objects, 129_024UL)
        val allocatedFractions = allocateSegmentFractions(
            allocated.map { it.sectorCount },
            availableWidthDp = 360f,
            minSegmentDp = 22f,
        )
        val probeLbas = listOf(0UL, 1UL, 2047UL, 2048UL, 2049UL, 2050UL, 70_000UL, 129_023UL, 129_024UL)
        for (lba in probeLbas) {
            val x = rawMapLbaToX(lba, 360f, allocated, allocatedFractions)
            val back = rawMapXToLba(x, 360f, allocated, allocatedFractions)
            val delta = if (back >= lba) (back - lba).toLong() else (lba - back).toLong()
            assertTrue("round trip for $lba drifted to $back", delta <= 2L)
        }
    }

    @Test
    fun snapPrefersBoundaryThenGridAndClampsToMaxStart() {
        val segments = listOf(segment(0UL, 10_000UL))
        val fractions = listOf(1f)
        val width = 1_000f
        val tolerance = 2f

        // Grid: 1000 sectors = 100 px; 1005 lands 0.5 px away from the 1 MiB mark.
        assertEquals(
            1_000UL,
            rawMapSnapStart(
                x = rawMapLbaToX(1_005UL, width, segments, fractions),
                widthPx = width,
                segments = segments,
                fractions = fractions,
                maxStart = 9_000UL,
                boundarySnapPoints = listOf(0UL, 9_000UL),
                sectorsPerMib = 100UL,
                tolerancePx = tolerance,
            ),
        )
        // 1030 sectors is 3 px from the grid mark, outside the magnet: keep raw LBA.
        val loose = rawMapSnapStart(
            x = rawMapLbaToX(1_030UL, width, segments, fractions),
            widthPx = width,
            segments = segments,
            fractions = fractions,
            maxStart = 9_000UL,
            boundarySnapPoints = listOf(0UL, 9_000UL),
            sectorsPerMib = 100UL,
            tolerancePx = tolerance,
        )
        assertTrue("expected raw LBA near 1030, got $loose", loose in 1_028UL..1_032UL)

        // Boundary takes precedence over the grid when both are within tolerance.
        assertEquals(
            1_050UL,
            rawMapSnapStart(
                x = rawMapLbaToX(1_048UL, width, segments, fractions),
                widthPx = width,
                segments = segments,
                fractions = fractions,
                maxStart = 9_000UL,
                boundarySnapPoints = listOf(0UL, 9_000UL, 1_050UL),
                sectorsPerMib = 100UL,
                tolerancePx = 3f,
            ),
        )

        // Out-of-range x clamps to the disk/maxStart edges.
        assertEquals(
            0UL,
            rawMapSnapStart(
                x = -50f,
                widthPx = width,
                segments = segments,
                fractions = fractions,
                maxStart = 9_000UL,
                boundarySnapPoints = emptyList(),
                sectorsPerMib = 100UL,
                tolerancePx = tolerance,
            ),
        )
        assertEquals(
            9_000UL,
            rawMapSnapStart(
                x = width * 2f,
                widthPx = width,
                segments = segments,
                fractions = fractions,
                maxStart = 9_000UL,
                boundarySnapPoints = emptyList(),
                sectorsPerMib = 100UL,
                tolerancePx = tolerance,
            ),
        )
        assertEquals(
            9_000UL,
            rawMapSnapStart(
                x = rawMapLbaToX(9_500UL, width, segments, fractions),
                widthPx = width,
                segments = segments,
                fractions = fractions,
                maxStart = 9_000UL,
                boundarySnapPoints = emptyList(),
                sectorsPerMib = 100UL,
                tolerancePx = tolerance,
            ),
        )
    }

    @Test
    fun gridTicksAreCoarsenedForDenseDisks() {
        assertEquals(0UL, rawMapGridStepMib(0UL, 24))
        assertEquals(1UL, rawMapGridStepMib(10UL, 24))
        assertEquals(64UL, rawMapGridStepMib(1_000UL, 24))
        assertEquals(
            listOf(3_200UL, 6_400UL, 9_600UL),
            rawMapGridPoints(
                diskSectorCount = 10_000UL,
                sectorsPerMib = 100UL,
                maxTicks = 4,
            ),
        )
        assertTrue(rawMapSectorsPerMib(512) == 2_048UL)
        assertNull(rawMapSectorsPerMib(1_000))
    }
}
