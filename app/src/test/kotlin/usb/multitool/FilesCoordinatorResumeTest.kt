package usb.multitool

import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import usb.device.BlockGeometry
import usb.device.FakeBotSession
import usb.device.UsbDisk
import usb.device.UsbExclusiveClaim
import usb.files.AttachmentPin
import usb.files.FilesOperationRunner
import usb.files.FilesVolumeSession
import usb.files.MountedFilesVolume
import usb.files.UsbVolume
import usb.fs.UsbFsDirEntry
import usb.fs.UsbFsVolume
import usb.operation.DiskOperation
import usb.operation.OperationState
import usb.service.OperationHandle
import usb.service.OperationSubmitter
import usb.service.OperationToken
import usb.ui.AppUiState
import usb.ui.DeviceIdentity
import usb.ui.DevicePresence
import usb.ui.FilesConflictDecision
import usb.ui.OperationProgress
import usb.ui.OperationState as UiOperationState
import usb.ui.OperationTitle
import usb.ui.PartitionTab
import usb.ui.UiAttachmentPin
import usb.ui.UiEffect
import usb.ui.UiIntent
import usb.ui.UiMessage
import usb.ui.UiMessageKey

private const val DOCS_AUTHORITY = "usb.resume.docs"
private const val TREE_AUTHORITY = "usb.resume.tree"

/**
 * Park/resume refresh contracts: a resumed batch upload must re-list the Files
 * tab on every terminal outcome, and a resumed folder upload must also report
 * its success status like the initial folder upload does.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class FilesCoordinatorResumeTest {

    private val intents = CopyOnWriteArrayList<UiIntent>()
    private val tokenCounter = AtomicLong(0)

    private val testPin = AttachmentPin(attachGeneration = 1L, deviceKey = "SanDisk#SN-1")
    private val testIdentity = DeviceIdentity(
        label = "SanDisk",
        capacityBytes = 8_000_000_000uL,
        serialNumber = "SN-1",
        attachGeneration = 1L,
    )
    private val partition =
        PartitionTab("part-1", "DATA", readOnly = false, startLba = 2048uL, sectorCount = 1000uL)

    private lateinit var fakeSession: FilesVolumeSession
    private lateinit var runner: FilesOperationRunner
    private var currentState: AppUiState = baseState()

    @Before
    fun setUp() {
        currentState = baseState()
        fakeSession = FilesVolumeSession(
            currentAttachment = { testPin },
            openMounted = { partitionId, writable, _, lease ->
                val disk = UsbDisk(FakeBotSession(), BlockGeometry(512, 64UL), lease = lease)
                val vol = object : UsbFsVolume {
                    override fun list(path: String) = emptyList<UsbFsDirEntry>()
                    override fun stat(path: String) = error("unused")
                    override fun statOrNull(path: String) = null
                    override fun mkdir(path: String) = Unit
                    override fun delete(path: String) = Unit
                    override fun rename(from: String, to: String) = Unit
                    override fun read(path: String, offset: Long, length: Int) = ByteArray(0)
                    override fun write(
                        path: String,
                        data: ByteArray,
                        offset: Long,
                        create: Boolean,
                        plannedTotalSize: Long,
                        exclusiveCreate: Boolean,
                    ) = Unit
                    override fun sync() = Unit
                    override fun close() = Unit
                }
                MountedFilesVolume(partitionId, disk, vol, writable).also {
                    it.bindLease(lease)
                }
            },
            claim = UsbExclusiveClaim(),
        )
        runner = FilesOperationRunner(fakeSession)
    }

    private fun baseState(): AppUiState = AppUiState(
        presence = DevicePresence.Ready,
        device = testIdentity,
        partitions = listOf(partition),
        selectedPartitionId = "part-1",
    )

    private class FakeSubmitter(
        private val coroutineScope: CoroutineScope,
    ) : OperationSubmitter {
        override fun submit(operation: DiskOperation, token: OperationToken): OperationHandle {
            val result = CompletableDeferred<OperationState>()
            coroutineScope.launch {
                try {
                    operation.run()
                    result.complete(OperationState.Completed)
                } catch (e: Throwable) {
                    result.complete(OperationState.Failed(e))
                }
            }
            return object : OperationHandle {
                override val token: OperationToken get() = token
                override val state: OperationState get() = result.getCompleted()
                override suspend fun await(): OperationState = result.await()
                override fun cancel() {
                    result.complete(OperationState.Cancelled)
                }
            }
        }
    }

    private fun coordinator(
        volume: UsbVolume,
        submitter: OperationSubmitter,
        resolver: ContentResolver,
        coroutineScope: CoroutineScope,
    ): FilesCoordinator = FilesCoordinator(
        scope = coroutineScope,
        volume = volume,
        runner = runner,
        submitter = submitter,
        pin = { testPin },
        state = { currentState },
        intents = { intents += it },
        log = { },
        onHandleStarted = { _, _ -> },
        onHandleFinished = { },
        resolver = { resolver },
        nextToken = { OperationToken(tokenCounter.incrementAndGet()) },
    )

    /** Makes the next submission the token the resumed operation checks for onSuccess. */
    private fun expectResumeToken(nextTokenValue: Long) {
        currentState = baseState().copy(
            operation = OperationProgress(
                state = UiOperationState.Running,
                title = OperationTitle.UploadBatch(1),
                token = OperationToken(nextTokenValue),
            ),
        )
    }

    private fun uploadedFileStatuses(): List<UiMessage.Key> =
        intents.filterIsInstance<UiIntent.Status>().mapNotNull { it.message as? UiMessage.Key }
            .filter { it.key == UiMessageKey.UploadedFile }

    @Test
    fun resumedDocsUploadRefreshesFilesOnTerminal() = runTest {
        val volume = ResumeUsbVolume().apply { fs.seedFile("/a.bin", byteArrayOf(1, 2, 3)) }
        val docsProvider =
            Robolectric.setupContentProvider(ResumeDocsProvider::class.java, DOCS_AUTHORITY)
        val docUri = Uri.parse("content://$DOCS_AUTHORITY/a")
        docsProvider.names[docUri] = "a.bin"
        val resolver = RuntimeEnvironment.getApplication().contentResolver
        val coord = coordinator(volume, FakeSubmitter(this), resolver, this)

        coord.uploadBatchDocs(
            UiEffect.UploadBatchDocs(
                directory = "/",
                uris = listOf(docUri.toString()),
                attachment = UiAttachmentPin(testIdentity, partition),
            ),
        )
        testScheduler.advanceUntilIdle()
        assertTrue(
            "initial upload must park on the conflict",
            intents.any { it is UiIntent.FilesBatchConflict },
        )

        intents.clear()
        expectResumeToken(nextTokenValue = 2L)
        coord.continueBatch(FilesConflictDecision.Skip)
        testScheduler.advanceUntilIdle()

        assertTrue(
            "resumed upload must refresh the listing on terminal",
            intents.contains(UiIntent.RefreshFiles),
        )
        assertEquals(1, uploadedFileStatuses().size)
        assertEquals(listOf("1", "/"), uploadedFileStatuses().single().args)
        assertEquals(
            byteArrayOf(1, 2, 3).toList(),
            volume.fs.read("/a.bin", 0, 3).toList(),
        )
    }

    @Test
    fun resumedFolderUploadReportsSuccessAndRefreshesFiles() = runTest {
        val volume = ResumeUsbVolume().apply { fs.seedFile("/picked/a.bin", byteArrayOf(1)) }
        val treeProvider =
            Robolectric.setupContentProvider(ResumeTreeProvider::class.java, TREE_AUTHORITY)
        treeProvider.docs["root"] =
            ResumeTreeProvider.Doc(name = "picked", isDirectory = true, size = 0L, parentId = null)
        treeProvider.docs["a1"] =
            ResumeTreeProvider.Doc(name = "a.bin", isDirectory = false, size = 4L, parentId = "root")
        val resolver = RuntimeEnvironment.getApplication().contentResolver
        val treeUri = DocumentsContract.buildTreeDocumentUri(TREE_AUTHORITY, "root")
        val coord = coordinator(volume, FakeSubmitter(this), resolver, this)

        coord.uploadBatchFolder(
            UiEffect.UploadFolderBatch(
                treeUri = treeUri.toString(),
                directory = "/",
                attachment = UiAttachmentPin(testIdentity, partition),
            ),
        )
        testScheduler.advanceUntilIdle()
        assertTrue(
            "initial folder upload must park on the conflict",
            intents.any { it is UiIntent.FilesBatchConflict },
        )
        assertTrue(
            "a park is not a success",
            uploadedFileStatuses().isEmpty(),
        )

        intents.clear()
        expectResumeToken(nextTokenValue = 2L)
        coord.continueBatch(FilesConflictDecision.Skip)
        testScheduler.advanceUntilIdle()

        assertTrue(
            "resumed folder upload must refresh the listing on success",
            intents.contains(UiIntent.RefreshFiles),
        )
        assertEquals(1, uploadedFileStatuses().size)
        assertEquals(listOf("1", "/"), uploadedFileStatuses().single().args)
        assertEquals(byteArrayOf(1).toList(), volume.fs.read("/picked/a.bin", 0, 1).toList())
    }

    /** Minimal in-memory USB volume: just the surface the Skip-resume paths touch. */
    private class ResumeVolume : UsbFsVolume {
        private val dirs = mutableSetOf("/")
        private val files = mutableMapOf<String, ByteArray>()

        fun seedFile(path: String, bytes: ByteArray) {
            files[path] = bytes
            path.substringBeforeLast('/', missingDelimiterValue = "").takeIf { it.isNotEmpty() }
                ?.let { dirs += it }
        }

        private fun entry(path: String): UsbFsDirEntry = UsbFsDirEntry(
            name = path.substringAfterLast('/'),
            isDirectory = path in dirs,
            size = files[path]?.size?.toLong() ?: 0L,
        )

        override fun list(path: String): List<UsbFsDirEntry> =
            (dirs + files.keys).filter { it != path && it.substringBeforeLast('/') == path }
                .map { entry(it) }

        override fun stat(path: String): UsbFsDirEntry = statOrNull(path) ?: error("no entry: $path")

        override fun statOrNull(path: String): UsbFsDirEntry? =
            if (path in files || path in dirs) entry(path) else null

        override fun mkdir(path: String) {
            dirs += path
        }

        override fun delete(path: String) {
            files.remove(path)
            dirs.remove(path)
        }

        override fun rename(from: String, to: String) {
            files.remove(from)?.let { files[to] = it }
            if (from in dirs) {
                dirs.remove(from)
                dirs += to
            }
        }

        override fun read(path: String, offset: Long, length: Int): ByteArray {
            val data = files[path] ?: return ByteArray(0)
            if (offset >= data.size) return ByteArray(0)
            val end = minOf(data.size.toLong(), offset + length).toInt()
            return data.copyOfRange(offset.toInt(), end)
        }

        override fun write(
            path: String,
            data: ByteArray,
            offset: Long,
            create: Boolean,
            plannedTotalSize: Long,
            exclusiveCreate: Boolean,
        ) {
            val current = files[path] ?: ByteArray(0)
            val end = (offset + data.size).toInt()
            val merged = if (current.size < end) current + ByteArray(end - current.size) else current.copyOf()
            data.copyInto(merged, offset.toInt())
            files[path] = merged
        }

        override fun sync() = Unit
        override fun close() = Unit
    }

    private class ResumeUsbVolume : UsbVolume {
        val fs = ResumeVolume()

        override fun read(pin: AttachmentPin?, partitionId: String): UsbFsVolume = fs

        override fun <T> write(
            pin: AttachmentPin?,
            partitionId: String,
            operation: DiskOperation,
            body: (UsbFsVolume) -> T,
        ): T = body(fs)
    }

    /** OpenableColumns meta for picked documents (display name lookup only on these paths). */
    class ResumeDocsProvider : ContentProvider() {
        val names = mutableMapOf<Uri, String>()

        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor? {
            val name = names[uri] ?: return null
            val cols =
                projection?.toList()
                    ?: listOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
            val cursor = MatrixCursor(cols.toTypedArray())
            cursor.addRow(
                cols.map { col ->
                    when (col) {
                        OpenableColumns.DISPLAY_NAME -> name
                        OpenableColumns.SIZE -> 0L
                        else -> null
                    }
                },
            )
            return cursor
        }

        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor =
            error("read-only meta provider")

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

    /**
     * Plain provider answering DocumentsContract tree URIs: document queries by last
     * segment, child listings when the path contains the children segment. Rows follow
     * the requested projection order, like a conforming DocumentsProvider.
     */
    class ResumeTreeProvider : ContentProvider() {
        data class Doc(
            val name: String,
            val isDirectory: Boolean,
            val size: Long,
            val parentId: String?,
        )

        val docs = mutableMapOf<String, Doc>()

        override fun onCreate(): Boolean = true

        private fun valueFor(column: String, id: String, doc: Doc): Any? = when (column) {
            DocumentsContract.Document.COLUMN_DOCUMENT_ID -> id
            DocumentsContract.Document.COLUMN_DISPLAY_NAME -> doc.name
            DocumentsContract.Document.COLUMN_MIME_TYPE ->
                if (doc.isDirectory) {
                    DocumentsContract.Document.MIME_TYPE_DIR
                } else {
                    "application/octet-stream"
                }
            DocumentsContract.Document.COLUMN_SIZE -> doc.size
            OpenableColumns.DISPLAY_NAME -> doc.name
            OpenableColumns.SIZE -> doc.size
            else -> null
        }

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor? {
            val segments = uri.pathSegments
            val cols =
                projection?.toList()
                    ?: listOf(
                        DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                        DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                        DocumentsContract.Document.COLUMN_MIME_TYPE,
                        DocumentsContract.Document.COLUMN_SIZE,
                    )
            val cursor = MatrixCursor(cols.toTypedArray())
            if ("children" in segments) {
                val parentId = segments.last()
                docs.entries
                    .filter { it.value.parentId == parentId }
                    .forEach { (id, doc) -> cursor.addRow(cols.map { valueFor(it, id, doc) }) }
            } else {
                val id = segments.lastOrNull() ?: return null
                val doc = docs[id] ?: return null
                cursor.addRow(cols.map { valueFor(it, id, doc) })
            }
            return cursor
        }

        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor =
            error("read-only tree provider")

        override fun getType(uri: Uri): String =
            if (uri.pathSegments.lastOrNull() == "root") {
                DocumentsContract.Document.MIME_TYPE_DIR
            } else {
                "application/octet-stream"
            }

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
