package usb.image

import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import usb.testutil.InMemoryUsbVolume

class RawSourceChooserTest {
    @Test
    fun listsEveryRegularFileWithoutExtensionFilter() {
        val volume =
            InMemoryUsbVolume(
                mapOf(
                    "/disk.img" to byteArrayOf(1),
                    "/photo.jpg" to byteArrayOf(2, 3),
                    "/noext" to byteArrayOf(4, 5, 6),
                    "/nested/archive.bin" to byteArrayOf(7),
                    "/nested/README" to ByteArray(0),
                ),
            )
        val listing = RawSourceChooser.list(volume, "/", maxEntries = 50, maxDepth = 3)
        assertFalse(listing.truncated)
        assertEquals(
            listOf("/disk.img", "/nested/README", "/nested/archive.bin", "/noext", "/photo.jpg"),
            listing.candidates.map { it.path },
        )
        assertEquals(2L, listing.candidates.first { it.name == "photo.jpg" }.sizeBytes)
    }

    @Test
    fun truncatesAtTheConfiguredEntryLimit() {
        val volume = InMemoryUsbVolume((1..10).associate { "/f$it.bin" to byteArrayOf(it.toByte()) })
        val listing = RawSourceChooser.list(volume, "/", maxEntries = 3, maxDepth = 0)
        assertTrue(listing.truncated)
        // /ISO is a directory entry and now counts toward the same bound.
        assertEquals(2, listing.candidates.size)
    }

    @Test
    fun boundedSelectionMatchesFullSortRegardlessOfListOrder() {
        val names = (1..20).map { "f%02d.bin".format(it) }
        val volume = InMemoryUsbVolume(names.associate { "/$it" to byteArrayOf(1) })
        val reversed =
            object : usb.fs.UsbFsVolume by volume {
                override fun list(path: String) = volume.list(path).reversed()
            }
        val forward = RawSourceChooser.list(volume, "/", maxEntries = 6, maxDepth = 0)
        val backward = RawSourceChooser.list(reversed, "/", maxEntries = 6, maxDepth = 0)
        assertEquals(forward.candidates.map { it.path }, backward.candidates.map { it.path })
        assertEquals(
            listOf("/f01.bin", "/f02.bin", "/f03.bin", "/f04.bin", "/f05.bin"),
            forward.candidates.map { it.path },
        )
    }

    @Test
    fun caseOnlyNameTiesAreDeterministic() {
        val volume =
            InMemoryUsbVolume(
                mapOf("/A.img" to byteArrayOf(1), "/a.img" to byteArrayOf(2)),
            )
        val reversed =
            object : usb.fs.UsbFsVolume by volume {
                override fun list(path: String) = volume.list(path).reversed()
            }
        val forward = RawSourceChooser.list(volume, "/", maxEntries = 4, maxDepth = 0)
        val backward = RawSourceChooser.list(reversed, "/", maxEntries = 4, maxDepth = 0)
        assertEquals(listOf("A.img", "a.img"), forward.candidates.map { it.name })
        assertEquals(forward.candidates.map { it.path }, backward.candidates.map { it.path })
    }

    @Test
    fun dotEntriesDoNotConsumeSelectionBudget() {
        val volume = InMemoryUsbVolume((1..5).associate { "/f$it.bin" to byteArrayOf(1) })
        val withDots =
            object : usb.fs.UsbFsVolume by volume {
                override fun list(path: String): List<usb.fs.UsbFsDirEntry> =
                    if (path == "/") {
                        listOf(
                            usb.fs.UsbFsDirEntry(".", isDirectory = true, size = 0L),
                            usb.fs.UsbFsDirEntry("..", isDirectory = true, size = 0L),
                        ) + volume.list(path)
                    } else {
                        volume.list(path)
                    }
            }
        val listing = RawSourceChooser.list(withDots, "/", maxEntries = 2, maxDepth = 0)
        assertEquals(listOf("/f1.bin"), listing.candidates.map { it.path })
    }

    @Test
    fun unreadableSubdirectoryDoesNotHideOtherFiles() {
        val volume =
            InMemoryUsbVolume(
                mapOf(
                    "/good/one" to byteArrayOf(1),
                    "/bad/hidden" to byteArrayOf(2),
                ),
            )
        volume.unreadableDirectories = setOf("/bad")
        val listing = RawSourceChooser.list(volume, "/", maxEntries = 10, maxDepth = 3)
        assertEquals(listOf("/good/one"), listing.candidates.map { it.path })
        assertEquals(1, listing.unreadable.size)
        assertTrue(listing.unreadable.single().startsWith("/bad"))
    }

    @Test
    fun cancellationStopsBeforeTouchingMoreEntries() {
        val volume = InMemoryUsbVolume((1..5).associate { "/f$it" to byteArrayOf(it.toByte()) })
        var active = true
        val failure =
            assertThrows(CancellationException::class.java) {
                RawSourceChooser.list(volume, "/", isActive = { active.also { active = false } })
            }
        assertTrue(failure.message!!.contains("cancelled"))
    }

    @Test
    fun respectsMaxDepthAndReportsTheOmission() {
        val volume =
            InMemoryUsbVolume(
                mapOf(
                    "/a/b/deep.bin" to byteArrayOf(1),
                    "/a/top.bin" to byteArrayOf(2),
                    "/b/ok.bin" to byteArrayOf(3),
                ),
            )
        val listing = RawSourceChooser.list(volume, "/", maxEntries = 10, maxDepth = 1)
        // A depth omission under /a must not suppress the eligible sibling /b.
        assertEquals(listOf("/a/top.bin", "/b/ok.bin"), listing.candidates.map { it.path })
        assertTrue("a depth-limited listing must not look complete", listing.truncated)
    }

    @Test
    fun directoriesCountTowardTheEntryLimit() {
        val volume =
            InMemoryUsbVolume(
                (1..10).associate { "/dir$it/file.bin" to byteArrayOf(it.toByte()) },
            )
        val listing = RawSourceChooser.list(volume, "/", maxEntries = 4, maxDepth = 3)
        assertTrue(listing.truncated)
        assertTrue("directory traversal exceeded the bound", listing.candidates.size <= 2)
    }
}
