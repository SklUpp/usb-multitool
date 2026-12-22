package usb.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DemoModeTest {
    private val demo = demoAppUiState(AppUiState())

    @Test
    fun `demo stick is ready with consistent geometry`() {
        assertEquals(DevicePresence.Ready, demo.presence)
        assertTrue(demo.demoMode)
        val diskSectors = demo.device!!.capacityBytes / demo.diskSectorSize.toULong()
        val occupied = mutableListOf<Pair<ULong, ULong>>()
        for (partition in demo.partitions) {
            val start = partition.startLba!!
            val endExclusive = start + partition.sectorCount!!
            assertTrue("partition ${partition.id} past disk", endExclusive <= diskSectors)
            assertTrue(
                "partition ${partition.id} overlaps",
                occupied.none { (s, e) -> start < e && s < endExclusive },
            )
            occupied += start to endExclusive
        }
        for (free in demo.freeRegions) {
            val endExclusive = free.startLba + free.sectorCount
            assertTrue("free region past disk", endExclusive <= diskSectors)
            assertTrue(
                "free region overlaps a partition",
                occupied.none { (s, e) -> free.startLba < e && s < endExclusive },
            )
        }
        assertTrue(demo.partitions.any { it.id == demo.selectedPartitionId })
        assertTrue(demo.freeRegions.size > 1)
    }

    @Test
    fun `demo files listing is loaded`() {
        assertEquals(FilesListingState.Loaded, demo.filesScreen.filesListingState)
        assertTrue(demo.filesScreen.files.any { it.isDirectory })
        assertTrue(demo.filesScreen.files.any { it.isIso })
    }
}
