package usb.ventoy

import java.io.IOException
import kotlinx.coroutines.CancellationException
import usb.fs.FatKind
import usb.fs.FatVolume
import usb.fs.UsbFsVolume

/** Ventoy persistence backend flavours and the label/extra file each one expects. */
enum class PersistencePreset(
    val id: String,
    val defaultLabel: String,
    val needsPersistenceConf: Boolean,
) {
    UBUNTU_WRITABLE("ubuntu_writable", "writable", false),
    UBUNTU_CASPER("ubuntu_casper", "casper-rw", false),
    DEBIAN_KALI("debian_kali", "persistence", true),
    MX_LINUX("mx_linux", "MX-Persist", false),
    CUSTOM("custom", "persistence", false),
}

/**
 * One persistence .dat to create on the Ventoy data partition and bind to an image.
 * [sizeMiB] is the ext4 filesystem size, not the raw file size.
 */
data class VentoyPersistenceSpec(
    val isoPath: String,
    val datPath: String,
    val sizeMiB: Long,
    val preset: PersistencePreset = PersistencePreset.CUSTOM,
    val label: String = preset.defaultLabel,
    val createPersistenceConf: Boolean = preset.needsPersistenceConf,
    val autosel: Int = 1,
)

/**
 * Creates a FAT-backed ext4 persistence file and points `/ventoy/ventoy.json` at it.
 * The JSON mutation is pure ([WindowsSetup.applyPersistence]); the volume is synced
 * before returning and an existing config is copied to a unique backup first.
 */
object VentoyPersistence {
    /** Largest .dat below the 4096 MiB ceiling for classic FAT volumes (4 GiB - 1). */
    const val FAT32_MAX_DAT_BYTES: Long = 4_294_967_295L

    const val CONFIG_PATH: String = DEFAULT_VENTOY_CONFIG_PATH
    const val CONFIG_DIR: String = "/ventoy"
    const val PERSISTENCE_CONF: String = "/persistence.conf"
    private const val MAX_CONFIG_BYTES = 2L * 1024 * 1024
    private const val MIB = 1024L * 1024L

    /** Reject impossible specs before the first allocation or config write. */
    fun validate(spec: VentoyPersistenceSpec, fatKind: FatKind) {
        require(spec.sizeMiB > 0L) { "persistence size must be positive" }
        val sizeBytes =
            try {
                Math.multiplyExact(spec.sizeMiB, MIB)
            } catch (overflow: ArithmeticException) {
                throw IllegalArgumentException("persistence size overflows bytes", overflow)
            }
        // Classic FAT (FAT12/FAT16/FAT32/unknown) volumes carry the 4 GiB single-file
        // ceiling; only exFAT may hold a persistence file of 4096 MiB or more. Sizes are
        // whole MiB, so > FAT32_MAX_DAT_BYTES (4096 MiB - 1) is exactly ">= 4096 MiB".
        if (fatKind != FatKind.EXFAT && sizeBytes > FAT32_MAX_DAT_BYTES) {
            throw IllegalArgumentException(
                "$fatKind persistence files must be smaller than 4096 MiB " +
                    "(requested ${spec.sizeMiB} MiB); only EXFAT volumes can hold " +
                    "a persistence file of 4096 MiB or more",
            )
        }
        val isoPath = canonicalPath(spec.isoPath, "image")
        val datPath = canonicalPath(spec.datPath, "persistence")
        require(datPath != "/") { "persistence path must name a file" }
        require(isoPath != "/") { "image path must name a file" }
        val labelBytes = spec.label.toByteArray(Charsets.UTF_8)
        require(labelBytes.isNotEmpty()) { "persistence label must not be empty" }
        require(labelBytes.size <= 15) {
            "persistence label is ${labelBytes.size} UTF-8 bytes; limit is 15"
        }
        require(spec.label.none { it.code < 0x20 || it.code == 0x7F }) {
            "persistence label must not contain control characters"
        }
        require(spec.autosel >= 0) { "autosel must not be negative" }
    }

    /** Normalize separators and reject traversal; result is used for every FatFs call. */
    internal fun canonicalPath(raw: String, kind: String): String {
        require(raw.none { it == '\u0000' }) { "$kind path contains NUL" }
        val slashed = raw.trim().replace('\\', '/')
        require(slashed.startsWith("/")) { "$kind path must be absolute: $raw" }
        val segments = slashed.split('/').filter { it.isNotEmpty() }
        require(segments.none { it == "." || it == ".." }) {
            "$kind path must not contain . or .. segments: $raw"
        }
        return "/" + segments.joinToString("/")
    }

    /**
     * Create [VentoyPersistenceSpec.datPath], format it as ext4 (optionally writing
     * `/persistence.conf`), then bind it to the image in `ventoy.json`.
     * Returns the new JSON document.
     */
    fun createAndBind(
        volume: FatVolume,
        spec: VentoyPersistenceSpec,
        isCancelled: () -> Boolean = { false },
        onProgress: (Long, Long) -> Unit = { _, _ -> },
    ): String =
        createAndBindWith(
            volume = volume,
            spec = spec,
            isCancelled = isCancelled,
            onProgress = onProgress,
            allocate = { target, path, bytes, fillByte, cancelled, progress, onCreated ->
                (target as FatVolume).allocateFilledFile(
                    path = path,
                    sizeBytes = bytes,
                    fillByte = fillByte,
                    isCancelled = cancelled,
                    onProgress = progress,
                )
                onCreated()
            },
            format = { target, path, label, persistenceConf ->
                (target as FatVolume).formatFileAsExt4(
                    path = path,
                    label = label,
                    persistenceConfContent = persistenceConf,
                )
            },
        )

    /** Test seam: the same orchestration over any volume plus allocation/format hooks. */
    internal fun createAndBindWith(
        volume: UsbFsVolume,
        spec: VentoyPersistenceSpec,
        isCancelled: () -> Boolean = { false },
        onProgress: (Long, Long) -> Unit = { _, _ -> },
        allocate: (
            UsbFsVolume,
            String,
            Long,
            Byte,
            () -> Boolean,
            (Long, Long) -> Unit,
            () -> Unit,
        ) -> Unit,
        format: (UsbFsVolume, String, String, String?) -> Unit,
    ): String {
        validate(spec, if (volume is FatVolume) volume.kind else FatKind.UNKNOWN)
        val isoPath = canonicalPath(spec.isoPath, "image")
        val datPath = canonicalPath(spec.datPath, "persistence")
        if (isCancelled()) throw CancellationException("persistence creation cancelled")
        val sizeBytes = Math.multiplyExact(spec.sizeMiB, MIB)
        // Validate the merge/autosel against the current config before any destructive work.
        val existing = readConfig(volume)
        val json =
            WindowsSetup.applyPersistence(
                existingJson = existing?.toString(Charsets.UTF_8) ?: "",
                isoPath = isoPath,
                backendPath = datPath,
                autosel = spec.autosel,
            )
        val existedBefore = volume.statOrNull(datPath) != null
        var createdByUs = false
        try {
            ensurePathDirectory(volume, datPath.substringBeforeLast('/', "/"))
            allocate(
                volume,
                datPath,
                sizeBytes,
                0xFF.toByte(),
                isCancelled,
                onProgress,
            ) {
                // Ownership is proven only after the exclusive create succeeds.
                createdByUs = !existedBefore
            }
            if (isCancelled()) throw CancellationException("persistence creation cancelled")
            format(
                volume,
                datPath,
                spec.label,
                if (spec.createPersistenceConf) "/ union\n" else null,
            )
            if (isCancelled()) throw CancellationException("persistence creation cancelled")

            // Past this point the config may be replaced; a failure leaves the .dat in
            // place rather than deleting a file the new config could reference.
            createdByUs = false
            ensurePathDirectory(volume, CONFIG_DIR)
            existing?.let { VentoySetup.backupBeforeReplace(volume, CONFIG_PATH, it) }
            VentoySetup.replaceFile(volume, CONFIG_PATH, json.toByteArray(Charsets.UTF_8))
            volume.sync()
            return json
        } catch (failure: Throwable) {
            if (createdByUs) {
                runCatching { volume.delete(datPath) }
                runCatching { volume.sync() }
            }
            throw failure
        }
    }

    private fun readConfig(volume: UsbFsVolume): ByteArray? {
        val entry = volume.statOrNull(CONFIG_PATH) ?: return null
        if (entry.isDirectory) {
            throw IOException("$CONFIG_PATH is a directory; refusing to overwrite it")
        }
        if (entry.size > MAX_CONFIG_BYTES) {
            throw IOException("$CONFIG_PATH is ${entry.size} bytes; limit is $MAX_CONFIG_BYTES")
        }
        if (entry.size <= 0L) return ByteArray(0)
        val total = entry.size.toInt()
        val bytes = ByteArray(total)
        var offset = 0
        while (offset < total) {
            val chunk = volume.read(CONFIG_PATH, offset.toLong(), total - offset)
            if (chunk.isEmpty()) {
                throw IOException("short read from $CONFIG_PATH at byte $offset")
            }
            if (chunk.size > total - offset) {
                throw IOException("$CONFIG_PATH returned more bytes than requested")
            }
            System.arraycopy(chunk, 0, bytes, offset, chunk.size)
            offset += chunk.size
        }
        return bytes
    }

    private fun ensurePathDirectory(volume: UsbFsVolume, path: String) {
        if (path == "/" || path.isEmpty()) return
        var current = ""
        for (segment in path.trim('/').split('/')) {
            if (segment.isEmpty()) continue
            current = "$current/$segment"
            val entry = volume.statOrNull(current)
            if (entry == null) {
                volume.mkdir(current)
            } else if (!entry.isDirectory) {
                throw IOException("$current is not a directory")
            }
        }
    }
}
