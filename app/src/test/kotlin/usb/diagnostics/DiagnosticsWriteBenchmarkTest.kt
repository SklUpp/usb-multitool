package usb.diagnostics

import usb.operation.DestructiveConfirmation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import usb.device.TransferTuning
import usb.device.capacityBytes
import usb.operation.DiskOperation
import usb.testutil.RecordingDisk

class DiagnosticsWriteBenchmarkTest {

    private fun withTunedChunk(block: () -> Unit) {
        try {
            TransferTuning.apply(
                scsiChunkKib = 16,
                jniCapKib = TransferTuning.DEFAULT_JNI_CAP_KIB,
                rescueCheckpointMib = TransferTuning.DEFAULT_RESCUE_CHECKPOINT_MIB,
                sectorSize = 512,
            )
            block()
        } finally {
            TransferTuning.apply(
                TransferTuning.DEFAULT_SCSI_CHUNK_KIB,
                TransferTuning.DEFAULT_JNI_CAP_KIB,
                TransferTuning.DEFAULT_RESCUE_CHECKPOINT_MIB,
            )
        }
    }

    @Test
    fun benchmarkWritesTunedScsiChunksAndCountsThem() = withTunedChunk {
        val disk = RecordingDisk(sectorCount = 4096UL, sectorSize = 512)
        val operation = DiskOperation("write-bench")
        val report =
            Diagnostics.writeBenchmark(
                disk = disk,
                identity = "bench-id",
                confirmation = DestructiveConfirmation("bench-id", disk.geometry.capacityBytes),
                startLba = PARTITION_METADATA_SECTORS,
                sectors = 200UL,
                operation = operation,
            )
        // 16 KiB tuning = 32 sectors per SCSI request: 6 full chunks + an 8-sector tail.
        val expected = List(6) { 32 } + 8
        assertEquals(expected, disk.writtenRanges.map { it.second })
        assertEquals(
            List(6) { PARTITION_METADATA_SECTORS + (it * 32).toULong() } + (PARTITION_METADATA_SECTORS + 192UL),
            disk.writes,
        )
        assertEquals(200L * 512L, report.bytesWritten)
        assertEquals(200UL, report.sectors)
        assertEquals(PARTITION_METADATA_SECTORS, report.startLba)
        assertEquals(200L * 512L, operation.bytesDone)
        assertTrue(operation.mutationAttempted)
        assertTrue(report.elapsedMs >= 0L)
    }

    @Test
    fun benchmarkStopsAfterTheChunkInFlightWhenCancelled() = withTunedChunk {
        val disk = RecordingDisk(sectorCount = 4096UL, sectorSize = 512)
        var active = true
        val operation = DiskOperation("write-bench", active = { active })
        disk.writeHook = { active = false }
        val report =
            Diagnostics.writeBenchmark(
                disk = disk,
                identity = "bench-id",
                confirmation = DestructiveConfirmation("bench-id", disk.geometry.capacityBytes),
                startLba = PARTITION_METADATA_SECTORS,
                sectors = 200UL,
                operation = operation,
            )
        // The chunk already handed to the transport is committed, then the loop stops.
        assertEquals(1, disk.writeCount)
        assertEquals(32L * 512L, report.bytesWritten)
        assertEquals(32UL, report.sectors)
    }
}
