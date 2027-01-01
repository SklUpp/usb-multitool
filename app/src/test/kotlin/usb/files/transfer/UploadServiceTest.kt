package usb.files.transfer

import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import usb.files.FilesOperationPolicy
import usb.files.FilesOperationsBatchTest.RecordingResolver
import usb.fs.UsbFsDirEntry
import usb.fs.UsbFsVolume
import usb.operation.DiskOperation

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class UploadServiceTest {
    @Test
    fun replaceSyncsEachCommitStepOnceWithoutDuplicateAfterTempWrite() {
        val volume = FakeVolume()
        volume.write("/a.bin", byteArrayOf(1, 1), create = true)
        volume.events.clear()
        volume.syncCount = 0
        val uri = Uri.parse("content://usb.batch.test.doc/replace-sync")
        val resolver = RecordingResolver.inputsOnly(mapOf(uri to byteArrayOf(9, 8, 7)))
        val operation = DiskOperation("up-replace-sync")

        UploadService.replaceUploadedFile(
            resolver = resolver.resolver,
            uri = uri,
            target = "/a.bin",
            volume = volume,
            operation = operation,
            chunkBytes = 8,
            onCleanupFailure = {},
        )

        assertEquals(byteArrayOf(9, 8, 7).toList(), volume.read("/a.bin", 0, 3).toList())
        // Temp-stream sync (inside upload()) + backup-rename sync + move sync +
        // backup-delete sync. The duplicate sync after upload() returned is gone.
        assertEquals(4, volume.syncCount)
        assertTrue(volume.list("/").none { it.name.startsWith(".up-") })
        // Progress names the real target, never the `.up-t-…` staging temp.
        assertEquals("a.bin", operation.currentFile)
    }

    @Test
    fun replaceLongNameShowsRealTargetNotStagingTemp() {
        val name = "y".repeat(250)
        val volume = FakeVolume()
        volume.write("/$name", byteArrayOf(1), create = true)
        val uri = Uri.parse("content://usb.batch.test.doc/replace-long")
        val resolver = RecordingResolver.inputsOnly(mapOf(uri to byteArrayOf(4, 5)))
        val operation = DiskOperation("up-replace-long")

        UploadService.replaceUploadedFile(
            resolver = resolver.resolver,
            uri = uri,
            target = "/$name",
            volume = volume,
            operation = operation,
            chunkBytes = 8,
            onCleanupFailure = {},
        )

        assertEquals(byteArrayOf(4, 5).toList(), volume.read("/$name", 0, 2).toList())
        assertEquals(name, operation.currentFile)
        assertTrue(volume.list("/").none { it.name.startsWith(".up-") })
    }

    @Test
    fun longNameNewUploadShowsRealTargetNotShortStagingSibling() {
        val name = "x".repeat(250)
        val volume = FakeVolume()
        val uri = Uri.parse("content://usb.batch.test.doc/new-long")
        val resolver = RecordingResolver.inputsOnly(mapOf(uri to byteArrayOf(4, 5)))
        val operation = DiskOperation("up-new-long")

        UploadService.upload(
            resolver = resolver.resolver,
            uri = uri,
            target = "/$name",
            volume = volume,
            operation = operation,
            chunkBytes = 8,
        )

        assertEquals(byteArrayOf(4, 5).toList(), volume.read("/$name", 0, 2).toList())
        // Staging fell back to the short `.up-p-…` allocator (`.name.part` would
        // exceed the 255-unit cap), but progress still shows the real long name.
        assertTrue(volume.events.any { it.startsWith("write:/.up-p-") })
        assertEquals(name, operation.currentFile)
        assertEquals(1, volume.list("/").size)
    }

    /** Minimal in-memory volume: files/dirs by normalized path, event + sync log. */
    private class FakeVolume : UsbFsVolume {
        private data class Node(var isDirectory: Boolean, var bytes: ByteArray = ByteArray(0))

        private val nodes = linkedMapOf("/" to Node(true))
        val events = mutableListOf<String>()
        var syncCount = 0

        private fun key(path: String): String = FilesOperationPolicy.normalizeVolumePathExact(path)

        override fun list(path: String): List<UsbFsDirEntry> {
            val parent = key(path)
            require(nodes[parent]?.isDirectory == true) { "not a directory: $parent" }
            val prefix = if (parent == "/") "/" else "$parent/"
            return nodes.keys
                .filter { it != parent && it.startsWith(prefix) && !it.substring(prefix.length).contains('/') }
                .map { child ->
                    val node = nodes.getValue(child)
                    UsbFsDirEntry(child.substringAfterLast('/'), node.isDirectory, node.bytes.size.toLong())
                }
        }

        override fun stat(path: String): UsbFsDirEntry =
            statOrNull(path) ?: error("missing $path")

        override fun statOrNull(path: String): UsbFsDirEntry? {
            val node = nodes[key(path)] ?: return null
            val name = if (path == "/") "/" else path.trim('/').substringAfterLast('/')
            return UsbFsDirEntry(name, node.isDirectory, node.bytes.size.toLong())
        }

        override fun mkdir(path: String) {
            val p = key(path)
            require(nodes[p] == null) { "exists $p" }
            nodes[p] = Node(true)
            events += "mkdir:$p"
        }

        override fun delete(path: String) {
            val p = key(path)
            require(nodes.remove(p) != null) { "missing $p" }
            events += "delete:$p"
        }

        override fun rename(from: String, to: String) {
            val src = key(from)
            val dst = key(to)
            require(nodes[src] != null) { "missing $src" }
            require(nodes[dst] == null) { "exists $dst" }
            val moving = nodes.keys.filter { it == src || it.startsWith("$src/") }.sortedByDescending { it.length }
            for (old in moving) {
                val node = nodes.remove(old)!!
                nodes[if (old == src) dst else dst + old.removePrefix(src)] = node
            }
            events += "rename:$src->$dst"
        }

        override fun read(path: String, offset: Long, length: Int): ByteArray {
            val bytes = nodes.getValue(key(path)).bytes
            if (offset >= bytes.size) return ByteArray(0)
            val end = minOf(bytes.size, (offset + length).toInt())
            return bytes.copyOfRange(offset.toInt(), end)
        }

        override fun write(
            path: String,
            data: ByteArray,
            offset: Long,
            create: Boolean,
            plannedTotalSize: Long,
            exclusiveCreate: Boolean,
        ) {
            val p = key(path)
            val existing = nodes[p]
            if (existing == null) {
                require(create) { "missing $p" }
                nodes[p] = Node(
                    false,
                    ByteArray(maxOf(plannedTotalSize.toInt().coerceAtLeast(0), data.size)),
                )
            } else {
                if (exclusiveCreate && create) error("already exists: $p")
                require(!existing.isDirectory) { "is directory $p" }
            }
            val node = nodes.getValue(p)
            val need = offset.toInt() + data.size
            if (node.bytes.size < need) node.bytes = node.bytes.copyOf(need)
            System.arraycopy(data, 0, node.bytes, offset.toInt(), data.size)
            events += "write:$p"
        }

        override fun sync() {
            syncCount++
            events += "sync"
        }

        override fun close() = Unit
    }
}
