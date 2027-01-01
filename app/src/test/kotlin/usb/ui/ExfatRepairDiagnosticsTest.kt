package usb.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import usb.fs.FilesystemId
import usb.image.ImageFormat
import usb.service.OperationToken
import usb.service.OperationTokenGenerator

/**
 * P1.6 Diagnostics contracts: the exFAT check verdict survives opening, cancelling
 * and refusing the repair dialog, only a fresh check result replaces it, a clean or
 * completed-repair verdict blocks Repair until that fresh check, and replacing one
 * half of a complete rescue pair drops the other half (a same-pick folder pair and
 * manual completion of the missing half keep working).
 */
class ExfatRepairDiagnosticsTest {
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

    private fun ready(outcome: ExfatCheckOutcome? = null): AppUiState =
        AppUiState(
            presence = DevicePresence.Ready,
            device = device,
            partitions = listOf(partition()),
            selectedPartitionId = "1",
            partitionSelectionInitialized = true,
            exfatCheckOutcome = outcome,
        )

    private fun outcome(
        partitionId: String = "1",
        clean: Boolean = false,
        repaired: Boolean = false,
        summary: String = "Errors remain",
    ) =
        ExfatCheckOutcome(
            partitionId = partitionId,
            clean = clean,
            repaired = repaired,
            summary = summary,
        )

    private fun openRepair(state: AppUiState): ReduceResult =
        UiReducer.reduce(state, UiIntent.RequestExfatRepair("1"))

    // Item 1: opening and cancelling the dialog keep the enabling check visible.

    @Test
    fun openingAndCancellingRepairKeepsCheckOutcome() {
        val dirty = outcome()
        val opened = openRepair(ready(dirty))
        assertNotNull(opened.state.confirmation())
        assertEquals(dirty, opened.state.exfatCheckOutcome)

        val cancelled = UiReducer.reduce(opened.state, UiIntent.DismissDecision)
        assertNull(cancelled.state.confirmation())
        assertEquals(dirty, cancelled.state.exfatCheckOutcome)
        // Dismissing may release a deferred listing refresh, but must never submit the write.
        assertTrue(cancelled.effects.none { it is UiEffect.SubmitDestructive })
    }

    @Test
    fun freshCheckKeepsPreviousOutcomeUntilItsResultArrives() {
        val repaired = outcome(repaired = true, summary = "Repaired")
        val started = UiReducer.reduce(ready(repaired), UiIntent.RunExfatCheck("1"))
        assertEquals(repaired, started.state.exfatCheckOutcome)
        assertTrue(started.effects.single() is UiEffect.RunExfatCheck)

        val token = OperationTokenGenerator.next()
        val running =
            UiReducer.reduce(
                started.state,
                UiIntent.OperationBegan(
                    OperationProgress(OperationState.Queued, OperationTitle.ExfatCheck, token),
                ),
            ).state
        val fresh = outcome(summary = "Errors remain again")
        val stale =
            UiReducer.reduce(
                running,
                UiIntent.ExfatCheckResulted(
                    attachGeneration = device.attachGeneration,
                    deviceIdentity = device.identity,
                    operationToken = OperationToken(token.value + 1L),
                    outcome = fresh,
                ),
            ).state
        assertEquals(repaired, stale.exfatCheckOutcome)

        val applied =
            UiReducer.reduce(
                running,
                UiIntent.ExfatCheckResulted(
                    attachGeneration = device.attachGeneration,
                    deviceIdentity = device.identity,
                    operationToken = token,
                    outcome = fresh,
                ),
            ).state
        assertEquals(fresh, applied.exfatCheckOutcome)
        // The fresh dirty verdict re-enables Repair once the check operation releases the lane.
        val cleared = UiReducer.reduce(applied, UiIntent.OperationCleared(token)).state
        assertNull(cleared.operation)
        assertNotNull(openRepair(cleared).state.confirmation())
    }

    // Item 2: clean, repaired, foreign or missing verdicts block Repair.

    @Test
    fun repairedOutcomeBlocksRepairUntilFreshCheck() {
        val repaired = outcome(repaired = true, summary = "Repaired")
        val result = openRepair(ready(repaired))
        assertNull(result.state.confirmation())
        assertEquals(UiMessage.Key(UiMessageKey.ExfatCheckRequired), result.state.statusMessage)
        assertEquals(repaired, result.state.exfatCheckOutcome)
        assertTrue(result.effects.isEmpty())
    }

    @Test
    fun cleanOutcomeBlocksRepair() {
        val clean = outcome(clean = true, summary = "No errors")
        val result = openRepair(ready(clean))
        assertNull(result.state.confirmation())
        assertEquals(UiMessage.Key(UiMessageKey.ExfatCheckRequired), result.state.statusMessage)
        assertEquals(clean, result.state.exfatCheckOutcome)
    }

    @Test
    fun missingOrForeignOutcomeBlocksRepair() {
        val missing = openRepair(ready())
        assertNull(missing.state.confirmation())
        assertEquals(UiMessage.Key(UiMessageKey.ExfatCheckRequired), missing.state.statusMessage)
        assertNull(missing.state.exfatCheckOutcome)

        val foreign = outcome(partitionId = "2")
        val other = openRepair(ready(foreign))
        assertNull(other.state.confirmation())
        assertEquals(UiMessage.Key(UiMessageKey.ExfatCheckRequired), other.state.statusMessage)
        assertEquals(foreign, other.state.exfatCheckOutcome)
    }

    @Test
    fun genericDestructiveRequestAlsoRequiresDirtyCheck() {
        val refused =
            UiReducer.reduce(ready(), UiIntent.RequestDestructive(DestructiveAction.EXFAT_REPAIR))
        assertNull(refused.state.confirmation())
        assertEquals(UiMessage.Key(UiMessageKey.ExfatCheckRequired), refused.state.statusMessage)

        val allowed =
            UiReducer.reduce(
                ready(outcome()),
                UiIntent.RequestDestructive(DestructiveAction.EXFAT_REPAIR),
            )
        assertEquals(DestructiveAction.EXFAT_REPAIR, allowed.state.confirmation()?.action)
        assertEquals("1", allowed.state.confirmation()?.partitionId)
    }

    @Test
    fun confirmRefusesWhenOutcomeNoLongerJustifiesRepair() {
        val opened = openRepair(ready(outcome()))
        val repaired = outcome(repaired = true, summary = "Repaired")
        val drifted = opened.state.copy(exfatCheckOutcome = repaired)
        val confirmed =
            UiReducer.reduce(drifted, UiIntent.ConfirmDecision(drifted.decisionGeneration))
        assertTrue(confirmed.effects.isEmpty())
        assertNull(confirmed.state.confirmation())
        assertEquals(repaired, confirmed.state.exfatCheckOutcome)
        assertEquals(UiMessage.Key(UiMessageKey.ExfatCheckRequired), confirmed.state.statusMessage)
    }

    @Test
    fun confirmStartsRepairAndDropsOutcome() {
        val opened = openRepair(ready(outcome()))
        val confirmed =
            UiReducer.reduce(opened.state, UiIntent.ConfirmDecision(opened.state.decisionGeneration))
        val effect = confirmed.effects.single() as UiEffect.SubmitDestructive
        assertEquals(DestructiveAction.EXFAT_REPAIR, effect.action)
        assertEquals("1", effect.confirmation.partitionId)
        assertNull(confirmed.state.exfatCheckOutcome)
    }

    // Item 3: only exFAT partitions may be checked, repaired or confirmed.

    @Test
    fun nonExfatAndMissingPartitionsAreRefusedAndKeepOutcome() {
        val dirty = outcome()
        val fatReady =
            ready(dirty).copy(partitions = listOf(partition(FilesystemId.FAT)))
        val fatResult = openRepair(fatReady)
        assertNull(fatResult.state.confirmation())
        assertEquals(
            UiMessage.Key(UiMessageKey.ExfatPartitionRequired),
            fatResult.state.statusMessage,
        )
        assertEquals(dirty, fatResult.state.exfatCheckOutcome)

        val missingResult = UiReducer.reduce(ready(dirty), UiIntent.RequestExfatRepair("missing"))
        assertNull(missingResult.state.confirmation())
        assertEquals(
            UiMessage.Key(UiMessageKey.SelectPartitionFirst),
            missingResult.state.statusMessage,
        )
        assertEquals(dirty, missingResult.state.exfatCheckOutcome)
    }

    @Test
    fun confirmRefusesWhenPartitionStoppedBeingExfat() {
        val dirty = outcome()
        val opened = openRepair(ready(dirty))
        val drifted = opened.state.copy(partitions = listOf(partition(FilesystemId.FAT)))
        val confirmed =
            UiReducer.reduce(drifted, UiIntent.ConfirmDecision(drifted.decisionGeneration))
        assertTrue(confirmed.effects.isEmpty())
        assertNull(confirmed.state.confirmation())
        assertEquals(dirty, confirmed.state.exfatCheckOutcome)
        assertEquals(
            UiMessage.Key(UiMessageKey.ExfatPartitionRequired),
            confirmed.state.statusMessage,
        )
    }

    // Item 4: replacing one half of a complete rescue pair drops the other half.

    private val imageA = "content://docs/a.img"
    private val mapA = "content://docs/a.map"
    private val imageB = "content://docs/b.img"
    private val mapB = "content://docs/b.map"

    private fun imageInspection(uri: String) =
        RescueImageInspection(uri, uri.substringAfterLast('/'), 1_048_576L, ImageFormat.IMG)

    private fun mapInspection(uri: String) =
        RescueMapInspection(uri, uri.substringAfterLast('/'), null, null)

    private fun pairState(): AppUiState {
        var state = AppUiState()
        state = UiReducer.reduce(state, UiIntent.SetRescueImage(imageA, imageInspection(imageA), 1L)).state
        state = UiReducer.reduce(state, UiIntent.SetRescueMap(mapA, mapInspection(mapA), 2L)).state
        assertEquals(imageA, state.rescueImageUri)
        assertEquals(mapA, state.rescueMapUri)
        return state
    }

    @Test
    fun newRescueImageDropsStaleMapAndItsInspection() {
        val replaced =
            UiReducer.reduce(pairState(), UiIntent.SetRescueImage(imageB, imageInspection(imageB), 3L)).state
        assertEquals(imageB, replaced.rescueImageUri)
        assertNull(replaced.rescueMapUri)
        assertNull(replaced.rescueMapInspection)
    }

    @Test
    fun newRescueMapDropsStaleImageAndItsInspection() {
        val replaced =
            UiReducer.reduce(pairState(), UiIntent.SetRescueMap(mapB, mapInspection(mapB), 3L)).state
        assertEquals(mapB, replaced.rescueMapUri)
        assertNull(replaced.rescueImageUri)
        assertNull(replaced.rescueImageInspection)
    }

    @Test
    fun completingTheMissingHalfKeepsTheExistingHalf() {
        val imageOnlyState =
            UiReducer.reduce(
                AppUiState(),
                UiIntent.SetRescueImage(imageA, imageInspection(imageA), 1L),
            ).state
        val imageCompleted =
            UiReducer.reduce(
                imageOnlyState,
                UiIntent.SetRescueMap(mapA, mapInspection(mapA), 2L),
            ).state
        assertEquals(imageA, imageCompleted.rescueImageUri)
        assertEquals(mapA, imageCompleted.rescueMapUri)

        val mapOnly =
            UiReducer.reduce(AppUiState(), UiIntent.SetRescueMap(mapA, mapInspection(mapA), 1L)).state
        val completed =
            UiReducer.reduce(mapOnly, UiIntent.SetRescueImage(imageA, imageInspection(imageA), 2L)).state
        assertEquals(imageA, completed.rescueImageUri)
        assertEquals(mapA, completed.rescueMapUri)
    }

    @Test
    fun folderPickPairSurvivesInEitherDeliveryOrder() {
        val afterImage =
            UiReducer.reduce(pairState(), UiIntent.SetRescueImage(imageB, imageInspection(imageB), 9L)).state
        val imageFirst =
            UiReducer.reduce(afterImage, UiIntent.SetRescueMap(mapB, mapInspection(mapB), 9L)).state
        assertEquals(imageB, imageFirst.rescueImageUri)
        assertEquals(mapB, imageFirst.rescueMapUri)

        val imageOnly =
            UiReducer.reduce(
                AppUiState(),
                UiIntent.SetRescueImage(imageA, imageInspection(imageA), 1L),
            ).state
        val mapFirst =
            UiReducer.reduce(imageOnly, UiIntent.SetRescueMap(mapB, mapInspection(mapB), 9L)).state
        val mapFirstDone =
            UiReducer.reduce(mapFirst, UiIntent.SetRescueImage(imageB, imageInspection(imageB), 9L)).state
        assertEquals(imageB, mapFirstDone.rescueImageUri)
        assertEquals(mapB, mapFirstDone.rescueMapUri)
    }

    @Test
    fun repickingSameRescueImageKeepsItsMap() {
        val repicked =
            UiReducer.reduce(
                pairState(),
                UiIntent.SetRescueImage(imageA, imageInspection(imageA), 3L),
            ).state
        assertEquals(mapA, repicked.rescueMapUri)
        assertNotNull(repicked.rescueMapInspection)
    }
}
