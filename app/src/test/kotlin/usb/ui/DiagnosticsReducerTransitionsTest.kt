package usb.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import usb.diagnostics.RescueMap
import usb.fs.FilesystemId
import usb.image.ImageFormat
import usb.service.OperationToken
import usb.service.OperationTokenGenerator

/**
 * Direct [DiagnosticsReducer] transitions. The exFAT verdict is sticky: starting a
 * fresh check, opening the repair confirmation and cancelling it all keep the last
 * outcome; only an exact-token/attach-matched result replaces it. Rescue/GPT
 * selection resets clear only their own pair.
 */
class DiagnosticsReducerTransitionsTest {
    private val device =
        DeviceIdentity(
            label = "Stick",
            capacityBytes = 8_000_000_000uL,
            serialNumber = "SN-1",
            attachGeneration = 7L,
        )

    private fun partition(filesystemId: FilesystemId = FilesystemId.EXFAT) =
        PartitionTab(
            id = "1",
            name = "DATA",
            readOnly = false,
            filesystemId = filesystemId,
            startLba = 2048uL,
            sectorCount = 4096uL,
        )

    private fun ready(
        outcome: ExfatCheckOutcome? = null,
        filesystemId: FilesystemId = FilesystemId.EXFAT,
    ): AppUiState =
        AppUiState(
            presence = DevicePresence.Ready,
            device = device,
            partitions = listOf(partition(filesystemId)),
            selectedPartitionId = "1",
            partitionSelectionInitialized = true,
            exfatCheckOutcome = outcome,
        )

    private fun dirtyOutcome(summary: String = "Errors remain") =
        ExfatCheckOutcome(partitionId = "1", clean = false, repaired = false, summary = summary)

    private fun destructiveAction(state: AppUiState): DestructiveAction? =
        (state.pendingDecision as? PendingDecision.Destructive)?.confirmation?.action

    @Test
    fun runExfatCheckKeepsPreviousOutcomeUntilFreshResult() {
        val dirty = dirtyOutcome()
        val started =
            DiagnosticsReducer.reduce(ready(dirty), UiIntent.RunExfatCheck("1"))
        assertEquals(dirty, started!!.state.exfatCheckOutcome)
        assertEquals(listOf(UiEffect.RunExfatCheck("1")), started.effects)
    }

    @Test
    fun runExfatCheckOnNonExfatKeepsOutcomeAndReportsProblem() {
        val dirty = dirtyOutcome()
        val refused =
            DiagnosticsReducer.reduce(ready(dirty, FilesystemId.FAT), UiIntent.RunExfatCheck("1"))
        assertEquals(dirty, refused!!.state.exfatCheckOutcome)
        assertEquals(
            UiMessage.Key(UiMessageKey.ExfatPartitionRequired),
            refused.state.statusMessage,
        )
        assertTrue(refused.effects.isEmpty())
    }

    @Test
    fun exfatResultAppliesOnlyForExactTokenGenerationAndIdentity() {
        val previous = dirtyOutcome("Previous verdict")
        val token = OperationTokenGenerator.next()
        val running =
            ready(previous).copy(
                operation =
                    OperationProgress(
                        state = OperationState.Running,
                        title = OperationTitle.ExfatCheck,
                        token = token,
                    ),
            )
        val fresh = dirtyOutcome("Fresh verdict")

        val wrongToken =
            DiagnosticsReducer.reduce(
                running,
                UiIntent.ExfatCheckResulted(
                    attachGeneration = device.attachGeneration,
                    deviceIdentity = device.identity,
                    operationToken = OperationToken(token.value + 1L),
                    outcome = fresh,
                ),
            )
        assertEquals(previous, wrongToken!!.state.exfatCheckOutcome)

        val wrongGeneration =
            DiagnosticsReducer.reduce(
                running,
                UiIntent.ExfatCheckResulted(
                    attachGeneration = device.attachGeneration + 1L,
                    deviceIdentity = device.identity,
                    operationToken = token,
                    outcome = fresh,
                ),
            )
        assertEquals(previous, wrongGeneration!!.state.exfatCheckOutcome)

        val wrongIdentity =
            DiagnosticsReducer.reduce(
                running,
                UiIntent.ExfatCheckResulted(
                    attachGeneration = device.attachGeneration,
                    deviceIdentity = device.identity + "-other",
                    operationToken = token,
                    outcome = fresh,
                ),
            )
        assertEquals(previous, wrongIdentity!!.state.exfatCheckOutcome)

        val applied =
            DiagnosticsReducer.reduce(
                running,
                UiIntent.ExfatCheckResulted(
                    attachGeneration = device.attachGeneration,
                    deviceIdentity = device.identity,
                    operationToken = token,
                    outcome = fresh,
                ),
            )
        assertEquals(fresh, applied!!.state.exfatCheckOutcome)
    }

    @Test
    fun openingAndCancellingExfatRepairKeepsCheckOutcome() {
        val dirty = dirtyOutcome()
        val opened =
            DiagnosticsReducer.reduce(ready(dirty), UiIntent.RequestExfatRepair("1"))
        assertEquals(DestructiveAction.EXFAT_REPAIR, destructiveAction(opened!!.state))
        assertEquals(dirty, opened.state.exfatCheckOutcome)

        // Cancel is the shell-level dismiss; it must hand the same verdict back.
        val cancelled = UiReducer.reduce(opened.state, UiIntent.DismissDecision)
        assertNull(cancelled.state.pendingDecision)
        assertEquals(dirty, cancelled.state.exfatCheckOutcome)
        // Dismissing may release a deferred listing refresh, but must never submit the write.
        assertTrue(cancelled.effects.none { it is UiEffect.SubmitDestructive })
    }

    private fun populatedSelection(): AppUiState {
        val imageUri = "content://docs/stick.img"
        val mapUri = "content://docs/stick.map"
        val gptUri = "content://docs/gpt.bin"
        return ready(dirtyOutcome()).copy(
            rescueArchiveTreeUri = "content://docs/tree",
            rescueImageUri = imageUri,
            rescueImageInspection =
                RescueImageInspection(imageUri, "stick.img", 1_048_576L, ImageFormat.IMG),
            rescueMapUri = mapUri,
            rescueMapInspection =
                RescueMapInspection(
                    mapUri,
                    "stick.map",
                    null,
                    RescueMap.forRestore(2048UL, sectorSize = 512).summary(),
                ),
            backupUri = gptUri,
            backupInspection =
                GptBackupInspection(
                    uri = gptUri,
                    name = "gpt.bin",
                    sizeBytes = 34_304L,
                    summary =
                        GptBackupSummary(
                            sectorSize = 512,
                            primarySectors = 34,
                            backupSectors = 33,
                            blobBytes = 34_304,
                            partitions = 2,
                            firstUsable = 34UL,
                            lastUsable = 2014UL,
                            originalSectorCount = 2048UL,
                        ),
                ),
        )
    }

    @Test
    fun resetRescueSelectionClearsPairAndTreeButKeepsGptAndExfatOutcome() {
        val dirty = dirtyOutcome()
        val opened =
            DiagnosticsReducer.reduce(ready(dirty), UiIntent.RequestExfatRepair("1"))!!
        val populated = populatedSelection().copy(
            pendingDecision = opened.state.pendingDecision,
            decisionGeneration = opened.state.decisionGeneration,
        )
        assertNotNull(destructiveAction(populated))

        val cleared =
            DiagnosticsReducer.reduce(populated, UiIntent.ResetRescueSelection)!!
        assertNull(cleared.state.rescueArchiveTreeUri)
        assertNull(cleared.state.rescueImageUri)
        assertNull(cleared.state.rescueImageInspection)
        assertNull(cleared.state.rescueMapUri)
        assertNull(cleared.state.rescueMapInspection)
        assertNull(cleared.state.pendingDecision)
        assertEquals("content://docs/gpt.bin", cleared.state.backupUri)
        assertNotNull(cleared.state.backupInspection)
        assertEquals(dirty, cleared.state.exfatCheckOutcome)
    }

    @Test
    fun resetGptSelectionClearsOnlyBackupPair() {
        val populated = populatedSelection()
        val cleared = DiagnosticsReducer.reduce(populated, UiIntent.ResetGptSelection)!!
        assertNull(cleared.state.backupUri)
        assertNull(cleared.state.backupInspection)
        assertEquals(populated.rescueImageUri, cleared.state.rescueImageUri)
        assertEquals(populated.rescueMapUri, cleared.state.rescueMapUri)
        assertEquals(populated.rescueArchiveTreeUri, cleared.state.rescueArchiveTreeUri)
        assertEquals(populated.exfatCheckOutcome, cleared.state.exfatCheckOutcome)
    }

    @Test
    fun setRescueArchiveTreeOnlySetsTree() {
        val populated = populatedSelection()
        val changed =
            DiagnosticsReducer.reduce(
                populated,
                UiIntent.SetRescueArchiveTree("content://docs/other-tree"),
            )!!
        assertEquals("content://docs/other-tree", changed.state.rescueArchiveTreeUri)
        assertEquals(populated.rescueImageUri, changed.state.rescueImageUri)
        assertEquals(populated.rescueMapUri, changed.state.rescueMapUri)
        assertEquals(populated.backupUri, changed.state.backupUri)
    }

    @Test
    fun runSelfTestStartsWhenIdleAndIsRefusedWhileRunning() {
        val dirty = dirtyOutcome()
        val idle = DiagnosticsReducer.reduce(ready(dirty), UiIntent.RunSelfTest)!!
        assertEquals(listOf(UiEffect.RunSelfTest), idle.effects)
        assertEquals(
            UiMessage.Key(UiMessageKey.SelfTestStarting),
            idle.state.statusMessage,
        )
        assertEquals(dirty, idle.state.exfatCheckOutcome)

        val running =
            ready(dirty).copy(
                operation =
                    OperationProgress(
                        state = OperationState.Running,
                        title = OperationTitle.ExfatCheck,
                        token = OperationTokenGenerator.next(),
                    ),
            )
        val refused = DiagnosticsReducer.reduce(running, UiIntent.RunSelfTest)!!
        assertTrue(refused.effects.isEmpty())
        assertEquals(
            UiMessage.Key(UiMessageKey.OperationInProgress),
            refused.state.statusMessage,
        )
        assertEquals(dirty, refused.state.exfatCheckOutcome)
    }

    @Test
    fun f3RequestClearsPreviousResultAndStaleResultIsDropped() {
        val previous =
            F3ProbeOutcome(
                fakeType = F3FakeTypeUi.GOOD,
                realSizeBytes = 1_000L,
                announcedSizeBytes = 1_000L,
                restoredOk = true,
            )
        val state = ready().copy(f3Result = previous)
        val opened = DiagnosticsReducer.reduce(state, UiIntent.RequestF3Probe)!!
        assertNull(opened.state.f3Result)
        assertEquals(DestructiveAction.F3_CAPACITY_PROBE, destructiveAction(opened.state))

        val token = OperationTokenGenerator.next()
        val running =
            opened.state.copy(
                operation =
                    OperationProgress(
                        state = OperationState.Running,
                        title = OperationTitle.Destructive(DestructiveAction.F3_CAPACITY_PROBE),
                        token = token,
                    ),
            )
        val fresh =
            F3ProbeOutcome(
                fakeType = F3FakeTypeUi.BAD,
                realSizeBytes = 100L,
                announcedSizeBytes = 1_000L,
                restoredOk = true,
            )
        val stale =
            DiagnosticsReducer.reduce(
                running,
                UiIntent.F3ProbeResulted(
                    attachGeneration = device.attachGeneration,
                    deviceIdentity = device.identity,
                    operationToken = OperationToken(token.value + 1L),
                    outcome = fresh,
                ),
            )!!
        assertNull(stale.state.f3Result)

        val applied =
            DiagnosticsReducer.reduce(
                running,
                UiIntent.F3ProbeResulted(
                    attachGeneration = device.attachGeneration,
                    deviceIdentity = device.identity,
                    operationToken = token,
                    outcome = fresh,
                ),
            )!!
        assertEquals(fresh, applied.state.f3Result)
    }
}
