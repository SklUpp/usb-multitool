package usb.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import usb.formatBinarySize
import usb.multitool.R
import usb.ventoy.VentoyAssets
import usb.ventoy.VentoyDownloader
import usb.ventoy.VentoyReleaseProvenance
import usb.ventoy.VentoyReleaseStore

/**
 * Foreground `dataSync` owner for the up-to-512 MiB Ventoy archive download and store
 * publication. The download must not ride a ViewModel scope: it survives Activity
 * recreation, keeps the process alive while the user leaves the screen, and is stopped
 * only by its own completion, an explicit stop, or process death.
 *
 * One download runs at a time; results are published on [events] for the ViewModel to map
 * onto UI intents. The service never touches the USB device.
 */
class VentoyDownloadService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    @Volatile
    private var activeToken: Long? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val requestToken = intent?.getLongExtra(EXTRA_REQUEST_TOKEN, -1L) ?: -1L
        if (!startForegroundInternal()) {
            // The platform refused foreground promotion (background start):
            // fail this requester gracefully instead of crashing, and leave
            // the service stopped rather than started-but-never-foreground.
            if (intent?.action == ACTION_CANCEL) {
                activeToken?.let { _events.tryEmit(VentoyDownloadEvent.Cancelled(it)) }
            } else {
                val token = activeToken ?: requestToken.takeIf { it >= 0L }
                if (token != null) {
                    _events.tryEmit(
                        VentoyDownloadEvent.Failed(
                            token,
                            "Cannot start the Ventoy download in the foreground.",
                        ),
                    )
                }
            }
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_CANCEL) {
            val token = activeToken
            if (token != null && (requestToken < 0L || requestToken == token)) {
                // The ViewModel owns cancellation UI; this event is its terminal answer.
                _events.tryEmit(VentoyDownloadEvent.Cancelled(token))
                job?.cancel()
            } else {
                stopSelf(startId)
            }
            return START_NOT_STICKY
        }
        val upstreamVersion = intent?.getStringExtra(EXTRA_UPSTREAM_VERSION)
        if (requestToken < 0L) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (job?.isActive == true) {
            // Never leave a second requester waiting forever: reject it explicitly.
            _events.tryEmit(
                VentoyDownloadEvent.Failed(
                    requestToken,
                    "Another Ventoy download is already in progress.",
                ),
            )
            return START_NOT_STICKY
        }
        activeToken = requestToken
        job = scope.launch { runDownload(requestToken, upstreamVersion) }
        return START_NOT_STICKY
    }

    /** API 35+ dataSync timeout: the system is about to stop us; cancel and report. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        val token = activeToken
        job?.cancel()
        if (token != null) {
            _events.tryEmit(
                VentoyDownloadEvent.Failed(
                    token,
                    "Ventoy download timed out; the system stopped the foreground service.",
                ),
            )
        }
        // Remove the foreground state and stop *now*, synchronously: the
        // runDownload finally also does this, but its cancellation unwind (and
        // any in-flight store/network cleanup) is async and may land after the
        // platform timeout kill. Never rely on that finally alone here.
        stopForeground(STOP_FOREGROUND_REMOVE)
        // Unconditional: a later busy start may have raised the last startId, and must not
        // keep this already-timed-out service alive into the platform's timeout crash.
        stopSelf()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private suspend fun runDownload(requestToken: Long, upstreamVersion: String?) {
        val app = applicationContext
        val ownJob = currentCoroutineContext()[Job]
        try {
            val releaseName = upstreamVersion ?: VentoyAssets.PINNED_RELEASE
            val progress = ProgressReporter(requestToken, releaseName)
            val downloaded =
                if (upstreamVersion != null &&
                    VentoyDownloader.pinnedSourceOrNull(upstreamVersion) == null
                ) {
                    VentoyDownloader.downloadUnpinnedRelease(
                        cacheDir = app.cacheDir,
                        release = upstreamVersion,
                        isActive = { ownJob?.isActive == true },
                        onProgress = progress::report,
                    )
                } else {
                    val source = VentoyDownloader.pinnedDownloadSource(upstreamVersion)
                    VentoyDownloader.downloadRelease(
                        cacheDir = app.cacheDir,
                        release = source.release,
                        isActive = { ownJob?.isActive == true },
                        onProgress = progress::report,
                    )
                }
            val stored =
                VentoyReleaseStore.save(
                    filesDir = app.filesDir,
                    download = downloaded,
                    syncDirectory = ::fsyncDirectory,
                )
            _events.emit(
                VentoyDownloadEvent.Completed(requestToken, stored.toProvenance()),
            )
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (failure: Throwable) {
            VentoyReleaseStore.fatalCauseOrNull(failure)?.let { throw it }
            val event =
                when (failure) {
                    is VentoyReleaseStore.PromotionButUnconfirmedException ->
                        VentoyDownloadEvent.StoreChanged(
                            requestToken = requestToken,
                            provenance = failure.stored.toProvenance(),
                            requestedRelease = failure.requestedRelease,
                            kind = VentoyStoreChange.PromotionUnconfirmed,
                        )
                    is VentoyReleaseStore.PublishedButUnconfirmedException ->
                        VentoyDownloadEvent.StoreChanged(
                            requestToken = requestToken,
                            provenance = failure.stored.toProvenance(),
                            requestedRelease = failure.requestedRelease,
                            kind = VentoyStoreChange.PublishedUnconfirmed,
                        )
                    is VentoyReleaseStore.StoreUnknownException ->
                        VentoyDownloadEvent.StoreUnknown(
                            requestToken = requestToken,
                            requestedRelease = failure.requestedRelease,
                        )
                    is VentoyReleaseStore.StoreChangedException ->
                        VentoyDownloadEvent.StoreChanged(
                            requestToken = requestToken,
                            provenance = failure.stored.toProvenance(),
                            requestedRelease = failure.requestedRelease,
                            kind = VentoyStoreChange.Recovered,
                        )
                    else ->
                        VentoyDownloadEvent.Failed(
                            requestToken = requestToken,
                            message = failure.message ?: failure.javaClass.simpleName,
                        )
                }
            _events.emit(event)
        } finally {
            // Ignored start requests raise the last start id; stopSelf() is authoritative.
            if (activeToken == requestToken) activeToken = null
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    /** Makes a directory-entry change durable; failures abort the download, not hidden. */
    private fun fsyncDirectory(dir: File) {
        val fd = android.system.Os.open(dir.path, android.system.OsConstants.O_RDONLY, 0)
        try {
            android.system.Os.fsync(fd)
        } catch (failure: android.system.ErrnoException) {
            // EINVAL means this filesystem does not fsync directory entries; all file
            // data was already fsynced. Any other errno is a real failure.
            if (failure.errno != android.system.OsConstants.EINVAL) throw failure
        } finally {
            android.system.Os.close(fd)
        }
    }

    /**
     * Promotes the service to foreground; false when the platform refused with
     * `ForegroundServiceStartNotAllowedException` (background start on API 31+).
     * Any other failure still propagates — only that refusal is graceful.
     */
    private fun startForegroundInternal(): Boolean {
        val notification =
            Notification.Builder(this, CHANNEL_ID)
                .setContentTitle(getString(R.string.app_name))
                .setContentText(getString(R.string.ventoy_download))
                .setSmallIcon(R.drawable.ic_stat_usb)
                .setOngoing(true)
                .setContentIntent(mainActivityIntent())
                .build()
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            return true
        } catch (failure: RuntimeException) {
            if (isForegroundServiceStartNotAllowed(failure)) return false
            throw failure
        }
    }

    /** Throttles byte callbacks so neither the UI flow nor the notification churns. */
    private inner class ProgressReporter(
        private val requestToken: Long,
        private val release: String,
    ) {
        private var lastBytes = -1L
        private var lastPercent = -1

        fun report(bytes: Long, total: Long) {
            val percent = if (total > 0) ((bytes * 100) / total).toInt().coerceIn(0, 100) else -1
            if (bytes - lastBytes < PROGRESS_STEP_BYTES && percent == lastPercent) return
            lastBytes = bytes
            lastPercent = percent
            _events.tryEmit(VentoyDownloadEvent.Progress(requestToken, bytes, total))
            updateNotification(release, bytes, total, percent)
        }
    }

    private fun updateNotification(release: String, bytes: Long, total: Long, percent: Int) {
        val text =
            if (percent >= 0) {
                getString(R.string.ventoy_download_progress_percent, release, percent)
            } else if (bytes > 0L) {
                getString(
                    R.string.ventoy_download_progress_downloaded,
                    release,
                    formatBinarySize(bytes, java.util.Locale.getDefault()),
                )
            } else {
                getString(R.string.ventoy_download_progress, release)
            }
        val builder =
            Notification.Builder(this, CHANNEL_ID)
                .setContentTitle(getString(R.string.app_name))
                .setContentText(text)
                .setSmallIcon(R.drawable.ic_stat_usb)
                .setOngoing(true)
                .setContentIntent(mainActivityIntent())
        if (percent >= 0) {
            builder.setProgress(100, percent, false)
        } else {
            builder.setProgress(0, 0, true)
        }
        getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID, builder.build())
    }

    private fun mainActivityIntent(): PendingIntent {
        val intent = Intent(this, usb.multitool.MainActivity::class.java)
        return PendingIntent.getActivity(
            this,
            0,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    private fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT < 26) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val channel =
            NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.notification_channel_operations),
                NotificationManager.IMPORTANCE_LOW,
            )
        manager.createNotificationChannel(channel)
    }

    /** One-shot result of a download attempt; consumed by the ViewModel. */
    sealed interface VentoyDownloadEvent {
        val requestToken: Long

        data class Completed(
            override val requestToken: Long,
            val provenance: VentoyReleaseProvenance,
        ) : VentoyDownloadEvent

        data class StoreChanged(
            override val requestToken: Long,
            val provenance: VentoyReleaseProvenance,
            val requestedRelease: String,
            val kind: VentoyStoreChange,
        ) : VentoyDownloadEvent

        data class StoreUnknown(
            override val requestToken: Long,
            val requestedRelease: String,
        ) : VentoyDownloadEvent

        /** In-flight throughput; emitted at most every [PROGRESS_STEP_BYTES] or 1% steps. */
        data class Progress(
            override val requestToken: Long,
            val bytes: Long,
            val total: Long,
        ) : VentoyDownloadEvent

        /** Answered an explicit cancel from the shared operation action. */
        data class Cancelled(override val requestToken: Long) : VentoyDownloadEvent

        data class Failed(
            override val requestToken: Long,
            val message: String,
        ) : VentoyDownloadEvent
    }

    enum class VentoyStoreChange { PromotionUnconfirmed, PublishedUnconfirmed, Recovered }

    private fun VentoyReleaseStore.StoredRelease.toProvenance(): VentoyReleaseProvenance =
        VentoyReleaseProvenance(
            release = assets.release,
            archiveSha256 = archiveSha256,
            sourceUrl = sourceUrl,
            independentlyPinned = independentlyPinned,
        )

    companion object {
        private const val CHANNEL_ID = "usb.ventoy"
        private const val NOTIFICATION_ID = 43
        private const val EXTRA_REQUEST_TOKEN = "usb.service.VentoyDownloadService.TOKEN"
        private const val EXTRA_UPSTREAM_VERSION = "usb.service.VentoyDownloadService.VERSION"
        private const val ACTION_CANCEL = "usb.service.VentoyDownloadService.CANCEL"
        private const val PROGRESS_STEP_BYTES = 1L shl 20

        // Progress ticks are 1 MiB apart and may arrive while the main thread is busy;
        // dropping the oldest tick keeps the terminal Cancelled/Completed event.
        private val _events =
            MutableSharedFlow<VentoyDownloadEvent>(
                extraBufferCapacity = 8,
                onBufferOverflow = BufferOverflow.DROP_OLDEST,
            )
        val events: SharedFlow<VentoyDownloadEvent> = _events.asSharedFlow()

        /**
         * True only for `android.app.ForegroundServiceStartNotAllowedException`
         * (API 31+). The SDK guard keeps the API-31 class reference from ever
         * being resolved on API 28–30, where the type does not exist and the
         * platform cannot throw it.
         */
        internal fun isForegroundServiceStartNotAllowed(failure: Throwable): Boolean =
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                failure is android.app.ForegroundServiceStartNotAllowedException

        /** Starts the foreground download; a running download keeps its first request. */
        fun start(context: Context, requestToken: Long, upstreamVersion: String?) {
            val app = context.applicationContext
            val intent =
                Intent(app, VentoyDownloadService::class.java).apply {
                    putExtra(EXTRA_REQUEST_TOKEN, requestToken)
                    putExtra(EXTRA_UPSTREAM_VERSION, upstreamVersion)
                }
            try {
                if (Build.VERSION.SDK_INT >= 26) {
                    app.startForegroundService(intent)
                } else {
                    @Suppress("DEPRECATION")
                    app.startService(intent)
                }
            } catch (failure: RuntimeException) {
                // Background start refusal: the ViewModel already published a
                // Queued operation for this token, so answer it with the normal
                // failure event instead of crashing the caller.
                if (!isForegroundServiceStartNotAllowed(failure)) throw failure
                _events.tryEmit(
                    VentoyDownloadEvent.Failed(
                        requestToken,
                        "Cannot start the Ventoy download in the foreground.",
                    ),
                )
            }
        }

        /** Cancels [requestToken] when it is still the active download. */
        fun cancel(context: Context, requestToken: Long) {
            val app = context.applicationContext
            val intent =
                Intent(app, VentoyDownloadService::class.java).apply {
                    action = ACTION_CANCEL
                    putExtra(EXTRA_REQUEST_TOKEN, requestToken)
                }
            try {
                if (Build.VERSION.SDK_INT >= 26) {
                    app.startForegroundService(intent)
                } else {
                    @Suppress("DEPRECATION")
                    app.startService(intent)
                }
            } catch (failure: RuntimeException) {
                if (!isForegroundServiceStartNotAllowed(failure)) throw failure
                // Delivering the cancel intent is refused; stopService is
                // allowed from the background and tears the download down.
                // Answer with the same terminal Cancelled event the service
                // itself would have emitted.
                app.stopService(intent)
                _events.tryEmit(VentoyDownloadEvent.Cancelled(requestToken))
            }
        }
    }
}
