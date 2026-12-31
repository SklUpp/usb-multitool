package usb.fs

import java.io.FileNotFoundException
import java.io.IOException
import java.nio.ByteBuffer
import usb.device.BlockDevice

internal const val MAX_UDF_IO_BYTES: Int = 8 * 1024 * 1024

private const val UDF_ANCHOR_BLOCK = 256
private const val UDF_ANCHOR_BLOCK_SIZE = 2048
private const val UDF_ANCHOR_OFFSET = UDF_ANCHOR_BLOCK.toLong() * UDF_ANCHOR_BLOCK_SIZE
private const val UDF_VRS_OFFSET = 32_768L
private const val UDF_VRS_SCAN_BYTES = 64 * 1024
private const val UDF_DESCRIPTOR_SIZE = 512
private const val UDF_LVD_FIXED_SIZE = 440
private const val UDF_MAX_VDS_BYTES = 4 * 1024 * 1024L
private const val UDF_MAX_DIRECTORY_BYTES = 32 * 1024 * 1024L
private const val UDF_MAX_FILE_ENTRY_BYTES = 64 * 1024
private const val UDF_MAX_ALLOCATION_DEPTH = 64

private const val TAG_ANCHOR_VOLUME_DESCRIPTOR_POINTER = 2
private const val TAG_PARTITION_DESCRIPTOR = 5
private const val TAG_LOGICAL_VOLUME_DESCRIPTOR = 6
private const val TAG_TERMINATING_DESCRIPTOR = 8
private const val TAG_FILE_SET_DESCRIPTOR = 256
private const val TAG_FILE_IDENTIFIER_DESCRIPTOR = 257
private const val TAG_ALLOCATION_EXTENT_DESCRIPTOR = 258
private const val TAG_INDIRECT_ENTRY = 259
private const val TAG_FILE_ENTRY = 261
private const val TAG_EXTENDED_FILE_ENTRY = 266

private const val ICB_FILE_TYPE_DIRECTORY = 4

/** Allocation descriptor type stored in the low three ICB tag flag bits. */
private const val AD_TYPE_SHORT = 0
private const val AD_TYPE_LONG = 1
private const val AD_TYPE_EXTENDED = 2
private const val AD_TYPE_EMBEDDED = 3

/** Information Control Block address. A data class so equal addresses share fileEntryCache entries. */
internal data class Icb(val block: Long, val partitionRef: Int)

/**
 * Read-only ECMA-167 / UDF volume reader for pure-UDF images (for example Windows ISOs
 * that have no ISO9660 primary descriptor) and as a fallback for hybrid images.
 *
 * It parses the anchor volume descriptor pointer at sector 256, the main volume descriptor
 * sequence, the partition/logical volume descriptors, the file set descriptor and the file
 * entry tree. Directory data and file extents are read directly from the block device; no
 * native engine and no mounting are involved. Mutations always fail with [IOException].
 */
class UdfVolume(
    private val device: BlockDevice,
) : UsbFsVolume {
    private class Extent(
        val block: Long,
        val partitionRef: Int,
        val size: Long,
        val recorded: Boolean,
    )

    private class Node(
        val name: String,
        val directory: Boolean,
        val icb: Icb,
    )

    private class FileEntry(
        val directory: Boolean,
        val size: Long,
        val extents: List<Extent>,
        val embedded: ByteArray?,
    )

    private class VolumeDescriptor(
        val blockSize: Int,
        val volumeLabel: String,
        val partitionStart: Map<Int, Long>,
        val partitionOfRef: Map<Int, Int>,
        val rootIcb: Icb,
    )

    private val descriptor: VolumeDescriptor = readVolumeDescriptor()
    private val blockSize: Int get() = descriptor.blockSize
    private val rootNode = Node("/", directory = true, icb = descriptor.rootIcb)
    private val pathCache = HashMap<String, Node>()
    private val directoryCache = HashMap<String, List<Node>>()
    private val fileEntryCache = HashMap<Icb, FileEntry>()

    val volumeLabel: String get() = descriptor.volumeLabel

    override fun list(path: String): List<UsbFsDirEntry> {
        val normalized = normalize(path)
        val node = resolve(normalized)
        if (!node.directory) throw IOException("not a directory: $path")
        return directoryEntries(node, normalized).map { child ->
            UsbFsDirEntry(
                name = child.name,
                isDirectory = child.directory,
                size = if (child.directory) 0L else fileEntry(child.icb).size,
            )
        }
    }

    override fun stat(path: String): UsbFsDirEntry {
        val node = resolve(path)
        return UsbFsDirEntry(
            name = node.name,
            isDirectory = node.directory,
            size = if (node.directory) 0L else fileEntry(node.icb).size,
        )
    }

    override fun statOrNull(path: String): UsbFsDirEntry? =
        try {
            stat(path)
        } catch (_: FileNotFoundException) {
            null
        }

    override fun read(path: String, offset: Long, length: Int): ByteArray {
        require(offset >= 0L) { "negative offset: $offset" }
        require(length >= 0) { "negative length: $length" }
        require(length <= MAX_UDF_IO_BYTES) { "request too large: $length > $MAX_UDF_IO_BYTES" }
        val node = resolve(path)
        if (node.directory) throw IOException("cannot read a directory: $path")
        return readEntryData(fileEntry(node.icb), offset, length)
    }

    override fun mkdir(path: String) = readOnly()
    override fun delete(path: String) = readOnly()
    override fun rename(from: String, to: String) = readOnly()
    override fun write(
        path: String,
        data: ByteArray,
        offset: Long,
        create: Boolean,
        plannedTotalSize: Long,
        exclusiveCreate: Boolean,
    ) = readOnly()

    override fun sync() = Unit

    override fun close() = Unit

    private fun readOnly(): Nothing = throw IOException("UDF is read-only")

    @Synchronized
    private fun resolve(path: String): Node {
        val normalized = normalize(path)
        if (normalized == "/") return rootNode
        pathCache[normalized]?.let { return it }
        var current = rootNode
        var currentPath = "/"
        for (part in normalized.trim('/').split('/')) {
            if (part.isEmpty()) continue
            if (!current.directory) throw FileNotFoundException(normalized)
            current = directoryEntries(current, currentPath)
                .firstOrNull { it.name.equals(part, ignoreCase = true) }
                ?: throw FileNotFoundException(normalized)
            currentPath = if (currentPath == "/") "/$part" else "$currentPath/$part"
        }
        pathCache[normalized] = current
        return current
    }

    @Synchronized
    private fun directoryEntries(node: Node, path: String): List<Node> {
        directoryCache[path]?.let { return it }
        if (!node.directory) throw FileNotFoundException(path)
        val entry = fileEntry(node.icb)
        if (!entry.directory) throw FileNotFoundException(path)
        if (entry.size < 0L || entry.size > UDF_MAX_DIRECTORY_BYTES) {
            throw IOException("UDF directory too large: ${entry.size} bytes")
        }
        val bytes = readEntryData(entry, 0L, entry.size.toInt())
        val children = parseDirectory(bytes)
        directoryCache[path] = children
        return children
    }

    private fun parseDirectory(bytes: ByteArray): List<Node> {
        val result = ArrayList<Node>()
        var position = 0
        while (position + 38 <= bytes.size) {
            val tag = udfLe16(bytes, position)
            if (tag == 0) {
                // Unused tail of a logical block: jump to the next block boundary.
                val next = ((position / blockSize) + 1) * blockSize
                if (next <= position) break
                position = next
                continue
            }
            if (tag != TAG_FILE_IDENTIFIER_DESCRIPTOR) {
                throw IOException("malformed UDF directory record at $position")
            }
            val characteristics = bytes[position + 18].toInt() and 0xFF
            val nameLength = bytes[position + 19].toInt() and 0xFF
            val implementationUseLength = udfLe16(bytes, position + 36)
            val recordLength = 38 + implementationUseLength + nameLength
            val paddedLength = (recordLength + 3) and -4
            if (recordLength < 38 || paddedLength <= 0 || position + paddedLength > bytes.size) {
                throw IOException("malformed UDF file identifier at $position")
            }
            val parent = characteristics and 0x08 != 0
            val deleted = characteristics and 0x04 != 0
            if (!parent && !deleted) {
                val name = decodeUdfName(
                    bytes,
                    position + 38 + implementationUseLength,
                    nameLength,
                ).trimEnd('\u0000')
                if (name.isNotEmpty() && name != "." && name != "..") {
                    result += Node(
                        name = name,
                        directory = characteristics and 0x02 != 0,
                        icb = Icb(
                            block = udfLe32(bytes, position + 24),
                            partitionRef = udfLe16(bytes, position + 28),
                        ),
                    )
                }
            }
            position += paddedLength
        }
        return result
    }

    private fun fileEntry(icb: Icb): FileEntry {
        fileEntryCache[icb]?.let { return it }
        val entry = readFileEntry(icb, 0)
        fileEntryCache[icb] = entry
        return entry
    }

    private fun readFileEntry(icb: Icb, depth: Int): FileEntry {
        if (depth > 8) throw IOException("UDF indirect entry chain too deep")
        val absolute = absoluteBlockOffset(icb.partitionRef, icb.block)
        val bytes = readAbsolute(absolute, minOf(blockSize, UDF_MAX_FILE_ENTRY_BYTES))
        return when (val tag = udfLe16(bytes, 0)) {
            TAG_INDIRECT_ENTRY -> {
                val nextBlock = udfLe32(bytes, 40)
                val nextRef = udfLe16(bytes, 44)
                readFileEntry(Icb(nextBlock, nextRef), depth + 1)
            }
            TAG_FILE_ENTRY -> parseFileEntry(
                icb = icb,
                bytes = bytes,
                allocationOffset = 176,
                extendedAttributesLengthOffset = 168,
                allocationDescriptorsLengthOffset = 172,
                informationLengthOffset = 56,
            )
            TAG_EXTENDED_FILE_ENTRY -> parseFileEntry(
                icb = icb,
                bytes = bytes,
                allocationOffset = 216,
                extendedAttributesLengthOffset = 208,
                allocationDescriptorsLengthOffset = 212,
                informationLengthOffset = 56,
            )
            else -> throw IOException("unsupported UDF file entry tag $tag")
        }
    }

    private fun parseFileEntry(
        icb: Icb,
        bytes: ByteArray,
        allocationOffset: Int,
        extendedAttributesLengthOffset: Int,
        allocationDescriptorsLengthOffset: Int,
        informationLengthOffset: Int,
    ): FileEntry {
        if (bytes.size < allocationOffset) throw IOException("truncated UDF file entry")
        val fileType = bytes[27].toInt() and 0xFF
        val flags = udfLe16(bytes, 34)
        val size = udfLe64(bytes, informationLengthOffset)
        val extendedAttributesLength = udfU32ToInt(bytes, extendedAttributesLengthOffset)
        val allocationDescriptorsLength = udfU32ToInt(bytes, allocationDescriptorsLengthOffset)
        val start = allocationOffset + extendedAttributesLength
        if (start < 0 || start.toLong() + allocationDescriptorsLength > bytes.size) {
            throw IOException("truncated UDF allocation descriptors")
        }
        val directory = fileType == ICB_FILE_TYPE_DIRECTORY
        val allocationType = flags and 0x7
        if (allocationType == AD_TYPE_EMBEDDED) {
            return FileEntry(
                directory = directory,
                size = size,
                extents = emptyList(),
                embedded = bytes.copyOfRange(start, start + allocationDescriptorsLength),
            )
        }
        val extents = ArrayList<Extent>()
        readAllocationDescriptors(
            bytes = bytes,
            start = start,
            length = allocationDescriptorsLength,
            type = allocationType,
            entryPartitionRef = icb.partitionRef,
            out = extents,
            depth = 0,
        )
        return FileEntry(directory = directory, size = size, extents = extents, embedded = null)
    }

    private fun readAllocationDescriptors(
        bytes: ByteArray,
        start: Int,
        length: Int,
        type: Int,
        entryPartitionRef: Int,
        out: MutableList<Extent>,
        depth: Int,
    ) {
        if (depth > UDF_MAX_ALLOCATION_DEPTH) {
            throw IOException("UDF allocation extent chain too deep")
        }
        val endLong = start.toLong() + length.toLong()
        if (start < 0 || length < 0 || endLong > bytes.size) {
            throw IOException("UDF allocation descriptor range is out of bounds")
        }
        val end = endLong.toInt()
        var position = start
        when (type) {
            AD_TYPE_SHORT -> while (position + 8 <= end) {
                val rawLength = udfLe32(bytes, position)
                val kind = ((rawLength ushr 30) and 0x3L).toInt()
                val extentLength = rawLength and 0x3FFFFFFFL
                val block = udfLe32(bytes, position + 4)
                position += 8
                addExtent(out, kind, extentLength, block, entryPartitionRef, type, depth)
            }
            AD_TYPE_LONG -> while (position + 16 <= end) {
                val rawLength = udfLe32(bytes, position)
                val kind = ((rawLength ushr 30) and 0x3L).toInt()
                val extentLength = rawLength and 0x3FFFFFFFL
                val block = udfLe32(bytes, position + 4)
                val partitionRef = udfLe16(bytes, position + 8)
                position += 16
                addExtent(out, kind, extentLength, block, partitionRef, type, depth)
            }
            AD_TYPE_EXTENDED -> while (position + 20 <= end) {
                val rawLength = udfLe32(bytes, position)
                val kind = ((rawLength ushr 30) and 0x3L).toInt()
                val recordedLength = udfLe32(bytes, position + 4) and 0x3FFFFFFFL
                val block = udfLe32(bytes, position + 12)
                val partitionRef = udfLe16(bytes, position + 16)
                position += 20
                addExtent(out, kind, recordedLength, block, partitionRef, type, depth)
            }
            else -> throw IOException("unsupported UDF allocation descriptor type $type")
        }
    }

    private fun addExtent(
        out: MutableList<Extent>,
        kind: Int,
        size: Long,
        block: Long,
        partitionRef: Int,
        type: Int,
        depth: Int,
    ) {
        when (kind) {
            0 -> out += Extent(block, partitionRef, size, recorded = true)
            1, 2 -> out += Extent(block, partitionRef, size, recorded = false)
            3 -> {
                val continuationAbsolute = absoluteBlockOffset(partitionRef, block)
                val continuation = readAbsolute(continuationAbsolute, blockSize)
                if (udfLe16(continuation, 0) != TAG_ALLOCATION_EXTENT_DESCRIPTOR) {
                    throw IOException("missing UDF allocation extent descriptor")
                }
                val continuationLength = udfU32ToInt(continuation, 20)
                if (continuationLength < 0 || continuationLength > continuation.size - 24) {
                    throw IOException("UDF allocation extent descriptor overruns its block")
                }
                readAllocationDescriptors(
                    bytes = continuation,
                    start = 24,
                    length = continuationLength,
                    type = type,
                    entryPartitionRef = partitionRef,
                    out = out,
                    depth = depth + 1,
                )
            }
            else -> throw IOException("unknown UDF extent type $kind")
        }
    }

    private fun readEntryData(entry: FileEntry, offset: Long, length: Int): ByteArray {
        if (length == 0 || offset >= entry.size) return ByteArray(0)
        val count = minOf(length.toLong(), entry.size - offset).toInt()
        val embedded = entry.embedded
        if (embedded != null) {
            val result = ByteArray(count)
            if (offset < embedded.size) {
                val start = offset.toInt()
                val take = minOf(count, embedded.size - start)
                embedded.copyInto(result, 0, start, start + take)
            }
            return result
        }
        val result = ByteArray(count)
        var copied = 0
        var extentStart = 0L
        for (extent in entry.extents) {
            if (copied == count) break
            val extentEnd = extentStart + extent.size
            if (extentEnd < extentStart) throw IOException("UDF extent length overflow")
            if (offset < extentEnd) {
                val within = maxOf(0L, offset - extentStart)
                val take = minOf((count - copied).toLong(), extent.size - within).toInt()
                if (take > 0) {
                    if (extent.recorded) {
                        val absolute =
                            absoluteBlockOffset(extent.partitionRef, extent.block) + within
                        readInto(absolute, result, copied, take)
                    }
                    copied += take
                }
            }
            extentStart = extentEnd
        }
        // Unrecorded tail extents and missing allocation descriptors are sparse zeros.
        return result
    }

    private fun readVolumeDescriptor(): VolumeDescriptor {
        val anchor = readAbsolute(UDF_ANCHOR_OFFSET, UDF_DESCRIPTOR_SIZE)
        if (udfLe16(anchor, 0) != TAG_ANCHOR_VOLUME_DESCRIPTOR_POINTER) {
            throw IOException("missing UDF anchor volume descriptor pointer")
        }
        if (!hasValidDescriptorTagChecksum(anchor, 0)) {
            throw IOException("bad UDF anchor descriptor tag checksum")
        }
        val tagLocation = udfLe32(anchor, 12)
        if (tagLocation != UDF_ANCHOR_BLOCK.toLong()) {
            throw IOException("bad UDF anchor descriptor TagLocation: $tagLocation")
        }
        val mainLength = udfLe32(anchor, 16)
        val mainLocation = udfLe32(anchor, 20)
        if (mainLength < UDF_DESCRIPTOR_SIZE || mainLength > UDF_MAX_VDS_BYTES) {
            throw IOException("unsupported UDF volume descriptor sequence length: $mainLength")
        }
        val sequenceOffset = mainLocation * UDF_ANCHOR_BLOCK_SIZE
        val sequence = readAbsolute(sequenceOffset, mainLength.toInt())
        val partitionStart = HashMap<Int, Long>()
        var logicalVolume: ByteArray? = null
        var position = 0
        while (position + UDF_DESCRIPTOR_SIZE <= sequence.size) {
            val tag = udfLe16(sequence, position)
            when (tag) {
                TAG_PARTITION_DESCRIPTOR -> {
                    val number = udfLe16(sequence, position + 22)
                    partitionStart[number] = udfLe32(sequence, position + 188)
                }
                TAG_LOGICAL_VOLUME_DESCRIPTOR -> if (logicalVolume == null) {
                    val mapTableLength = udfLe32(sequence, position + 264)
                    val needed = minOf(
                        UDF_ANCHOR_BLOCK_SIZE.toLong(),
                        UDF_LVD_FIXED_SIZE + mapTableLength,
                    )
                    logicalVolume = if (needed <= UDF_DESCRIPTOR_SIZE) {
                        sequence.copyOfRange(position, position + UDF_DESCRIPTOR_SIZE)
                    } else {
                        readAbsolute(sequenceOffset + position, needed.toInt())
                    }
                }
                TAG_TERMINATING_DESCRIPTOR -> break
            }
            position += UDF_DESCRIPTOR_SIZE
        }
        val logical = logicalVolume
            ?: throw IOException("UDF volume has no logical volume descriptor")
        val logicalBlockSize = udfLe32(logical, 212)
        if (logicalBlockSize !in 512L..4096L || logicalBlockSize and (logicalBlockSize - 1) != 0L) {
            throw IOException("unsupported UDF logical block size: $logicalBlockSize")
        }
        var label = decodeUdfDString(logical, 84, 128).trimEnd('\u0000', ' ')
        val partitionOfRef = parsePartitionMaps(logical)
        val effectiveRefs = if (partitionOfRef.isEmpty()) {
            val onlyPartition = partitionStart.keys.singleOrNull() ?: 0
            mapOf(0 to onlyPartition)
        } else {
            partitionOfRef
        }
        val fileSetBlock = udfLe32(logical, 252)
        val fileSetRef = udfLe16(logical, 256)
        val fileSet = readPartitionBlock(
            partitionRef = fileSetRef,
            block = fileSetBlock,
            blockSize = logicalBlockSize.toInt(),
            partitionStart = partitionStart,
            partitionOfRef = effectiveRefs,
        )
        if (udfLe16(fileSet, 0) != TAG_FILE_SET_DESCRIPTOR) {
            throw IOException("UDF volume has no file set descriptor")
        }
        if (label.isEmpty()) {
            label = decodeUdfDString(fileSet, 304, 32).trimEnd('\u0000', ' ')
        }
        return VolumeDescriptor(
            blockSize = logicalBlockSize.toInt(),
            volumeLabel = label,
            partitionStart = partitionStart,
            partitionOfRef = effectiveRefs,
            rootIcb = Icb(
                block = udfLe32(fileSet, 404),
                partitionRef = udfLe16(fileSet, 408),
            ),
        )
    }

    private fun parsePartitionMaps(logicalVolume: ByteArray): Map<Int, Int> {
        val mapTableLength = udfU32ToInt(logicalVolume, 264)
        val numberOfMaps = udfU32ToInt(logicalVolume, 268)
        val end = minOf(
            logicalVolume.size.toLong(),
            UDF_LVD_FIXED_SIZE.toLong() + mapTableLength,
        ).toInt()
        val result = HashMap<Int, Int>()
        var position = UDF_LVD_FIXED_SIZE
        for (reference in 0 until numberOfMaps) {
            if (position + 2 > end) break
            val type = logicalVolume[position].toInt() and 0xFF
            val length = logicalVolume[position + 1].toInt() and 0xFF
            if (length < 2 || position + length > end) break
            val partitionNumber = when (type) {
                1 -> if (length >= 6) udfLe16(logicalVolume, position + 4) else null
                // Type 2 (*UDF Metadata Partition, UDF 2.50+): block numbers address the
                // metadata file, not the physical partition directly, so mapping the
                // reference onto that partition would read the wrong blocks.
                2 -> throw IOException("UDF 2.50+ metadata partition is not supported")
                else -> null
            }
            if (partitionNumber != null) result[reference] = partitionNumber
            position += length
        }
        return result
    }

    private fun readPartitionBlock(
        partitionRef: Int,
        block: Long,
        blockSize: Int,
        partitionStart: Map<Int, Long>,
        partitionOfRef: Map<Int, Int>,
    ): ByteArray {
        val partitionNumber = partitionOfRef[partitionRef]
            ?: throw IOException("UDF partition reference $partitionRef has no map")
        val start = partitionStart[partitionNumber]
            ?: throw IOException("UDF partition $partitionNumber has no descriptor")
        return readAbsolute((start + block) * blockSize, minOf(blockSize, UDF_DESCRIPTOR_SIZE))
    }

    private fun absoluteBlockOffset(partitionRef: Int, block: Long): Long {
        val partitionNumber = descriptor.partitionOfRef[partitionRef]
            ?: throw IOException("UDF partition reference $partitionRef has no map")
        val start = descriptor.partitionStart[partitionNumber]
            ?: throw IOException("UDF partition $partitionNumber has no descriptor")
        return (start + block) * blockSize
    }

    private fun readInto(offset: Long, destination: ByteArray, destinationOffset: Int, length: Int) {
        try {
            readDeviceInto(device, offset, destination, destinationOffset, length)
        } catch (failure: RuntimeException) {
            throw IOException("UDF read failed at $offset", failure)
        }
    }

    private fun readAbsolute(offset: Long, length: Int): ByteArray {
        try {
            return readDeviceBytes(device, offset, length)
        } catch (failure: RuntimeException) {
            throw IOException("UDF read failed at $offset", failure)
        }
    }

    private fun normalize(path: String): String {
        val parts = path.replace('\\', '/').split('/').filter { it.isNotEmpty() }
        if (parts.any { it == "." || it == ".." }) throw FileNotFoundException(path)
        return "/" + parts.joinToString("/")
    }

    companion object {
        /**
         * Signature probe: UDF volume recognition sequence or the anchor descriptor at sector 256.
         * When an anchor descriptor is present it must carry a valid ECMA-167 tag checksum and
         * TagLocation 256; a mismatch fails closed even if the recognition sequence matched.
         * A device too small to hold the anchor (or without one) keeps the recognition verdict.
         */
        fun probe(device: BlockDevice): Boolean {
            return try {
                val recognition = runCatching {
                    readDeviceBytes(device, UDF_VRS_OFFSET, UDF_VRS_SCAN_BYTES)
                }.getOrDefault(ByteArray(0))
                var hasRecognition = false
                var position = 0
                while (position + 6 <= recognition.size) {
                    val atIdentifier = String(recognition, position + 1, 5, Charsets.US_ASCII)
                    val atStart = String(recognition, position, 5, Charsets.US_ASCII)
                    if (atIdentifier == "NSR02" || atIdentifier == "NSR03" ||
                        atStart == "NSR02" || atStart == "NSR03"
                    ) {
                        hasRecognition = true
                        break
                    }
                    position += UDF_ANCHOR_BLOCK_SIZE
                }
                val anchor = runCatching {
                    readDeviceBytes(device, UDF_ANCHOR_OFFSET, UDF_DESCRIPTOR_SIZE)
                }.getOrNull() ?: return hasRecognition
                if (udfLe16(anchor, 0) != TAG_ANCHOR_VOLUME_DESCRIPTOR_POINTER) {
                    return hasRecognition
                }
                hasValidDescriptorTagChecksum(anchor, 0) &&
                    udfLe32(anchor, 12) == UDF_ANCHOR_BLOCK.toLong()
            } catch (_: Throwable) {
                false
            }
        }
    }
}

private fun decodeUdfName(bytes: ByteArray, offset: Int, length: Int): String {
    if (length <= 0 || offset < 0 || offset + length > bytes.size) return ""
    return when (bytes[offset].toInt() and 0xFF) {
        8 -> String(bytes, offset + 1, length - 1, Charsets.ISO_8859_1)
        16 -> String(bytes, offset + 1, (length - 1) and -2, Charsets.UTF_16BE)
        else -> String(bytes, offset, length, Charsets.UTF_8)
    }
}

private fun decodeUdfDString(bytes: ByteArray, offset: Int, fieldLength: Int): String {
    if (fieldLength <= 0 || offset < 0 || offset + fieldLength > bytes.size) return ""
    val declared = bytes[offset + fieldLength - 1].toInt() and 0xFF
    val contentLength = if (declared in 1..fieldLength) declared else fieldLength
    if (contentLength <= 1) return ""
    return decodeUdfName(bytes, offset, contentLength)
}

private fun readDeviceBytes(device: BlockDevice, offset: Long, length: Int): ByteArray {
    require(offset >= 0L) { "negative device offset: $offset" }
    require(length >= 0) { "negative device length: $length" }
    if (length == 0) return ByteArray(0)
    val result = ByteArray(length)
    readDeviceInto(device, offset, result, 0, length)
    return result
}

private fun readDeviceInto(
    device: BlockDevice,
    offset: Long,
    destination: ByteArray,
    destinationOffset: Int,
    length: Int,
) {
    if (length == 0) return
    val sectorSize = device.sectorSize
    val startSector = offset / sectorSize
    val offsetInSector = (offset % sectorSize).toInt()
    if (offsetInSector == 0 && length % sectorSize == 0) {
        device.read(startSector.toULong(), ByteBuffer.wrap(destination, destinationOffset, length))
        return
    }
    val sectors = (offsetInSector + length + sectorSize - 1) / sectorSize
    val raw = ByteArray(sectors * sectorSize)
    device.read(startSector.toULong(), ByteBuffer.wrap(raw))
    raw.copyInto(destination, destinationOffset, offsetInSector, offsetInSector + length)
}

/** ECMA-167 descriptor tag checksum: byte 4 is the sum (mod 256) of tag bytes 0..3 and 5..15. */
private fun hasValidDescriptorTagChecksum(bytes: ByteArray, offset: Int): Boolean {
    if (offset < 0 || bytes.size - offset < 16) return false
    var sum = 0
    for (index in 0 until 16) {
        if (index != 4) sum += bytes[offset + index].toInt() and 0xFF
    }
    return (sum and 0xFF) == (bytes[offset + 4].toInt() and 0xFF)
}

private fun udfLe16(bytes: ByteArray, offset: Int): Int =
    (bytes[offset].toInt() and 0xFF) or
        ((bytes[offset + 1].toInt() and 0xFF) shl 8)

private fun udfLe32(bytes: ByteArray, offset: Int): Long =
    (bytes[offset].toLong() and 0xFF) or
        ((bytes[offset + 1].toLong() and 0xFF) shl 8) or
        ((bytes[offset + 2].toLong() and 0xFF) shl 16) or
        ((bytes[offset + 3].toLong() and 0xFF) shl 24)

private fun udfLe64(bytes: ByteArray, offset: Int): Long {
    val low = udfLe32(bytes, offset)
    val high = udfLe32(bytes, offset + 4)
    if (high > Int.MAX_VALUE.toLong()) throw IOException("UDF 64-bit length is too large")
    return (high shl 32) or low
}

private fun udfU32ToInt(bytes: ByteArray, offset: Int): Int {
    val value = udfLe32(bytes, offset)
    if (value > Int.MAX_VALUE.toLong()) throw IOException("UDF 32-bit length is too large: $value")
    return value.toInt()
}
