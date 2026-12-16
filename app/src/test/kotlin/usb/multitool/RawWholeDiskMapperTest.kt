package usb.multitool

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import usb.fs.FilesystemId
import usb.partition.ImageBlockDevice
import usb.partition.PartitionTable
import usb.ui.VolumeKind

/**
 * Raw Rufus/DD-style images have no usable partition table; the mapper must surface the
 * filesystem at LBA 0 as a read-only synthetic volume without USB hardware.
 */
class RawWholeDiskMapperTest {
    @Test
    fun rawIsoImageAtLbaZeroBecomesReadOnlyWholeDiskVolume() {
        val bytes = isoBytes("TESTVOL")
        val image = ImageBlockDevice(bytes, SECTOR, bytesToSectors(bytes.size))

        val tab = mapWholeDiskTab(image)

        assertEquals(WHOLE_DISK_VOLUME_ID, tab?.id)
        assertTrue(tab?.wholeDisk == true)
        assertTrue(tab?.readOnly == true)
        assertEquals(0UL, tab?.startLba)
        assertEquals(image.sectorCount, tab?.sectorCount)
        assertEquals(FilesystemId.ISO, tab?.filesystemId)
        assertEquals(VolumeKind.Iso9660, tab?.volumeKind)
        assertEquals("TESTVOL", tab?.volumeLabel)
        assertEquals("TESTVOL", tab?.name)
        assertFalse(tab?.bootable == true)
    }

    @Test
    fun rawUdfImageAtLbaZeroIsDetectedAsUdf() {
        val bytes = udfRecognitionBytes()
        val image = ImageBlockDevice(bytes, SECTOR, bytesToSectors(bytes.size))

        val tab = mapWholeDiskTab(image)

        assertTrue(tab?.wholeDisk == true)
        assertTrue(tab?.readOnly == true)
        assertEquals(FilesystemId.ISO, tab?.filesystemId)
        assertEquals(VolumeKind.Udf, tab?.volumeKind)
        assertEquals("ISO/IMG", tab?.name)
    }

    @Test
    fun rawFatImageAtLbaZeroIsDetectedAsReadOnly() {
        val bytes = fatBootBytes()
        val image = ImageBlockDevice(bytes, SECTOR, bytesToSectors(bytes.size))

        val tab = mapWholeDiskTab(image)

        assertTrue(tab?.wholeDisk == true)
        assertTrue(tab?.readOnly == true)
        assertEquals(FilesystemId.FAT, tab?.filesystemId)
        assertNull(tab?.volumeKind)
        assertEquals(0UL, tab?.startLba)
    }

    @Test
    fun hybridPartitionTableAndIsoAtLbaZeroExposeBothVolumes() {
        val bytes = isoBytes("HYBRID").also(::writeMbrWithOnePartition)
        val disk = ImageBlockDevice(bytes, SECTOR, bytesToSectors(bytes.size))
        val table = PartitionTable.read(disk)
        assertEquals(1, table.partitions.size)

        val partitions = mapPartitionTabs(disk, table.partitions)
        val whole = mapWholeDiskTab(disk)

        assertEquals(listOf("1"), partitions.map { it.id })
        assertEquals(112UL, partitions.single().startLba)
        assertEquals(FilesystemId.ISO, whole?.filesystemId)
        assertEquals(VolumeKind.Iso9660, whole?.volumeKind)
        assertEquals("HYBRID", whole?.volumeLabel)
        assertTrue(whole?.wholeDisk == true)
        assertFalse(whole?.id == partitions.single().id)
        assertEquals(listOf("1", WHOLE_DISK_VOLUME_ID), (partitions + listOfNotNull(whole)).map { it.id })
    }

    @Test
    fun emptyAndZeroSectorDisksHaveNoWholeDiskVolume() {
        assertNull(mapWholeDiskTab(ImageBlockDevice(ByteArray(4096), SECTOR, 8UL)))
        assertNull(mapWholeDiskTab(ImageBlockDevice(ByteArray(0), SECTOR, 0UL)))
    }

    private fun bytesToSectors(size: Int): ULong = (size / SECTOR).toULong()

    private fun isoBytes(label: String): ByteArray {
        val block = 2048
        val image = ByteArray(block * 40)
        val descriptor = block * 16
        image[descriptor] = 1
        putAscii(image, descriptor + 1, "CD001")
        image[descriptor + 6] = 1
        putAscii(image, descriptor + 40, label.padEnd(32, ' '))
        putLe16(image, descriptor + 128, block)
        // Minimal root directory record (34 bytes) pointing at an empty directory block.
        image[descriptor + 156] = 34
        putLe32(image, descriptor + 156 + 2, 18)
        putLe32(image, descriptor + 156 + 10, block.toLong())
        image[descriptor + 156 + 25] = 0x02
        image[descriptor + 156 + 32] = 1
        val terminator = block * 17
        image[terminator] = 255.toByte()
        putAscii(image, terminator + 1, "CD001")
        image[terminator + 6] = 1
        return image
    }

    private fun udfRecognitionBytes(): ByteArray {
        // VRS starts at byte 32768; UDF probe scans 64 KiB for BEA01/NSR02/NSR03.
        val image = ByteArray(128 * 1024)
        putAscii(image, 32_768 + 1, "NSR02")
        return image
    }

    private fun fatBootBytes(): ByteArray {
        val image = ByteArray(512 * 8)
        image[510] = 0x55
        image[511] = 0xAA.toByte()
        putAscii(image, 3, "MSDOS5.0")
        putAscii(image, 54, "FAT16   ")
        return image
    }

    private fun writeMbrWithOnePartition(image: ByteArray) {
        image[510] = 0x55
        image[511] = 0xAA.toByte()
        val entry = 446
        image[entry + 4] = 0x0C
        putLe32(image, entry + 8, 112)
        putLe32(image, entry + 12, 40)
    }

    private fun putAscii(destination: ByteArray, offset: Int, text: String) {
        text.toByteArray(Charsets.US_ASCII).copyInto(destination, offset)
    }

    private fun putLe16(destination: ByteArray, offset: Int, value: Int) {
        destination[offset] = (value and 0xFF).toByte()
        destination[offset + 1] = ((value ushr 8) and 0xFF).toByte()
    }

    private fun putLe32(destination: ByteArray, offset: Int, value: Long) {
        for (index in 0 until 4) {
            destination[offset + index] = ((value ushr (8 * index)) and 0xFF).toByte()
        }
    }

    private fun putLe32(destination: ByteArray, offset: Int, value: Int) {
        putLe32(destination, offset, value.toLong())
    }

    private companion object {
        const val SECTOR = 512
    }
}
