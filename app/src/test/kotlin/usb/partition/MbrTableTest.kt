package usb.partition

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class MbrTableTest {
    private fun craftedDisk(type: Int, start: Int, count: Int): ImageBlockDevice {
        val disk = DiskFixture.empty(sectorCount = 100UL)
        val bytes = (disk as ImageBlockDevice).snapshot()
        bytes[510] = 0x55
        bytes[511] = 0xAA.toByte()
        bytes[446 + 4] = type.toByte()
        putLeInt(bytes, 446 + 8, start)
        putLeInt(bytes, 446 + 12, count)
        return ImageBlockDevice(bytes, disk.sectorSize, disk.sectorCount)
    }

    private fun putLeInt(bytes: ByteArray, offset: Int, value: Int) {
        bytes[offset] = value.toByte()
        bytes[offset + 1] = (value ushr 8).toByte()
        bytes[offset + 2] = (value ushr 16).toByte()
        bytes[offset + 3] = (value ushr 24).toByte()
    }

    @Test
    fun mbrPartitionAtLbaZeroRejectedOnRead() {
        val crafted = craftedDisk(type = 0x83, start = 0, count = 20)
        val failure = assertThrows(IllegalArgumentException::class.java) {
            MbrTable.read(crafted)
        }
        assertTrue(failure.message!!.contains("LBA 0"))
    }

    @Test
    fun protectiveEntryStartFieldDoesNotRejectRead() {
        // A protective (0xEE) entry's start field is not a partition start; GPT
        // recognition downstream must not break over a sloppy protective record.
        val result = MbrTable.read(craftedDisk(type = 0xEE, start = 0, count = 50))
        assertTrue(result.protective)
        assertEquals(emptyList<Partition>(), result.partitions)
    }
}
