package usb.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import usb.fs.FilesystemId
import usb.fs.FilesystemSpace
import usb.fs.FilesystemUsage
import usb.fs.FilesystemUsageReason
import usb.fs.FilesystemUsageSnapshot
import usb.partition.TableScheme

class DiagnosticsReportFactsTest {
    private val device = DeviceIdentity(label = "Test Stick", capacityBytes = 8_000_000_000uL)

    private fun partition(
        id: String = "1",
        name: String = "DATA",
        filesystem: FilesystemId? = FilesystemId.FAT,
        startLba: ULong? = 2_048uL,
        sectorCount: ULong? = 4_096uL,
        readOnly: Boolean = false,
        efi: Boolean = false,
        bootable: Boolean = false,
        wholeDisk: Boolean = false,
    ) = PartitionTab(
        id = id,
        name = name,
        readOnly = readOnly,
        isEfiType = efi,
        filesystemId = filesystem,
        startLba = startLba,
        sectorCount = sectorCount,
        bootable = bootable,
        wholeDisk = wholeDisk,
    )

    private fun state(
        partitions: List<PartitionTab>,
        freeRegions: List<FreeRegionUi> = emptyList(),
        usage: Map<usb.fs.FilesystemUsageKey, FilesystemUsageSnapshot> = emptyMap(),
    ) = AppUiState(
        device = device,
        partitions = partitions,
        freeRegions = freeRegions,
        diskSectorSize = 512,
        partitionScheme = TableScheme.GPT,
        partitionUsage = usage,
    )

    private fun snapshot(state: AppUiState, partition: PartitionTab, usage: FilesystemUsage) =
        FilesystemUsageSnapshot(
            key = requireNotNull(state.filesystemUsageKey(partition)),
            usage = usage,
        )

    @Test
    fun partitionAndFreeRegionFactsIncludeGeometryFlagsAndUsage() {
        val data = partition(readOnly = true, efi = true, bootable = true)
        val whole = partition(id = "disk", name = "Whole disk", wholeDisk = true)
        val base = state(listOf(data, whole))
        val withUsage = base.copy(
            partitionUsage = mapOf(
                requireNotNull(base.filesystemUsageKey(data)) to snapshot(
                    base,
                    data,
                    FilesystemUsage.Known(
                        space = FilesystemSpace(totalBytes = 2_000_000uL, freeBytes = 500_000uL),
                        measuredAtMillis = 7L,
                    ),
                ),
            ),
        )
        val facts = diagnosticsReportFacts(withUsage)

        val partitionFact = facts.single { it.name == "Partition 1 (DATA)" }
        assertEquals(
            "fs=FAT, startLba=2048, sectors=4096, sizeBytes=2097152, " +
                "flags=read-only|efi-type|bootable, usage=usedBytes=1500000, totalBytes=2000000",
            partitionFact.value,
        )
        assertFalse(facts.any { it.name.startsWith("Partition disk") })
    }

    @Test
    fun unavailableUsageAndUnknownGeometryUseHonestFacts() {
        val unmeasured = partition(
            id = "2",
            name = "",
            filesystem = null,
            startLba = null,
            sectorCount = null,
        )
        val unavailable = partition(
            id = "3",
            name = "APPS",
            filesystem = FilesystemId.NTFS,
            startLba = 8_192uL,
            sectorCount = 2_048uL,
        )
        val base = state(
            partitions = listOf(unmeasured, unavailable),
            freeRegions = listOf(FreeRegionUi(startLba = 8_192uL, sectorCount = 2_048uL)),
        )
        val withUnavailable = base.copy(
            partitionUsage = mapOf(
                requireNotNull(base.filesystemUsageKey(unavailable)) to snapshot(
                    base,
                    unavailable,
                    FilesystemUsage.Unavailable(FilesystemUsageReason.IoFailure),
                ),
            ),
        )
        val facts = diagnosticsReportFacts(withUnavailable)

        val unmeasuredFact = facts.single { it.name == "Partition 2" }
        assertEquals("fs=none, startLba=?, sectors=?, usage=not measured", unmeasuredFact.value)
        val unavailableFact = facts.single { it.name == "Partition 3 (APPS)" }
        assertEquals(
            "fs=NTFS, startLba=8192, sectors=2048, sizeBytes=1048576, " +
                "usage=unavailable (IoFailure)",
            unavailableFact.value,
        )
        val freeFact = facts.single { it.name == "Free region @8192" }
        assertEquals("startLba=8192, sectors=2048, sizeBytes=1048576", freeFact.value)
    }

    @Test
    fun missingSmartRowsAreExplicitlyNotRun() {
        val facts = diagnosticsReportFacts(state(emptyList()))

        assertTrue(facts.any { it.name == "SMART telemetry" && it.value == "not run" })
        assertTrue(facts.any { it.name == "Partition scheme" && it.value == "GPT" })
        assertTrue(facts.any { it.name == "Ventoy store" })
    }
}
