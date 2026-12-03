package usb.multitool

import androidx.lifecycle.SavedStateHandle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import usb.operation.DiskOperationPhase
import usb.ui.DevicePresence
import usb.ui.OperationProgress
import usb.ui.OperationState
import usb.ui.OperationTitle
import usb.ui.UiIntent

/**
 * The 120 ms ticker contract: post-transition samples update only [MainViewModel.progressFlow]
 * and never rebuild the root state; lifecycle transitions still reach the reducer, and a
 * stale sample cannot move the live bar backwards.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class ProgressFlowIsolationTest {
    @Before
    fun drainMain() {
        ShadowLooper.idleMainLooper()
    }

    private fun viewModel(): MainViewModel =
        MainViewModel(RuntimeEnvironment.getApplication(), SavedStateHandle()).also {
            ShadowLooper.idleMainLooper()
        }

    @Test
    fun tickSampleUpdatesFlowWithoutReducerRoundTrip() {
        val vm = viewModel()
        val token = vm.nextOperationToken()
        vm.onIntent(
            UiIntent.OperationBegan(
                OperationProgress(OperationState.Queued, OperationTitle.SmartRead, token),
            ),
        )
        vm.onIntent(
            UiIntent.OperationUpdated(
                OperationProgress(OperationState.Running, OperationTitle.SmartRead, token),
            ),
        )
        assertEquals(OperationState.Running, vm.state.operation?.state)
        assertEquals(OperationState.Running, vm.progressFlow.value?.state)

        vm.publishLiveProgress(
            OperationProgress(
                state = OperationState.Running,
                title = OperationTitle.SmartRead,
                token = token,
                bytesDone = 50L,
                bytesTotal = 100L,
            ),
        )

        // Flow moved; the reducer-owned operation did not.
        assertEquals(50L, vm.progressFlow.value?.bytesDone)
        assertEquals(0L, vm.state.operation?.bytesDone)
        assertEquals(OperationState.Running, vm.state.operation?.state)
    }

    @Test
    fun unrelatedIntentNeverRewindsLiveBytes() {
        val vm = viewModel()
        val token = vm.nextOperationToken()
        vm.onIntent(
            UiIntent.OperationBegan(
                OperationProgress(OperationState.Queued, OperationTitle.SmartRead, token),
            ),
        )
        vm.onIntent(
            UiIntent.OperationUpdated(
                OperationProgress(OperationState.Running, OperationTitle.SmartRead, token),
            ),
        )
        vm.publishLiveProgress(
            OperationProgress(
                state = OperationState.Running,
                title = OperationTitle.SmartRead,
                token = token,
                bytesDone = 50L,
                bytesTotal = 100L,
            ),
        )

        // Same-stick blip while running: preserveNoDeviceOperation keeps the operation,
        // and the lifecycle sync must not copy its stale zero bytes over the live tick.
        vm.onIntent(UiIntent.DeviceChanged(presence = DevicePresence.Absent))

        assertEquals(token, vm.state.operation?.token)
        assertEquals(50L, vm.progressFlow.value?.bytesDone)
    }

    @Test
    fun staleTickForAnotherTokenIsIgnored() {
        val vm = viewModel()
        val token = vm.nextOperationToken()
        val other = vm.nextOperationToken()
        vm.onIntent(
            UiIntent.OperationBegan(
                OperationProgress(OperationState.Queued, OperationTitle.SmartRead, token),
            ),
        )
        vm.onIntent(
            UiIntent.OperationUpdated(
                OperationProgress(OperationState.Running, OperationTitle.SmartRead, token),
            ),
        )
        val before = vm.progressFlow.value

        vm.publishLiveProgress(
            OperationProgress(
                state = OperationState.Running,
                title = OperationTitle.SmartRead,
                token = other,
                bytesDone = 99L,
                bytesTotal = 100L,
            ),
        )

        assertEquals(before, vm.progressFlow.value)
        assertNotEquals(other, vm.progressFlow.value?.token)
    }

    @Test
    fun terminalTransitionStillReachesBothFlowAndState() {
        val vm = viewModel()
        val token = vm.nextOperationToken()
        vm.onIntent(
            UiIntent.OperationBegan(
                OperationProgress(OperationState.Queued, OperationTitle.SmartRead, token),
            ),
        )
        vm.onIntent(
            UiIntent.OperationUpdated(
                OperationProgress(OperationState.Running, OperationTitle.SmartRead, token),
            ),
        )
        vm.onIntent(
            UiIntent.OperationUpdated(
                OperationProgress(OperationState.Completed, OperationTitle.SmartRead, token),
            ),
        )

        assertEquals(OperationState.Completed, vm.state.operation?.state)
        assertEquals(OperationState.Completed, vm.progressFlow.value?.state)
    }

    @Test
    fun phaseResetUpdatesFlowInsteadOfBeingDropped() {
        val vm = viewModel()
        val token = vm.nextOperationToken()
        vm.onIntent(
            UiIntent.OperationBegan(
                OperationProgress(OperationState.Queued, OperationTitle.SmartRead, token),
            ),
        )
        vm.onIntent(
            UiIntent.OperationUpdated(
                OperationProgress(
                    state = OperationState.Running,
                    title = OperationTitle.SmartRead,
                    token = token,
                    bytesDone = 0L,
                    bytesTotal = 100L,
                    phase = DiskOperationPhase.Write,
                ),
            ),
        )
        vm.publishLiveProgress(
            OperationProgress(
                state = OperationState.Running,
                title = OperationTitle.SmartRead,
                token = token,
                bytesDone = 50L,
                bytesTotal = 100L,
                phase = DiskOperationPhase.Write,
            ),
        )

        // Verify starts its own byte counter at zero; the phase change must republish.
        vm.onIntent(
            UiIntent.OperationUpdated(
                OperationProgress(
                    state = OperationState.Running,
                    title = OperationTitle.SmartRead,
                    token = token,
                    bytesDone = 0L,
                    bytesTotal = 100L,
                    phase = DiskOperationPhase.Verify,
                ),
            ),
        )

        assertEquals(DiskOperationPhase.Verify, vm.progressFlow.value?.phase)
        assertEquals(0L, vm.progressFlow.value?.bytesDone)
    }

    @Test
    fun terminalTransitionKeepsFinalByteCounters() {
        val vm = viewModel()
        val token = vm.nextOperationToken()
        vm.onIntent(
            UiIntent.OperationBegan(
                OperationProgress(OperationState.Queued, OperationTitle.SmartRead, token),
            ),
        )
        vm.onIntent(
            UiIntent.OperationUpdated(
                OperationProgress(OperationState.Running, OperationTitle.SmartRead, token),
            ),
        )
        vm.publishLiveProgress(
            OperationProgress(
                state = OperationState.Running,
                title = OperationTitle.SmartRead,
                token = token,
                bytesDone = 50L,
                bytesTotal = 100L,
            ),
        )
        vm.onIntent(
            UiIntent.OperationUpdated(
                OperationProgress(
                    state = OperationState.Completed,
                    title = OperationTitle.SmartRead,
                    token = token,
                    bytesDone = 100L,
                    bytesTotal = 100L,
                ),
            ),
        )

        assertEquals(100L, vm.state.operation?.bytesDone)
        assertEquals(100L, vm.progressFlow.value?.bytesDone)
        assertEquals(OperationState.Completed, vm.progressFlow.value?.state)
    }

    @Test
    fun deviceChangedDoesNotRevertFlowToOlderPhase() {
        val vm = viewModel()
        val token = vm.nextOperationToken()
        vm.onIntent(
            UiIntent.OperationBegan(
                OperationProgress(OperationState.Queued, OperationTitle.SmartRead, token),
            ),
        )
        vm.onIntent(
            UiIntent.OperationUpdated(
                OperationProgress(
                    state = OperationState.Running,
                    title = OperationTitle.SmartRead,
                    token = token,
                    bytesDone = 0L,
                    bytesTotal = 100L,
                    phase = DiskOperationPhase.Write,
                ),
            ),
        )
        // The ticker has already reached Verify while reducer state froze at the first
        // Running sample (Write). A same-stick blip must not drag the bar back.
        vm.publishLiveProgress(
            OperationProgress(
                state = OperationState.Running,
                title = OperationTitle.SmartRead,
                token = token,
                bytesDone = 0L,
                bytesTotal = 100L,
                phase = DiskOperationPhase.Verify,
            ),
        )

        vm.onIntent(UiIntent.DeviceChanged(presence = DevicePresence.Absent))

        assertEquals(token, vm.state.operation?.token)
        assertEquals(DiskOperationPhase.Verify, vm.progressFlow.value?.phase)
    }
}
