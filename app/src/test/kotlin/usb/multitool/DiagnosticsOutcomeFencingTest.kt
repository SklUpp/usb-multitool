package usb.multitool

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import usb.service.OperationToken
import usb.service.OperationTokenGenerator
import usb.ui.AppUiState
import usb.ui.DeviceIdentity
import usb.ui.DevicePresence
import usb.ui.ExfatCheckOutcome
import usb.ui.F3FakeTypeUi
import usb.ui.F3ProbeOutcome
import usb.fs.FilesystemId
import usb.ui.OperationProgress
import usb.ui.OperationState
import usb.ui.OperationTitle
import usb.ui.PartitionTab
import usb.ui.UiIntent
import usb.ui.UiReducer

/**
 * Outcome intents are mapping + fencing contracts: the reducer stores the diagnostics fact
 * only when the attach generation, device identity and owning operation token all match.
 */
class DiagnosticsOutcomeFencingTest {
    private val device =
        DeviceIdentity(
            label = "Stick",
            capacityBytes = 8_000_000_000uL,
            serialNumber = "SN-1",
            attachGeneration = 7L,
        )
    private val partition =
        PartitionTab(
            id = "1",
            name = "DATA",
            readOnly = false,
            filesystemId = FilesystemId.EXFAT,
            startLba = 2048uL,
            sectorCount = 100_000uL,
        )

    private fun ready(): AppUiState =
        AppUiState(
            presence = DevicePresence.Ready,
            device = device,
            partitions = listOf(partition),
            selectedPartitionId = partition.id,
        )

    private fun running(token: OperationToken): AppUiState {
        val began = UiReducer.reduce(
            ready(),
            UiIntent.OperationBegan(
                OperationProgress(OperationState.Queued, OperationTitle.ExfatCheck, token),
            ),
        ).state
        return UiReducer.reduce(
            began,
            UiIntent.OperationUpdated(
                OperationProgress(OperationState.Running, OperationTitle.ExfatCheck, token),
            ),
        ).state
    }

    private fun exfat(clean: Boolean, summary: String) =
        ExfatCheckOutcome(
            partitionId = partition.id,
            clean = clean,
            repaired = false,
            summary = summary,
        )

    private fun f3(fakeType: F3FakeTypeUi, restoredOk: Boolean = true) =
        F3ProbeOutcome(
            fakeType = fakeType,
            realSizeBytes = 4_096L,
            announcedSizeBytes = 4_096L,
            wrap = 0,
            cacheSizeBytes = 0L,
            blockOrder = 0,
            restoredOk = restoredOk,
        )

    @Test
    fun exfatResultAppliesToMatchingOperationOnly() {
        val token = OperationTokenGenerator.next()
        val state = running(token)
        val outcome = exfat(clean = true, summary = "No errors")

        val applied = UiReducer.reduce(
            state,
            UiIntent.ExfatCheckResulted(
                attachGeneration = device.attachGeneration,
                deviceIdentity = device.identity,
                operationToken = token,
                outcome = outcome,
            ),
        ).state
        assertEquals(outcome, applied.exfatCheckOutcome)

        val other = OperationToken(token.value + 1L)
        val staleToken = UiReducer.reduce(
            state,
            UiIntent.ExfatCheckResulted(
                attachGeneration = device.attachGeneration,
                deviceIdentity = device.identity,
                operationToken = other,
                outcome = exfat(clean = false, summary = "Errors remain"),
            ),
        ).state
        assertNull(staleToken.exfatCheckOutcome)

        val staleGeneration = UiReducer.reduce(
            state,
            UiIntent.ExfatCheckResulted(
                attachGeneration = device.attachGeneration + 1L,
                deviceIdentity = device.identity,
                operationToken = token,
                outcome = outcome,
            ),
        ).state
        assertNull(staleGeneration.exfatCheckOutcome)

        val staleIdentity = UiReducer.reduce(
            state,
            UiIntent.ExfatCheckResulted(
                attachGeneration = device.attachGeneration,
                deviceIdentity = "other#serial",
                operationToken = token,
                outcome = outcome,
            ),
        ).state
        assertNull(staleIdentity.exfatCheckOutcome)
    }

    @Test
    fun f3ResultAppliesToMatchingOperationOnly() {
        val token = OperationTokenGenerator.next()
        val state = running(token)
        val outcome = f3(F3FakeTypeUi.BAD)

        val applied = UiReducer.reduce(
            state,
            UiIntent.F3ProbeResulted(
                attachGeneration = device.attachGeneration,
                deviceIdentity = device.identity,
                operationToken = token,
                outcome = outcome,
            ),
        ).state
        assertEquals(outcome, applied.f3Result)
        assertEquals(F3FakeTypeUi.BAD, applied.f3Result?.fakeType)
        assertEquals(true, applied.f3Result?.restoredOk)

        val other = OperationToken(token.value + 1L)
        val stale = UiReducer.reduce(
            state,
            UiIntent.F3ProbeResulted(
                attachGeneration = device.attachGeneration,
                deviceIdentity = device.identity,
                operationToken = other,
                outcome = f3(F3FakeTypeUi.GOOD),
            ),
        ).state
        assertNull(stale.f3Result)

        val staleGeneration = UiReducer.reduce(
            state,
            UiIntent.F3ProbeResulted(
                attachGeneration = device.attachGeneration + 1L,
                deviceIdentity = device.identity,
                operationToken = token,
                outcome = f3(F3FakeTypeUi.GOOD),
            ),
        ).state
        assertNull(staleGeneration.f3Result)

        val staleIdentity = UiReducer.reduce(
            state,
            UiIntent.F3ProbeResulted(
                attachGeneration = device.attachGeneration,
                deviceIdentity = "other#serial",
                operationToken = token,
                outcome = f3(F3FakeTypeUi.GOOD),
            ),
        ).state
        assertNull(staleIdentity.f3Result)

        val unrestored = UiReducer.reduce(
            state,
            UiIntent.F3ProbeResulted(
                attachGeneration = device.attachGeneration,
                deviceIdentity = device.identity,
                operationToken = token,
                outcome = f3(F3FakeTypeUi.BAD, restoredOk = false),
            ),
        ).state
        assertEquals(false, unrestored.f3Result?.restoredOk)
        assertEquals(false, unrestored.f3Result?.capacityTrusted)
    }

    @Test
    fun ventoyIsoSha256MapsOnlyTheRequestedPath() {
        val path = "/a.iso"
        val other = "/b.iso"
        val state = AppUiState(ventoyIsoHashingPath = path)

        val mapped = UiReducer.reduce(
            state,
            UiIntent.VentoyIsoSha256Resulted(path, "abcd"),
        ).state
        assertNull(mapped.ventoyIsoHashingPath)
        assertEquals("ABCD", mapped.ventoyIsoSha256[path])

        val mismatched = UiReducer.reduce(
            state,
            UiIntent.VentoyIsoSha256Resulted(other, "ffff"),
        ).state
        assertEquals(path, mismatched.ventoyIsoHashingPath)
        assertNull(mismatched.ventoyIsoSha256[path])
        assertNull(mismatched.ventoyIsoSha256[other])
    }
}
