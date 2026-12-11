package usb.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import usb.service.OperationTokenGenerator

class OperationTransitionsTest {
    private val device = DeviceIdentity("Test stick", 8_000_000_000uL, serialNumber = "SN-1", attachGeneration = 4L)
    private val partition = PartitionTab("1", "DATA", readOnly = false, startLba = 2048uL, sectorCount = 100_000uL)

    private fun ready() = AppUiState(
        presence = DevicePresence.Ready,
        device = device,
        partitions = listOf(partition),
        selectedPartitionId = partition.id,
        tab = ShellTab.Files,
        filesScreen = FilesUiState(
            files = listOf(FileEntry("old.bin", isDirectory = false, sizeBytes = 1uL)),
            filesListingState = FilesListingState.Loaded,
        )
    )

    @Test
    fun completedWritePublishesSuccessAndReloadsFiles() {
        val token = OperationTokenGenerator.next()
        val running = UiReducer.reduce(
            ready(),
            UiIntent.OperationBegan(OperationProgress(OperationState.Running, OperationTitle.Upload, token)),
        )
        val completedUpdate = UiReducer.reduce(
            running.state,
            UiIntent.OperationUpdated(OperationProgress(OperationState.Completed, OperationTitle.Upload, token)),
        )
        val completed = UiReducer.reduce(
            completedUpdate.state,
            UiIntent.OperationCompletionEffects(
                token = token,
                attachmentGeneration = device.attachGeneration,
                title = OperationTitle.Upload,
                state = OperationState.Completed,
            ),
        )

        assertEquals(UiMessage.Key(UiMessageKey.Success), completedUpdate.state.statusMessage)
        assertEquals(
            completedUpdate.state.statusSequence,
            completedUpdate.state.operationStatusSequence,
        )
        val rejected = UiReducer.reduce(
            completedUpdate.state,
            UiIntent.Status(UiMessage.Key(UiMessageKey.TargetChanged)),
        )
        assertTrue(rejected.state.statusSequence > rejected.state.operationStatusSequence)
        assertEquals(
            UiMessage.Key(UiMessageKey.TargetChanged),
            newerStandaloneStatusMessage(rejected.state),
        )
        assertEquals(null, newerStandaloneStatusMessage(completedUpdate.state))
        assertEquals(FilesListingState.Loading, completed.state.filesScreen.filesListingState)
        assertTrue(completed.state.filesScreen.files.isEmpty())
        assertEquals(listOf(UiEffect.LoadFiles("/")), completed.effects)
    }

    @Test
    fun refusalSurvivesRunningTicksAndStaysNewerThanTheOperation() {
        val token = OperationTokenGenerator.next()
        val running = UiReducer.reduce(
            ready(),
            UiIntent.OperationBegan(OperationProgress(OperationState.Running, OperationTitle.Upload, token)),
        )
        val rejected = UiReducer.reduce(running.state, UiIntent.SelectTab(ShellTab.Ventoy))
        assertEquals(
            UiMessage.Key(UiMessageKey.WaitForOperation),
            rejected.state.statusMessage,
        )
        assertEquals(
            UiMessage.Key(UiMessageKey.WaitForOperation),
            newerStandaloneStatusMessage(rejected.state),
        )
        // The 120 ms ticker must not copy RunningStatus over the refusal.
        val ticked = UiReducer.reduce(
            rejected.state,
            UiIntent.OperationUpdated(OperationProgress(OperationState.Running, OperationTitle.Upload, token)),
        )
        assertEquals(
            UiMessage.Key(UiMessageKey.WaitForOperation),
            ticked.state.statusMessage,
        )
        assertEquals(
            UiMessage.Key(UiMessageKey.WaitForOperation),
            newerStandaloneStatusMessage(ticked.state),
        )
    }

    @Test
    fun staleUpdateAndCompletionDoNotChangeStateOrEffects() {
        val currentToken = OperationTokenGenerator.next()
        val staleToken = OperationTokenGenerator.next()
        val running = UiReducer.reduce(
            ready(),
            UiIntent.OperationBegan(OperationProgress(OperationState.Running, OperationTitle.Upload, currentToken)),
        )
        val failed = UiReducer.reduce(
            running.state,
            UiIntent.OperationUpdated(
                OperationProgress(
                    OperationState.Failed,
                    OperationTitle.Upload,
                    currentToken,
                    failure = OperationFailure.SafIo,
                ),
            ),
        )
        assertEquals(UiMessage.Failure(OperationFailure.SafIo), failed.state.statusMessage)
        val stale = UiReducer.reduce(
            running.state,
            UiIntent.OperationUpdated(OperationProgress(OperationState.Failed, OperationTitle.Upload, staleToken, failure = OperationFailure.SafIo)),
        )
        val staleCompletion = UiReducer.reduce(
            running.state,
            UiIntent.OperationCompletionEffects(
                token = currentToken,
                attachmentGeneration = device.attachGeneration - 1L,
                title = OperationTitle.Upload,
                state = OperationState.Completed,
            ),
        )

        assertEquals(running.state, stale.state)
        assertTrue(stale.effects.isEmpty())
        assertEquals(running.state, staleCompletion.state)
        assertTrue(staleCompletion.effects.isEmpty())
    }

    @Test
    fun closeDiagnosticAfterNewOperationIsAppendOnly() {
        val newToken = OperationTokenGenerator.next()
        val current = UiReducer.reduce(
            ready(),
            UiIntent.OperationBegan(OperationProgress(OperationState.Queued, OperationTitle.ReadScan, newToken)),
        )
        val diagnostic = UiReducer.reduce(
            current.state,
            UiIntent.AppendLog("Volume close/sync unconfirmed: old close failure"),
        )

        assertEquals(current.state.operation, diagnostic.state.operation)
        assertEquals(current.state.statusMessage, diagnostic.state.statusMessage)
        assertEquals(current.state, diagnostic.state)
        assertTrue(diagnostic.effects.isEmpty())
        val line = "Volume close/sync unconfirmed: old close failure"
        // Both journals live outside AppUiState and keep the same append-only rule.
        assertEquals(
            listOf(line),
            JournalReducer.reduce(emptyList(), UiIntent.AppendLog(line)),
        )
        assertEquals(
            listOf(line),
            OperationLogReducer.reduce(emptyList(), current.state, UiIntent.AppendLog(line)),
        )
    }

    @Test
    fun cancelUsesCurrentCancelableTokenOnly() {
        val token = OperationTokenGenerator.next()
        val running = UiReducer.reduce(
            ready(),
            UiIntent.OperationBegan(
                OperationProgress(OperationState.Running, OperationTitle.Upload, token, cancelable = true),
            ),
        )
        val cancelled = UiReducer.reduce(running.state, UiIntent.CancelOperation(token))
        val stale = UiReducer.reduce(running.state, UiIntent.CancelOperation(OperationTokenGenerator.next()))

        assertEquals(listOf(UiEffect.CancelOperation(token)), cancelled.effects)
        assertTrue(stale.effects.isEmpty())
    }

    @Test
    fun operationLogClearsOnlyForTheCurrentOperationToken() {
        val token = OperationTokenGenerator.next()
        val running = UiReducer.reduce(
            ready(),
            UiIntent.OperationBegan(OperationProgress(OperationState.Running, OperationTitle.Upload, token)),
        ).state
        var lines = listOf("kept")
        lines = OperationLogReducer.reduce(
            lines,
            running,
            UiIntent.OperationCleared(OperationTokenGenerator.next()),
        )
        assertEquals(listOf("kept"), lines)
        lines = OperationLogReducer.reduce(lines, running, UiIntent.OperationCleared(token))
        assertEquals(emptyList<String>(), lines)
    }

    @Test
    fun operationScopedLogResetsOnNewOperationAndKeepsJournalHistory() {
        var journal: List<String> = emptyList()
        journal = JournalReducer.reduce(journal, UiIntent.AppendLog("device ready")).orEmpty()
        journal = JournalReducer.reduce(journal, UiIntent.AppendLog("old operation line")).orEmpty()
        val token = OperationTokenGenerator.next()
        val begin = UiIntent.OperationBegan(
            OperationProgress(OperationState.Running, OperationTitle.Upload, token),
        )
        val begun = UiReducer.reduce(ready(), begin).state
        var operationLog = listOf("old operation line")
        operationLog = OperationLogReducer.reduce(operationLog, ready(), begin)
        val running = UiReducer.reduce(begun, UiIntent.AppendLog("new operation line")).state
        assertEquals(begun, running)
        operationLog = OperationLogReducer.reduce(
            operationLog,
            begun,
            UiIntent.AppendLog("new operation line"),
        )
        journal = JournalReducer.reduce(journal, UiIntent.AppendLog("new operation line")).orEmpty()

        // The journal is out of state and keeps history across operation boundaries.
        assertEquals(
            listOf("device ready", "old operation line", "new operation line"),
            journal,
        )
        // The status dialog's operation-scoped log still resets on each new operation,
        // then receives the new operation's first line.
        assertEquals(listOf("new operation line"), operationLog)
        assertEquals(emptyList<String>(), OperationLogReducer.reduce(
            listOf("old operation line"),
            ready(),
            begin,
        ))
        assertEquals(listOf("new operation line"), OperationLogReducer.reduce(
            emptyList(),
            begun,
            UiIntent.AppendLog("new operation line"),
        ))
    }
}
