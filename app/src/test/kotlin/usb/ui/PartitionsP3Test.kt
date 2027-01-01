package usb.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import usb.partition.TableScheme

/** P3 Partitions checklist: whole-disk isolation, protected raw overlap, scheme warning. */
class PartitionsP3Test {
    private val device = DeviceIdentity(label = "Stick", capacityBytes = 8_000_000_000uL)

    private fun partition(
        id: String,
        name: String,
        readOnly: Boolean = false,
        startLba: ULong? = 2048uL,
        sectorCount: ULong? = 4096uL,
        wholeDisk: Boolean = false,
    ) = PartitionTab(
        id = id,
        name = name,
        readOnly = readOnly,
        startLba = startLba,
        sectorCount = sectorCount,
        wholeDisk = wholeDisk,
    )

    private fun wholeDisk() = partition(
        id = "whole-disk",
        name = "Whole disk",
        readOnly = true,
        startLba = 0uL,
        sectorCount = 15_625_000uL,
        wholeDisk = true,
    )

    @Test
    fun tablePartitionsExcludesSyntheticWholeDiskVolume() {
        val partitions = listOf(
            wholeDisk(),
            partition("1", "DATA"),
            partition("2", "SECOND", startLba = 8192uL, sectorCount = 1024uL),
        )
        assertEquals(listOf("1", "2"), partitions.tablePartitions().map { it.id })
        assertEquals(
            emptyList<String>(),
            listOf(wholeDisk()).tablePartitions().map { it.id },
        )
    }

    @Test
    fun schemeChangeDestroysOnlyRealPartitions() {
        assertFalse(schemeChangeDestroysExistingPartitions(emptyList()))
        assertFalse(schemeChangeDestroysExistingPartitions(listOf(wholeDisk())))
        assertTrue(
            schemeChangeDestroysExistingPartitions(listOf(wholeDisk(), partition("1", "DATA"))),
        )
    }

    @Test
    fun initializeSnapshotExcludesSyntheticWholeDiskVolume() {
        val base = AppUiState(
            presence = DevicePresence.Ready,
            device = device,
            partitions = listOf(
                wholeDisk(),
                partition("1", "DATA"),
            ),
            partitionScheme = TableScheme.MBR,
            partitionTableRecognized = true,
            metadataFingerprint = "base",
            initializationMetadataFingerprintGpt = "gpt-target",
            initializationMetadataFingerprintMbr = "mbr-target",
        )
        val result = UiReducer.reduce(base, UiIntent.RequestInitializePartitionTable(PartitionScheme.Gpt))
        val confirmation = requireNotNull(result.state.confirmation())
        assertEquals(DestructiveAction.INITIALIZE_PARTITION_TABLE, confirmation.action)
        assertEquals(listOf(PartitionRef(2048uL, 4096uL)), confirmation.initialPartitions)
        assertEquals(listOf("DATA"), confirmation.initialPartitionNames)
    }

    @Test
    fun initializeOverWholeDiskVolumeOnlyPinsEmptySnapshot() {
        val base = AppUiState(
            presence = DevicePresence.Ready,
            device = device,
            partitions = listOf(wholeDisk()),
            partitionScheme = TableScheme.MBR,
            partitionTableRecognized = true,
            metadataFingerprint = "base",
            initializationMetadataFingerprintGpt = "gpt-target",
            initializationMetadataFingerprintMbr = "mbr-target",
        )
        val result = UiReducer.reduce(base, UiIntent.RequestInitializePartitionTable(PartitionScheme.Gpt))
        val confirmation = result.state.confirmation()
        assertNotNull(confirmation)
        assertEquals(emptyList<PartitionRef>(), confirmation!!.initialPartitions)
        assertEquals(emptyList<String>(), confirmation.initialPartitionNames)
    }

    @Test
    fun rangeOverlapIsHalfOpenAndOverflowSafe() {
        // Adjacent ranges share an edge only: no overlap.
        assertFalse(partitionRangesOverlap(6144uL, 2048uL, 2048uL, 4096uL))
        assertFalse(partitionRangesOverlap(0uL, 2048uL, 2048uL, 4096uL))
        // Partial overlap, containment both ways.
        assertTrue(partitionRangesOverlap(4096uL, 4096uL, 2048uL, 4096uL))
        assertTrue(partitionRangesOverlap(3072uL, 1024uL, 2048uL, 4096uL))
        assertTrue(partitionRangesOverlap(1024uL, 8192uL, 2048uL, 4096uL))
        // Empty ranges never overlap.
        assertFalse(partitionRangesOverlap(2048uL, 0uL, 2048uL, 4096uL))
        assertFalse(partitionRangesOverlap(2048uL, 4096uL, 2048uL, 0uL))
        // Ranges running past ULong.MAX_VALUE saturate instead of wrapping.
        assertTrue(
            partitionRangesOverlap(
                ULong.MAX_VALUE - 10uL,
                20uL,
                ULong.MAX_VALUE - 5uL,
                3uL,
            ),
        )
        assertFalse(
            partitionRangesOverlap(
                ULong.MAX_VALUE - 10uL,
                5uL,
                ULong.MAX_VALUE - 5uL,
                3uL,
            ),
        )
    }

    @Test
    fun rawRangeTouchesProtectedPartitionOnlyForProtectedOverlap() {
        val partitions = listOf(
            wholeDisk(),
            partition("1", "ESP", readOnly = true),
            partition("2", "DATA", startLba = 8192uL, sectorCount = 1024uL),
            partition("3", "UNKNOWN", readOnly = true, startLba = null, sectorCount = null),
        )
        val isProtected: (PartitionTab) -> Boolean = { it.readOnly }
        // Overlaps the protected ESP.
        assertTrue(rawRangeTouchesProtectedPartition(4096uL, 4096uL, partitions, isProtected))
        assertTrue(rawRangeTouchesProtectedPartition(2048uL, 4096uL, partitions, isProtected))
        // Overlaps only the unprotected DATA partition.
        assertFalse(rawRangeTouchesProtectedPartition(8192uL, 1024uL, partitions, isProtected))
        // Covers only the synthetic whole-disk span before the first partition:
        // the whole-disk volume is filtered out, so nothing protected is touched.
        assertFalse(rawRangeTouchesProtectedPartition(0uL, 2048uL, partitions, isProtected))
        // Adjacent to the protected partition is not an overlap.
        assertFalse(rawRangeTouchesProtectedPartition(6144uL, 2048uL, partitions, isProtected))
        // A protected partition with unknown geometry cannot be hit by geometry.
        assertFalse(
            rawRangeTouchesProtectedPartition(
                2048uL,
                4096uL,
                listOf(partition("3", "UNKNOWN", readOnly = true, startLba = null, sectorCount = null)),
                isProtected,
            ),
        )
    }
}
