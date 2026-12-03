package usb.ventoy

import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import usb.operation.DiskOperation
import usb.fs.UsbFsVolume
import usb.testutil.InMemoryUsbVolume

class VentoyImageLibraryTest {
    @Test
    fun newFileIsWrittenAndNoTempOrBackupRemains() {
        val volume = InMemoryUsbVolume()
        val operation = DiskOperation("import")
        val outcome = VentoyIsoLibrary.import(
            volume = volume,
            input = ByteArrayInputStream(byteArrayOf(1, 2, 3, 4)),
            rawName = "win.img",
            operation = operation,
            overwrite = false,
        )
        assertEquals("/ISO/win.img", outcome.targetPath)
        assertEquals(4L, outcome.bytes)
        assertFalse(outcome.replaced)
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), volume.fileBytes("/ISO/win.img"))
        assertTrue(volume.paths().none { it.contains(".xi-") || it.contains(".xb-") || it.contains(".import-") })
        assertTrue(operation.mutationAttempted)
        assertTrue(operation.commitReached)
    }

    @Test
    fun existingFileIsNotTouchedWithoutOverwrite() {
        val volume = InMemoryUsbVolume(mapOf("/ISO/win.img" to byteArrayOf(9, 9)))
        val operation = DiskOperation("import")
        assertThrows(ImageAlreadyExistsException::class.java) {
            VentoyIsoLibrary.import(
                volume,
                ByteArrayInputStream(byteArrayOf(1)),
                "win.img",
                operation,
                overwrite = false,
            )
        }
        assertArrayEquals(byteArrayOf(9, 9), volume.fileBytes("/ISO/win.img"))
        assertFalse(operation.mutationAttempted)
        assertTrue(volume.paths().none { it.contains(".xi-") || it.contains(".xb-") || it.contains(".import-") })
    }

    @Test
    fun overwriteReplacesOnlyAfterTheNewFileIsComplete() {
        val volume = InMemoryUsbVolume(mapOf("/ISO/win.img" to byteArrayOf(9, 9)))
        val outcome = VentoyIsoLibrary.import(
            volume,
            ByteArrayInputStream(byteArrayOf(1, 2, 3)),
            "win.img",
            DiskOperation("import"),
            overwrite = true,
        )
        assertTrue(outcome.replaced)
        assertArrayEquals(byteArrayOf(1, 2, 3), volume.fileBytes("/ISO/win.img"))
        assertTrue(volume.paths().none { it.contains(".xi-") || it.contains(".xb-") || it.contains(".import-") })
    }

    @Test
    fun importDirectoryNormalizesAndRejectsTraversal() {
        assertEquals("/Images", VentoyIsoLibrary.normalizeDirectory("Images"))
        assertEquals("/A/B", VentoyIsoLibrary.normalizeDirectory("/A//B/"))
        assertThrows(IllegalArgumentException::class.java) {
            VentoyIsoLibrary.normalizeDirectory("../etc")
        }
    }

    @Test
    fun chosenImportDirectoryIsUsed() {
        val volume = InMemoryUsbVolume()
        volume.mkdir("/Images")
        val operation = DiskOperation("import")
        val outcome =
            VentoyIsoLibrary.import(
                volume = volume,
                input = ByteArrayInputStream(byteArrayOf(7)),
                rawName = "win.img",
                operation = operation,
                overwrite = false,
                importDirectory = "/Images",
            )
        assertEquals("/Images/win.img", outcome.targetPath)
        assertArrayEquals(byteArrayOf(7), volume.fileBytes("/Images/win.img"))
    }

    @Test
    fun rootImportUsesSingleSlash() {
        val volume = InMemoryUsbVolume()
        val outcome =
            VentoyIsoLibrary.import(
                volume = volume,
                input = ByteArrayInputStream(byteArrayOf(3)),
                rawName = "win.img",
                operation = DiskOperation("import"),
                overwrite = false,
                importDirectory = "/",
            )
        assertEquals("/win.img", outcome.targetPath)
        assertArrayEquals(byteArrayOf(3), volume.fileBytes("/win.img"))
    }

    @Test
    fun importCannotOverwriteVentoyConfig() {
        val volume = InMemoryUsbVolume(mapOf("/ventoy/ventoy.json" to byteArrayOf(1)))
        assertThrows(IllegalArgumentException::class.java) {
            VentoyIsoLibrary.import(
                volume = volume,
                input = ByteArrayInputStream(byteArrayOf(2)),
                rawName = "ventoy.json",
                operation = DiskOperation("import"),
                overwrite = true,
                importDirectory = "/ventoy",
            )
        }
        assertArrayEquals(byteArrayOf(1), volume.fileBytes("/ventoy/ventoy.json"))
    }

    @Test
    fun cancelledImportPreservesPreviousFileAndRemovesTemp() {
        val volume = InMemoryUsbVolume(mapOf("/ISO/win.img" to byteArrayOf(9, 9)))
        var active = true
        val stream =
            object : InputStream() {
                private var sent = false
                override fun read(): Int = throw AssertionError("single-byte read not expected")
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    if (sent) return -1
                    sent = true
                    b[off] = 5
                    active = false // cancel after this chunk
                    return 1
                }
            }
        val operation = DiskOperation("import", active = { active })
        assertThrows(CancellationException::class.java) {
            VentoyIsoLibrary.import(volume, stream, "win.img", operation, overwrite = true)
        }
        assertArrayEquals(byteArrayOf(9, 9), volume.fileBytes("/ISO/win.img"))
        assertTrue(volume.paths().none { it.contains(".xi-") || it.contains(".xb-") || it.contains(".import-") })
    }

    @Test
    fun streamFailureBeforeRenamePreservesPreviousFile() {
        val volume = InMemoryUsbVolume(mapOf("/ISO/win.img" to byteArrayOf(9, 9)))
        val failing =
            object : InputStream() {
                private var reads = 0
                override fun read(): Int = throw IOException("boom")
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    if (reads++ == 0) {
                        b[off] = 1
                        return 1
                    }
                    throw IOException("boom")
                }
            }
        assertThrows(IOException::class.java) {
            VentoyIsoLibrary.import(
                volume,
                failing,
                "win.img",
                DiskOperation("import"),
                overwrite = true,
            )
        }
        assertArrayEquals(byteArrayOf(9, 9), volume.fileBytes("/ISO/win.img"))
        assertTrue(volume.paths().none { it.contains(".xi-") || it.contains(".xb-") || it.contains(".import-") })
    }

    @Test
    fun syncFailureAfterTargetRenameRestoresBackupBeforeDeletingTarget() {
        val delegate = InMemoryUsbVolume(mapOf("/ISO/win.img" to byteArrayOf(9, 9)))
        val volume = FailSyncVolume(delegate, failAt = 2)

        assertThrows(IOException::class.java) {
            VentoyIsoLibrary.import(
                volume,
                ByteArrayInputStream(byteArrayOf(1, 2, 3)),
                "win.img",
                DiskOperation("import"),
                overwrite = true,
            )
        }

        assertArrayEquals(byteArrayOf(9, 9), delegate.fileBytes("/ISO/win.img"))
        assertTrue(delegate.paths().none { it.contains(".xi-") || it.contains(".xb-") })
    }

    @Test
    fun providerSizeMismatchAbortsWithoutReplacing() {
        val volume = InMemoryUsbVolume(mapOf("/ISO/win.img" to byteArrayOf(9, 9)))
        assertThrows(ImageSizeMismatchException::class.java) {
            VentoyIsoLibrary.import(
                volume,
                ByteArrayInputStream(byteArrayOf(1, 2, 3)),
                "win.img",
                DiskOperation("import"),
                overwrite = true,
                expectedSize = 10,
            )
        }
        assertArrayEquals(byteArrayOf(9, 9), volume.fileBytes("/ISO/win.img"))
    }

    @Test
    fun capacityCeilingRejectsBeforeWriting() {
        val volume = InMemoryUsbVolume(mapOf("/ISO/win.img" to byteArrayOf(9, 9)))
        val operation = DiskOperation("import")
        assertThrows(ImageTooLargeException::class.java) {
            VentoyIsoLibrary.import(
                volume,
                ByteArrayInputStream(byteArrayOf(1, 2, 3, 4, 5)),
                "win.img",
                operation,
                overwrite = true,
                maxBytes = 3,
            )
        }
        assertArrayEquals(byteArrayOf(9, 9), volume.fileBytes("/ISO/win.img"))
        assertFalse("rejected before the first write", operation.mutationAttempted)
    }

    @Test
    fun emptyFileIsRefused() {
        val volume = InMemoryUsbVolume()
        assertThrows(ImageEmptyException::class.java) {
            VentoyIsoLibrary.import(
                volume,
                ByteArrayInputStream(ByteArray(0)),
                "empty.xml",
                DiskOperation("import"),
                overwrite = false,
            )
        }
        assertFalse(volume.paths().contains("/ISO/empty.xml"))
    }

    @Test
    fun templateImportUsesExistingVentoyDirectoryAndKeepsBytes() {
        val volume = InMemoryUsbVolume()
        volume.mkdir("/ventoy")
        val xml = "<unattend/>".toByteArray()
        val outcome = VentoyIsoLibrary.import(
            volume = volume,
            input = ByteArrayInputStream(xml),
            rawName = "my.xml",
            operation = DiskOperation("import"),
            overwrite = false,
            importDirectory = "/ventoy",
        )
        assertEquals("/ventoy/my.xml", outcome.targetPath)
        assertArrayEquals(xml, volume.fileBytes("/ventoy/my.xml"))
    }

    @Test
    fun missingImportDirectoryFailsClosedWithoutCreatingIt() {
        val volume = InMemoryUsbVolume()
        val operation = DiskOperation("import")
        assertThrows(ImportDirectoryMissingException::class.java) {
            VentoyIsoLibrary.import(
                volume = volume,
                input = ByteArrayInputStream(byteArrayOf(1, 2, 3)),
                rawName = "win.img",
                operation = operation,
                overwrite = false,
                importDirectory = "/Gone",
            )
        }
        // No folder, no target, and the operation never reached a mutation.
        assertNull(volume.statOrNull("/Gone"))
        assertNull(volume.fileBytes("/Gone/win.img"))
        assertTrue(volume.paths().none { it.contains(".xi-") || it.contains(".import-") })
        assertFalse(operation.mutationAttempted)
        assertFalse(operation.commitReached)
    }

    @Test
    fun namesCannotEscapeTheDestinationDirectory() {
        // Only the basename is used; no segment can reach outside the destination.
        assertEquals("passwd", VentoyIsoLibrary.requireImportName("../etc/passwd"))
        assertEquals("archive.tar.gz", VentoyIsoLibrary.requireImportName("archive.tar.gz"))
        assertThrows(InvalidImageNameException::class.java) {
            VentoyIsoLibrary.requireImportName("..")
        }
        assertThrows(InvalidImageNameException::class.java) {
            VentoyIsoLibrary.requireImportName("")
        }
    }

    @Test
    fun sha256HashesExactFileBytes() {
        val volume = InMemoryUsbVolume(mapOf("/ISO/a.bin" to "abc".toByteArray()))
        val progress = mutableListOf<Pair<Long, Long>>()
        val hash =
            VentoyIsoLibrary.computeSha256(
                volume,
                "/ISO/a.bin",
                onProgress = { done, total -> progress.add(done to total) },
            )
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", hash)
        assertEquals(0L to 3L, progress.first())
        assertEquals(3L to 3L, progress.last())
    }

    @Test
    fun sha256MatchesDigestAcrossChunkBoundaries() {
        val payload = ByteArray(1024 * 1024 + 3) { (it * 31).toByte() }
        val volume = InMemoryUsbVolume(mapOf("/ISO/big.bin" to payload))
        val expected =
            java.security.MessageDigest.getInstance("SHA-256")
                .digest(payload)
                .joinToString("") { "%02x".format(it) }
        var last = 0L to 0L
        val hash =
            VentoyIsoLibrary.computeSha256(
                volume,
                "/ISO/big.bin",
                onProgress = { done, total -> last = done to total },
            )
        assertEquals(expected, hash)
        assertEquals(payload.size.toLong() to payload.size.toLong(), last)
    }

    @Test
    fun sha256CancelsAndRejectsMissingOrDirectoryPaths() {
        val volume = InMemoryUsbVolume(mapOf("/ISO/a.bin" to byteArrayOf(1, 2)))
        assertThrows(CancellationException::class.java) {
            VentoyIsoLibrary.computeSha256(volume, "/ISO/a.bin", isCancelled = { true })
        }
        assertThrows(IOException::class.java) {
            VentoyIsoLibrary.computeSha256(volume, "/ISO/missing.bin")
        }
        assertThrows(IOException::class.java) {
            VentoyIsoLibrary.computeSha256(volume, "/ISO")
        }
    }
}

private class FailSyncVolume(
    private val delegate: InMemoryUsbVolume,
    private val failAt: Int,
) : UsbFsVolume by delegate {
    private var syncs = 0

    override fun sync() {
        syncs++
        if (syncs == failAt) throw IOException("sync failed")
        delegate.sync()
    }
}
