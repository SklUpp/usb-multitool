package usb.service

import android.app.ForegroundServiceStartNotAllowedException
import android.content.Context
import android.content.pm.ServiceInfo
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/**
 * Foreground-service contract, without any network or real download:
 *
 * - onTimeout stops the service synchronously (no job is running here, so the
 *   async runDownload finally can never be what stops it).
 * - A platform refusal to start in the foreground
 *   (ForegroundServiceStartNotAllowedException, API 31+) is answered with the
 *   normal Failed/Cancelled events instead of crashing the caller.
 *
 * Robolectric (sdk 33 by default) supplies the real framework classes; the
 * refusing Context is a mockk double because shadows do not simulate the
 * background-start refusal.
 */
@RunWith(RobolectricTestRunner::class)
class VentoyDownloadServiceTest {

    @Test
    fun classifiesOnlyForegroundServiceStartNotAllowed() {
        assertTrue(
            VentoyDownloadService.isForegroundServiceStartNotAllowed(
                ForegroundServiceStartNotAllowedException("background start"),
            ),
        )
        assertFalse(
            VentoyDownloadService.isForegroundServiceStartNotAllowed(
                IllegalStateException("other failure"),
            ),
        )
        assertFalse(
            VentoyDownloadService.isForegroundServiceStartNotAllowed(RuntimeException("boom")),
        )
    }

    @Test
    fun onTimeoutStopsSelfImmediatelyWithoutActiveDownload() {
        val service = Robolectric.buildService(VentoyDownloadService::class.java)
            .create()
            .get()
        service.onTimeout(7, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        val shadow = shadowOf(service)
        assertTrue(
            "onTimeout must remove the foreground notification synchronously",
            shadow.isForegroundStopped,
        )
        assertTrue(
            "stopForeground must use STOP_FOREGROUND_REMOVE",
            shadow.notificationShouldRemoved,
        )
        assertTrue(
            "onTimeout must stopSelf synchronously, not via the async finally",
            shadow.isStoppedBySelf,
        )
    }

    /** Context whose startForegroundService always hits the background-start refusal. */
    private fun denyingContext(): Context {
        val app = mockk<Context>(relaxed = true)
        every { app.applicationContext } returns app
        every { app.startForegroundService(any()) } throws
            ForegroundServiceStartNotAllowedException("background start not allowed")
        return app
    }

    /**
     * Runs [action] with a collector already subscribed (onSubscription fires
     * only after the SharedFlow slot is registered), then returns the next
     * event for [token]. Unique tokens per test keep the process-wide flow free
     * of cross-talk.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun awaitEventFor(token: Long, action: () -> Unit): VentoyDownloadService.VentoyDownloadEvent =
        kotlinx.coroutines.coroutineScope {
            val subscribed = CompletableDeferred<Unit>()
            val arrived = CompletableDeferred<VentoyDownloadService.VentoyDownloadEvent>()
            val collector = launch(Dispatchers.IO) {
                VentoyDownloadService.events
                    .onSubscription { subscribed.complete(Unit) }
                    .first { it.requestToken == token }
                    .let { arrived.complete(it) }
            }
            try {
                withTimeout(10_000) { subscribed.await() }
                action()
                withTimeout(10_000) { arrived.await() }
            } finally {
                collector.cancel()
            }
        }

    @Test
    fun startReportsFailureInsteadOfThrowingWhenForegroundStartNotAllowed() = runBlocking {
        val token = 424_242L
        val event = awaitEventFor(token) {
            VentoyDownloadService.start(denyingContext(), token, upstreamVersion = null)
        }
        assertTrue(
            "refused start must surface as Failed, was: $event",
            event is VentoyDownloadService.VentoyDownloadEvent.Failed,
        )
    }

    @Test
    fun cancelReportsCancelledInsteadOfThrowingWhenForegroundStartNotAllowed() = runBlocking {
        val token = 424_243L
        val event = awaitEventFor(token) {
            VentoyDownloadService.cancel(denyingContext(), token)
        }
        assertTrue(
            "refused cancel delivery must surface as Cancelled, was: $event",
            event is VentoyDownloadService.VentoyDownloadEvent.Cancelled,
        )
    }
}
