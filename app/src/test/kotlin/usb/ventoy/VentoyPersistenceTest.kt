package usb.ventoy

import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import usb.fs.FatKind
import usb.testutil.InMemoryUsbVolume

class VentoyPersistenceTest {
    private val spec =
        VentoyPersistenceSpec(
            isoPath = "/ISO/ubuntu.iso",
            datPath = "/persistence/ubuntu.dat",
            sizeMiB = 1,
            preset = PersistencePreset.UBUNTU_WRITABLE,
        )

    @Test
    fun presetsCarryVentoyLabelsAndFlags() {
        assertEquals("writable", PersistencePreset.UBUNTU_WRITABLE.defaultLabel)
        assertEquals("casper-rw", PersistencePreset.UBUNTU_CASPER.defaultLabel)
        assertEquals("persistence", PersistencePreset.DEBIAN_KALI.defaultLabel)
        assertTrue(PersistencePreset.DEBIAN_KALI.needsPersistenceConf)
        assertFalse(PersistencePreset.UBUNTU_WRITABLE.needsPersistenceConf)
        assertEquals("MX-Persist", PersistencePreset.MX_LINUX.defaultLabel)
        assertEquals("persistence", PersistencePreset.CUSTOM.defaultLabel)
    }

    @Test
    fun specDefaultsFollowPreset() {
        val debian =
            VentoyPersistenceSpec(
                isoPath = "/ISO/kali.iso",
                datPath = "/p/kali.dat",
                sizeMiB = 8,
                preset = PersistencePreset.DEBIAN_KALI,
            )
        assertEquals("persistence", debian.label)
        assertTrue(debian.createPersistenceConf)
        assertEquals(1, debian.autosel)
    }

    @Test
    fun classicFatRejectsFourGiBAndKeepsSmallerSizes() {
        // Every classic FAT kind carries the 4 GiB single-file ceiling.
        for (kind in listOf(FatKind.FAT12, FatKind.FAT16, FatKind.FAT32, FatKind.UNKNOWN)) {
            VentoyPersistence.validate(spec.copy(sizeMiB = 4095), kind)
            val failure =
                assertThrows(IllegalArgumentException::class.java) {
                    VentoyPersistence.validate(spec.copy(sizeMiB = 4096), kind)
                }
            assertTrue(
                "message must name the 4096 MiB ceiling and exFAT escape: ${failure.message}",
                failure.message?.contains("4096 MiB") == true &&
                    failure.message?.contains("EXFAT") == true,
            )
        }
        // Only exFAT may hold a persistence file of 4096 MiB or more.
        VentoyPersistence.validate(spec.copy(sizeMiB = 4096), FatKind.EXFAT)
        VentoyPersistence.validate(spec.copy(sizeMiB = 8192), FatKind.EXFAT)
    }

    @Test
    fun absolutePathsAreRequired() {
        assertThrows(IllegalArgumentException::class.java) {
            VentoyPersistence.validate(spec.copy(isoPath = "ISO/ubuntu.iso"), FatKind.FAT32)
        }
        assertThrows(IllegalArgumentException::class.java) {
            VentoyPersistence.validate(spec.copy(datPath = "persistence/ubuntu.dat"), FatKind.FAT32)
        }
        assertThrows(IllegalArgumentException::class.java) {
            VentoyPersistence.validate(spec.copy(datPath = "/p/../ubuntu.dat"), FatKind.FAT32)
        }
    }

    @Test
    fun labelMustFitFifteenByteLabelFieldAndHaveNoControls() {
        VentoyPersistence.validate(spec.copy(label = "abcdefghijklmno"), FatKind.FAT32) // 15 bytes
        VentoyPersistence.validate(spec.copy(label = "aééééééé"), FatKind.FAT32) // 1 + 14 = 15 UTF-8 bytes
        assertThrows(IllegalArgumentException::class.java) {
            VentoyPersistence.validate(spec.copy(label = "abcdefghijklmnop"), FatKind.FAT32)
        }
        assertThrows(IllegalArgumentException::class.java) {
            VentoyPersistence.validate(spec.copy(label = "éééééééé"), FatKind.FAT32) // 16 UTF-8 bytes
        }
        assertThrows(IllegalArgumentException::class.java) {
            VentoyPersistence.validate(spec.copy(label = ""), FatKind.FAT32)
        }
        assertThrows(IllegalArgumentException::class.java) {
            VentoyPersistence.validate(spec.copy(label = "bad\nlabel"), FatKind.FAT32)
        }
        assertThrows(IllegalArgumentException::class.java) {
            VentoyPersistence.validate(spec.copy(label = "bad\u007Flabel"), FatKind.FAT32)
        }
    }

    @Test
    fun sizeMustBePositiveAndAutoselNonNegative() {
        assertThrows(IllegalArgumentException::class.java) {
            VentoyPersistence.validate(spec.copy(sizeMiB = 0), FatKind.FAT32)
        }
        VentoyPersistence.validate(spec.copy(autosel = 0), FatKind.FAT32)
        assertThrows(IllegalArgumentException::class.java) {
            VentoyPersistence.validate(spec.copy(autosel = -1), FatKind.FAT32)
        }
        assertThrows(IllegalArgumentException::class.java) {
            VentoyPersistence.validate(spec.copy(sizeMiB = Long.MAX_VALUE), FatKind.FAT16)
        }
    }

    @Test
    fun backslashesAndDotSegmentsAreCanonicalizedOrRejected() {
        assertEquals("/ISO/ubuntu.iso", VentoyPersistence.canonicalPath("\\ISO\\ubuntu.iso", "image"))
        assertEquals("/p/ubuntu.dat", VentoyPersistence.canonicalPath("  /p//ubuntu.dat  ", "persistence"))
        assertThrows(IllegalArgumentException::class.java) {
            VentoyPersistence.canonicalPath("/p/..\\ubuntu.dat", "persistence")
        }
        assertThrows(IllegalArgumentException::class.java) {
            VentoyPersistence.validate(
                spec.copy(datPath = "/p\\..\\ubuntu.dat"),
                FatKind.FAT32,
            )
        }
    }

    @Test
    fun canonicalPathsReachAllocationFormatAndJson() {
        val volume = InMemoryUsbVolume()
        var allocated = ""
        var formatted = ""
        val json =
            VentoyPersistence.createAndBindWith(
                volume = volume,
                spec = spec.copy(
                    isoPath = "\\ISO\\ubuntu.iso",
                    datPath = "\\persistence\\ubuntu.dat",
                ),
                allocate = { _, path, _, _, _, _, _ -> allocated = path },
                format = { _, path, _, _ -> formatted = path },
            )
        assertEquals("/persistence/ubuntu.dat", allocated)
        assertEquals("/persistence/ubuntu.dat", formatted)
        assertTrue(json.contains("\"/ISO/ubuntu.iso\""))
        assertTrue(json.contains("\"/persistence/ubuntu.dat\""))
    }

    @Test
    fun formatFailureDeletesOnlyTheNewlyCreatedDat() {
        val volume = InMemoryUsbVolume()
        assertThrows(IllegalStateException::class.java) {
            VentoyPersistence.createAndBindWith(
                volume = volume,
                spec = spec,
                allocate = { target, path, size, fill, _, _, onCreated ->
                    target.write(
                        path = path,
                        data = ByteArray(size.toInt()) { fill },
                        create = true,
                        plannedTotalSize = size,
                        exclusiveCreate = true,
                    )
                    onCreated()
                },
                format = { _, _, _, _ -> throw IllegalStateException("format failed") },
            )
        }
        assertNull(volume.fileBytes(spec.datPath))
    }

    @Test
    fun preExistingDatSurvivesFormatFailure() {
        val volume = InMemoryUsbVolume(mapOf(spec.datPath to byteArrayOf(1, 2, 3)))
        assertThrows(IllegalStateException::class.java) {
            VentoyPersistence.createAndBindWith(
                volume = volume,
                spec = spec,
                allocate = { _, _, _, _, _, _, _ -> },
                format = { _, _, _, _ -> throw IllegalStateException("format failed") },
            )
        }
        assertArrayEquals(byteArrayOf(1, 2, 3), volume.fileBytes(spec.datPath))
    }

    @Test
    fun concurrentCreatorDatIsNotDeletedWhenAllocationLosesTheRace() {
        val volume = InMemoryUsbVolume()
        val other = byteArrayOf(7, 8, 9)
        assertThrows(java.io.IOException::class.java) {
            VentoyPersistence.createAndBindWith(
                volume = volume,
                spec = spec,
                allocate = { target, path, _, _, _, _, _ ->
                    // Another actor wins the exclusive create between stat and allocate.
                    target.write(
                        path = path,
                        data = other,
                        create = true,
                        plannedTotalSize = other.size.toLong(),
                        exclusiveCreate = true,
                    )
                    throw java.io.IOException("exclusive create was lost")
                },
                format = { _, _, _, _ -> throw AssertionError("must not format") },
            )
        }
        assertArrayEquals(other, volume.fileBytes(spec.datPath))
    }

    @Test
    fun cancellationAfterAllocationDeletesNewlyCreatedDat() {
        val volume = InMemoryUsbVolume()
        var allocated = 0
        var cancelled = false
        assertThrows(CancellationException::class.java) {
            VentoyPersistence.createAndBindWith(
                volume = volume,
                spec = spec,
                isCancelled = { cancelled },
                allocate = { target, path, size, fill, _, _, onCreated ->
                    allocated++
                    target.write(
                        path = path,
                        data = ByteArray(size.toInt()) { fill },
                        create = true,
                        plannedTotalSize = size,
                        exclusiveCreate = true,
                    )
                    onCreated()
                    cancelled = true
                },
                format = { _, _, _, _ -> throw AssertionError("must not format") },
            )
        }
        assertEquals(1, allocated)
        assertNull(volume.fileBytes(spec.datPath))
    }

    @Test
    fun createAndBindWritesFilledDatFormatsThenBindsAndBacksUpConfig() {
        val previous =
            """{"control":[{"VTOY_DEFAULT_SEARCH_ROOT":"/ISO"}],"keep":"yes"}"""
        val volume = InMemoryUsbVolume(mapOf(VentoyPersistence.CONFIG_PATH to previous.toByteArray()))
        var formatted = ""
        var lastProgress = 0L to 0L
        val json =
            VentoyPersistence.createAndBindWith(
                volume = volume,
                spec = spec,
                onProgress = { done, total -> lastProgress = done to total },
                allocate = { target, path, size, fill, cancelled, progress, onCreated ->
                    assertFalse(cancelled())
                    progress(0L, size)
                    target.write(
                        path = path,
                        data = ByteArray(size.toInt()) { fill },
                        create = true,
                        plannedTotalSize = size,
                        exclusiveCreate = true,
                    )
                    onCreated()
                    progress(size, size)
                    target.sync()
                },
                format = { target, path, label, conf ->
                    formatted = "$path|$label|$conf"
                    target.write("/formatted.marker", formatted.toByteArray(), create = true)
                },
            )
        val dat = volume.fileBytes(spec.datPath)!!
        assertEquals(1024 * 1024, dat.size)
        assertTrue(dat.all { it == 0xFF.toByte() })
        assertEquals("/persistence/ubuntu.dat|writable|null", formatted)
        assertEquals(1024L * 1024L, lastProgress.first)
        assertEquals(1024L * 1024L, lastProgress.second)
        assertTrue(json.contains("/persistence/ubuntu.dat"))
        assertTrue(volume.fileBytes(VentoyPersistence.CONFIG_PATH)!!.contentEquals(json.toByteArray()))
        assertArrayEquals(previous.toByteArray(), volume.fileBytes(VentoySetup.CONFIG_BACKUP_PATH))
        val marker = volume.fileBytes("/formatted.marker")!!.toString(Charsets.UTF_8)
        assertEquals(formatted, marker)
        assertTrue(
            volume.paths().none {
                it.contains(".xt-") || it.contains(".xb-") || it.contains(".xk-")
            },
        )
        assertNull(volume.fileBytes("/ventoy/ventoy.json.bak-1"))
        assertTrue(volume.syncCount > 0)
    }

    @Test
    fun cancelledCreationDoesNotAllocateOrWriteConfig() {
        val volume = InMemoryUsbVolume(mapOf(VentoyPersistence.CONFIG_PATH to "{}".toByteArray()))
        assertThrows(CancellationException::class.java) {
            VentoyPersistence.createAndBindWith(
                volume = volume,
                spec = spec,
                isCancelled = { true },
                allocate = { _, _, _, _, _, _, _ -> throw AssertionError("must not allocate") },
                format = { _, _, _, _ -> throw AssertionError("must not format") },
            )
        }
        assertEquals("{}", volume.fileBytes(VentoyPersistence.CONFIG_PATH)!!.toString(Charsets.UTF_8))
        assertNull(volume.fileBytes(spec.datPath))
    }

    @Test
    fun createAndBindRefusesWrongFatKindBeforeAllocation() {
        assertThrows(IllegalArgumentException::class.java) {
            VentoyPersistence.validate(spec.copy(sizeMiB = 4096), FatKind.FAT32)
        }
    }
}
