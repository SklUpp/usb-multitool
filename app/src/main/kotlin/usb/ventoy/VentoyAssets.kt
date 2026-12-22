package usb.ventoy

import java.security.MessageDigest

/**
 * Pinned official release assets and checksum contracts for Ventoy v1.1.19.
 */
data class VentoyAssets(
    val release: String = PINNED_RELEASE,
    val commit: String = PINNED_COMMIT,
    val bootImg: ByteArray,
    val coreImg: ByteArray,
    val efiPartImg: ByteArray,
    val supports4Kn: Boolean = false,
    val bootImgSha256: String = OFFICIAL_BOOT_IMG_SHA256,
    val coreImgSha256: String = OFFICIAL_CORE_IMG_SHA256,
    val diskImgSha256: String = OFFICIAL_DISK_IMG_SHA256,
) {
    init {
        require(bootImg.size >= 446) { "boot.img must be at least 446 bytes" }
        require(coreImg.isNotEmpty()) { "core.img must not be empty" }
        require(efiPartImg.isNotEmpty()) { "efi_part.img must not be empty" }
    }

    fun validateChecksums(strict: Boolean = true) {
        if (!strict) return
        val digest = MessageDigest.getInstance("SHA-256")

        val actualBootSha = digest.digest(bootImg).toHex()
        check(actualBootSha.equals(bootImgSha256, ignoreCase = true)) {
            "boot.img SHA-256 mismatch: got $actualBootSha, expected $bootImgSha256"
        }

        digest.reset()
        val actualCoreSha = digest.digest(coreImg).toHex()
        check(actualCoreSha.equals(coreImgSha256, ignoreCase = true)) {
            "core.img SHA-256 mismatch: got $actualCoreSha, expected $coreImgSha256"
        }

        digest.reset()
        val actualDiskSha = digest.digest(efiPartImg).toHex()
        check(actualDiskSha.equals(diskImgSha256, ignoreCase = true)) {
            "efiPartImg SHA-256 mismatch: got $actualDiskSha, expected $diskImgSha256"
        }
    }

    fun decompressCoreImg(): ByteArray = decompressXz(coreImg)

    fun decompressEfiPartImg(): ByteArray = decompressXz(efiPartImg)

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is VentoyAssets) return false
        return release == other.release &&
            commit == other.commit &&
            bootImg.contentEquals(other.bootImg) &&
            coreImg.contentEquals(other.coreImg) &&
            efiPartImg.contentEquals(other.efiPartImg) &&
            supports4Kn == other.supports4Kn
    }

    override fun hashCode(): Int {
        var result = release.hashCode()
        result = 31 * result + commit.hashCode()
        result = 31 * result + bootImg.contentHashCode()
        result = 31 * result + coreImg.contentHashCode()
        result = 31 * result + efiPartImg.contentHashCode()
        result = 31 * result + supports4Kn.hashCode()
        return result
    }

    companion object {
        const val PINNED_RELEASE = "1.1.19"
        const val PINNED_COMMIT = "ddea24e438671d4ce84e2223ae050ad9f5e0766c"
        const val RELEASE_1_1_05 = "1.1.05"
        const val RELEASE_1_1_18 = "1.1.18"
        const val RELEASE_1_1_19 = "1.1.19"

        /**
         * Official `ventoy-1.1.05-linux.tar.gz` member digests (boot/boot.img,
         * boot/core.img.xz, ventoy/ventoy.disk.img.xz), measured from the release asset.
         */
        val RELEASE_1_1_05_HASHES: Map<String, String> = mapOf(
            "boot.img" to "c2d400a821134e051764eacace530636e1e76596ca04308dbd122e4708c4455a",
            "core.img.xz" to "0eeb0e0af219722714faf2011f62f89f1829edc4b8e005e2d15707a89df11f96",
            "ventoy.disk.img.xz" to "00c75919bd4686ba3315d25403f1d1f38cd170438ca8c4a78ec1ade93260edd8",
        )

        val RELEASE_1_1_18_HASHES: Map<String, String> = mapOf(
            "boot.img" to "85b4b080765738ca96620c32d8182edddbaf6a36149162946d12aa1f9802bc44",
            "core.img.xz" to "97d70bf738a6e8d72fae6eb1a8993ceb4ac8bcd9aef3723431",
            "ventoy.disk.img.xz" to "19174f133c4df8acda4423b1bc40ae69961773ef54e286ffd8c42fefaf6f174f",
        )

        val RELEASE_1_1_19_HASHES: Map<String, String> = mapOf(
            "boot.img" to OFFICIAL_BOOT_IMG_SHA256,
            "core.img.xz" to OFFICIAL_CORE_IMG_SHA256,
            "ventoy.disk.img.xz" to OFFICIAL_DISK_IMG_SHA256,
        )


        const val OFFICIAL_BOOT_IMG_SHA256 =
            "b57001cea0d773ecafbb81c6f96d1ff81b5c93da3eb10f1b28f52195a382da2d"
        const val OFFICIAL_CORE_IMG_SHA256 =
            "3c60a84b69b42b9bf2e66a41787eae9e60054a9f444e7a564dd5a4e7476c32af"
        const val OFFICIAL_DISK_IMG_SHA256 =
            "f05478fa2419bfd6dff63d734a631d0478e336fd037cea085f46b6ffb3d6c783"

        /**
         * Version actually bundled with this APK: assets/ventoy/version when shipped,
         * otherwise the pinned release that names the same bundled bytes. No download and
         * no external-storage lookup can change this value.
         */
        fun bundledRelease(
            assetManager: android.content.res.AssetManager,
            basePath: String = "ventoy",
        ): String =
            runCatching {
                assetManager.open("$basePath/version").bufferedReader().use { reader ->
                    reader.readLine()?.trim()
                }
            }.getOrNull()?.takeIf { it.isNotEmpty() } ?: PINNED_RELEASE

        fun loadFromAssets(
            assetManager: android.content.res.AssetManager,
            basePath: String = "ventoy",
            strict: Boolean = true,
        ): VentoyAssets {
            val boot = assetManager.open("$basePath/boot.img").use { it.readBytes() }
            val core = assetManager.open("$basePath/core.img.xz").use { it.readBytes() }
            val disk = assetManager.open("$basePath/ventoy.disk.img.xz").use { it.readBytes() }

            var rel = PINNED_RELEASE
            var com = PINNED_COMMIT
            runCatching {
                assetManager.open("$basePath/version").bufferedReader().use {
                    val line = it.readLine()?.trim()
                    if (!line.isNullOrEmpty()) rel = line
                }
            }

            var bootSha: String? = null
            var coreSha: String? = null
            var diskSha: String? = null

            runCatching {
                assetManager.open("$basePath/sha256.txt").bufferedReader().use { reader ->
                    reader.lineSequence().forEach { rawLine ->
                        val line = rawLine.trim()
                        if (line.isNotEmpty() && !line.startsWith("#")) {
                            val parts = line.split(Regex("\\s+"))
                            if (parts.size >= 2) {
                                val hash = parts[0].trim()
                                val name = parts[1].trim().removePrefix("*")
                                when {
                                    name.endsWith("boot.img") -> bootSha = hash
                                    name.endsWith("core.img.xz") || name.endsWith("core.img") -> coreSha = hash
                                    name.endsWith("ventoy.disk.img.xz") || name.endsWith("ventoy.disk.img") || name.endsWith("efi_part.img") -> diskSha = hash
                                }
                            }
                        }
                    }
                }
            }

            val defaultBootSha = if (rel == RELEASE_1_1_05) RELEASE_1_1_05_HASHES.getValue("boot.img") else OFFICIAL_BOOT_IMG_SHA256
            val defaultCoreSha = if (rel == RELEASE_1_1_05) RELEASE_1_1_05_HASHES.getValue("core.img.xz") else OFFICIAL_CORE_IMG_SHA256
            val defaultDiskSha = if (rel == RELEASE_1_1_05) RELEASE_1_1_05_HASHES.getValue("ventoy.disk.img.xz") else OFFICIAL_DISK_IMG_SHA256

            val finalBootSha = bootSha ?: defaultBootSha
            val finalCoreSha = coreSha ?: defaultCoreSha
            val finalDiskSha = diskSha ?: defaultDiskSha

            val assets = VentoyAssets(
                release = rel,
                commit = com,
                bootImg = boot,
                coreImg = core,
                efiPartImg = disk,
                bootImgSha256 = finalBootSha,
                coreImgSha256 = finalCoreSha,
                diskImgSha256 = finalDiskSha,
            )
            assets.validateChecksums(strict = strict)
            return assets
        }

        fun fromAssetManager(
            assetManager: android.content.res.AssetManager,
            basePath: String = "ventoy",
            strict: Boolean = true,
        ): VentoyAssets = loadFromAssets(assetManager, basePath, strict)

        fun loadFromDirectory(
            dir: java.io.File,
            strict: Boolean = true,
        ): VentoyAssets {
            val boot = readAssetFile(java.io.File(dir, "boot.img"), "boot.img")
            val core = readAssetFile(java.io.File(dir, "core.img.xz"), "core.img.xz")
            val disk = readAssetFile(java.io.File(dir, "ventoy.disk.img.xz"), "ventoy.disk.img.xz")

            var rel = PINNED_RELEASE
            val verFile = java.io.File(dir, "version")
            if (verFile.exists()) {
                val line = verFile.readText().trim()
                if (line.isNotEmpty()) rel = line
            }

            var bootSha: String? = null
            var coreSha: String? = null
            var diskSha: String? = null
            val shaFile = java.io.File(dir, "sha256.txt")
            if (shaFile.exists()) {
                shaFile.readLines().forEach { rawLine ->
                    val line = rawLine.trim()
                    if (line.isNotEmpty() && !line.startsWith("#")) {
                        val parts = line.split(Regex("\\s+"))
                        if (parts.size >= 2) {
                            val hash = parts[0].trim()
                            val name = parts[1].trim().removePrefix("*")
                            when {
                                name.endsWith("boot.img") -> bootSha = hash
                                name.endsWith("core.img.xz") || name.endsWith("core.img") -> coreSha = hash
                                name.endsWith("ventoy.disk.img.xz") || name.endsWith("ventoy.disk.img") || name.endsWith("efi_part.img") -> diskSha = hash
                            }
                        }
                    }
                }
            }

            val defaultBootSha = if (rel == RELEASE_1_1_05) RELEASE_1_1_05_HASHES.getValue("boot.img") else OFFICIAL_BOOT_IMG_SHA256
            val defaultCoreSha = if (rel == RELEASE_1_1_05) RELEASE_1_1_05_HASHES.getValue("core.img.xz") else OFFICIAL_CORE_IMG_SHA256
            val defaultDiskSha = if (rel == RELEASE_1_1_05) RELEASE_1_1_05_HASHES.getValue("ventoy.disk.img.xz") else OFFICIAL_DISK_IMG_SHA256

            val finalBootSha = bootSha ?: defaultBootSha
            val finalCoreSha = coreSha ?: defaultCoreSha
            val finalDiskSha = diskSha ?: defaultDiskSha

            val assets = VentoyAssets(
                release = rel,
                commit = PINNED_COMMIT,
                bootImg = boot,
                coreImg = core,
                efiPartImg = disk,
                bootImgSha256 = finalBootSha,
                coreImgSha256 = finalCoreSha,
                diskImgSha256 = finalDiskSha,
            )
            assets.validateChecksums(strict = strict)
            return assets
        }

        /** Read one release member, refusing an oversized file before allocating its bytes. */
        private fun readAssetFile(file: java.io.File, label: String): ByteArray {
            require(file.isFile) { "$label is missing from ${file.parentFile}" }
            require(file.length() <= MAX_COMPRESSED_ASSET_BYTES) {
                "$label is ${file.length()} bytes; limit is $MAX_COMPRESSED_ASSET_BYTES"
            }
            return file.readBytes()
        }

        fun isXz(data: ByteArray): Boolean {
            if (data.size < 6) return false
            return data[0] == 0xFD.toByte() &&
                data[1] == '7'.code.toByte() &&
                data[2] == 'z'.code.toByte() &&
                data[3] == 'X'.code.toByte() &&
                data[4] == 'Z'.code.toByte() &&
                data[5] == 0x00.toByte()
        }

        /**
         * Decompresses one pinned XZ asset. The output is capped at [maxBytes] so a
         * malformed or substituted stream cannot allocate unbounded memory before the
         * result would reach the USB medium.
         */
        fun decompressXz(data: ByteArray, maxBytes: Long = MAX_DECOMPRESSED_ASSET_BYTES): ByteArray {
            require(isXz(data)) { "Ventoy payload must be an XZ stream" }
            require(maxBytes >= 0) { "maxBytes must be non-negative, was $maxBytes" }
            try {
                val bais = java.io.ByteArrayInputStream(data)
                val xzIn = org.apache.commons.compress.compressors.xz.XZCompressorInputStream(
                    bais,
                    false,
                    XZ_MEMORY_LIMIT_KB,
                )
                val baos = java.io.ByteArrayOutputStream()
                val buf = ByteArray(65536)
                var total = 0L
                var n: Int
                while (xzIn.read(buf).also { n = it } != -1) {
                    total += n
                    if (total > maxBytes) {
                        throw IllegalStateException(
                            "decompressed XZ asset exceeds the $maxBytes byte limit",
                        )
                    }
                    baos.write(buf, 0, n)
                }
                xzIn.close()
                return baos.toByteArray()
            } catch (e: Throwable) {
                throw IllegalStateException("Failed to decompress XZ asset: ${e.message}", e)
            }
        }

        /** Upper bound for one decompressed Ventoy asset (64 MiB). */
        const val MAX_DECOMPRESSED_ASSET_BYTES: Long = 64L * 1024 * 1024

        /** Upper bound for one on-disk release member; also the decoder memory ceiling. */
        const val MAX_COMPRESSED_ASSET_BYTES: Long = 64L * 1024 * 1024
        private const val XZ_MEMORY_LIMIT_KB = 64 * 1024

        private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
    }
}
