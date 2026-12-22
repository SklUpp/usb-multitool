package usb.ui

import usb.fs.FilesystemId
import usb.partition.TableScheme

/**
 * Debug-only fake attachment for interface preview without hardware.
 *
 * One 32 GiB GPT stick (512-byte sectors, 67,108,864 sectors): a VTOYEFI system
 * partition, a large exFAT Ventoy volume, an NTFS data volume and an EXT volume,
 * with two free regions so the create-dialog region picker is reachable. The
 * Files screen gets a seeded root listing for the selected exFAT volume.
 * All actions stay inert against the fake device — nothing here touches USB.
 */
internal fun demoAppUiState(base: AppUiState): AppUiState {
    val device = DeviceIdentity(
        label = "DemoStick 3.2",
        capacityBytes = 32UL * 1024UL * 1024UL * 1024UL,
        serialNumber = "DEM0SERIAL01",
        attachGeneration = 1L,
    )
    return base.copy(
        presence = DevicePresence.Ready,
        demoMode = true,
        device = device,
        partitions = listOf(
            PartitionTab(
                id = "1",
                name = "VTOYEFI",
                readOnly = true,
                filesystemId = FilesystemId.FAT,
                volumeLabel = "VTOYEFI",
                startLba = 2048UL,
                sectorCount = 1_048_576UL,
            ),
            PartitionTab(
                id = "2",
                name = "Ventoy",
                readOnly = false,
                filesystemId = FilesystemId.EXFAT,
                volumeLabel = "VENTOY",
                startLba = 1_050_624UL,
                sectorCount = 40_000_000UL,
            ),
            PartitionTab(
                id = "3",
                name = "data",
                readOnly = false,
                filesystemId = FilesystemId.NTFS,
                volumeLabel = "DATA",
                startLba = 42_000_000UL,
                sectorCount = 19_050_624UL,
            ),
            PartitionTab(
                id = "4",
                name = "linux",
                readOnly = false,
                filesystemId = FilesystemId.EXT,
                startLba = 61_050_624UL,
                sectorCount = 4_000_000UL,
            ),
        ),
        freeRegions = listOf(
            FreeRegionUi(startLba = 41_050_624UL, sectorCount = 949_376UL),
            FreeRegionUi(startLba = 65_050_624UL, sectorCount = 2_058_240UL),
        ),
        partitionSelectionInitialized = true,
        selectedPartitionId = "2",
        vtoyEfiWritePartitionId = "1",
        vtoyEfiWriteStartLba = 2048UL,
        vtoyEfiWriteSectorCount = 1_048_576UL,
        partitionScheme = TableScheme.GPT,
        diskSectorSize = 512,
        metadataFingerprint = "demo-metadata",
        filesScreen = base.filesScreen.copy(
            currentPath = "/",
            files = listOf(
                FileEntry(name = "ISOs", isDirectory = true, sizeBytes = 0UL),
                FileEntry(name = "ubuntu-24.04.iso", isDirectory = false, sizeBytes = 5_700_000_000UL),
                FileEntry(name = "debian-12.img", isDirectory = false, sizeBytes = 3_900_000_000UL),
                FileEntry(name = "notes.txt", isDirectory = false, sizeBytes = 2_048UL),
            ),
            filesListingState = FilesListingState.Loaded,
        ),
    )
}
