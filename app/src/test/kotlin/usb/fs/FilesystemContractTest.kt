package usb.fs

import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test
import usb.partition.VirtualPartition
import usb.testutil.ExtImage
import usb.testutil.FatImage
import usb.testutil.RecordingDisk

class FilesystemContractTest {
    @Test fun probeSelectsFatFromBootSignature() {
        assertEquals(FilesystemId.FAT, Filesystem.probe(FatImage.partition()))
    }

    @Test fun probeSelectsExtFromSuperblockMagic() {
        assertEquals(FilesystemId.EXT, Filesystem.probe(ExtImage.partition()))
    }

    @Test fun probeSelectsFatFromValidBpbWithoutTypeString() {
        assertEquals(FilesystemId.FAT, Filesystem.probe(bpbPartition()))
        // Boundary-valid BPB values must still pass the fallback.
        assertEquals(
            FilesystemId.FAT,
            Filesystem.probe(
                bpbPartition(
                    bytesPerSector = 4096,
                    sectorsPerCluster = 128,
                    reservedSectors = 32,
                    numFats = 1,
                    mediaDescriptor = 0xF0,
                ),
            ),
        )
        assertEquals(
            FilesystemId.FAT,
            Filesystem.probe(bpbPartition(sectorsPerCluster = 64, mediaDescriptor = 0xFF)),
        )
    }

    @Test fun probeRejectsBadBpbFallback() {
        val badCases: List<Pair<String, VirtualPartition>> = listOf(
            "bytesPerSector 1000" to bpbPartition(bytesPerSector = 1000),
            "sectorsPerCluster 0" to bpbPartition(sectorsPerCluster = 0),
            "sectorsPerCluster 3 (not power of two)" to bpbPartition(sectorsPerCluster = 3),
            "sectorsPerCluster 129 (out of range)" to bpbPartition(sectorsPerCluster = 129),
            "reservedSectors 0" to bpbPartition(reservedSectors = 0),
            "numFats 0" to bpbPartition(numFats = 0),
            "numFats 3" to bpbPartition(numFats = 3),
            "mediaDescriptor 0xEF" to bpbPartition(mediaDescriptor = 0xEF),
        )
        for ((name, partition) in badCases) {
            try {
                Filesystem.probe(partition)
                fail("bad BPB must not probe as FAT: $name")
            } catch (_: UnsupportedFilesystemException) {
                // Expected: no other supported signature is present either.
            }
        }
    }

    /** Boot sector with no FAT/EXFAT/NTFS type string: only the BPB fallback can match. */
    private fun bpbPartition(
        bytesPerSector: Int = 512,
        sectorsPerCluster: Int = 1,
        reservedSectors: Int = 1,
        numFats: Int = 2,
        mediaDescriptor: Int = 0xF8,
    ): VirtualPartition {
        val boot = ByteArray(512)
        boot[510] = 0x55.toByte()
        boot[511] = 0xAA.toByte()
        boot[11] = (bytesPerSector and 0xFF).toByte()
        boot[12] = ((bytesPerSector ushr 8) and 0xFF).toByte()
        boot[13] = sectorsPerCluster.toByte()
        boot[14] = (reservedSectors and 0xFF).toByte()
        boot[15] = ((reservedSectors ushr 8) and 0xFF).toByte()
        boot[16] = numFats.toByte()
        boot[21] = mediaDescriptor.toByte()
        val disk = RecordingDisk.fromBytes(boot)
        return VirtualPartition(0UL, 1UL, disk)
    }
}
