package usb.multitool

import android.hardware.usb.UsbDevice
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import usb.device.BlockGeometry
import usb.device.FakeBotSession
import usb.device.UsbDisk
import usb.device.UsbExclusiveClaim
import usb.fs.FilesystemId
import usb.operation.DiskOperation
import usb.operation.OperationState
import usb.partition.PartitionEditor
import usb.partition.PartitionTable
import usb.partition.PartitionType
import usb.partition.PartitionWriter
import usb.service.DiskWorkAccess
import usb.service.OperationHandle
import usb.service.OperationToken
import usb.ui.AppUiState
import usb.ui.DestructiveAction
import usb.ui.DestructiveConfirmation
import usb.ui.DeviceIdentity
import usb.ui.OperationProgress
import usb.ui.OperationState as UiOperationState
import usb.ui.OperationTitle
import usb.ui.UiEffect
import usb.ui.UiIntent

/**
 * Pins two coordinator contracts without a real device or native engines:
 *
 * 1. FORMAT_PARTITION writes the *confirmed* volume label (an over-long EXT
 *    label is refused by Formatter validation, before any native mkfs — the
 *    refusal message carrying the label proves the value reached format()).
 * 2. Worker-time guards read live state(): a GPT backup selection changed
 *    after submit (but before the queued run executes) refuses the restore,
 *    while the bytes themselves still come from the confirmed snapshot URI.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class DestructiveOperationCoordinatorTest {

    private val testScope = TestScope(StandardTestDispatcher())
    private val intents = mutableListOf<usb.ui.UiIntent>()

    @After
    fun tearDown() {
        testScope.cancel()
    }

    /** Records submitted operations without running them; the test drives run(). */
    private class RecordingDiskAccess : DiskWorkAccess {
        val submitted = mutableListOf<DiskOperation>()

        override val usbClaim: UsbExclusiveClaim = UsbExclusiveClaim()

        override fun submit(operation: DiskOperation, token: OperationToken): OperationHandle {
            submitted += operation
            val result = CompletableDeferred<OperationState>()
            return object : OperationHandle {
                override val token: OperationToken get() = token

                override val state: OperationState
                    get() = if (result.isCompleted) result.getCompleted() else OperationState.Queued

                override suspend fun await(): OperationState = result.await()

                override fun cancel() {
                    result.complete(OperationState.Cancelled)
                }
            }
        }

        override fun onConnected(deviceId: String?) = Unit

        override fun onDisconnected() = Unit

        override fun hasOutstandingWork(): Boolean = false
    }

    private val sectorCount = 16_384UL
    private val identity = DeviceIdentity(
        label = "SanDisk",
        capacityBytes = 512uL * 16_384uL,
        serialNumber = "SN-1",
        attachGeneration = 1L,
    )

    /** A BOT-fake disk with a zeroed sector 0 (blank MBR). */
    private fun fakeDisk(): UsbDisk {
        val bot = FakeBotSession()
        bot.putSector(0UL, ByteArray(512))
        return UsbDisk(bot, BlockGeometry(512, sectorCount))
    }

    /** Like [RecordingDiskAccess] but the handle reports Running and never completes. */
    private class RunningDiskAccess : DiskWorkAccess {
        val submitted = mutableListOf<DiskOperation>()

        override val usbClaim: UsbExclusiveClaim = UsbExclusiveClaim()

        override fun submit(operation: DiskOperation, token: OperationToken): OperationHandle {
            submitted += operation
            val result = CompletableDeferred<OperationState>()
            return object : OperationHandle {
                override val token: OperationToken get() = token

                override val state: OperationState get() = OperationState.Running

                override suspend fun await(): OperationState = result.await()

                override fun cancel() {
                    result.complete(OperationState.Cancelled)
                }
            }
        }

        override fun onConnected(deviceId: String?) = Unit

        override fun onDisconnected() = Unit

        override fun hasOutstandingWork(): Boolean = false
    }

    private fun coordinatorFor(
        disk: UsbDisk,
        diskAccess: DiskWorkAccess,
        publishProgress: (OperationProgress) -> Unit = {},
        state: () -> AppUiState,
    ): DestructiveOperationCoordinator {
        val device = mockk<UsbDevice>(relaxed = true)
        return DestructiveOperationCoordinator(
            application = RuntimeEnvironment.getApplication(),
            scope = testScope,
            state = state,
            attachGeneration = { identity.attachGeneration },
            openRawDisk = { UsbOpenBoundary.RawUsbSession(disk, device) },
            intents = { intents += it },
            disk = diskAccess,
            publishProgress = publishProgress,
            logLine = { it },
            nextToken = { OperationToken(9_001L) },
            activeHandle = { null },
            setActiveHandle = {},
            activeHandles = mutableSetOf(),
            refreshPartitions = {},
            readBlob = { _, _ -> ByteArray(0) },
            readText = { _, _ -> "" },
            contentInfo = { _, _ -> null to null },
            contentLastModified = { _, _ -> null },
            backupDirectory = {
                java.nio.file.Files.createTempDirectory("destructive-coordinator-test").toFile()
            },
            timestamp = { "20270101-000000" },
            ventoyAssets = { error("unused in this test") },
            settingsSuffix = { _, _ -> "" },
        )
    }

    private fun runRecorded(diskAccess: RecordingDiskAccess): Throwable? {
        testScope.testScheduler.runCurrent()
        assertTrue(diskAccess.submitted.isNotEmpty())
        val op = diskAccess.submitted.single()
        return runBlocking {
            try {
                op.run()
                null
            } catch (failure: Throwable) {
                failure
            }
        }
    }

    @Test
    fun formatPartitionPassesConfirmedVolumeLabelToFormatter() {
        val disk = fakeDisk()
        val blank = PartitionTable.read(disk)
        val committed = PartitionWriter.commit(
            disk,
            PartitionEditor.create(blank, size = 1024UL, type = PartitionType.BASIC),
        )
        val partition = committed.partitions.single()

        val diskAccess = RecordingDiskAccess()
        val coordinator = coordinatorFor(disk, diskAccess) {
            AppUiState(device = identity)
        }
        coordinator.run(
            UiEffect.SubmitDestructive(
                action = DestructiveAction.FORMAT_PARTITION,
                confirmation = DestructiveConfirmation(
                    action = DestructiveAction.FORMAT_PARTITION,
                    identity = identity,
                    formatId = FilesystemId.EXT,
                    partitionStartLba = partition.startLba,
                    partitionSectorCount = partition.sectorCount,
                    // 20 bytes > EXT's 15-byte label ceiling: format() must
                    // refuse it by name before touching the native engine.
                    volumeLabel = "LABEL-LONGER-THAN-15",
                ),
            ),
        )

        val failure = runRecorded(diskAccess)
        assertNotNull("invalid confirmed label must be refused", failure)
        assertTrue(
            "refusal must name the confirmed label, was: ${failure?.message}",
            failure?.message.orEmpty().contains("LABEL-LONGER-THAN-15"),
        )
    }

    @Test
    fun gptRestoreRefusesWhenLiveBackupSelectionChangedAfterSubmit() {
        val disk = fakeDisk()
        val diskAccess = RecordingDiskAccess()
        var currentState = AppUiState(
            device = identity,
            backupUri = "content://backup/gpt.bin",
        )
        val coordinator = coordinatorFor(disk, diskAccess) { currentState }
        coordinator.run(
            UiEffect.SubmitDestructive(
                action = DestructiveAction.GPT_RESTORE,
                confirmation = DestructiveConfirmation(
                    action = DestructiveAction.GPT_RESTORE,
                    identity = identity,
                    gptBackupUri = "content://backup/gpt.bin",
                ),
            ),
        )
        // The pick changes after submit but before the queued run executes;
        // the worker must see the live selection, not the submit snapshot.
        currentState = currentState.copy(backupUri = "content://backup/other.bin")

        val failure = runRecorded(diskAccess)
        assertNotNull("changed live selection must refuse the restore", failure)
        assertTrue(
            "refusal must say the URI changed, was: ${failure?.message}",
            failure?.message.orEmpty().contains("changed after confirmation"),
        )
    }

    /**
     * Progress samples ride the ~120 ms ticker while journal lines wait for the
     * ~1000 ms ticker, and the journal keeps its token freshness guard: once the
     * live operation token moves on, no further lines are appended for this run.
     */
    @Test
    fun progressTickerPublishesBeforeJournalTickerAndJournalKeepsTokenGuard() {
        val disk = fakeDisk()
        val access = RunningDiskAccess()
        val published = mutableListOf<OperationProgress>()
        var currentState = AppUiState(
            device = identity,
            operation = OperationProgress(
                state = UiOperationState.Running,
                title = OperationTitle.Destructive(DestructiveAction.FORMAT_PARTITION),
                token = OperationToken(9_001L),
            ),
        )
        val coordinator = coordinatorFor(
            disk,
            access,
            publishProgress = { published += it },
        ) { currentState }
        coordinator.run(
            UiEffect.SubmitDestructive(
                action = DestructiveAction.FORMAT_PARTITION,
                confirmation = DestructiveConfirmation(
                    action = DestructiveAction.FORMAT_PARTITION,
                    identity = identity,
                    formatId = FilesystemId.EXT,
                    volumeLabel = "OK",
                ),
            ),
        )
        val scheduler = testScope.testScheduler
        scheduler.runCurrent()

        // First Running sample at 120 ms goes through intents; publishProgress
        // and the journal ticker have not fired yet.
        scheduler.advanceTimeBy(120)
        scheduler.runCurrent()
        assertTrue(
            "first Running sample must go through intents",
            intents.filterIsInstance<UiIntent.OperationUpdated>().any {
                it.progress.state == UiOperationState.Running
            },
        )
        assertTrue("publishProgress waits for the second sample", published.isEmpty())
        assertTrue(
            "journal must wait for its own ticker",
            intents.filterIsInstance<UiIntent.AppendLog>().isEmpty(),
        )

        // Second sample at 240 ms rides publishProgress; still no journal line.
        scheduler.advanceTimeBy(120)
        scheduler.runCurrent()
        assertEquals(1, published.size)
        assertTrue(intents.filterIsInstance<UiIntent.AppendLog>().isEmpty())

        // Crossing 1000 ms appends exactly one journal line.
        scheduler.advanceTimeBy(761)
        scheduler.runCurrent()
        assertEquals(1, intents.filterIsInstance<UiIntent.AppendLog>().size)

        // A different live token fences the journal off; progress keeps flowing.
        val publishedBefore = published.size
        currentState = currentState.copy(
            operation = currentState.operation?.copy(token = OperationToken(9_999L)),
        )
        scheduler.advanceTimeBy(1_001)
        scheduler.runCurrent()
        assertEquals(1, intents.filterIsInstance<UiIntent.AppendLog>().size)
        assertTrue("progress samples keep flowing", published.size > publishedBefore)
    }
}
