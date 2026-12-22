package usb.service

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

import usb.device.UsbExclusiveClaim
import usb.operation.DiskOperation

private val defaultProcessIoFailureReporter: (Throwable) -> Unit = { error ->
    error.printStackTrace()
}

/**
 * Process-safe disk work accessor. Owns the single-thread scope and [OperationExecutor].
 * Idle [ServiceControl.stopWhenIdle] must not cancel this controller — later [submit] still runs.
 */
class DiskController(
    wakeLock: OperationWakeLock = NoOpWakeLock,
    serviceControl: ServiceControl = NoOpServiceControl,
    dispatcher: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(1),
    private val failureReporter: (Throwable) -> Unit = defaultProcessIoFailureReporter,
) : OperationSubmitter, DiskWorkAccess {
    private val job = SupervisorJob()
    private val scope = CoroutineScope(job + dispatcher)
    val executor = OperationExecutor(scope, wakeLock = wakeLock, serviceControl = serviceControl, failureReporter = failureReporter)

    /**
     * Process-wide exclusive USB claim. Every ViewModel's files session uses this instance,
     * so two Activity instances in one process cannot claim the stick at the same time.
     */
    override val usbClaim = UsbExclusiveClaim()

    fun submit(operation: DiskOperation): OperationHandle = executor.submit(operation)

    override fun submit(operation: DiskOperation, token: OperationToken): OperationHandle =
        executor.submit(operation, token)

    override fun hasOutstandingWork(): Boolean = executor.hasOutstandingWork()
    override fun onDisconnected() = executor.onDisconnected()
    override fun onConnected(deviceId: String?) = executor.onConnected(deviceId)

    /** Rebind Android wake/service control without replacing the executor. */
    fun bind(wakeLock: OperationWakeLock, serviceControl: ServiceControl) {
        executor.bind(wakeLock, serviceControl)
    }

    /** Unbind only if [serviceControl] is still the active binding. */
    fun unbind(serviceControl: ServiceControl) {
        executor.unbind(serviceControl)
    }

    /**
     * Process-lifetime IO that survives ViewModel [CoroutineScope] cancellation.
     * Used for non-blocking files-volume teardown from onCleared.
     */
    fun runProcessIo(
        onFailure: (Throwable) -> Unit = failureReporter,
        block: () -> Unit,
    ) {
        scope.launch {
            runCatching(block).onFailure(onFailure)
        }
    }


    /** Terminal teardown only (process/app shutdown). Not used on idle service stop. */
    fun shutdown() {
        scope.cancel()
    }

    companion object {
        @Volatile
        private var shared: DiskController? = null

        /** Process-wide accessor for submitting disk work. */
        fun get(): DiskController {
            val existing = shared
            if (existing != null) return existing
            return synchronized(this) {
                shared ?: DiskController().also { shared = it }
            }
        }

        /** Test / service hook to install or clear the shared controller. */
        fun setForTest(controller: DiskController?) {
            synchronized(this) {
                shared = controller
            }
        }
    }
}
