package usb.multitool

import android.content.ContentResolver
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import usb.device.BlockGeometry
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
import usb.device.FakeBotSession
import usb.ui.AppUiState
import usb.ui.DeviceIdentity
import usb.ui.DevicePresence
import usb.ui.FilesBatchItem
import usb.ui.FilesBatchSelection
import usb.ui.FilesListingState
import usb.ui.FilesUiState
import usb.ui.PartitionTab
import usb.ui.UiIntent
import usb.ui.UiMessage
import usb.ui.UiMessageKey

@OptIn(ExperimentalCoroutinesApi::class)
class FilesCoordinatorTest {

    private val testDispatcher = StandardTestDispatcher()
    private val scope = TestScope(testDispatcher)
    private val intents = CopyOnWriteArrayList<UiIntent>()
    private val logs = CopyOnWriteArrayList<String>()
    private val startedHandles = CopyOnWriteArrayList<Pair<OperationHandle, Boolean>>()
    private val finishedHandles = CopyOnWriteArrayList<OperationHandle>()
    private val tokenCounter = AtomicLong(100)

    private val testPin = AttachmentPin(attachGeneration = 1L, deviceKey = "SanDisk#SN-1")
    private val testIdentity = DeviceIdentity(
        label = "SanDisk",
        capacityBytes = 8_000_000_000uL,
        serialNumber = "SN-1",
        attachGeneration = 1L,
    )

    private lateinit var fakeSession: FilesVolumeSession
    private lateinit var runner: FilesOperationRunner

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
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

    @After
    fun tearDown() {
        scope.cancel()
        Dispatchers.resetMain()
    }

    private class FakeUsbVolume : UsbVolume {
        var lastReadPin: AttachmentPin? = null
        var lastReadPartitionId: String? = null
        var lastWritePin: AttachmentPin? = null
        var lastWritePartitionId: String? = null

        val entriesToList = mutableListOf<UsbFsDirEntry>()

        override fun read(pin: AttachmentPin?, partitionId: String): UsbFsVolume {
            lastReadPin = pin
            lastReadPartitionId = partitionId
            return object : UsbFsVolume {
                override fun list(path: String): List<UsbFsDirEntry> = entriesToList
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
        }

        override fun <T> write(
            pin: AttachmentPin?,
            partitionId: String,
            operation: DiskOperation,
            body: (UsbFsVolume) -> T,
        ): T {
            lastWritePin = pin
            lastWritePartitionId = partitionId
            val dummyVolume = object : UsbFsVolume {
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
            return body(dummyVolume)
        }
    }

    /** Volume whose (single) list call blocks until [release], so a running search holds the session lock deterministically. */
    private class BlockingListVolume(
        private val entered: CountDownLatch,
        private val release: CountDownLatch,
    ) : UsbVolume {
        override fun read(pin: AttachmentPin?, partitionId: String): UsbFsVolume =
            object : UsbFsVolume {
                override fun list(path: String): List<UsbFsDirEntry> {
                    entered.countDown()
                    release.await(15, TimeUnit.SECONDS)
                    return listOf(
                        UsbFsDirEntry(name = "needle.txt", isDirectory = false, size = 7L),
                    )
                }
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

        override fun <T> write(
            pin: AttachmentPin?,
            partitionId: String,
            operation: DiskOperation,
            body: (UsbFsVolume) -> T,
        ): T = error("search is read-only")
    }

    private class FakeSubmitter(
        private val coroutineScope: CoroutineScope,
    ) : OperationSubmitter {
        val submitted = mutableListOf<Pair<DiskOperation, OperationToken>>()
        var runSynchronously = true

        override fun submit(operation: DiskOperation, token: OperationToken): OperationHandle {
            submitted += operation to token
            val result = CompletableDeferred<OperationState>()
            if (runSynchronously) {
                coroutineScope.launch {
                    try {
                        operation.run()
                        result.complete(OperationState.Completed)
                    } catch (e: Throwable) {
                        result.complete(OperationState.Failed(e))
                    }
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
        stateProvider: () -> AppUiState,
        contentResolver: ContentResolver? = null,
        coroutineScope: CoroutineScope = scope,
        onIntent: (UiIntent) -> Unit = {},
    ): FilesCoordinator = FilesCoordinator(
        scope = coroutineScope,
        volume = volume,
        runner = runner,
        submitter = submitter,
        pin = { testPin },
        state = stateProvider,
        intents = {
            intents += it
            onIntent(it)
        },
        log = { logs += it },
        onHandleStarted = { handle, makeCurrent -> startedHandles += handle to makeCurrent },
        onHandleFinished = { handle -> finishedHandles += handle },
        resolver = { contentResolver ?: error("resolver not needed in this test") },
        nextToken = { OperationToken(tokenCounter.incrementAndGet()) },
    )

    @Test
    fun listSuccessPostsFilesListed() = runTest {
        val volume = FakeUsbVolume()
        volume.entriesToList += UsbFsDirEntry(
            name = "file.txt",
            isDirectory = false,
            size = 1234L,
        )
        val submitter = FakeSubmitter(this)

        var currentState = AppUiState(
            presence = DevicePresence.Ready,
            device = testIdentity,
            selectedPartitionId = "part-1",
            filesScreen = FilesUiState(
                filesListGeneration = 5L,
            )
        )

        val coord = coordinator(
            volume = volume,
            submitter = submitter,
            stateProvider = { currentState },
        )

        coord.list("/docs")
        testScheduler.advanceUntilIdle()

        assertEquals(1, submitter.submitted.size)
        assertEquals("part-1", volume.lastReadPartitionId)
        assertEquals(testPin, volume.lastReadPin)

        val listed = intents.filterIsInstance<UiIntent.FilesListed>()
        assertEquals(1, listed.size)
        assertEquals("/docs", listed[0].path)
        assertEquals(1, listed[0].files.size)
        assertEquals("file.txt", listed[0].files[0].name)
        assertFalse(listed[0].files[0].isDirectory)
        assertEquals(1234uL, listed[0].files[0].sizeBytes)
        assertEquals(5L, listed[0].generation)
        assertEquals("part-1", listed[0].partitionId)
    }

    private fun searchState(): AppUiState = AppUiState(
        presence = DevicePresence.Ready,
        device = testIdentity,
        selectedPartitionId = "part-1",
        filesScreen = FilesUiState(filesListGeneration = 5L),
    )

    @Test
    fun searchHoldsSessionLockSoCloseCannotInterleave() = runTest {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val published = CountDownLatch(1)
        // Real dispatcher: wait on publication latches instead of pumping the
        // test scheduler, which cannot observe resumption from Dispatchers.IO.
        val realScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val coord = coordinator(
            volume = BlockingListVolume(entered, release),
            submitter = FakeSubmitter(this),
            stateProvider = { searchState() },
            coroutineScope = realScope,
            onIntent = { if (it is UiIntent.FilesSearchResults) published.countDown() },
        )
        try {
            coord.search("needle", "/")
            // Search is inside list() on Dispatchers.IO under the session lock.
            assertTrue("search reached list()", entered.await(10, TimeUnit.SECONDS))
            // A second lock consumer (close/openAfterCloseClaimed take withLock)
            // cannot sneak in; the non-blocking entry refuses instead.
            assertNull(fakeSession.withLockOrNull { "acquired" })

            val closeDone = CountDownLatch(1)
            val closeThread = Thread {
                fakeSession.close()
                closeDone.countDown()
            }
            closeThread.start()
            // Deterministic: close() cannot complete while the blocked search
            // holds the lock, regardless of whether the thread reached lock().
            assertEquals(1L, closeDone.count)
            release.countDown()
            closeThread.join(10_000)
            assertFalse(closeThread.isAlive)
            assertEquals(0L, closeDone.count)

            assertTrue(
                "search publishes its result after the lock is released",
                published.await(10, TimeUnit.SECONDS),
            )
            val results = intents.filterIsInstance<UiIntent.FilesSearchResults>()
            assertEquals(1, results.size)
            assertEquals(listOf("needle.txt"), results[0].hits.map { it.entry.name })
            assertFalse("single hit under every limit is not truncated", results[0].truncated)
            assertTrue(intents.filterIsInstance<UiIntent.Status>().isEmpty())
        } finally {
            release.countDown()
            realScope.cancel()
        }
    }

    @Test
    fun searchRefusesQuietlyWithEmptyResultWhenSessionBusy() = runTest {
        val holderEntered = CountDownLatch(1)
        val holderRelease = CountDownLatch(1)
        val published = CountDownLatch(1)
        val holder = Thread {
            fakeSession.withLock {
                holderEntered.countDown()
                holderRelease.await(15, TimeUnit.SECONDS)
            }
        }
        val realScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val volume = FakeUsbVolume().apply {
            entriesToList += UsbFsDirEntry(name = "needle.txt", isDirectory = false, size = 7L)
        }
        holder.start()
        try {
            assertTrue(holderEntered.await(10, TimeUnit.SECONDS))
            val coord = coordinator(
                volume = volume,
                submitter = FakeSubmitter(this),
                stateProvider = { searchState() },
                coroutineScope = realScope,
                onIntent = { if (it is UiIntent.FilesSearchResults) published.countDown() },
            )
            coord.search("needle", "/")

            assertTrue(
                "busy lock still publishes the quiet result",
                published.await(10, TimeUnit.SECONDS),
            )
            val results = intents.filterIsInstance<UiIntent.FilesSearchResults>()
            assertEquals(1, results.size)
            // The volume holds a matching entry, so non-empty hits would prove
            // the scan read it without taking the session lock.
            assertTrue("busy lock => empty hits", results[0].hits.isEmpty())
            assertFalse("quiet refusal is not a truncated scan", results[0].truncated)
            assertTrue(
                "quiet refusal publishes no error status",
                intents.filterIsInstance<UiIntent.Status>().isEmpty(),
            )
        } finally {
            holderRelease.countDown()
            holder.join(10_000)
            realScope.cancel()
        }
    }

    @Test
    fun searchAfterCancelWaitsForPredecessorLockAndPublishesNewQuery() = runTest {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val published = CountDownLatch(1)
        val realScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val coord = coordinator(
            volume = BlockingListVolume(entered, release),
            submitter = FakeSubmitter(this),
            stateProvider = { searchState() },
            coroutineScope = realScope,
            onIntent = { if (it is UiIntent.FilesSearchResults) published.countDown() },
        )
        try {
            coord.search("old", "/")
            assertTrue("first search reached list()", entered.await(10, TimeUnit.SECONDS))
            // New query cancels the blocked predecessor; the replacement must wait
            // for the predecessor to release the session lock instead of failing
            // its try-lock and publishing a false empty result for the new query.
            coord.search("needle", "/")
            release.countDown()
            assertTrue(
                "replacement search publishes after predecessor releases lock",
                published.await(10, TimeUnit.SECONDS),
            )
            val results = intents.filterIsInstance<UiIntent.FilesSearchResults>()
            assertEquals(1, results.size)
            assertEquals("needle", results[0].query)
            assertEquals(listOf("needle.txt"), results[0].hits.map { it.entry.name })
        } finally {
            release.countDown()
            realScope.cancel()
        }
    }

    @Test
    fun searchChainCancelledMidWaitDoesNotPublishFalseEmptyResult() = runTest {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val published = CountDownLatch(1)
        val realScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val coord = coordinator(
            volume = BlockingListVolume(entered, release),
            submitter = FakeSubmitter(this),
            stateProvider = { searchState() },
            coroutineScope = realScope,
            onIntent = { if (it is UiIntent.FilesSearchResults) published.countDown() },
        )
        try {
            coord.search("first", "/")
            assertTrue("first search reached list()", entered.await(10, TimeUnit.SECONDS))
            // Second and third queries issue rapid cancellations while the first
            // scan is still blocked in list(): the third must still wait for the
            // blocked scan instead of try-locking and publishing an empty result.
            coord.search("second", "/")
            coord.search("needle", "/")
            release.countDown()
            assertTrue(
                "third search publishes after the blocked scan releases the lock",
                published.await(10, TimeUnit.SECONDS),
            )
            val results = intents.filterIsInstance<UiIntent.FilesSearchResults>()
            assertEquals(1, results.size)
            assertEquals("needle", results[0].query)
            assertEquals(listOf("needle.txt"), results[0].hits.map { it.entry.name })
        } finally {
            release.countDown()
            realScope.cancel()
        }
    }

    @Test
    fun searchOverHitCapPublishesCappedHitsAndLimitedJournalLine() = runTest {
        val published = CountDownLatch(1)
        val realScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val volume = FakeUsbVolume().apply {
            entriesToList += (1..105).map { index ->
                UsbFsDirEntry(name = "needle-$index.txt", isDirectory = false, size = 1L)
            }
        }
        val cappedState = AppUiState(
            presence = DevicePresence.Ready,
            device = testIdentity,
            selectedPartitionId = "part-1",
            filesScreen = FilesUiState(
                filesListGeneration = 5L,
                filesSearchQuery = "needle",
                filesSearchRoot = "/",
            ),
        )
        val coord = coordinator(
            volume = volume,
            submitter = FakeSubmitter(this),
            stateProvider = { cappedState },
            coroutineScope = realScope,
            onIntent = { if (it is UiIntent.AppendLog) published.countDown() },
        )
        try {
            coord.search("needle", "/")

            assertTrue(
                "truncated search appends its limited journal line",
                published.await(10, TimeUnit.SECONDS),
            )
            val results = intents.filterIsInstance<UiIntent.FilesSearchResults>()
            assertEquals(1, results.size)
            assertEquals(100, results[0].hits.size)
            assertTrue("hit cap with unscanned entries is truncated", results[0].truncated)
            val lines = intents.filterIsInstance<UiIntent.AppendLog>().map { it.line }
            assertEquals(1, lines.size)
            assertTrue(
                "limited line keeps the timestamped logLine format, was: ${lines.single()}",
                lines.single().matches(
                    Regex(
                        "\\[\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}\\] " +
                            "Search limited to 100 matches / 200 folders for \"needle\"",
                    ),
                ),
            )
        } finally {
            realScope.cancel()
        }
    }

    @Test
    fun truncatedSearchLogRequiresFreshListGeneration() = runTest {
        val resultsPublished = CountDownLatch(1)
        val realScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val volume = FakeUsbVolume().apply {
            entriesToList += (1..105).map { index ->
                UsbFsDirEntry(name = "needle-$index.txt", isDirectory = false, size = 1L)
            }
        }
        var current = AppUiState(
            presence = DevicePresence.Ready,
            device = testIdentity,
            selectedPartitionId = "part-1",
            filesScreen = FilesUiState(
                filesListGeneration = 5L,
                filesSearchQuery = "needle",
                filesSearchRoot = "/",
            ),
        )
        val coord = coordinator(
            volume = volume,
            submitter = FakeSubmitter(this),
            stateProvider = { current },
            coroutineScope = realScope,
            onIntent = { intent ->
                if (intent is UiIntent.FilesSearchResults) {
                    // A refresh bumps the list generation while the truncated scan
                    // is finishing: the stale limited line must be dropped too.
                    current = current.copy(
                        filesScreen = current.filesScreen.copy(filesListGeneration = 6L),
                    )
                    resultsPublished.countDown()
                }
            },
        )
        try {
            coord.search("needle", "/")
            assertTrue("results published", resultsPublished.await(10, TimeUnit.SECONDS))
            realScope.coroutineContext.job.children.toList().forEach { it.join() }
            assertTrue(
                "stale truncated scan must not append a limited journal line",
                intents.filterIsInstance<UiIntent.AppendLog>().isEmpty(),
            )
        } finally {
            realScope.cancel()
        }
    }

    @Test
    fun searchCappedByMatchingDirectoryAtLastIndexStillReportsTruncation() = runTest {
        val logged = CountDownLatch(1)
        val realScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val volume = FakeUsbVolume().apply {
            entriesToList += (1..99).map { index ->
                UsbFsDirEntry(name = "needle-$index.txt", isDirectory = false, size = 1L)
            }
            entriesToList += UsbFsDirEntry(name = "needle-dir", isDirectory = true, size = 0L)
        }
        val cappedState = AppUiState(
            presence = DevicePresence.Ready,
            device = testIdentity,
            selectedPartitionId = "part-1",
            filesScreen = FilesUiState(
                filesListGeneration = 5L,
                filesSearchQuery = "needle",
                filesSearchRoot = "/",
            ),
        )
        val coord = coordinator(
            volume = volume,
            submitter = FakeSubmitter(this),
            stateProvider = { cappedState },
            coroutineScope = realScope,
            onIntent = { if (it is UiIntent.AppendLog) logged.countDown() },
        )
        try {
            coord.search("needle", "/")
            assertTrue(
                "100th hit being a directory still leaves its subtree unscanned",
                logged.await(10, TimeUnit.SECONDS),
            )
            assertEquals(100, intents.filterIsInstance<UiIntent.FilesSearchResults>().single().hits.size)
            assertTrue(
                intents.filterIsInstance<UiIntent.FilesSearchResults>().single().truncated,
            )
            assertEquals(1, intents.filterIsInstance<UiIntent.AppendLog>().size)
        } finally {
            realScope.cancel()
        }
    }

    @Test
    fun deleteBatchMismatchSubmitsNothing() = runTest {
        val volume = FakeUsbVolume()
        val submitter = FakeSubmitter(this)

        // State has different partition or listing not loaded
        val currentState = AppUiState(
            presence = DevicePresence.Ready,
            device = testIdentity,
            selectedPartitionId = "part-1",
            filesScreen = FilesUiState(
                filesListingState = FilesListingState.Loaded,
                files = emptyList(),
                // item not in files -> matches() returns false
                           currentPath = "/",
            )
        )

        val coord = coordinator(
            volume = volume,
            submitter = submitter,
            stateProvider = { currentState },
        )

        val selection = FilesBatchSelection(
            directory = "/",
            items = listOf(
                FilesBatchItem(name = "gone.txt", isDirectory = false, sizeBytes = 10uL),
            ),
            identity = testIdentity.identity,
            attachGeneration = testIdentity.attachGeneration,
            partitionId = "part-1",
            startLba = 2048uL,
            sectorCount = 1000uL,
        )

        coord.deleteBatch(selection)
        testScheduler.advanceUntilIdle()

        // Batch did not match -> must submit nothing and post FilesPickTargetInvalid
        assertTrue(submitter.submitted.isEmpty())
        val statusIntents = intents.filterIsInstance<UiIntent.Status>()
        assertEquals(1, statusIntents.size)
        val msg = statusIntents[0].message as UiMessage.Key
        assertEquals(UiMessageKey.FilesPickTargetInvalid, msg.key)
    }
}
