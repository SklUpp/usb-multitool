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
        // The single journal tags the line with the operation live when it arrives; that
        // tag is what the status dialog filters on.
        val token = current.state.operation!!.token
        val appended = JournalReducer.reduce(emptyList(), UiIntent.AppendLog(line), token)
        assertEquals(listOf(JournalEntry(line, token, 1L)), appended)
        assertEquals(listOf(line), operationJournalLines(appended.orEmpty(), token))
        assertEquals(emptyList<String>(), operationJournalLines(appended.orEmpty(), null))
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
    fun journalHistorySurvivesOperationClearAndFiltersByToken() {
        val oldToken = OperationTokenGenerator.next()
        val token = OperationTokenGenerator.next()
        val entries = listOf(
            JournalEntry("idle"),
            JournalEntry("old operation line", oldToken),
            JournalEntry("current operation line", token),
        )
        // OperationCleared retires the status strip, not the journal.
        assertEquals(
            null,
            JournalReducer.reduce(entries, UiIntent.OperationCleared(token), token),
        )
        assertEquals(listOf("current operation line"), operationJournalLines(entries, token))
        assertEquals(listOf("old operation line"), operationJournalLines(entries, oldToken))
        assertEquals(emptyList<String>(), operationJournalLines(entries, null))
    }

    @Test
    fun journalKeepsHistoryAcrossOperationsAndFiltersByToken() {
        var journal: List<JournalEntry> = emptyList()
        journal = JournalReducer.reduce(journal, UiIntent.AppendLog("device ready")).orEmpty()
        val oldToken = OperationTokenGenerator.next()
        journal = JournalReducer.reduce(
            journal,
            UiIntent.AppendLog("old operation line"),
            oldToken,
        ).orEmpty()
        val token = OperationTokenGenerator.next()
        journal = JournalReducer.reduce(
            journal,
            UiIntent.AppendLog("new operation line"),
            token,
        ).orEmpty()

        // One journal keeps every boundary; operation tags select each operation's tail.
        assertEquals(
            listOf("device ready", "old operation line", "new operation line"),
            journal.map { it.line },
        )
        assertEquals(listOf("new operation line"), operationJournalLines(journal, token))
        assertEquals(listOf("old operation line"), operationJournalLines(journal, oldToken))
        // Idle lines are not attributed to any operation.
        assertEquals(emptyList<String>(), operationJournalLines(journal, null))
    }

    @Test
    fun standaloneNextStepGrantsOnlyForPermissionRequired() {
        assertEquals(
            StandaloneNextStep.GrantPermission,
            standaloneNextStep(UiMessage.Key(UiMessageKey.PermissionRequired)),
        )
        assertEquals(
            StandaloneNextStep.Journal,
            standaloneNextStep(UiMessage.Key(UiMessageKey.NoDevice)),
        )
        assertEquals(StandaloneNextStep.Journal, standaloneNextStep(null))
        assertEquals(
            StandaloneNextStep.Journal,
            standaloneNextStep(UiMessage.Raw("boom")),
        )
    }
}
