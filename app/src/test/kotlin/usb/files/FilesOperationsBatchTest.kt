package usb.files

import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowContentResolver
import usb.fs.UsbFsDirEntry
import usb.fs.UsbFsVolume
import usb.operation.DiskOperation
import usb.operation.OperationState
import usb.operation.ProviderRejectedException

import usb.saf.SafDocument
import usb.image.ImageStaging
import usb.ui.FilesConflict
import usb.ui.FilesConflictDecision

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class FilesOperationsBatchTest {
    private val filesDir = RuntimeEnvironment.getApplication().filesDir
    @Test
    fun deleteRecursivelyRemovesNestedTreeAndSyncsOnce() {
        val volume = MemoryVolume()
        volume.mkdir("/docs")
        volume.write("/docs/a.bin", byteArrayOf(1), create = true)
        volume.mkdir("/docs/nested")
        volume.write("/docs/nested/b.bin", byteArrayOf(2, 3), create = true)
        volume.events.clear()
        val op = DiskOperation("delete-tree")
        FilesOperations.deleteRecursively(volume, "/docs", op)
        assertNull(volume.statOrNull("/docs"))
        assertTrue(op.mutationAttempted)
        assertEquals(1, volume.events.count { it == "sync" })
        assertEquals(
            listOf("delete:/docs/a.bin", "delete:/docs/nested/b.bin", "delete:/docs/nested", "delete:/docs", "sync"),
            volume.events,
        )
    }

    @Test
    fun deleteRecursivelyCancelBeforeMutationStaysClean() {
        val volume = MemoryVolume()
        volume.mkdir("/docs")
        volume.write("/docs/a.bin", byteArrayOf(1), create = true)
        volume.events.clear()
        val op = DiskOperation("delete-cancel", active = { false })
        assertThrows(CancellationException::class.java) {
            FilesOperations.deleteRecursively(volume, "/docs", op)
        }
        assertFalse(op.mutationAttempted)
        assertEquals(OperationState.Queued, op.state)
        assertEquals(UsbFsDirEntry("a.bin", false, 1), volume.stat("/docs/a.bin"))
        assertTrue(volume.events.none { it.startsWith("delete:") })
    }

    @Test
    fun deleteRecursivelyRejectsDotDotBeforeAnyStat() {
        val volume = MemoryVolume()
        volume.mkdir("/docs")
        volume.write("/docs/a.bin", byteArrayOf(1), create = true)
        volume.events.clear()
        val op = DiskOperation("delete-dotdot")
        for (target in listOf("/docs/../docs", "/docs/./a.bin", "/docs/..", "/a/../../b")) {
            val error = assertThrows(IllegalArgumentException::class.java) {
                FilesOperations.deleteRecursively(volume, target, op)
            }
            assertTrue(error.message!!.contains("invalid file name") || error.message!!.contains("path"))
        }
        assertFalse(op.mutationAttempted)
        assertTrue(volume.events.none { it.startsWith("delete:") || it == "sync" })
        assertNotNull(volume.statOrNull("/docs/a.bin"))
    }

    @Test
    fun deleteRecursivelyRefusesVolumeRoot() {
        val volume = MemoryVolume()
        volume.mkdir("/docs")
        volume.events.clear()
        val op = DiskOperation("delete-root")
        val error = assertThrows(IllegalArgumentException::class.java) {
            FilesOperations.deleteRecursively(volume, "/", op)
        }
        assertTrue(error.message!!.contains("volume root"))
        assertFalse(op.mutationAttempted)
        assertTrue(volume.events.none { it.startsWith("delete:") })
        assertNotNull(volume.statOrNull("/docs"))
    }

    @Test
    fun downloadTreePreservesNestedAndEmptyDirs() {
        val volume = MemoryVolume()
        volume.mkdir("/docs")
        volume.mkdir("/docs/empty")
        volume.mkdir("/docs/nested")
        volume.write("/docs/nested/a.bin", byteArrayOf(9, 8), create = true)
        val (saf, resolver) = RecordingResolver.paired()
        val dest = saf.root
        val op = DiskOperation("dl-tree")
        FilesOperations.downloadTree(
            resolver = resolver.resolver,
            volume = volume,
            sourcePath = "/docs",
            destTree = saf,
            destParent = dest,
            operation = op,

            conflict = { error("unexpected conflict $it") },
        )
        assertTrue(saf.isDirectory(dest, "docs"))
        val docs = saf.child(dest, "docs")!!
        assertTrue(saf.isDirectory(docs, "empty"))
        assertEquals(0, saf.listChildren(saf.child(docs, "empty")!!).size)
        assertEquals(byteArrayOf(9, 8).toList(), resolver.written[saf.child(saf.child(docs, "nested")!!, "a.bin")!!]!!.toList())
        assertTrue(op.mutationAttempted)
    }

    @Test
    fun downloadChildrenMultiRootsIntoFlatDestination() {
        val volume = MemoryVolume()
        volume.write("/a.bin", byteArrayOf(1), create = true)
        volume.mkdir("/folder")
        volume.write("/folder/b.bin", byteArrayOf(2), create = true)
        val (saf, resolver) = RecordingResolver.paired()
        val op = DiskOperation("dl-multi")
        FilesOperations.downloadChildren(
            resolver = resolver.resolver,
            volume = volume,
            parentPath = "/",
            names = listOf("a.bin", "folder"),
            destTree = saf,
            destParent = saf.root,
            operation = op,

            conflict = { error("unexpected $it") },
        )
        assertEquals(byteArrayOf(1).toList(), resolver.written[saf.child(saf.root, "a.bin")!!]!!.toList())
        assertEquals(
            byteArrayOf(2).toList(),
            resolver.written[saf.child(saf.child(saf.root, "folder")!!, "b.bin")!!]!!.toList(),
        )
    }

    @Test
    fun downloadChildrenPreservesPaddedParentInsteadOfTrimming() {
        val volume = MemoryVolume()
        volume.mkdir("/docs")
        volume.mkdir("/docs ")
        volume.write("/docs/report.txt", byteArrayOf(8), create = true)
        volume.write("/docs /report.txt", byteArrayOf(7), create = true)
        val (saf, resolver) = RecordingResolver.paired()
        FilesOperations.downloadChildren(
            resolver = resolver.resolver,
            volume = volume,
            parentPath = "/docs ",
            names = listOf("report.txt"),
            destTree = saf,
            destParent = saf.root,
            operation = DiskOperation("dl-padded"),

            conflict = { error("unexpected $it") },
        )
        assertEquals(
            byteArrayOf(7).toList(),
            resolver.written[saf.child(saf.root, "report.txt")!!]!!.toList(),
        )
    }

    @Test
    fun nonemptyDestinationDirectoryCannotReplaceOnDownload() {
        val volume = MemoryVolume()
        volume.mkdir("/docs")
        volume.write("/docs/a.bin", byteArrayOf(1), create = true)
        val (saf, resolver) = RecordingResolver.paired()
        val existing = saf.createExclusiveSubfolder(saf.root, "docs")
        saf.createExclusiveFile(existing, "keep.bin", "application/octet-stream")
        val decisions = mutableListOf<FilesConflict>()
        val op = DiskOperation("dl-nonempty")
        val thrown = assertThrows(IOException::class.java) {
            FilesOperations.downloadTree(
                resolver = resolver.resolver,
                volume = volume,
                sourcePath = "/docs",
                destTree = saf,
                destParent = saf.root,
                operation = op,

                conflict = {
                    decisions += it
                    FilesConflictDecision.ReplaceFile
                },
            )
        }
        assertTrue(thrown.message!!.contains("nonempty directory") || thrown.message!!.contains("only Skip or Cancel"))
        assertEquals(1, decisions.size)
        assertTrue(decisions.single().isDirectory)
        assertEquals(false, decisions.single().destinationEmpty)
        assertFalse("SAF downloads must not offer ReplaceFile", decisions.single().replaceFileAvailable)
        assertEquals(1, saf.listChildren(existing).size)
        assertEquals("keep.bin", saf.listChildren(existing).single().name)
        assertNull(saf.child(existing, "a.bin"))
    }

    @Test
    fun emptyDestinationDirectoryIsReusedWithoutReplace() {
        val volume = MemoryVolume()
        volume.mkdir("/docs")
        volume.write("/docs/a.bin", byteArrayOf(4), create = true)
        val (saf, resolver) = RecordingResolver.paired()
        val existing = saf.createExclusiveSubfolder(saf.root, "docs")
        FilesOperations.downloadTree(
            resolver = resolver.resolver,
            volume = volume,
            sourcePath = "/docs",
            destTree = saf,
            destParent = saf.root,
            operation = DiskOperation("dl-empty-reuse"),

            conflict = { error("reuse must not conflict: $it") }
        )
        assertEquals(existing, saf.child(saf.root, "docs"))
        assertEquals(byteArrayOf(4).toList(), resolver.written[saf.child(existing, "a.bin")!!]!!.toList())
    }

    @Test
    fun safFileReplaceFailsClosedWithoutAtomicRename() {
        val volume = MemoryVolume()
        volume.write("/a.bin", byteArrayOf(9), create = true)
        val (saf, resolver) = RecordingResolver.paired()
        val old = saf.createExclusiveFile(saf.root, "a.bin", "application/octet-stream")
        resolver.seedOutput(old, byteArrayOf(1, 2, 3))
        val op = DiskOperation("dl-replace-closed")
        val thrown = assertThrows(ProviderRejectedException::class.java) {
            FilesOperations.downloadTree(
                resolver = resolver.resolver,
                volume = volume,
                sourcePath = "/a.bin",
                destTree = saf,
                destParent = saf.root,
                operation = op,

                conflict = {
                    assertFalse(it.isDirectory)
                    assertFalse("SAF downloads must not offer ReplaceFile", it.replaceFileAvailable)
                    FilesConflictDecision.ReplaceFile
                },
            )
        }
        assertTrue(thrown.message!!.contains("atomic rename") || thrown.message!!.contains("Cannot safely replace"))
        // Original destination untouched — no delete-before-write.
        assertEquals(old, saf.child(saf.root, "a.bin"))
        assertEquals(byteArrayOf(1, 2, 3).toList(), resolver.written[old]!!.toList())
        assertFalse(op.mutationAttempted)
        assertEquals(OperationState.Queued, op.state)
    }


    @Test
    fun downloadCancelBeforeWriteStaysClean() {
        val volume = MemoryVolume()
        volume.write("/a.bin", byteArrayOf(1), create = true)
        val (saf, resolver) = RecordingResolver.paired()
        val op = DiskOperation("dl-cancel", active = { false })
        assertThrows(CancellationException::class.java) {
            FilesOperations.downloadTree(
                resolver = resolver.resolver,
                volume = volume,
                sourcePath = "/a.bin",
                destTree = saf,
                destParent = saf.root,
                operation = op,

                conflict = { error("no") },
            )
        }
        assertFalse(op.mutationAttempted)
        assertEquals(0, saf.listChildren(saf.root).size)
        assertEquals(OperationState.Queued, op.state)
    }
    @Test
    fun downloadUsesPinnedSizeWhenSourceStatReportsZero() {
        val volume = object : MemoryVolume() {
            override fun stat(path: String): UsbFsDirEntry = super.stat(path).copy(size = 0L)
        }
        volume.write("/a.bin", byteArrayOf(1, 2, 3, 4), create = true)
        val uri = Uri.parse("content://usb.batch.test.doc/download-zero-stat")
        val resolver = RecordingResolver()
        resolver.trackOutput(uri, reportedSize = 4L)
        val op = DiskOperation("download-zero-stat")
        FilesOperations.download(
            resolver = resolver.resolver,
            target = "/a.bin",
            destination = uri,
            volume = volume,
            operation = op,
            expectedSize = 4L,
        )
        assertEquals(byteArrayOf(1, 2, 3, 4).toList(), resolver.written.getValue(uri).toList())
        assertEquals(4L, op.bytesTotal)
    }

    @Test
    fun writeSyncedReturnsWriterBytes() {
        val resolver = RecordingResolver()
        val uri = Uri.parse("content://${RecordingResolver.DOC_AUTHORITY}/write-synced-bytes")
        resolver.trackOutput(uri)
        val written = SafWriter(resolver.resolver).writeSynced(uri) { out ->
            out.write(byteArrayOf(1, 2, 3, 4, 5)); 5L
        }
        assertEquals(5L, written)
        assertEquals(listOf<Byte>(1, 2, 3, 4, 5), resolver.written.getValue(uri).toList())
    }

    @Test
    fun downloadUsbReadFailureDeletesCreatedSafDestination() {
        val volume = object : MemoryVolume() {
            override fun read(path: String, offset: Long, length: Int): ByteArray =
                throw IOException("usb read failure")
        }
        volume.write("/a.bin", byteArrayOf(1, 2, 3), create = true)
        val (saf, resolver) = RecordingResolver.paired()
        val op = DiskOperation("dl-read-failure")
        assertThrows(IOException::class.java) {
            FilesOperations.downloadTree(
                resolver = resolver.resolver,
                volume = volume,
                sourcePath = "/a.bin",
                destTree = saf,
                destParent = saf.root,
                operation = op,

                conflict = { error("no conflict before read") },
            )
        }
        assertTrue(saf.listChildren(saf.root).isEmpty())
        assertTrue(op.mutationAttempted)
    }
    @Test
    fun skippedSafConflictAvoidsUsbRead() {
        val volume = object : MemoryVolume() {
            override fun read(path: String, offset: Long, length: Int): ByteArray =
                throw IOException("must not read skipped source")
        }
        volume.write("/a.bin", byteArrayOf(1), create = true)
        val (saf, resolver) = RecordingResolver.paired()
        saf.createExclusiveFile(saf.root, "a.bin", "application/octet-stream")
        val before = ImageStaging.listStagingFiles(filesDir).map { it.canonicalPath }.toSet()
        FilesOperations.downloadTree(
            resolver = resolver.resolver,
            volume = volume,
            sourcePath = "/a.bin",
            destTree = saf,
            destParent = saf.root,
            operation = DiskOperation("dl-skip-preflight"),

            conflict = { FilesConflictDecision.Skip },
        )
        assertEquals(before, ImageStaging.listStagingFiles(filesDir).map { it.canonicalPath }.toSet())
    }

    @Test
    fun downloadCancelAfterMutationIsPartial() {
        val volume = MemoryVolume()
        volume.mkdir("/docs")
        volume.write("/docs/a.bin", byteArrayOf(1), create = true)
        volume.write("/docs/b.bin", byteArrayOf(2), create = true)
        var writes = 0
        val (saf, resolver) = RecordingResolver.paired(onWrite = { writes++ })
        val op = DiskOperation("dl-partial", active = { writes < 1 })
        assertThrows(CancellationException::class.java) {
            FilesOperations.downloadTree(
                resolver = resolver.resolver,
                volume = volume,
                sourcePath = "/docs",
                destTree = saf,
                destParent = saf.root,
                operation = op,

                conflict = { error("no") },
            )
        }
        assertTrue(op.mutationAttempted)
        assertEquals(OperationState.Partial, op.state)
        assertTrue(saf.listChildren(saf.child(saf.root, "docs")!!).isEmpty())
    }

    @Test
    fun uploadTreePreservesStructureAndReusesEmptyUsbDir() {
        val volume = MemoryVolume()
        volume.mkdir("/dest")
        volume.mkdir("/dest/docs") // empty → reuse
        val saf = MemorySafFolder()
        val docs = saf.createExclusiveSubfolder(saf.root, "docs")
        saf.createExclusiveSubfolder(docs, "empty")
        val nested = saf.createExclusiveSubfolder(docs, "nested")
        val fileUri = saf.createExclusiveFile(nested, "a.bin", "application/octet-stream")
        val resolver = RecordingResolver.inputsOnly(mapOf(fileUri to byteArrayOf(7, 7)))
        FilesOperations.uploadTree(
            resolver = resolver.resolver,
            sources = listOf(SafDocument(docs, "docs", true, null)),
            sourceTree = saf,
            destDir = "/dest",
            volume = volume,
            operation = DiskOperation("up-tree"),
            chunkBytes = 16,
            conflict = { error("unexpected $it") },
        )
        assertEquals(byteArrayOf(7, 7).toList(), volume.read("/dest/docs/nested/a.bin", 0, 2).toList())
        assertTrue(volume.stat("/dest/docs/empty").isDirectory)
        assertEquals(0, volume.list("/dest/docs/empty").size)
    }

    @Test
    fun uploadTreeResumeSkipsSettledSiblingsAndReusesCreatedDirs() {
        val volume = MemoryVolume()
        volume.mkdir("/dest")
        volume.mkdir("/dest/docs")
        volume.mkdir("/dest/docs/nested")
        volume.write("/dest/docs/nested/a.bin", byteArrayOf(7), create = true)
        // The parked conflict target already exists; resume must ask about it and replace it.
        volume.write("/dest/docs/nested/b.bin", byteArrayOf(1), create = true)
        val saf = MemorySafFolder()
        val docs = saf.createExclusiveSubfolder(saf.root, "docs")
        val nested = saf.createExclusiveSubfolder(docs, "nested")
        saf.createExclusiveFile(nested, "a.bin", "application/octet-stream")
        val pending = saf.createExclusiveFile(nested, "b.bin", "application/octet-stream")
        val resolver = RecordingResolver.inputsOnly(mapOf(pending to byteArrayOf(9)))
        val conflicts = mutableListOf<String>()
        FilesOperations.uploadTree(
            resolver = resolver.resolver,
            sources = listOf(SafDocument(docs, "docs", true, null)),
            sourceTree = saf,
            destDir = "/dest",
            volume = volume,
            operation = DiskOperation("up-tree-resume"),
            chunkBytes = 16,
            conflict = { conflict ->
                conflicts += conflict.pathLabel
                usb.files.transfer.TransferDecision.ReplaceFile
            },
            resume = usb.files.transfer.UploadCursor(
                remainingRoots = listOf("docs"),
                activeRoot = "docs",
                remainingRelative = listOf("nested", "b.bin"),
                remainingChildren = listOf("b.bin"),
                ancestorUris = listOf(docs.toString()),
            ),
        )
        // The created directory is reused silently and the settled sibling is not revisited.
        assertEquals(listOf("/dest/docs/nested/b.bin"), conflicts)
        assertEquals(byteArrayOf(9).toList(), volume.read("/dest/docs/nested/b.bin", 0, 1).toList())
        assertEquals(byteArrayOf(7).toList(), volume.read("/dest/docs/nested/a.bin", 0, 1).toList())
    }

    @Test
    fun uploadNonemptyUsbDirectoryRefusesReplace() {
        val volume = MemoryVolume()
        volume.mkdir("/docs")
        volume.write("/docs/keep.bin", byteArrayOf(1), create = true)
        val saf = MemorySafFolder()
        val docs = saf.createExclusiveSubfolder(saf.root, "docs")
        val fileUri = saf.createExclusiveFile(docs, "a.bin", "application/octet-stream")
        val thrown = assertThrows(IOException::class.java) {
            FilesOperations.uploadTree(
                resolver = RecordingResolver.inputsOnly(mapOf(fileUri to byteArrayOf(2))).resolver,
                sources = listOf(SafDocument(docs, "docs", true, null)),
                sourceTree = saf,
                destDir = "/",
                volume = volume,
                operation = DiskOperation("up-nonempty"),
                chunkBytes = 8,
                conflict = { FilesConflictDecision.ReplaceFile },
            )
        }
        assertTrue(thrown.message!!.contains("nonempty") || thrown.message!!.contains("Skip or Cancel"))
    }

    @Test
    fun uploadDocumentsFlatConflictReplaceAndSkip() {
        val volume = MemoryVolume()
        volume.write("/a.bin", byteArrayOf(1), create = true)
        volume.write("/b.bin", byteArrayOf(2), create = true)
        val a = Uri.parse("content://usb.batch.test.doc/a")
        val b = Uri.parse("content://usb.batch.test.doc/b")
        val resolver = RecordingResolver.inputsOnly(
            contents = mapOf(a to byteArrayOf(9), b to byteArrayOf(8)),
            names = mapOf(a to "a.bin", b to "b.bin"),
        )
        var seen = 0
        val replaceFlags = mutableListOf<Boolean>()
        FilesOperations.uploadDocuments(
            resolver = resolver.resolver,
            uris = listOf(a, b),
            destDir = "/",
            volume = volume,
            operation = DiskOperation("up-docs"),
            chunkBytes = 8,
            conflict = {
                seen++
                replaceFlags += it.replaceFileAvailable
                if (it.name == "a.bin") FilesConflictDecision.ReplaceFile else FilesConflictDecision.Skip
            },
        )
        assertEquals(2, seen)
        assertEquals(
            "USB uploads keep ReplaceFile",
            listOf(true, true),
            replaceFlags,
        )
        assertEquals(byteArrayOf(9).toList(), volume.read("/a.bin", 0, 1).toList())
        assertEquals(byteArrayOf(2).toList(), volume.read("/b.bin", 0, 1).toList())
    }

    @Test
    fun uploadDocumentsPreservesPaddedDestinationInsteadOfTrimming() {
        val volume = MemoryVolume()
        volume.mkdir("/docs")
        volume.mkdir("/docs ")
        volume.write("/docs/a.bin", byteArrayOf(1), create = true)
        volume.write("/docs /a.bin", byteArrayOf(2), create = true)
        val a = Uri.parse("content://usb.batch.test.doc/padded-upload")
        val resolver = RecordingResolver.inputsOnly(
            contents = mapOf(a to byteArrayOf(9)),
            names = mapOf(a to "a.bin"),
        )
        FilesOperations.uploadDocuments(
            resolver = resolver.resolver,
            uris = listOf(a),
            destDir = "/docs ",
            volume = volume,
            operation = DiskOperation("up-padded"),
            chunkBytes = 8,
            conflict = { FilesConflictDecision.ReplaceFile },
        )
        assertEquals(byteArrayOf(9).toList(), volume.read("/docs /a.bin", 0, 1).toList())
        assertEquals(byteArrayOf(1).toList(), volume.read("/docs/a.bin", 0, 1).toList())
    }

    @Test
    fun pathEscapeRejectedByPolicyHelpers() {
        assertThrows(IllegalArgumentException::class.java) {
            FilesOperationPolicy.resolveInsideTree("/docs", "..")
        }
        assertThrows(IllegalArgumentException::class.java) {
            FilesOperationPolicy.resolveInsideTree("/docs", "a/b")
        }
        assertFalse(FilesOperationPolicy.isSafeRelativePath("../x"))
        assertFalse(FilesOperationPolicy.isSafeRelativePath("a/../b"))
        assertTrue(FilesOperationPolicy.isSafeRelativePath("a/b"))
    }

    @Test
    fun skippedSafDestinationReleasesPrivateStage() {
        val volume = MemoryVolume()
        volume.write("/a.bin", byteArrayOf(3, 4), create = true)
        val (saf, resolver) = RecordingResolver.paired()
        saf.createExclusiveFile(saf.root, "a.bin", "application/octet-stream")
        val before = usb.image.ImageStaging.listStagingFiles(filesDir).map { it.canonicalPath }.toSet()
        FilesOperations.downloadTree(
            resolver = resolver.resolver,
            volume = volume,
            sourcePath = "/a.bin",
            destTree = saf,
            destParent = saf.root,
            operation = DiskOperation("dl-skip-cleanup"),

            conflict = { FilesConflictDecision.Skip },
        )
        assertEquals(before, usb.image.ImageStaging.listStagingFiles(filesDir).map { it.canonicalPath }.toSet())
    }

    @Test
    fun parkAfterPriorMutationIsPartialAndKeepsRemainingRoots() {
        val volume = MemoryVolume()
        volume.write("/a.bin", byteArrayOf(1), create = true)
        volume.write("/b.bin", byteArrayOf(2), create = true)
        val (saf, resolver) = RecordingResolver.paired()
        // Conflicting second root so first write mutates then park.
        saf.createExclusiveFile(saf.root, "b.bin", "application/octet-stream")
        var cursor: usb.files.transfer.DownloadCursor? = null
        val op = DiskOperation("dl-partial-park")
        val parked = assertThrows(RuntimeException::class.java) {
            FilesOperations.downloadChildren(
                resolver = resolver.resolver,
                volume = volume,
                parentPath = "/",
                names = listOf("a.bin", "b.bin"),
                destTree = saf,
                destParent = saf.root,
                operation = op,

                conflict = { throw RuntimeException("park:${it.pathLabel}") },
                onCursor = { cursor = it },
            )
        }
        assertTrue(parked.message!!.contains("/b.bin"))
        assertEquals(OperationState.Partial, op.state)
        assertTrue(op.mutationAttempted)
        assertNotNull(cursor)
        assertEquals(listOf("b.bin"), cursor!!.remainingRoots)
        assertNull(cursor!!.activeRoot)
    }

    @Test
    fun nestedResumeSkipsNonemptyRootAndMatchesPathLabel() {
        val volume = MemoryVolume()
        volume.mkdir("/folder")
        volume.write("/folder/a.bin", byteArrayOf(1), create = true)
        volume.write("/folder/b.bin", byteArrayOf(2), create = true)
        val (saf, resolver) = RecordingResolver.paired()
        val existingRoot = saf.createExclusiveSubfolder(saf.root, "folder")
        // Nonempty dest: naive root restart would refuse. Resume must continue inside.
        saf.createExclusiveFile(existingRoot, "keep.bin", "application/octet-stream")
        val existingA = saf.createExclusiveFile(existingRoot, "a.bin", "application/octet-stream")
        resolver.seedOutput(existingA, byteArrayOf(7, 7))
        val resume = usb.files.transfer.DownloadCursor(
            remainingRoots = listOf("folder"),
            activeRoot = "folder",
            remainingRelative = listOf("a.bin", "b.bin"),
        )
        val op = DiskOperation("dl-resume-nested")
        var decisions = 0
        val thrown = assertThrows(ProviderRejectedException::class.java) {
            FilesOperations.downloadChildren(
                resolver = resolver.resolver,
                volume = volume,
                parentPath = "/",
                names = resume.remainingRoots,
                destTree = saf,
                destParent = saf.root,
                operation = op,

                resume = resume,
                conflict = {
                    decisions++
                    assertFalse("must not re-ask nonempty root dir", it.isDirectory)
                    assertEquals("/folder/a.bin", it.pathLabel)
                    FilesConflictDecision.ReplaceFile
                },
            )
        }
        assertEquals(1, decisions)
        assertTrue(thrown.message!!.contains("atomic rename") || thrown.message!!.contains("Cannot safely replace"))
        // a.bin original retained; b.bin never reached.
        assertEquals(existingA, saf.child(existingRoot, "a.bin"))
        assertEquals(byteArrayOf(7, 7).toList(), resolver.written[existingA]!!.toList())
        assertNull(saf.child(existingRoot, "b.bin"))
        assertNotNull(saf.child(existingRoot, "keep.bin"))
        assertFalse(op.mutationAttempted)
    }


    @Test
    fun parkInsideNestedKeepsAncestorSiblingInCursor() {
        val volume = MemoryVolume()
        volume.mkdir("/folder")
        volume.mkdir("/folder/a")
        volume.write("/folder/a/x.bin", byteArrayOf(1), create = true)
        volume.write("/folder/b.bin", byteArrayOf(2), create = true)
        // Plant conflicting x.bin only after empty a/ is created so folder/a stay reusable
        // containers; a nonempty folder pre-seed would refuse at /folder first.
        lateinit var resolver: RecordingResolver
        val saf = object : MemorySafFolder(onFileCreated = { uri -> resolver.trackOutput(uri) }) {
            override fun createExclusiveSubfolder(parent: Uri, name: String): Uri {
                val created = super.createExclusiveSubfolder(parent, name)
                if (name == "a") {
                    createExclusiveFile(created, "x.bin", "application/octet-stream")
                }
                return created
            }
        }
        resolver = RecordingResolver.inputsOnly()
        var cursor: usb.files.transfer.DownloadCursor? = null
        val op = DiskOperation("dl-ancestor-tail")
        val parked = assertThrows(RuntimeException::class.java) {
            FilesOperations.downloadChildren(
                resolver = resolver.resolver,
                volume = volume,
                parentPath = "/",
                names = listOf("folder"),
                destTree = saf,
                destParent = saf.root,
                operation = op,

                onCursor = { cursor = it },
                conflict = {
                    if (it.pathLabel == "/folder/a/x.bin") throw RuntimeException("park-nested")
                    error("unexpected ${it.pathLabel}")
                },
            )
        }
        assertEquals("park-nested", parked.message)
        assertNotNull(cursor)
        assertEquals(listOf("folder"), cursor!!.remainingRoots)
        assertEquals("folder", cursor!!.activeRoot)
        assertEquals(listOf("a/x.bin", "b.bin"), cursor!!.remainingRelative)
    }

    @Test
    fun parkInsideSameNamedNestedDirKeepsRelativePath() {
        val volume = MemoryVolume()
        volume.mkdir("/foo")
        volume.mkdir("/foo/foo")
        volume.write("/foo/foo/file.bin", byteArrayOf(1), create = true)
        volume.write("/foo/sib.bin", byteArrayOf(2), create = true)
        lateinit var resolver: RecordingResolver
        val saf = object : MemorySafFolder(onFileCreated = { uri -> resolver.trackOutput(uri) }) {
            override fun createExclusiveSubfolder(parent: Uri, name: String): Uri {
                val created = super.createExclusiveSubfolder(parent, name)
                // Conflict only under nested foo/foo, after empty containers exist.
                if (parent != root && name == "foo") {
                    createExclusiveFile(created, "file.bin", "application/octet-stream")
                }
                return created
            }
        }
        resolver = RecordingResolver.inputsOnly()
        var cursor: usb.files.transfer.DownloadCursor? = null
        val op = DiskOperation("dl-same-name-nested")
        val parked = assertThrows(RuntimeException::class.java) {
            FilesOperations.downloadChildren(
                resolver = resolver.resolver,
                volume = volume,
                parentPath = "/",
                names = listOf("foo"),
                destTree = saf,
                destParent = saf.root,
                operation = op,

                onCursor = { cursor = it },
                conflict = {
                    if (it.pathLabel == "/foo/foo/file.bin") throw RuntimeException("park-same-name")
                    error("unexpected ${it.pathLabel}")
                },
            )
        }
        assertEquals("park-same-name", parked.message)
        assertNotNull(cursor)
        assertEquals(listOf("foo"), cursor!!.remainingRoots)
        assertEquals("foo", cursor!!.activeRoot)
        // Must keep foo/file.bin — not bare file.bin — so resume does not hit /foo/file.bin.
        assertEquals(listOf("foo/file.bin", "sib.bin"), cursor!!.remainingRelative)
    }

    @Test
    fun downloadChildrenResetsProgressPerFile() {
        val volume = MemoryVolume()
        volume.write("/big.bin", ByteArray(8) { 1 }, create = true)
        volume.write("/tiny.bin", ByteArray(1) { 2 }, create = true)
        val op = DiskOperation("dl-progress")
        val seenTotals = mutableListOf<Long>()
        val seenDoneAtOpen = mutableListOf<Long>()
        // openOutputStream runs before the first direct read, after beginCurrentFile reset
        // the counters for the file currently streaming.
        val (saf, resolver) =
            RecordingResolver.paired(
                onWrite = {
                    seenDoneAtOpen += op.bytesDone
                    seenTotals += op.bytesTotal
                },
            )
        FilesOperations.downloadChildren(
            resolver = resolver.resolver,
            volume = volume,
            parentPath = "/",
            names = listOf("big.bin", "tiny.bin"),
            destTree = saf,
            destParent = saf.root,
            operation = op,

            conflict = { error("unexpected $it") }
        )
        assertEquals(listOf(0L, 0L), seenDoneAtOpen)
        assertEquals(listOf(8L, 1L), seenTotals)
        assertEquals(1L, op.bytesDone)
        assertEquals(1L, op.bytesTotal)
    }





    @Test
    fun uploadReplaceOriginalSurvivesOpenFailure() {
        val volume = MemoryVolume()
        volume.write("/a.bin", byteArrayOf(1, 1, 1), create = true)
        val a = Uri.parse("content://usb.batch.test.doc/a-missing")
        val resolver = RecordingResolver.inputsOnly(
            names = mapOf(a to "a.bin"),
            openFailures = mapOf(a to IOException("cannot open source")),
        )
        val op = DiskOperation("up-replace-open-fail")
        val thrown = assertThrows(IOException::class.java) {
            FilesOperations.uploadDocuments(
                resolver = resolver.resolver,
                uris = listOf(a),
                destDir = "/",
                volume = volume,
                operation = op,
                chunkBytes = 8,
                conflict = { FilesConflictDecision.ReplaceFile },
            )
        }
        assertTrue(thrown.message!!.contains("cannot open"))
        assertEquals(byteArrayOf(1, 1, 1).toList(), volume.read("/a.bin", 0, 3).toList())
        assertTrue(volume.list("/").none { it.name.startsWith(".up-") })
        assertFalse(op.mutationAttempted)
    }

    @Test
    fun uploadReplaceOriginalSurvivesMidstreamReadFailure() {
        val volume = MemoryVolume()
        volume.write("/a.bin", byteArrayOf(4, 5), create = true)
        val uri = Uri.parse("content://usb.batch.test.doc/read-failure")
        val resolver = RecordingResolver.inputsOnly(names = mapOf(uri to "a.bin"))
        resolver.failAfterFirstRead(uri)
        val op = DiskOperation("up-replace-read-failure")
        assertThrows(IOException::class.java) {
            FilesOperations.uploadDocuments(
                resolver = resolver.resolver, uris = listOf(uri), destDir = "/",
                volume = volume, operation = op, chunkBytes = 8,
                conflict = { FilesConflictDecision.ReplaceFile },
            )
        }
        assertEquals(byteArrayOf(4, 5).toList(), volume.read("/a.bin", 0, 2).toList())
        assertTrue(volume.list("/").none { it.name.startsWith(".up-") })
        assertEquals(OperationState.Queued, op.state)
    }



    @Test
    fun uploadReplaceOriginalSurvivesCancelDuringStreaming() {
        val volume = MemoryVolume()
        volume.write("/a.bin", byteArrayOf(4, 5), create = true)
        val a = Uri.parse("content://usb.batch.test.doc/a-cancel")
        val payload = ByteArray(40) { 9 }
        val resolver = RecordingResolver.inputsOnly(
            contents = mapOf(a to payload),
            names = mapOf(a to "a.bin"),
        )
        // Cancel after first payload chunk on temp (not the original).
        val op = DiskOperation("up-replace-cancel", active = {
            // allow exclusive create empty write + first payload write, then cancel
            val tempWrites = volume.events.count { it.startsWith("write:/.up-t") }
            tempWrites < 2
        })
        assertThrows(CancellationException::class.java) {
            FilesOperations.uploadDocuments(
                resolver = resolver.resolver,
                uris = listOf(a),
                destDir = "/",
                volume = volume,
                operation = op,
                chunkBytes = 16,
                conflict = { FilesConflictDecision.ReplaceFile },
            )
        }
        assertEquals(byteArrayOf(4, 5).toList(), volume.read("/a.bin", 0, 2).toList())
        assertTrue(volume.list("/").none { it.name.startsWith(".up-") })
        // Never renamed original away.
        assertTrue(volume.events.none { it.startsWith("rename:/a.bin->") })
    }

    @Test
    fun uploadReplaceOriginalSurvivesNoSpaceBeforeStreaming() {
        val volume = object : MemoryVolume(), usb.fs.UsbFsUsageVolume {
            override fun space() = usb.fs.FilesystemSpace(totalBytes = 10uL, freeBytes = 2uL)
        }
        volume.write("/a.bin", byteArrayOf(1), create = true)
        val a = Uri.parse("content://usb.batch.test.doc/a-space")
        val resolver = RecordingResolver.inputsOnly(
            contents = mapOf(a to byteArrayOf(1, 2, 3, 4)),
            names = mapOf(a to "a.bin"),
        )
        val op = DiskOperation("up-replace-space")
        val thrown = assertThrows(IOException::class.java) {
            FilesOperations.uploadDocuments(
                resolver = resolver.resolver,
                uris = listOf(a),
                destDir = "/",
                volume = volume,
                operation = op,
                chunkBytes = 8,
                conflict = { FilesConflictDecision.ReplaceFile },
            )
        }
        assertEquals(
            FilesOperationPolicy.insufficientSpaceMessage(2uL, 4L),
            thrown.message,
        )
        assertEquals(byteArrayOf(1).toList(), volume.read("/a.bin", 0, 1).toList())
        assertTrue(volume.list("/").none { it.name.startsWith(".up-") })
        assertFalse(op.mutationAttempted)
    }

    @Test
    fun uploadNewFileStagesPartSiblingThenRenames() {
        val volume = MemoryVolume()
        val uri = Uri.parse("content://usb.batch.test.doc/new-atomic")
        val resolver = RecordingResolver(
            contents = mapOf(uri to byteArrayOf(1, 2, 3)),
            names = mapOf(uri to "phone.bin"),
        )
        FilesOperations.upload(
            resolver = resolver.resolver,
            uri = uri,
            target = "/phone.bin",
            volume = volume,
            operation = DiskOperation("upload-atomic"),
            chunkBytes = 2,
        )
        assertEquals(byteArrayOf(1, 2, 3).toList(), volume.read("/phone.bin", 0, 3).toList())
        // The final name is only written by the rename, never by the stream itself.
        assertTrue(volume.events.none { it == "write:/phone.bin" })
        assertTrue(volume.events.contains("write:/.phone.bin.part"))
        assertTrue(volume.events.contains("rename:/.phone.bin.part->/phone.bin"))
        assertNull(volume.statOrNull("/.phone.bin.part"))
    }

    @Test
    fun uploadNewFileFailureRemovesPartSiblingAndFinalName() {
        val volume = MemoryVolume()
        val uri = Uri.parse("content://usb.batch.test.doc/new-failing")
        val resolver = RecordingResolver.inputsOnly()
        resolver.failAfterFirstRead(uri)
        val op = DiskOperation("upload-atomic-fail")
        assertThrows(IOException::class.java) {
            FilesOperations.upload(
                resolver = resolver.resolver,
                uri = uri,
                target = "/phone.bin",
                volume = volume,
                operation = op,
                chunkBytes = 8,
            )
        }
        assertNull(volume.statOrNull("/phone.bin"))
        assertNull(volume.statOrNull("/.phone.bin.part"))
        assertTrue(volume.events.contains("delete:/.phone.bin.part"))
        assertTrue(volume.events.none { it.startsWith("rename:") })
    }

    @Test
    fun uploadLongNameFallsBackToShortPartSibling() {
        val name = "x".repeat(250)
        val volume = MemoryVolume()
        val uri = Uri.parse("content://usb.batch.test.doc/long-name")
        val resolver = RecordingResolver(
            contents = mapOf(uri to byteArrayOf(4, 5)),
            names = mapOf(uri to name),
        )
        FilesOperations.upload(
            resolver = resolver.resolver,
            uri = uri,
            target = "/$name",
            volume = volume,
            operation = DiskOperation("upload-long-name"),
            chunkBytes = 8,
        )
        assertEquals(byteArrayOf(4, 5).toList(), volume.read("/$name", 0, 2).toList())
        // The deterministic ".name.part" would exceed 255 units; use `.up-p-` instead.
        assertTrue(volume.events.any { it.startsWith("write:/.up-p-") })
        assertTrue(volume.events.none { it.contains(".part") })
        assertTrue(volume.list("/").single().name == name)
    }

    @Test
    fun uploadNonAsciiLongNameFallsBackOnUtf8ByteCap() {
        // 84 CJK chars: part name is 90 UTF-16 units but 258 UTF-8 bytes.
        val name = "中".repeat(84)
        val volume = MemoryVolume()
        val uri = Uri.parse("content://usb.batch.test.doc/cjk-long-name")
        val resolver = RecordingResolver(
            contents = mapOf(uri to byteArrayOf(6, 7)),
            names = mapOf(uri to name),
        )
        FilesOperations.upload(
            resolver = resolver.resolver,
            uri = uri,
            target = "/$name",
            volume = volume,
            operation = DiskOperation("upload-cjk-long-name"),
            chunkBytes = 8,
        )
        assertEquals(byteArrayOf(6, 7).toList(), volume.read("/$name", 0, 2).toList())
        assertTrue(volume.events.any { it.startsWith("write:/.up-p-") })
        assertTrue(volume.events.none { it.contains(".part") })
        assertTrue(volume.list("/").single().name == name)
    }

    @Test
    fun uploadFreshFileWithUserPartSiblingFailsInsteadOfDeletingIt() {
        val volume = MemoryVolume()
        // `.phone.bin.part` is a legal user file; a fresh upload must not reclaim it.
        volume.write("/.phone.bin.part", byteArrayOf(5, 5), create = true)
        volume.events.clear()
        val uri = Uri.parse("content://usb.batch.test.doc/fresh-part")
        val resolver = RecordingResolver(
            contents = mapOf(uri to byteArrayOf(1)),
            names = mapOf(uri to "phone.bin"),
        )
        val thrown = assertThrows(IllegalArgumentException::class.java) {
            FilesOperations.upload(
                resolver = resolver.resolver,
                uri = uri,
                target = "/phone.bin",
                volume = volume,
                operation = DiskOperation("upload-fresh-part"),
                chunkBytes = 8,
            )
        }
        assertTrue(thrown.message!!.contains("/.phone.bin.part"))
        assertEquals(byteArrayOf(5, 5).toList(), volume.read("/.phone.bin.part", 0, 2).toList())
        assertNull(volume.statOrNull("/phone.bin"))
        assertTrue(volume.events.none { it.startsWith("write:") })
        assertTrue(volume.events.none { it.startsWith("delete:") })
    }

    @Test
    fun uploadNewFileRenameFailureLeavesTargetAbsentAndSuppressesCleanup() {
        val cleanup = IllegalStateException("cleanup failed")
        val volume = object : MemoryVolume() {
            override fun rename(from: String, to: String) {
                throw IllegalStateException("rename failed")
            }

            override fun delete(path: String) {
                super.delete(path)
                throw cleanup
            }
        }
        val uri = Uri.parse("content://usb.batch.test.doc/rename-fail")
        val resolver = RecordingResolver(
            contents = mapOf(uri to byteArrayOf(1, 2, 3)),
            names = mapOf(uri to "phone.bin"),
        )
        val primary = assertThrows(IllegalStateException::class.java) {
            FilesOperations.upload(
                resolver = resolver.resolver,
                uri = uri,
                target = "/phone.bin",
                volume = volume,
                operation = DiskOperation("upload-rename-fail"),
                chunkBytes = 2,
            )
        }
        assertEquals("rename failed", primary.message)
        assertEquals(cleanup, primary.suppressed.single())
        // The completed stream never surfaced under the final name.
        assertNull(volume.statOrNull("/phone.bin"))
        // Cleanup deleted the marker before its own failure was suppressed.
        assertNull(volume.statOrNull("/.phone.bin.part"))
        assertTrue(volume.events.contains("delete:/.phone.bin.part"))
    }

    @Test
    fun uploadResumeReclaimsStalePartSiblingWithoutConflict() {
        val volume = MemoryVolume()
        volume.mkdir("/dest")
        // Simulated process death left the deterministic marker behind.
        volume.write("/dest/.a.bin.part", byteArrayOf(9, 9, 9), create = true)
        val saf = MemorySafFolder()
        val a = saf.createExclusiveFile(saf.root, "a.bin", "application/octet-stream")
        val resolver = RecordingResolver.inputsOnly(mapOf(a to byteArrayOf(7, 8)))
        val conflicts = mutableListOf<String>()
        FilesOperations.uploadTree(
            resolver = resolver.resolver,
            sources = listOf(SafDocument(a, "a.bin", false, 0L)),
            sourceTree = saf,
            destDir = "/dest",
            volume = volume,
            operation = DiskOperation("up-tree-stale-part"),
            chunkBytes = 8,
            conflict = { conflict ->
                conflicts += conflict.pathLabel
                usb.files.transfer.TransferDecision.Skip
            },
            resume = usb.files.transfer.UploadCursor(
                remainingRoots = listOf("a.bin"),
                activeRoot = "a.bin",
                remainingRelative = listOf("a.bin"),
                ancestorUris = listOf(saf.root.toString()),
            ),
        )
        assertTrue(conflicts.isEmpty())
        assertEquals(byteArrayOf(7, 8).toList(), volume.read("/dest/a.bin", 0, 2).toList())
        assertNull(volume.statOrNull("/dest/.a.bin.part"))
    }

    @Test
    fun uploadResumedFlatBatchPreservesUserPartSiblingAndFailsClosed() {
        val volume = MemoryVolume()
        // A parked flat batch resumes with the remaining URI list; nothing in it was
        // mid-upload, so a legal `.a.bin.part` must survive and the upload must fail.
        volume.write("/.a.bin.part", byteArrayOf(9), create = true)
        val a = Uri.parse("content://usb.batch.test.doc/flat-resume")
        val resolver = RecordingResolver.inputsOnly(
            contents = mapOf(a to byteArrayOf(1, 2)),
            names = mapOf(a to "a.bin"),
        )
        val thrown = assertThrows(IllegalArgumentException::class.java) {
            FilesOperations.uploadDocuments(
                resolver = resolver.resolver,
                uris = listOf(a),
                destDir = "/",
                volume = volume,
                operation = DiskOperation("up-docs-resume-part"),
                chunkBytes = 8,
                conflict = { error("unexpected $it") },
            )
        }
        assertTrue(thrown.message!!.contains("/.a.bin.part"))
        assertEquals(byteArrayOf(9).toList(), volume.read("/.a.bin.part", 0, 1).toList())
        assertNull(volume.statOrNull("/a.bin"))
        assertTrue(volume.events.none { it.startsWith("delete:") })
    }

    @Test
    fun uploadTreatsZeroReportedSizeAsUnknown() {
        val volume = MemoryVolume()
        val uri = Uri.parse("content://usb.batch.test.doc/zero-size")
        val resolver = RecordingResolver(
            contents = mapOf(uri to byteArrayOf(1, 2, 3, 4)),
            names = mapOf(uri to "phone.bin"),
        )
        resolver.reportSize(uri, 0L)
        val op = DiskOperation("upload-zero-size")
        FilesOperations.upload(
            resolver = resolver.resolver,
            uri = uri,
            target = "/phone.bin",
            volume = volume,
            operation = op,
            chunkBytes = 2,
        )
        assertEquals(byteArrayOf(1, 2, 3, 4).toList(), volume.read("/phone.bin", 0, 4).toList())
    }

    @Test
    fun uploadReplaceSucceedsAndRemovesTemps() {
        val volume = MemoryVolume()
        volume.write("/a.bin", byteArrayOf(1), create = true)
        val a = Uri.parse("content://usb.batch.test.doc/a-ok")
        val resolver = RecordingResolver.inputsOnly(
            contents = mapOf(a to byteArrayOf(9, 8, 7)),
            names = mapOf(a to "a.bin"),
        )
        FilesOperations.uploadDocuments(
            resolver = resolver.resolver,
            uris = listOf(a),
            destDir = "/",
            volume = volume,
            operation = DiskOperation("up-replace-ok"),
            chunkBytes = 8,
            conflict = { FilesConflictDecision.ReplaceFile },
        )
        assertEquals(byteArrayOf(9, 8, 7).toList(), volume.read("/a.bin", 0, 3).toList())
        assertTrue(volume.list("/").none { it.name.startsWith(".up-") })
    }

    @Test
    fun uploadReplaceDoesNotDeleteUnownedTempOnExclusiveRace() {
        val volume = object : MemoryVolume() {
            var racedPath: String? = null
            override fun write(
                path: String,
                data: ByteArray,
                offset: Long,
                create: Boolean,
                plannedTotalSize: Long,
                exclusiveCreate: Boolean,
            ) {
                if (racedPath == null && exclusiveCreate && path.contains(".up-t")) {
                    racedPath = path
                    super.write(path, byteArrayOf(42), 0, true, 1, false)
                    error("exclusive create failed: $path already exists")
                }
                super.write(path, data, offset, create, plannedTotalSize, exclusiveCreate)
            }
        }
        volume.write("/a.bin", byteArrayOf(3), create = true)
        val a = Uri.parse("content://usb.batch.test.doc/a-race")
        val resolver = RecordingResolver.inputsOnly(
            contents = mapOf(a to byteArrayOf(1)),
            names = mapOf(a to "a.bin"),
        )
        val op = DiskOperation("up-replace-race")
        assertThrows(Throwable::class.java) {
            FilesOperations.uploadDocuments(
                resolver = resolver.resolver,
                uris = listOf(a),
                destDir = "/",
                volume = volume,
                operation = op,
                chunkBytes = 8,
                conflict = { FilesConflictDecision.ReplaceFile },
            )
        }
        assertEquals(byteArrayOf(3).toList(), volume.read("/a.bin", 0, 1).toList())
        val peer = volume.racedPath!!
        assertEquals(byteArrayOf(42).toList(), volume.read(peer, 0, 1).toList())
        assertTrue(volume.events.none { it == "delete:$peer" })
    }

    @Test
    fun uploadDocumentsSettledDropsCompletedBeforePark() {
        val volume = MemoryVolume()
        volume.write("/b.bin", byteArrayOf(9), create = true)
        val a = Uri.parse("content://usb.batch.test.doc/a")
        val b = Uri.parse("content://usb.batch.test.doc/b")
        val resolver = RecordingResolver.inputsOnly(
            contents = mapOf(a to byteArrayOf(1), b to byteArrayOf(2)),
            names = mapOf(a to "a.bin", b to "b.bin"),
        )
        val remaining = mutableListOf(a.toString(), b.toString())
        val op = DiskOperation("up-settled")
        val thrown = assertThrows(RuntimeException::class.java) {
            FilesOperations.uploadDocuments(
                resolver = resolver.resolver,
                uris = remaining.map(Uri::parse),
                destDir = "/",
                volume = volume,
                operation = op,
                chunkBytes = 8,
                conflict = {
                    if (it.name == "b.bin") throw RuntimeException("park-b")
                    error("unexpected ${it.name}")
                },
                onDocumentSettled = { uri -> remaining.remove(uri.toString()) },
            )
        }
        assertEquals("park-b", thrown.message)
        assertEquals(listOf(b.toString()), remaining)
        assertEquals(byteArrayOf(1).toList(), volume.read("/a.bin", 0, 1).toList())
        assertEquals(OperationState.Partial, op.state)
    }

    @Test
    fun deleteBatchCommitFenceOnlyAfterAllRoots() {
        // Mirrors MainActivity.deleteBatch: mutationAttempted on first delete,
        // commitReached only after the full list succeeds.
        val volume = MemoryVolume()
        volume.write("/a.bin", byteArrayOf(1), create = true)
        volume.write("/b.bin", byteArrayOf(2), create = true)
        val op = DiskOperation("delete-batch")
        FilesOperations.deleteRecursively(volume, "/a.bin", op)
        assertTrue(op.mutationAttempted)
        assertFalse(op.commitReached)
        val inactive = DiskOperation("delete-batch-2", active = { false })
        inactive.mutationAttempted = true // prior root already mutated the batch
        assertThrows(CancellationException::class.java) {
            FilesOperations.deleteRecursively(volume, "/b.bin", inactive)
        }
        // Mid-cancel must not look Completed: commitReached stays false → Partial.
        assertFalse(inactive.commitReached)
        assertEquals(OperationState.Partial, inactive.state)
        assertNotNull(volume.statOrNull("/b.bin"))
    }

    private open class MemoryVolume : UsbFsVolume {
        private data class Node(var isDirectory: Boolean, var bytes: ByteArray = ByteArray(0))

        private val nodes = linkedMapOf<String, Node>("/" to Node(true))
        val events = mutableListOf<String>()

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
            require(nodes[parentKey(p)]?.isDirectory == true) { "missing parent ${parentKey(p)}" }
            nodes[p] = Node(true)
            events += "mkdir:$p"
        }

        override fun delete(path: String) {
            val p = key(path)
            val node = nodes[p] ?: error("missing $p")
            if (node.isDirectory) {
                require(list(p).isEmpty()) { "Directory not empty" }
            }
            nodes.remove(p)
            events += "delete:$p"
        }

        override fun rename(from: String, to: String) {
            val src = key(from)
            val dst = key(to)
            require(nodes[src] != null) { "missing $src" }
            require(nodes[dst] == null) { "exists $dst" }
            require(nodes[parentKey(dst)]?.isDirectory == true) { "missing parent ${parentKey(dst)}" }
            // Move whole subtree when renaming a directory.
            val moving = nodes.keys.filter { it == src || it.startsWith("$src/") }.sortedByDescending { it.length }
            for (old in moving) {
                val node = nodes.remove(old)!!
                val neu = if (old == src) dst else dst + old.removePrefix(src)
                nodes[neu] = node
            }
            events += "rename:$src->$dst"
        }

        override fun read(path: String, offset: Long, length: Int): ByteArray {
            val bytes = nodes.getValue(key(path)).bytes
            val end = minOf(bytes.size, (offset + length).toInt())
            if (offset >= bytes.size) return ByteArray(0)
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
                require(nodes[parentKey(p)]?.isDirectory == true) { "missing parent ${parentKey(p)}" }
                nodes[p] = Node(false, ByteArray(maxOf(plannedTotalSize.toInt().coerceAtLeast(0), data.size)))
            } else {
                if (exclusiveCreate && create) error("exclusive create failed: $p already exists")
                require(!existing.isDirectory) { "is directory $p" }
            }
            val node = nodes.getValue(p)
            val need = offset.toInt() + data.size
            if (node.bytes.size < need) {
                node.bytes = node.bytes.copyOf(need)
            }
            System.arraycopy(data, 0, node.bytes, offset.toInt(), data.size)
            events += "write:$p"
        }


        private fun parentKey(path: String): String {
            if (path == "/") return "/"
            val trimmed = path.trim('/')
            val cut = trimmed.lastIndexOf('/')
            return if (cut < 0) "/" else "/" + trimmed.substring(0, cut)
        }

        override fun sync() {
            events += "sync"
        }

        override fun close() = Unit
    }

    internal open class MemorySafFolder(
        private val onFileCreated: ((Uri) -> Unit)? = null,
    ) : BatchSafFolder {
        private data class Node(val name: String, val isDirectory: Boolean, val parent: Uri?)

        val root: Uri = Uri.parse("content://${RecordingResolver.DOC_AUTHORITY}/root-${nextId()}")
        private val nodes = linkedMapOf(root to Node("root", true, null))
        private val children = linkedMapOf<Uri, MutableList<Uri>>(root to mutableListOf())

        fun child(parent: Uri, name: String): Uri? =
            listChildren(parent).singleOrNull { it.name == name }?.uri

        fun isDirectory(parent: Uri, name: String): Boolean =
            listChildren(parent).single { it.name == name }.isDirectory

        override fun listChildren(parent: Uri): List<SafDocument> =
            children.getValue(parent).map { uri ->
                val node = nodes.getValue(uri)
                SafDocument(uri, node.name, node.isDirectory, if (node.isDirectory) null else 0L)
            }

        override fun createExclusiveFile(parent: Uri, name: String, mimeType: String): Uri {
            require(listChildren(parent).none { it.name == name }) { "exists $name" }
            val uri = Uri.parse("content://${RecordingResolver.DOC_AUTHORITY}/file-${nextId()}")
            nodes[uri] = Node(name, false, parent)
            children.getValue(parent) += uri
            children[uri] = mutableListOf()
            onFileCreated?.invoke(uri)
            return uri
        }

        open override fun createExclusiveSubfolder(parent: Uri, name: String): Uri {
            require(listChildren(parent).none { it.name == name }) { "exists $name" }
            val uri = Uri.parse("content://${RecordingResolver.DOC_AUTHORITY}/dir-${nextId()}")
            nodes[uri] = Node(name, true, parent)
            children.getValue(parent) += uri
            children[uri] = mutableListOf()
            return uri
        }

        override fun deleteDocument(document: Uri): Boolean {
            val node = nodes[document] ?: return false
            val parent = node.parent ?: return false
            children[parent]?.remove(document)
            children.remove(document)
            nodes.remove(document)
            return true
        }

        companion object {
            private val ids = AtomicInteger()
            fun nextId(): Int = ids.incrementAndGet()
        }
    }

    /**
     * Real [ContentResolver] via Robolectric shadows — ContentResolver.open* / query are final.
     * Output streams register when [MemorySafFolder] creates file URIs; inputs/OpenableColumns
     * come from [BatchOpenableProvider] + stream suppliers.
     */
    internal class RecordingResolver(
        contents: Map<Uri, ByteArray> = emptyMap(),
        names: Map<Uri, String> = emptyMap(),
        openFailures: Map<Uri, Throwable> = emptyMap(),
        private val onWrite: (() -> Unit)? = null,
    ) {
        val written: Map<Uri, ByteArray>
            get() = outputFiles.mapValues { (_, file) -> file.readBytes() }
        val resolver: ContentResolver =
            RuntimeEnvironment.getApplication().contentResolver
        private val shadow: ShadowContentResolver = Shadow.extract(resolver)
        private val provider: BatchOpenableProvider =
            Robolectric.setupContentProvider(BatchOpenableProvider::class.java, DOC_AUTHORITY)
        private val outputFiles = linkedMapOf<Uri, java.io.File>()

        init {
            for ((uri, bytes) in contents) {
                seedInput(uri, bytes, names[uri])
            }
            for ((uri, name) in names) {
                if (uri !in contents && uri !in openFailures) {
                    provider.meta[uri] = BatchOpenableProvider.Meta(name, null)
                }
            }
            for ((uri, failure) in openFailures) {
                provider.meta[uri] = BatchOpenableProvider.Meta(names[uri], null)
                shadow.registerInputStreamSupplier(uri) { throw failure }
            }
        }


        fun seedOutput(uri: Uri, bytes: ByteArray) {
            requireNotNull(outputFiles[uri]) { "no output registered for $uri" }.writeBytes(bytes)
        }

        fun trackOutput(uri: Uri, reportedSize: Long? = null) {
            val file = java.io.File.createTempFile("batch-out-", ".bin")
            file.deleteOnExit()
            // Truncate so mode "wt" starts empty even if the temp file had a previous length.
            java.io.FileOutputStream(file).close()
            outputFiles[uri] = file
            provider.outputFiles[uri] = file
            provider.meta[uri] = BatchOpenableProvider.Meta("out.bin", reportedSize)
            provider.onOpenWrite = onWrite
            shadow.registerOutputStreamSupplier(uri) {
                onWrite?.invoke()
                object : java.io.FileOutputStream(file) {
                    override fun flush() {
                        super.flush()
                    }
                }
            }
        }

        private fun seedInput(uri: Uri, bytes: ByteArray, name: String?) {
            provider.meta[uri] = BatchOpenableProvider.Meta(name, bytes.size.toLong())
            shadow.registerInputStreamSupplier(uri) { ByteArrayInputStream(bytes) }
        }

        fun reportSize(uri: Uri, size: Long?) {
            provider.meta[uri] =
                BatchOpenableProvider.Meta(provider.meta[uri]?.displayName, size)
        }

        fun failAfterFirstRead(uri: Uri) {
            shadow.registerInputStreamSupplier(uri) {
                object : java.io.InputStream() {
                    private var readOnce = false
                    override fun read(): Int {
                        if (readOnce) throw IOException("source read failure")
                        readOnce = true
                        return 9
                    }
                    override fun read(b: ByteArray, off: Int, len: Int): Int {
                        if (readOnce) throw IOException("source read failure")
                        readOnce = true
                        b[off] = 9
                        return 1
                    }
                }
            }
        }


        companion object {
            const val DOC_AUTHORITY = "usb.batch.test.doc"

            fun paired(
                contents: Map<Uri, ByteArray> = emptyMap(),
                names: Map<Uri, String> = emptyMap(),
                onWrite: (() -> Unit)? = null,
            ): Pair<MemorySafFolder, RecordingResolver> {
                lateinit var recording: RecordingResolver
                val folder = MemorySafFolder(onFileCreated = { uri -> recording.trackOutput(uri) })
                recording = RecordingResolver(contents = contents, names = names, onWrite = onWrite)
                return folder to recording
            }

            fun inputsOnly(
                contents: Map<Uri, ByteArray> = emptyMap(),
                names: Map<Uri, String> = emptyMap(),
                openFailures: Map<Uri, Throwable> = emptyMap(),
                onWrite: (() -> Unit)? = null,
            ): RecordingResolver = RecordingResolver(contents, names, openFailures, onWrite)
        }
    }

    /** OpenableColumns + openFile provider for upload/download document URIs. */
    class BatchOpenableProvider : ContentProvider() {
        data class Meta(val displayName: String?, val size: Long?)

        val meta = mutableMapOf<Uri, Meta>()
        val outputFiles = mutableMapOf<Uri, java.io.File>()
        var onOpenWrite: (() -> Unit)? = null

        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor? {
            val entry = meta[uri] ?: return null
            if (entry.displayName == null && entry.size == null) return null
            val cols =
                projection?.toList()
                    ?: listOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
            val cursor = MatrixCursor(cols.toTypedArray())
            cursor.addRow(
                cols.map { col ->
                    when (col) {
                        OpenableColumns.DISPLAY_NAME -> entry.displayName
                        OpenableColumns.SIZE -> entry.size
                        else -> null
                    }
                }.toTypedArray(),
            )
            return cursor
        }

        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            val file = outputFiles[uri]
                ?: error("no output file registered for $uri")
            onOpenWrite?.invoke()
            if (mode.contains('t') || (mode.contains('w') && !mode.contains('a'))) {
                java.io.FileOutputStream(file).close()
            }
            return ParcelFileDescriptor.open(file, ParcelFileDescriptor.parseMode(mode))
        }

        override fun getType(uri: Uri): String = "application/octet-stream"

        override fun insert(uri: Uri, values: ContentValues?): Uri? = null

        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 0
    }
}
