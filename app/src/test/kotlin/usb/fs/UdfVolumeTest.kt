package usb.fs

import java.io.FileNotFoundException
import java.io.IOException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import usb.partition.ImageBlockDevice
import usb.partition.VirtualPartition

/**
 * Synthetic ECMA-167/UDF image: BEA01/NSR02 volume recognition, an anchor descriptor at
 * sector 256, a main volume descriptor sequence, a physical partition, a file set and a
 * directory tree with short, inline, multi-extent and sparse allocation descriptors.
 */
class UdfVolumeTest {
    @Test
    fun probeRecognizesVolumeRecognitionSequenceAndAnchor() {
        val image = udfImage()
        val device = ImageBlockDevice(image, 512, (image.size / 512).toULong())
        assertTrue(UdfVolume.probe(device))
        assertFalse(IsoVolume.probe(device))

        val withoutVrs = image.copyOf()
        for (block in 16..18) withoutVrs.fill(0, block * BLOCK_SIZE, (block + 1) * BLOCK_SIZE)
        assertTrue(
            "anchor descriptor alone must identify UDF",
            UdfVolume.probe(ImageBlockDevice(withoutVrs, 512, (withoutVrs.size / 512).toULong())),
        )

        val withoutSignature = image.copyOf()
        for (blockIndex in 16..18) {
            withoutSignature.fill(
                0,
                blockIndex * BLOCK_SIZE,
                (blockIndex + 1) * BLOCK_SIZE,
            )
        }
        withoutSignature.fill(
            0,
            ANCHOR_SECTOR * BLOCK_SIZE,
            (ANCHOR_SECTOR + 1) * BLOCK_SIZE,
        )
        assertFalse(
            "an image without a recognition sequence or anchor is not UDF",
            UdfVolume.probe(
                ImageBlockDevice(
                    withoutSignature,
                    512,
                    (withoutSignature.size / 512).toULong(),
                ),
            ),
        )
    }

    @Test
    fun listsRootAndReadsFiles() {
        val volume = volume(udfImage())
        assertEquals("UDFVOL", volume.volumeLabel)

        val listing = volume.list("/").associateBy { it.name }
        assertEquals(
            setOf("hello.txt", "SUB", "inline.txt", "multi.txt", "sparse.bin", "файл.txt", "long.txt"),
            listing.keys,
        )
        assertTrue(listing.getValue("SUB").isDirectory)
        assertFalse(listing.getValue("hello.txt").isDirectory)
        assertEquals(11L, listing.getValue("hello.txt").size)

        assertEquals(11L, volume.stat("/hello.txt").size)
        assertEquals("hello world", String(volume.read("/hello.txt", 0, 11)))
        assertEquals("rld", String(volume.read("/hello.txt", 8, 3)))
        assertEquals(0, volume.read("/hello.txt", 11, 3).size)
        assertNull(volume.statOrNull("/missing"))
        assertTrue(
            runCatching { volume.list("/missing") }.exceptionOrNull() is FileNotFoundException,
        )
    }

    @Test
    fun directoriesResolveCaseInsensitively() {
        val volume = volume(udfImage())
        assertTrue(volume.stat("/sub").isDirectory)
        assertEquals("nested.txt", volume.list("/SUB").single().name)
        assertEquals("nested", String(volume.read("/sub/nested.txt", 0, 6)))
    }

    @Test
    fun inlineAndMultiExtentFilesReadAcrossDescriptorKinds() {
        val volume = volume(udfImage())
        assertEquals("inline data!", String(volume.read("/inline.txt", 0, 12)))
        assertEquals(5L, volume.stat("/multi.txt").size)
        assertEquals("abcde", String(volume.read("/multi.txt", 0, 5)))
        assertEquals("cde", String(volume.read("/multi.txt", 2, 3)))
        assertEquals("data", String(volume.read("/файл.txt", 0, 4)))
        assertEquals("long-data", String(volume.read("/long.txt", 0, 9)))
    }

    @Test
    fun unrecordedExtentsReadAsZeros() {
        val volume = volume(udfImage())
        assertArrayEquals(ByteArray(8), volume.read("/sparse.bin", 0, 8))
        assertArrayEquals(ByteArray(3), volume.read("/sparse.bin", 5, 3))
    }

    @Test
    fun mutationsAreRejectedAsReadOnly() {
        val volume = volume(udfImage())
        assertTrue(runCatching { volume.mkdir("/x") }.exceptionOrNull() is IOException)
        assertTrue(
            runCatching { volume.write("/hello.txt", ByteArray(1), 0, true, 1, false) }
                .exceptionOrNull() is IOException,
        )
        assertTrue(runCatching { volume.delete("/hello.txt") }.exceptionOrNull() is IOException)
        assertTrue(runCatching { volume.rename("/hello.txt", "/x") }.exceptionOrNull() is IOException)
    }

    @Test
    fun filesystemFallsBackToUdfWhenIsoDescriptorIsAbsent() {
        val image = udfImage()
        val device = ImageBlockDevice(image, 512, (image.size / 512).toULong())
        val partition = VirtualPartition(0u, device.sectorCount, device)

        assertEquals(FilesystemId.ISO, Filesystem.probe(partition))
        val opened = Filesystem.openIsoOrUdf(partition)
        try {
            assertTrue(opened is UdfVolume)
            assertEquals("UDFVOL", Filesystem.readLabel(partition, FilesystemId.ISO))
        } finally {
            opened.close()
        }
    }

    @Test
    fun malformedOrEmptyVolumesFailClosed() {
        val empty = ByteArray(BLOCK_SIZE * 300)
        val device = ImageBlockDevice(empty, 512, (empty.size / 512).toULong())
        assertFalse(UdfVolume.probe(device))
        assertTrue(runCatching { UdfVolume(device) }.exceptionOrNull() is IOException)
        assertTrue(
            runCatching { Filesystem.openIsoOrUdf(device) }.exceptionOrNull()
                is UnsupportedFilesystemException,
        )
    }

    @Test
    fun anchorWithBadTagChecksumIsRejected() {
        val valid = udfImage()
        assertTrue(
            "valid anchor with valid checksum must pass",
            UdfVolume.probe(ImageBlockDevice(valid, 512, (valid.size / 512).toULong())),
        )

        val image = udfImage()
        val anchorOffset = ANCHOR_SECTOR * BLOCK_SIZE
        // Corrupt a tag byte covered by the checksum without restamping byte 4.
        image[anchorOffset + 2] = (image[anchorOffset + 2] + 1).toByte()
        val device = ImageBlockDevice(image, 512, (image.size / 512).toULong())
        assertFalse(
            "bad anchor checksum must fail closed despite the recognition sequence",
            UdfVolume.probe(device),
        )
        assertTrue(runCatching { UdfVolume(device) }.exceptionOrNull() is IOException)
    }

    @Test
    fun anchorWithWrongTagLocationIsRejected() {
        val image = udfImage()
        val anchorOffset = ANCHOR_SECTOR * BLOCK_SIZE
        putLe32(image, anchorOffset + 12, (ANCHOR_SECTOR - 1).toLong())
        stampTagChecksum(image, anchorOffset) // isolate TagLocation: checksum stays valid
        val device = ImageBlockDevice(image, 512, (image.size / 512).toULong())
        assertFalse(
            "anchor TagLocation other than 256 must fail closed",
            UdfVolume.probe(device),
        )
        assertTrue(runCatching { UdfVolume(device) }.exceptionOrNull() is IOException)
    }

    @Test
    fun metadataPartitionMapIsRejected() {
        val failure = runCatching { volume(udfImage(metadataPartition = true)) }.exceptionOrNull()
        assertTrue(failure is IOException)
        assertEquals("UDF 2.50+ metadata partition is not supported", failure?.message)
    }

    @Test
    fun icbEqualityUsesBlockAndPartitionRef() {
        val icb = Icb(block = 7, partitionRef = 2)
        val same = Icb(block = 7, partitionRef = 2)
        assertEquals(icb, same)
        assertEquals(icb.hashCode(), same.hashCode())
        assertTrue(icb != Icb(block = 8, partitionRef = 2))
        assertTrue(icb != Icb(block = 7, partitionRef = 3))

        val cache = HashMap<Icb, String>()
        cache[icb] = "entry"
        assertEquals("entry", cache[same])
        assertNull(cache[Icb(block = 8, partitionRef = 2)])
    }

    private fun volume(image: ByteArray): UdfVolume =
        UdfVolume(ImageBlockDevice(image, 512, (image.size / 512).toULong()))

    private fun udfImage(metadataPartition: Boolean = false): ByteArray {
        val image = ByteArray(BLOCK_SIZE * 400)
        putRecognition(image, 16, "BEA01")
        putRecognition(image, 17, "NSR02")
        putRecognition(image, 18, "TEA01")

        val avdp = ByteArray(512)
        putTag(avdp, 0, TAG_ANCHOR, ANCHOR_SECTOR)
        putLe32(avdp, 16, 3L * BLOCK_SIZE)
        putLe32(avdp, 20, 32)
        avdp.copyInto(image, block(ANCHOR_SECTOR))

        val partition = ByteArray(512)
        putTag(partition, 0, TAG_PARTITION, 32)
        putLe16(partition, 22, 0)
        putLe32(partition, 188, PARTITION_START.toLong())
        putLe32(partition, 192, 200)
        partition.copyInto(image, block(32))

        val logical = ByteArray(512)
        putTag(logical, 0, TAG_LOGICAL_VOLUME, 33)
        putDString(logical, 84, 128, "UDFVOL")
        putLe32(logical, 212, BLOCK_SIZE.toLong())
        putLongAd(logical, 248, BLOCK_SIZE.toLong(), 0, 0)
        putLe32(logical, 264, if (metadataPartition) 40 else 6)
        putLe32(logical, 268, 1)
        if (metadataPartition) {
            logical[440] = 2 // type 2 partition map
            logical[441] = 40
            putLe16(logical, 478, 0)
        } else {
            logical[440] = 1 // type 1 partition map
            logical[441] = 6
            putLe16(logical, 442, 1)
            putLe16(logical, 444, 0)
        }
        logical.copyInto(image, block(33))

        val terminating = ByteArray(512)
        putTag(terminating, 0, TAG_TERMINATING, 34)
        terminating.copyInto(image, block(34))

        val fileSet = ByteArray(512)
        putTag(fileSet, 0, TAG_FILE_SET, 0)
        putDString(fileSet, 304, 32, "FILESET")
        putLongAd(fileSet, 400, BLOCK_SIZE.toLong(), 1, 0)
        fileSet.copyInto(image, partitionBlock(0))

        val hello = "hello world".toByteArray()
        val nested = "nested".toByteArray()
        val inline = "inline data!".toByteArray()
        val multi = "abcde".toByteArray()
        val unicode = "data".toByteArray()

        val rootDirectory = directory(
            identifier(ByteArray(0), 1, 0x08),
            identifier(name8("hello.txt"), 3, 0),
            identifier(name8("SUB"), 4, 0x02),
            identifier(name8("inline.txt"), 5, 0),
            identifier(name8("multi.txt"), 6, 0),
            identifier(name8("sparse.bin"), 13, 0),
            identifier(name16("файл.txt"), 14, 0),
            identifier(name8("long.txt"), 16, 0),
            identifier(name8("deleted.txt"), 3, 0x04),
        )
        val subDirectory = directory(
            identifier(ByteArray(0), 1, 0x08),
            identifier(name8("nested.txt"), 9, 0),
        )

        val rootAd = shortAd(0, rootDirectory.size.toLong(), 2)
        fileEntry(4, rootDirectory.size.toLong(), 0, rootAd).copyInto(image, partitionBlock(1))
        rootDirectory.copyInto(image, partitionBlock(2))

        val helloAd = shortAd(0, hello.size.toLong(), 7)
        fileEntry(5, hello.size.toLong(), 0, helloAd).copyInto(image, partitionBlock(3))
        hello.copyInto(image, partitionBlock(7))

        val subAd = shortAd(0, subDirectory.size.toLong(), 8)
        fileEntry(4, subDirectory.size.toLong(), 0, subAd).copyInto(image, partitionBlock(4))
        subDirectory.copyInto(image, partitionBlock(8))

        val nestedAd = shortAd(0, nested.size.toLong(), 10)
        fileEntry(5, nested.size.toLong(), 0, nestedAd).copyInto(image, partitionBlock(9))
        nested.copyInto(image, partitionBlock(10))

        fileEntry(5, inline.size.toLong(), AD_EMBEDDED, inline)
            .copyInto(image, partitionBlock(5))

        val multiAd = shortAd(0, 3, 11) + shortAd(0, 2, 12)
        fileEntry(5, multi.size.toLong(), 0, multiAd).copyInto(image, partitionBlock(6))
        val longData = "long-data".toByteArray()
        val longAd = longAd(0, longData.size.toLong(), 17, 0)
        fileEntry(5, longData.size.toLong(), AD_LONG, longAd)
            .copyInto(image, partitionBlock(16))
        longData.copyInto(image, partitionBlock(17))

        "abc".toByteArray().copyInto(image, partitionBlock(11))
        "de".toByteArray().copyInto(image, partitionBlock(12))

        val sparseAd = shortAd(1, 8, 0)
        fileEntry(5, 8, 0, sparseAd).copyInto(image, partitionBlock(13))

        val unicodeAd = shortAd(0, unicode.size.toLong(), 15)
        fileEntry(5, unicode.size.toLong(), 0, unicodeAd)
            .copyInto(image, partitionBlock(14))
        unicode.copyInto(image, partitionBlock(15))

        return image
    }

    private fun fileEntry(
        fileType: Int,
        informationLength: Long,
        allocationType: Int,
        allocationDescriptors: ByteArray,
    ): ByteArray {
        val entry = ByteArray(BLOCK_SIZE)
        putTag(entry, 0, TAG_FILE_ENTRY, 0)
        putLe16(entry, 20, 4)
        putLe16(entry, 24, 1)
        entry[27] = fileType.toByte()
        putLe32(entry, 28, 1)
        putLe16(entry, 32, 0)
        putLe16(entry, 34, allocationType)
        putLe32(entry, 44, 0xFFFF)
        putLe16(entry, 48, 1)
        putLe64(entry, 56, informationLength)
        putLe64(entry, 64, informationLength)
        putLe32(entry, 168, 0)
        putLe32(entry, 172, allocationDescriptors.size.toLong())
        allocationDescriptors.copyInto(entry, 176)
        return entry
    }

    private fun identifier(name: ByteArray, block: Int, characteristics: Int): ByteArray {
        val recordLength = 38 + name.size
        val padded = (recordLength + 3) and -4
        val record = ByteArray(padded)
        putTag(record, 0, TAG_FILE_IDENTIFIER, 2)
        putLe16(record, 16, 1)
        record[18] = characteristics.toByte()
        record[19] = name.size.toByte()
        putLongAd(record, 20, BLOCK_SIZE.toLong(), block.toLong(), 0)
        putLe16(record, 36, 0)
        name.copyInto(record, 38)
        return record
    }

    private fun directory(vararg records: ByteArray): ByteArray {
        val bytes = ArrayList<Byte>()
        for (record in records) bytes.addAll(record.toList())
        return bytes.toByteArray()
    }

    private fun shortAd(type: Int, length: Long, block: Int): ByteArray {
        val record = ByteArray(8)
        putLe32(record, 0, (type.toLong() shl 30) or (length and 0x3FFFFFFFL))
        putLe32(record, 4, block.toLong())
        return record
    }

    private fun longAd(type: Int, length: Long, block: Int, reference: Int): ByteArray {
        val record = ByteArray(16)
        putLe32(record, 0, (type.toLong() shl 30) or (length and 0x3FFFFFFFL))
        putLe32(record, 4, block.toLong())
        putLe16(record, 8, reference)
        return record
    }

    private fun name8(text: String): ByteArray =
        byteArrayOf(8) + text.toByteArray(Charsets.ISO_8859_1)

    private fun name16(text: String): ByteArray =
        byteArrayOf(16) + text.toByteArray(Charsets.UTF_16BE)

    private fun putDString(bytes: ByteArray, offset: Int, fieldLength: Int, text: String) {
        val content = text.toByteArray(Charsets.ISO_8859_1)
        bytes[offset] = 8
        content.copyInto(bytes, offset + 1)
        bytes[offset + fieldLength - 1] = (content.size + 1).toByte()
    }

    private fun putLongAd(bytes: ByteArray, offset: Int, length: Long, block: Long, ref: Int) {
        putLe32(bytes, offset, length)
        putLe32(bytes, offset + 4, block)
        putLe16(bytes, offset + 8, ref)
    }

    private fun putRecognition(image: ByteArray, blockIndex: Int, identifier: String) {
        image[block(blockIndex)] = 0
        identifier.toByteArray(Charsets.US_ASCII).copyInto(image, block(blockIndex) + 1)
        image[block(blockIndex) + 6] = 1
    }

    private fun putTag(bytes: ByteArray, offset: Int, identifier: Int, location: Int) {
        putLe16(bytes, offset, identifier)
        putLe16(bytes, offset + 2, 2)
        putLe16(bytes, offset + 6, 0)
        putLe16(bytes, offset + 8, 0)
        putLe16(bytes, offset + 10, 0)
        putLe32(bytes, offset + 12, location.toLong())
        stampTagChecksum(bytes, offset)
    }

    private fun stampTagChecksum(bytes: ByteArray, offset: Int) {
        var sum = 0
        for (index in 0 until 16) {
            if (index != 4) sum += bytes[offset + index].toInt() and 0xFF
        }
        bytes[offset + 4] = (sum and 0xFF).toByte()
    }

    private fun putLe16(bytes: ByteArray, offset: Int, value: Int) {
        bytes[offset] = value.toByte()
        bytes[offset + 1] = (value ushr 8).toByte()
    }

    private fun putLe32(bytes: ByteArray, offset: Int, value: Long) {
        for (index in 0 until 4) bytes[offset + index] = (value ushr (index * 8)).toByte()
    }

    private fun putLe64(bytes: ByteArray, offset: Int, value: Long) {
        putLe32(bytes, offset, value and 0xFFFFFFFFL)
        putLe32(bytes, offset + 4, value ushr 32)
    }

    private fun block(index: Int): Int = index * BLOCK_SIZE

    private fun partitionBlock(index: Int): Int = block(PARTITION_START + index)

    private companion object {
        private const val BLOCK_SIZE = 2048
        private const val ANCHOR_SECTOR = 256
        private const val PARTITION_START = 100
        private const val TAG_ANCHOR = 2
        private const val TAG_PARTITION = 5
        private const val TAG_LOGICAL_VOLUME = 6
        private const val TAG_TERMINATING = 8
        private const val TAG_FILE_SET = 256
        private const val TAG_FILE_IDENTIFIER = 257
        private const val TAG_FILE_ENTRY = 261
        private const val AD_LONG = 1
        private const val AD_EMBEDDED = 3
    }
}
