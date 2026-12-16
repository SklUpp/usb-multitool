package usb.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import usb.fs.FilesystemId

class FilesVolumesTest {
    private val partition = PartitionTab(
        id = "1",
        name = "DATA",
        readOnly = false,
        startLba = 2048UL,
        sectorCount = 4096UL,
    )

    private val image = PartitionTab(
        id = "whole",
        name = "ISO/IMG",
        readOnly = true,
        filesystemId = FilesystemId.ISO,
        startLba = 0UL,
        sectorCount = 8192UL,
        wholeDisk = true,
    )

    @Test
    fun hybridImageIsBrowsableNextToItsPartitions() {
        val state = AppUiState(
            partitions = listOf(partition),
            wholeDiskVolume = image,
            selectedPartitionId = "whole",
        )

        assertEquals(listOf(partition, image), state.filesVolumes)
        assertEquals(image, state.selectedFilesVolume())
        // Partition-editor selection stays constrained to real table slots.
        assertNull(state.selectedPartition())
    }

    @Test
    fun selectionFallsBackToFirstVolumeWhenStale() {
        val state = AppUiState(
            partitions = listOf(partition),
            wholeDiskVolume = image,
            selectedPartitionId = "gone",
        )

        assertEquals(partition, state.selectedFilesVolume())
        assertNull(state.selectedPartition())
    }

    @Test
    fun rawImageIsAutoSelectedWhenNoPartitionsExist() {
        val state = AppUiState(
            partitions = emptyList(),
            wholeDiskVolume = image,
        )

        assertEquals(listOf(image), state.filesVolumes)
        assertEquals(image, state.selectedFilesVolume())
        assertNull(state.selectedPartition())
        assertEquals(PartitionWriteAccess.ReadOnly, state.partitionWriteAccess(image))
    }

    @Test
    fun singleFileDownloadPinMatchesWholeDiskImageAndRejectsStaleGeometry() {
        val device = DeviceIdentity(
            label = "USB",
            capacityBytes = 8192UL * 512UL,
            attachGeneration = 3L,
        )
        val state = AppUiState(
            device = device,
            partitions = emptyList(),
            wholeDiskVolume = image,
            selectedPartitionId = image.id,
            filesScreen = FilesUiState(
                currentPath = "/",
                files = listOf(FileEntry("readme.txt", isDirectory = false, sizeBytes = 5UL)),
                filesListingState = FilesListingState.Loaded,
            ),
        )
        val binding = FilesDownloadBinding(
            directory = "/",
            name = "readme.txt",
            sizeBytes = 5UL,
            attachment = UiAttachmentPin(device, image),
        )

        assertTrue(binding.matchesAttachment(state))
        assertTrue(binding.matches(state))
        assertFalse(
            binding.matchesAttachment(state.copy(wholeDiskVolume = image.copy(sectorCount = 4096UL))),
        )
        assertFalse(
            binding.matchesAttachment(
                state.copy(device = device.copy(attachGeneration = 4L)),
            ),
        )
    }

    @Test
    fun writeBlockMessageNamesWholeDiskImageAsReadOnly() {
        val state = AppUiState(
            partitions = emptyList(),
            wholeDiskVolume = image,
        )

        assertEquals(
            UiMessage.Key(UiMessageKey.ReadOnlyPartition, listOf(image.name)),
            UiReducer.writeBlockMessage(state),
        )
    }
}
