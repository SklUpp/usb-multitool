package usb.fs

import usb.device.BlockDevice
import usb.partition.VirtualPartition

object Formatter {
    /** Closes every mounted volume on [device] before a destructive format/label write. */
    fun interface MountedVolumeGate {
        fun closeAll(device: BlockDevice)

        companion object {
            val NOOP: MountedVolumeGate = MountedVolumeGate { }
        }
    }

    fun supportedFormatIds(): List<FilesystemId> = FormatCatalog.supportedFormatIds()

    fun requireSupported(id: FilesystemId): FilesystemId = FormatCatalog.requireSupported(id)

    fun label(id: FilesystemId): String = FormatCatalog.label(id)

    /**
     * Format [partition] with upstream engine selected by [id]. Native mkfs calls are blocking
     * and expose no cancellation callback; callers must not advertise interruption while this
     * method runs. Caller must release any [usb.files.MountedFilesVolume] on the disk first
     * (ViewModel closeFilesVolume fail-closed). [label] is written by the same native
     * path as the format where the engine supports it (see [FormatCatalog.supportsVolumeLabel]).
     */
    fun format(
        partition: VirtualPartition,
        id: FilesystemId,
        label: String = "",
        /** Allocation unit size in bytes for FatFs f_mkfs; 0 = library default. */
        auSizeBytes: Int = 0,
        volumeGate: MountedVolumeGate = MountedVolumeGate.NOOP,
    ) {
        requireSupported(id)
        val normalizedLabel = requireWritableLabel(id, label)
        volumeGate.closeAll(partition)
        when (id) {
            FilesystemId.FAT, FilesystemId.EXFAT -> {
                FormatNative.fat(partition, id, auSizeBytes)
                if (normalizedLabel.isNotEmpty()) {
                    FatFs.setLabel(
                        callback = BlockDeviceFatCallback(partition),
                        sectorSize = partition.sectorSize,
                        sectorCount = partition.sectorCount.toLong(),
                        label = normalizedLabel,
                    )
                }
            }
            FilesystemId.NTFS -> NtfsFs.mkfs(partition, normalizedLabel)
            FilesystemId.EXT -> ExtFs.mkfs(partition, normalizedLabel)
            FilesystemId.ISO -> error("ISO9660 is read-only and not a format target")
        }
    }

    /**
     * Replace the volume label of an already formatted partition. Refused for filesystems
     * whose engine has no setter; [FormatCatalog.supportsVolumeLabelRename] is the gate.
     */
    fun setVolumeLabel(
        partition: VirtualPartition,
        id: FilesystemId,
        label: String,
        volumeGate: MountedVolumeGate = MountedVolumeGate.NOOP,
    ) {
        requireSupported(id)
        require(FormatCatalog.supportsVolumeLabelRename(id)) {
            "the $id volume label can only be written while formatting"
        }
        val normalizedLabel = requireWritableLabel(id, label)
        volumeGate.closeAll(partition)
        when (id) {
            FilesystemId.FAT, FilesystemId.EXFAT ->
                FatFs.setLabel(
                    callback = BlockDeviceFatCallback(partition),
                    sectorSize = partition.sectorSize,
                    sectorCount = partition.sectorCount.toLong(),
                    label = normalizedLabel,
                )
            FilesystemId.NTFS -> NtfsFs.setLabel(partition, normalizedLabel)
            FilesystemId.EXT ->
                throw IllegalArgumentException("the EXT volume label can only be written while formatting")
            FilesystemId.ISO ->
                throw IllegalArgumentException("the ISO9660 volume label is read-only")
        }
    }

    /** Trimmed label, validated against the native writer limits; blank means "no label". */
    private fun requireWritableLabel(id: FilesystemId, label: String): String {
        val normalized = VolumeLabel.normalize(label)
        if (normalized.isEmpty()) return normalized
        require(FormatCatalog.supportsVolumeLabel(id)) { "$id cannot store a volume label" }
        val problem = VolumeLabel.problem(normalized, id)
        require(problem == null) { "invalid $id volume label '$normalized': $problem" }
        return normalized
    }

}

internal object FormatNative {
    fun fat(partition: VirtualPartition, id: FilesystemId, auSizeBytes: Int = 0) {
        FatFs.mkfs(
            callback = BlockDeviceFatCallback(partition),
            sectorSize = partition.sectorSize,
            sectorCount = partition.sectorCount.toLong(),
            type = fatMkfsType(id, partition),
            auSizeBytes = auSizeBytes,
        )
    }

    fun ntfs(partition: VirtualPartition, label: String) {
        NtfsFs.mkfs(partition, label)
    }

    fun ext(partition: VirtualPartition, label: String) {
        ExtFs.mkfs(partition, label)
    }
}

/** FatFs mkfs flavour for a FAT-family [FilesystemId]. */
internal fun fatMkfsType(id: FilesystemId, partition: VirtualPartition? = null): FatMkfsType = when (id) {
    FilesystemId.FAT -> {
        val bytes = (partition?.sectorCount ?: 0UL) * (partition?.sectorSize?.toULong() ?: 512UL)
        // FAT32 needs > 65525 clusters; reserve headroom for FAT and alignment.
        // 64 MiB is enough at 512-byte sectors; larger sectors need a larger volume.
        val sectorBytes = partition?.sectorSize?.toULong() ?: 512UL
        val fat32MinBytes = maxOf(67_108_864UL, 66_000UL * sectorBytes)
        if (bytes >= fat32MinBytes) FatMkfsType.FAT32 else FatMkfsType.FAT
    }
    FilesystemId.EXFAT -> FatMkfsType.EXFAT
    else -> throw IllegalArgumentException("$id is not a FAT-family filesystem")
}
