package usb.multitool


import usb.files.AttachmentChangedException
import usb.files.AttachmentPin
import usb.files.AttachmentState
import usb.files.CloseEpochResult
import usb.files.FilesVolumeSession
import usb.files.FilesOperationPolicy
import usb.files.FilesOperationRunner
import android.content.Context
import android.content.Intent
import android.app.Application
import android.os.Looper
import android.content.ContentResolver
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import usb.ui.ShellTab
import usb.ui.VentoyPluginAliasUi
import usb.ui.VentoyPluginInjectionUi
import usb.ui.VentoyPluginSectionsUi
import usb.ui.ShellTabPersistence
import usb.ventoy.AutounattendBinding
import usb.ventoy.AutounattendState
import usb.ventoy.UnreadableProblem
import usb.ventoy.VentoyGlobalSettings
import usb.ventoy.VentoySettingsDocument
import usb.ventoy.VentoySettingsDocumentException
import usb.ventoy.VentoySettingsSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import usb.device.DiskException
import usb.device.TransferTuning
import usb.device.UsbDisk
import usb.device.withWriteTracking
import usb.service.DiskController
import usb.service.DiskWorkAccess
import usb.operation.DiskOperation
import usb.service.OperationHandle
import usb.service.OperationToken
import usb.service.OperationTokenGenerator
import usb.service.DiskService
import usb.service.VentoyDownloadService
import usb.ui.AppUiState
import usb.ui.FilesSortOrder
import usb.ui.BackupFolderAction
import usb.ui.PendingBackupFolderAction
import usb.ui.DeviceIdentity
import usb.ui.DevicePresence
import usb.ui.DestructiveAction
import usb.ui.isUsbDetached
import usb.ui.ventoyUpdateAfterDownloadAllowed
import usb.ui.FileEntry
import usb.ui.OperationFailure
import usb.ui.OperationProgress
import usb.ui.OperationTitle
import usb.ui.ReadScanOutcome
import usb.ui.SmartOutcome
import usb.ui.toOperationFailure
import usb.ui.toOperationResult
import usb.ui.OperationState
import usb.ui.UiEffect
import usb.ui.UiIntent
import usb.ui.demoAppUiState
import usb.ui.UiMessage
import usb.ui.UiMessageKey
import usb.ui.UiReducer
import usb.ui.JournalEntry
import usb.ui.JournalReducer
import usb.ui.appendBoundedEntry
import usb.ui.AppLanguage
import usb.ui.AppThemeMode
import usb.ui.VentoyPluginSettings
import usb.diagnostics.AppTraceLogger
import usb.diagnostics.RescueMap
import usb.saf.SafBackupFolder
import usb.fs.BlockDeviceFatCallback
import usb.fs.FatFs
import usb.fs.FatVolume
import usb.fs.UsbFsDirEntry
import usb.fs.withCloseSuppressing
import usb.requireLinkedEngine
import usb.ui.withStatus
import usb.ui.fatChildPath
import usb.ui.FilesDownloadBinding
import usb.ui.FilesBatchSelection
import usb.ui.FilesConflictDecision
import usb.ui.PartitionBinding
import usb.ui.matches
import usb.partition.PartitionTable
import usb.partition.VirtualPartition
import usb.image.ImageStaging
import usb.image.stageRawImageChunks
import usb.ventoy.VentoyAssets
import usb.ventoy.VentoyDownloader
import usb.ventoy.PersistencePreset
import usb.ventoy.VentoyIsoLibrary
import usb.ventoy.VentoyLayout
import usb.ventoy.VentoyPersistence
import usb.ventoy.VentoyPersistenceSpec
import usb.ventoy.VentoySetup
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.security.MessageDigest

internal fun <T> fingerprintOrNull(block: () -> T): T? = try {
    block()
} catch (cancel: kotlinx.coroutines.CancellationException) {
    throw cancel
} catch (_: DiskException) {
    null
} catch (_: IllegalArgumentException) {
    null
}
/** GPT critical backups in the shared backup folder use this deterministic prefix. */
internal fun isGptBackupName(name: String): Boolean =
    name.startsWith("gpt-critical-", ignoreCase = true) &&
        name.endsWith(".bin", ignoreCase = true)


class MainViewModel(
    application: Application,
    private val savedStateHandle: SavedStateHandle,
    /** Disk port; production default is the process singleton, tests inject a fake. */
    private val disk: DiskWorkAccess = DiskController.get(),
    /**
     * Upstream Ventoy release probe; production default hits the network. Tests inject a
     * fixed tag (or null) so Robolectric runs stay deterministic and offline.
     */
    private val upstreamReleaseChecker: () -> String? =
        { usb.ventoy.VentoyDownloader.checkLatestRelease() },
) : AndroidViewModel(application) {
    /** Unit tests may construct without a host-owned handle. */
    constructor(application: Application) : this(application, SavedStateHandle())
    private companion object {
        const val LANGUAGE_KEY = "language"
        /** Legacy two-state theme key kept in sync for downgrade/backward compatibility. */
        const val THEME_KEY = "dark_theme"
        /** Four-state theme selection (System, Dark, Light, Amoled). */
        const val THEME_MODE_KEY = "theme_mode"
        const val FILES_SORT_KEY = "files_sort_order"
        const val DEMO_MODE_KEY = "demo_mode"
        /** Persisted SAF tree shared by image+map folders and GPT copies. */
        const val BACKUP_FOLDER_URI_KEY = "backup_folder_uri"
        const val BACKUP_FOLDER_NAME_KEY = "backup_folder_name"
        const val PROGRESS_TICK_MS = 120L
        /** Log-append interval: coarser than the UI progress tick to keep the ring buffer readable. */
        const val LOG_TICK_MS = 1_000L
    }

    private val stateFlow = MutableStateFlow(AppUiState())

    /** Observable source for Compose; collect it instead of reading [state] in composition. */
    val uiState: StateFlow<AppUiState> = stateFlow.asStateFlow()

    /**
     * Plain accessor for callbacks and tests. Compose must collect [uiState]: this getter
     * is not observable and would freeze the screen at its first frame.
     */
    val state: AppUiState get() = stateFlow.value

    /** Throughput meter and last sample for the shared download operation. */
    private var ventoyDownloadMeter: DiskOperation? = null
    private var ventoyDownloadBytesDone = 0L
    private var ventoyDownloadBytesTotal = 0L

    /**
     * Download token whose verified completion already armed (or deliberately skipped)
     * the one automatic Update confirmation. Duplicate service events and stale replays
     * cannot open a second dialog or loop back into another download.
     */
    private var ventoyUpdateAfterDownloadToken: OperationToken? = null

    /**
     * High-frequency operation ticker. [state] only carries lifecycle-coarse operation
     * updates (Queued, first Running, terminal); 120 ms samples land here so the shell can
     * recompose progress without rebuilding the root state.
     */
    private val _progressFlow = MutableStateFlow<OperationProgress?>(null)
    val progressFlow: StateFlow<OperationProgress?> = _progressFlow.asStateFlow()

    /**
     * Full shell journal. Lives outside [AppUiState] so appending a line (Files and
     * destructive operations log once per second) does not publish a new root state and
     * recompose the active screen. Bounded by [JournalReducer]; cleared only on request.
     * Rows are tagged with the operation running when they were appended, so the status
     * dialog can show the current operation without a second list.
     */
    private val _journal = MutableStateFlow<List<JournalEntry>>(emptyList())
    val journal: StateFlow<List<JournalEntry>> = _journal.asStateFlow()

    /** Untagged display/export text of [journal]. */
    val journalLines: List<String> get() = _journal.value.map { it.line }

    /** Latched when a Ventoy volume/disk close could not be confirmed; never auto-cleared. */
    @Volatile private var unconfirmedVentoyClose: Throwable? = null

    /** Main-thread gate so repeated reconnect taps cannot launch overlapping closes. */
    @Volatile private var reconnectInFlight: Boolean = false

    /**
     * Mirror [state].operation] into [progressFlow] without ever rolling live bytes back:
     * same token/state/title only republishes when the reducer sample is newer than the
     * flow (un-migrated tickers), so DeviceChanged/log intents cannot rewind the bar.
     */
    private fun syncProgressFlow() {
        val current = state.operation
        val shown = _progressFlow.value
        if (current != null && shown != null &&
            current.token == shown.token &&
            current.state == shown.state &&
            current.title == shown.title
        ) {
            val currentPhaseRank = current.phase?.ordinal ?: -1
            val shownPhaseRank = shown.phase?.ordinal ?: -1
            if (currentPhaseRank < shownPhaseRank ||
                (currentPhaseRank == shownPhaseRank && current.bytesDone <= shown.bytesDone)
            ) {
                return
            }
        }
        _progressFlow.value = current
    }

    /** Publish one post-transition sample; ignores stale tokens and terminal/dismissed ops. */
    internal fun publishLiveProgress(progress: OperationProgress) {
        val op = state.operation
        if (op != null &&
            op.token == progress.token &&
            (op.state == OperationState.Queued || op.state == OperationState.Running)
        ) {
            _progressFlow.value = progress
        }
    }

    /** Owns download/batch picker slots and the FIFO effect channel for launches. */
    internal val safPicker =
        SafPickerCoordinator(
            resolver = application.contentResolver,
            intents = { onIntent(it) },
        )
    val pickerEvents: Flow<UiEffect> = safPicker.effects

    internal val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    /** Survives [onCleared]: a committed folder clear must still drop its persisted grant. */
    private val backupGrantScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    /** Survives ViewModel scope cancellation so completion can still release the handle. */
    private var activeHandle: OperationHandle? = null
    internal val pendingDownloadBinding: FilesDownloadBinding?
        get() = safPicker.pendingDownloadBinding
    internal val pendingDownloadRequestId: Long
        get() = safPicker.pendingDownloadRequestId
    @Volatile private var pendingRawStagingPath: String? = null
    /** SAF upload picked while a probe transiently owns the stick; retried on Ready. */
    private var pendingBatchUpload: UiIntent.UploadBatchDocs? = null
    /**
     * Staged path whose session ownership was already confirmed by [ImageStaging.isManaged].
     * Re-verifying it for every intent costs canonical-path syscalls on the main thread, and
     * the registry can only lose the entry through this class's own delete (or process death,
     * which also empties [state.stagedRawImagePath]). Deletes invalidate it.
     */
    private var ownedStagedPath: String? = null
    private val rawMeasurement by lazy {
        RawSourceMeasurementCoordinator(
            scope = scope,
            resolver = { getApplication<Application>().contentResolver },
            state = { state },
            onIntent = ::onIntent,
        )
    }
    // Parked batch transfer and conflict types now live on FilesCoordinator.
    private var windowsImageHandle: OperationHandle? = null
    private val activeHandles = java.util.concurrent.ConcurrentHashMap.newKeySet<OperationHandle>()
    private val operationGenerations = java.util.concurrent.ConcurrentHashMap<OperationToken, Long>()
    /** Attachment identity, published atomically: device and generation always change together. */
    private val attachment = AttachmentState<UsbDevice>()
    private val attachGeneration: Long get() = attachment.snapshot().generation
    internal val attachedDevice: UsbDevice? get() = attachment.snapshot().device

    internal fun nextOperationToken(): OperationToken = OperationTokenGenerator.next()
    // GPT/rescue/folder pick generations live on SafBackupCoordinator.
    private val ventoyUpstreamCache by lazy {
        usb.ventoy.VentoyUpstreamCache(getApplication<Application>())
    }
    @Volatile
    var usbManager: UsbManager? = null
        private set

    /**
     * One token per ViewModel (survives rotation, not process death). A backup-folder pick
     * restored from saved state keeps the old token, so a new process can never consume it.
     */
    val backupFolderLaunchToken: String = java.util.UUID.randomUUID().toString()

    /** One-snapshot view used by the picker target check; same source as the dispatch pin. */
    internal fun attachmentSnapshot(): AttachmentState.Snapshot<UsbDevice> = attachment.snapshot()

    /** True once the background startup read has been published. */
    @Volatile
    internal var startupDone = false
        private set

    /** Optional observer for the splash host: fires once the startup gate releases. */
    internal var onStartupDone: (() -> Unit)? = null

    // User edits win over a startup read that was already in flight.
    @Volatile private var startupLanguageDirty = false
    @Volatile private var startupPendingThemeMode: AppThemeMode? = null
    @Volatile private var startupPendingSort: FilesSortOrder? = null
    @Volatile private var startupSortDirty = false
    @Volatile private var startupFolderDirty = false

    private fun deviceKey(device: UsbDevice?): String? =
        device?.let { "${it.deviceId}:${it.deviceName}" }

    /**
     * Immutable pin for a files operation accepted now: attach generation + device key.
     * Captured on the main thread before the operation is queued; null means detached and
     * the operation must fail before touching any volume. Both halves come from one
     * [AttachmentState] snapshot.
     */
    private fun currentAttachmentPin(): AttachmentPin? {
        val live = attachment.snapshot()
        return live.device?.let { device -> AttachmentPin(live.generation, deviceKey(device)!!) }
    }

    /**
     * The live attachment is still the one an operation was accepted for, read from one
     * snapshot. Never combine a generation read and a device read from different publishes:
     * a same-key replug (same deviceId/name, new generation) must still fail the check.
     */
    private fun attachmentMatches(generation: Long, key: String?): Boolean {
        val live = attachment.snapshot()
        return live.generation == generation && deviceKey(live.device) == key
    }

    /** One-snapshot variant of `attachGeneration == gen && attachedDevice?.deviceId == id`. */
    private fun attachmentIs(generation: Long, device: UsbDevice?): Boolean {
        val live = attachment.snapshot()
        return live.generation == generation && live.device?.deviceId == device?.deviceId
    }

    /** One-snapshot variant of `attachGeneration == gen && attachedDevice != null`. */
    private fun attachmentLive(generation: Long): Boolean {
        val live = attachment.snapshot()
        return live.generation == generation && live.device != null
    }

    private val languagePrefs =
        application.getSharedPreferences("ui_prefs", Context.MODE_PRIVATE)

    /**
     * Structured, redacted trace in app-private storage (`filesDir/trace`), two 512 KiB
     * files. The screen journal stays short; this file carries the detail for diagnosis.
     */
    private val trace = AppTraceLogger(getApplication<Application>().filesDir)

    /** Same redacted trace file, reachable from Activity-side picker callbacks. */
    fun traceEvent(event: String, vararg fields: Pair<String, Any?>) {
        trace.log(event, *fields)
    }

    /**
     * The ViewModel's live logger, shared with Activity-side trace export.
     * Export must use this instance (not a fresh [AppTraceLogger] over the same
     * directory): [AppTraceLogger.snapshot] flushes this logger's queued events
     * before reading, so the export includes everything logged so far.
     */
    val traceLogger: AppTraceLogger
        get() = trace

    private val safBackup by lazy {
        SafBackupCoordinator(
            scope = scope,
            resolver = getApplication<Application>().contentResolver,
            intents = { onIntent(it) },
            log = { msg ->
                val parts = msg.split(' ', limit = 2)
                if (parts.size == 2 && '=' in parts[1]) {
                    val fields =
                        parts[1].split(' ').mapNotNull { token ->
                            val eq = token.indexOf('=')
                            if (eq <= 0) null
                            else token.substring(0, eq) to token.substring(eq + 1)
                        }
                    trace.log(parts[0], *fields.toTypedArray())
                } else {
                    trace.log(msg)
                }
            },
            prefs = languagePrefs,
            backupFolderUriKey = BACKUP_FOLDER_URI_KEY,
            backupFolderNameKey = BACKUP_FOLDER_NAME_KEY,
            liveState = { state },
        )
    }


    internal val backupActions by lazy {
        BackupActionCoordinator(
            attachment = { attachment.snapshot() },
            state = { state },
            safBackup = safBackup,
            intents = ::onIntent,
            logFolderLost = { trace.log("backup.folder_lost", "action" to it.name) },
        )
    }

    private val filesCoordinator by lazy {
        FilesCoordinator(
            scope = scope,
            volume = filesSession,
            runner = filesOperationRunner,
            submitter = disk,
            pin = ::currentAttachmentPin,
            state = { state },
            intents = { onIntent(it) },
            log = { msg ->
                val parts = msg.split(' ', limit = 2)
                if (parts.size == 2 && '=' in parts[1]) {
                    val fields =
                        parts[1].split(' ').mapNotNull { token ->
                            val eq = token.indexOf('=')
                            if (eq <= 0) null
                            else token.substring(0, eq) to token.substring(eq + 1)
                        }
                    trace.log(parts[0], *fields.toTypedArray())
                } else {
                    trace.log(msg)
                }
            },
            onHandleStarted = { handle, makeCurrent ->
                if (makeCurrent) activeHandle = handle
                activeHandles.add(handle)
            },
            onHandleFinished = { handle ->
                if (activeHandle === handle) activeHandle = null
                activeHandles.remove(handle)
            },
            resolver = { getApplication<Application>().contentResolver },
            nextToken = ::nextOperationToken,
            publishProgress = ::publishLiveProgress,
        )
    }
    private val filesSession: FilesVolumeSession =
        FilesVolumeSession(
            currentAttachment = { currentAttachmentPin() },
            openMounted = { partitionId, writable, pin, lease ->
                usbOpenBoundary.openMountedFilesVolume(partitionId, writable, pin, lease)
            },
            claim = disk.usbClaim,
        )
    private val filesOperationRunner = FilesOperationRunner(filesSession)
    /** SAF picker glue: image picks, cancellation, metadata and bounded preview reads. */
    private val safPickerHost by lazy {
        SafPickerHost(
            scope = scope,
            resolver = getApplication<Application>().contentResolver,
            filesSession = filesSession,
            currentAttachmentPin = ::currentAttachmentPin,
            selectedPartitionId = { state.selectedPartitionId },
            onIntent = ::onIntent,
            onIntentDeferred = ::onIntentDeferred,
            trace = { event, fields -> trace.log(event, *fields) },
            logLine = ::logLine,
        )
    }
    private val usbOpenBoundary: UsbOpenBoundary by lazy {
        UsbOpenBoundary(
            currentAttachment = { attachment.snapshot() },
            usbManager = { usbManager },
            filesSession = filesSession,
            trace = trace,
            deviceKey = ::deviceKey,
        )
    }
    private val destructive by lazy {
        DestructiveOperationCoordinator(
            application = getApplication(),
            disk = disk,
            scope = scope,
            state = { state },
            attachGeneration = { attachGeneration },
            openRawDisk = ::openRawDisk,
            intents = ::onIntent,
            publishProgress = ::publishLiveProgress,
            logLine = ::logLine,
            nextToken = ::nextOperationToken,
            activeHandle = { activeHandle },
            setActiveHandle = { activeHandle = it },
            activeHandles = activeHandles,
            refreshPartitions = ::refreshPartitions,
            readBlob = safBackup::readBlob,
            readText = ::readTextDocument,
            contentInfo = ::contentInfo,
            contentLastModified = ::contentLastModified,
            backupDirectory = ::backupDirectory,
            timestamp = ::timestamp,
            ventoyAssets = ::ventoyAssetsForInstall,
            settingsSuffix = ::settingsSuffix,
            closeFilesVolume = { filesSession.close()?.let { throw it } },
        )
    }
    private val filesystemUsage by lazy {
        FilesystemUsageCoordinator(
            scope = scope,
            state = { state },
            updateState = { stateFlow.value = it },
            attachment = { attachment.snapshot() },
            deviceKey = ::deviceKey,
            session = filesSession,
            intents = ::onIntent,
            deferredIntents = ::onIntentDeferred,
        )
    }

    /**
     * The one phone-import inspection allowed to open USB. Replaced/cleared atomically; workers
     * compare the immutable ticket instead of reading mutable state from a background thread.
     */
    private val inspectionOwner = InspectionOwnership()

    /**
     * Runs after every property delegate and session field is initialized: init coroutines
     * use Main.immediate and may call onIntent synchronously, which touches filesystemUsage
     * and other late-declared delegates.
     */
    init {
        val restoredTab = ShellTabPersistence.read(savedStateHandle) ?: ShellTab.Files
        stateFlow.value = state.copy(tab = restoredTab)
        // Seed the handle so a kill before any SelectTab still restores the same tab.
        ShellTabPersistence.write(savedStateHandle, restoredTab)
        // Demo mode (debug UI preview): seed the fake stick before startup prefs copy over.
        if (languagePrefs.getBoolean(DEMO_MODE_KEY, false)) {
            stateFlow.value = demoAppUiState(state)
        }
        DiskService.initialize(application)
        // Download results are produced by the foreground service, not this scope.
        scope.launch {
            VentoyDownloadService.events.collect { event -> onVentoyDownloadEvent(event) }
        }
        // Persisted prefs and SAF binder checks are disk/process work: never on the main thread.
        scope.launch {
            try {
                val startup = withContext(Dispatchers.IO) { readStartupState(application) }
                val loadedMode = startupPendingThemeMode ?: startup.themeMode
                val loadedSort = startupPendingSort ?: startup.filesSortOrder
                val loadedDark = loadedMode != AppThemeMode.Light
                stateFlow.value =
                    state.copy(
                        language = if (startupLanguageDirty) state.language else startup.language,
                        themeMode = loadedMode,
                        filesScreen = state.filesScreen.copy(
                            filesSortOrder =
                                if (startupSortDirty) state.filesScreen.filesSortOrder else loadedSort,
                        ),
                        backupFolderUri =
                            if (startupFolderDirty) state.backupFolderUri else startup.folder.uri,
                        backupFolderName =
                            if (startupFolderDirty) state.backupFolderName else startup.folder.name,
                        backupFolderUsable =
                            if (startupFolderDirty) state.backupFolderUsable else startup.folder.usable,
                    )
                languagePrefs.edit()
                    .putBoolean(THEME_KEY, loadedDark)
                    .putString(THEME_MODE_KEY, loadedMode.name)
                    .putString(FILES_SORT_KEY, loadedSort.name)
                    .apply()
                if (startup.leftoverCount > 0) {
                    onIntent(
                        UiIntent.Status(
                            UiMessage.Key(
                                UiMessageKey.StagingLeftovers,
                                listOf(startup.leftoverCount),
                            ),
                        ),
                    )
                }
            } finally {
                // Even a corrupt prefs read must release startup-pending gates and the splash.
                startupDone = true
                onStartupDone?.invoke()
            }
        }
        val storeRevision = state.ventoyStoreRevision
        scope.launch {
            val app = application
            val bundled = withContext(Dispatchers.IO) {
                VentoyAssets.bundledRelease(app.assets)
            }
            val storeState =
                withContext(Dispatchers.IO) {
                    when (val inspection =
                        usb.ventoy.VentoyReleaseStore.inspect(app.filesDir)) {
                        usb.ventoy.VentoyReleaseStore.Inspection.Absent ->
                            usb.ventoy.VentoyReleaseStoreState.Absent
                        usb.ventoy.VentoyReleaseStore.Inspection.Unknown ->
                            usb.ventoy.VentoyReleaseStoreState.Unknown
                        usb.ventoy.VentoyReleaseStore.Inspection.Corrupt ->
                            usb.ventoy.VentoyReleaseStoreState.Corrupt
                        is usb.ventoy.VentoyReleaseStore.Inspection.Verified -> {
                            val stored = inspection.stored
                            usb.ventoy.VentoyReleaseStoreState.Verified(
                                usb.ventoy.VentoyReleaseProvenance(
                                    release = stored.assets.release,
                                    archiveSha256 = stored.archiveSha256,
                                    sourceUrl = stored.sourceUrl,
                                    independentlyPinned = stored.independentlyPinned,
                                ),
                            )
                        }
                    }
                }
            onIntent(UiIntent.SetVentoyBundledRelease(bundled))
            onIntent(UiIntent.SetVentoyStoreState(storeRevision, storeState))
        }
    }

    private fun inspectionAttachmentStillHere(ticket: InspectionTicket): Boolean {
        val live = attachment.snapshot()
        return live.generation == ticket.attachGeneration &&
            deviceKey(live.device) == ticket.deviceKey
    }


    override fun onCleared() {
        usb.operation.OperationLifecyclePolicy.cancelAll(activeHandles)
        pendingRawStagingPath?.let { path ->
            if (state.stagedRawImagePath != path) {
                runCatching { ImageStaging.deleteIfManaged(getApplication<Application>().filesDir, path) }
            }
        }
        pendingRawStagingPath = null
        safPicker.clearDownload()
        inspectionOwner.cancel(cancelUsb = true)
        // Cancel usage/mount jobs first so async close cannot observe an empty session
        // while a still-running measure mounts after the close.
        filesystemUsage.cancel(markWaiting = false)
        val sessionToClose = filesSession
        safPicker.closeEffects()
        super.onCleared()
        scope.cancel()
        // Close off the main thread: umount/sync can block for seconds–minutes.
        // Process-lifetime DiskController scope survives this ViewModel cancel.
        // Process-IO scope is not on the UI port (see ADR-002): teardown must survive VM cancel.
        DiskController.get().runProcessIo {
            val error = try {
                sessionToClose.close()
            } catch (t: Throwable) {
                t
            }
            if (error != null) {
                trace.log(
                    "volume.close.onCleared",
                    "error" to (error.message ?: error.javaClass.simpleName),
                )
            }
        }
    }

    private fun persistThemeMode(mode: AppThemeMode) {
        languagePrefs.edit()
            .putString(THEME_MODE_KEY, mode.name)
            .putBoolean(THEME_KEY, mode != AppThemeMode.Light)
            .apply()
    }

    private fun readLanguage(): AppLanguage =
        runCatching {
            AppLanguage.valueOf(
                languagePrefs.getString(LANGUAGE_KEY, AppLanguage.System.name)
                    ?: AppLanguage.System.name,
            )
        }.getOrDefault(AppLanguage.System)

    /** Four-state mode; older installs only have the boolean key. Unset means System. */
    private fun readThemeMode(): AppThemeMode =
        runCatching {
            languagePrefs.getString(THEME_MODE_KEY, null)?.let { AppThemeMode.valueOf(it) }
                ?: when {
                    !languagePrefs.contains(THEME_KEY) -> AppThemeMode.System
                    languagePrefs.getBoolean(THEME_KEY, true) -> AppThemeMode.Dark
                    else -> AppThemeMode.Light
                }
        }.getOrDefault(AppThemeMode.System)

    private fun readFilesSortOrder(): FilesSortOrder =
        runCatching {
            FilesSortOrder.valueOf(
                languagePrefs.getString(FILES_SORT_KEY, FilesSortOrder.NameAsc.name)
                    ?: FilesSortOrder.NameAsc.name,
            )
        }.getOrDefault(FilesSortOrder.NameAsc)

    private data class StoredBackupFolder(
        val uri: String?,
        val name: String?,
        val usable: Boolean,
    )

    private data class StartupState(
        val folder: StoredBackupFolder,
        val language: AppLanguage,
        val themeMode: AppThemeMode,
        val leftoverCount: Int,
        val filesSortOrder: FilesSortOrder,
    )

    /** Disk/SAF work for [init]; must run off the main thread. */
    private fun readStartupState(application: Application): StartupState {
        val folder = readBackupFolder()
        val language = readLanguage()
        val themeMode = readThemeMode()
        val filesSortOrder = readFilesSortOrder()
        // Purge a server answer cached by a previous app version before it can be used.
        ventoyUpstreamCache.readRelease()
        // Name is not ownership proof: only old raw-* leftovers are collected here;
        // anything still present needs a user decision and is reported to the UI.
        val leftoverCount =
            runCatching {
                ImageStaging.cleanStaleFiles(application.filesDir)
                ImageStaging.listStagingFiles(application.filesDir).size
            }.getOrDefault(0)
        return StartupState(folder, language, themeMode, leftoverCount, filesSortOrder)
    }

    private fun hasPersistedWrite(uriString: String): Boolean =
        runCatching {
            getApplication<Application>().contentResolver.persistedUriPermissions.any {
                it.isWritePermission && it.uri.toString() == uriString
            }
        }.getOrDefault(false)

    private fun readBackupFolder(): StoredBackupFolder {
        val uri = languagePrefs.getString(BACKUP_FOLDER_URI_KEY, null)
            ?.takeIf { it.isNotBlank() }
            ?: return StoredBackupFolder(null, null, false)
        val name = languagePrefs.getString(BACKUP_FOLDER_NAME_KEY, null)
        return StoredBackupFolder(uri, name, hasPersistedWrite(uri))
    }

    /** Clear a persisted SAF grant unless a newer pick/clear superseded [operationGeneration]. */
    private fun releaseBackupFolderGrant(uriString: String?, operationGeneration: Long) {
        if (uriString == null) return
        val app = getApplication<Application>()
        val prefs = languagePrefs
        // Process-lifetime scope, not the ViewModel scope: onCleared must not cancel the
        // prefs removal/release after the UI already committed the clear.
        backupGrantScope.launch {
            // Same lock as SafBackupCoordinator.onFolderPicked: state/prefs update and the
            // release cannot interleave with a reselect's take/prefs commit.
            SafBackupGrantLock.mutex.withLock {
                // A newer clear/pick (possibly from another ViewModel) superseded this one.
                if (SafBackupGrantLock.currentGeneration() != operationGeneration) {
                    return@withLock
                }
                if (prefs.getString(BACKUP_FOLDER_URI_KEY, null) != uriString) {
                    return@withLock
                }
                prefs.edit()
                    .remove(BACKUP_FOLDER_URI_KEY)
                    .remove(BACKUP_FOLDER_NAME_KEY)
                    .apply()
                runCatching {
                    app.contentResolver.releasePersistableUriPermission(
                        Uri.parse(uriString),
                        Intent.FLAG_GRANT_READ_URI_PERMISSION or
                            Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                    )
                }
            }
        }
    }

    fun hasUsableBackupFolder(): Boolean = backupActions.hasUsableFolder()

    fun startCreateWithBackupFolder(action: BackupFolderAction) =
        backupActions.startCreate(action)

    suspend fun onBackupFolderPicked(uri: Uri): Boolean = backupActions.onFolderPicked(uri)

    fun requestBackupAction(action: BackupFolderAction) = backupActions.request(action)

    fun requestPinnedBackupAction(
        action: BackupFolderAction,
        expected: PendingBackupFolderAction,
    ) = backupActions.requestPinned(action, expected)

    /**
     * Keep a picked SAF upload until the stick is Ready. Returning from SAF can race a
     * lifecycle re-probe; dropping the result would silently lose the user's selection.
     */
    fun queueBatchUpload(intent: UiIntent.UploadBatchDocs) {
        if (state.actionsEnabled) {
            onIntent(intent)
            return
        }
        pendingBatchUpload = intent
        onIntent(intent)
        onIntent(UiIntent.Status(UiMessage.Key(UiMessageKey.UploadQueued)))
    }

    fun onIntent(intent: UiIntent) {
        // Reducers and the generation table assume one writer on Main. A DiskOperation body
        // (e.g. rescue-map updates) can call back from the controller's IO thread; marshal
        // instead of letting a second thread mutate the same bookkeeping.
        // Disk workers are looperless threads, so compare the thread, not the looper.
        // Only a real non-main thread is marshalled; a JVM test thread with no main looper
        // (and Robolectric's main thread) stays synchronous.
        val mainLooper = Looper.getMainLooper()
        if (mainLooper != null && Thread.currentThread() !== mainLooper.thread) {
            onIntentDeferred(intent)
            return
        }
        // Demo mode is host-owned seeding, not a reducer transition: persist the flag
        // and swap the whole fake attachment in/out without touching disk state.
        if (intent is UiIntent.SetDemoMode) {
            languagePrefs.edit().putBoolean(DEMO_MODE_KEY, intent.enabled).apply()
            stateFlow.value = if (intent.enabled) {
                demoAppUiState(state.copy(demoMode = true))
            } else {
                AppUiState(
                    language = state.language,
                    themeMode = state.themeMode,
                    tab = state.tab,
                )
            }
            syncProgressFlow()
            return
        }
        // While demo mode seeds a fake stick, real attach/scan/listing events must
        // not wipe it (emulator startup scans and fake-engine list failures would
        // otherwise clear the seeded partitions and file listing).
        if (state.demoMode && (
                intent is UiIntent.DeviceChanged ||
                    intent is UiIntent.FilesListed ||
                    intent is UiIntent.FilesListFailed ||
                    intent is UiIntent.RefreshFiles ||
                    intent is UiIntent.SelectPartition
            )
        ) {
            return
        }
        // Keep the out-of-state journal current before any reducer work: append/clear
        // never touch AppUiState, so a log line cannot republish the root shell state.
        // Lines appended while an operation is live carry its token for the status dialog.
        JournalReducer.reduce(_journal.value, intent, state.operation?.token)
            ?.let { _journal.value = it }
        // A reset must beat every inspection already in flight, not just the UI fields.
        when (intent) {
            UiIntent.ResetRescueSelection -> safBackup.invalidateRescueSelection()
            UiIntent.ResetGptSelection -> safBackup.invalidateGptSelection()
            else -> Unit
        }
        val previousTab = state.tab
        if (!startupDone) {
            when (intent) {
                is UiIntent.SetLanguage -> startupLanguageDirty = true
                is UiIntent.SetFilesSort -> startupSortDirty = true
                is UiIntent.SetBackupFolder -> startupFolderDirty = true
                else -> Unit
            }
        }
        if (intent is UiIntent.SetLanguage) {
            languagePrefs.edit().putString(LANGUAGE_KEY, intent.language.name).apply()
        }
        if (intent is UiIntent.SetThemeMode) {
            if (startupDone) {
                persistThemeMode(intent.mode)
            } else {
                startupPendingThemeMode = intent.mode
            }
        }
        if (intent is UiIntent.SetFilesSort) {
            if (startupDone) {
                languagePrefs.edit().putString(FILES_SORT_KEY, intent.order.name).apply()
            } else {
                startupPendingSort = intent.order
            }
        }
        if (intent is UiIntent.SetFilesSearch) {
            filesCoordinator.search(intent.query, intent.rootPath)
        }
        val clearedBackupFolder =
            (intent as? UiIntent.SetBackupFolder)?.takeIf { it.uri == null }
        val clearedBackupUri =
            clearedBackupFolder?.let {
                state.backupFolderUri
                    ?: languagePrefs.getString(BACKUP_FOLDER_URI_KEY, null)
            }
        val filesDir = getApplication<Application>().filesDir
        // Surviving UI staged path after process death is not session-owned — clear label only.
        val staleStaged = state.stagedRawImagePath
        if (staleStaged != null && staleStaged != ownedStagedPath) {
            if (ImageStaging.isManaged(filesDir, staleStaged)) {
                ownedStagedPath = staleStaged
            } else {
                ownedStagedPath = null
                stateFlow.value =
                    state.copy(
                        stagedRawImagePath = null,
                        stagedRawImageLabel = null,
                    ).withStatus(UiMessage.Key(UiMessageKey.StaleStagedImage))
            }
        }
        var stagingMutationFailed = false
        fun deleteOwnedOrReport(path: String?): Boolean {
            // The delete can drop the registry entry behind a cached verdict; never reuse it.
            ownedStagedPath = null
            return runCatching { ImageStaging.deleteIfManaged(filesDir, path) }
                .onFailure { err ->
                    stagingMutationFailed = true
                    stateFlow.value = state.withStatus(
                        UiMessage.Key(
                            UiMessageKey.CannotDeleteStaging,
                            listOf(err.message ?: err.javaClass.simpleName),
                        ),
                    )
                }
                .getOrDefault(false)
        }
        when (intent) {
            is UiIntent.ClearStagedRawImage -> if (intent.deleteFile && !state.isRunning && state.operation?.state != OperationState.Queued && state.pendingDecision == null) deleteOwnedOrReport(state.stagedRawImagePath)
            is UiIntent.SetStagedRawImage -> if (!state.isRunning && state.operation?.state != OperationState.Queued && state.pendingDecision == null) {
                val previous = state.stagedRawImagePath
                if (previous != null && previous != intent.path) deleteOwnedOrReport(previous)
            }
            is UiIntent.SetImage -> if (intent.uri != null &&
                !state.isRunning &&
                state.operation?.state != OperationState.Queued &&
                state.pendingDecision == null
            ) {
                // Same lock as the reducer: whenever a new pick replaces the source it also
                // clears the staged copy, so the file must not be orphaned on a detached stick.
                deleteOwnedOrReport(state.stagedRawImagePath)
            }
            else -> Unit
        }
        if (stagingMutationFailed) return
        val preserveNoDeviceOperation =
            intent is UiIntent.DeviceChanged &&
                intent.device == null &&
                isUsbDetached(intent.presence) &&
                state.operation?.let { operationGenerations[it.token] == attachGeneration } == true
        val result = UiReducer.reduce(state, intent)
        var adjustedResult =
            if (preserveNoDeviceOperation && result.state.operation == null) {
                result.copy(
                    state = result.state.copy(
                        operation = state.operation,
                        // Carried forward, not a new emission: no sequence bump.
                        statusMessage = state.statusMessage,
                        statusSequence = state.statusSequence,
                    ),
                )
            } else {
                result
            }
        if (intent is UiIntent.OperationBegan) {
            operationGenerations[intent.progress.token] = attachGeneration
        }
        if (intent is UiIntent.CancelIsoImportInspection) {
            // Best-effort cancel the SAF read and disown its ticket; the reducer already
            // released the SAF guard, so a stuck provider cannot block the next import.
            inspectionOwner.cancel(cancelUsb = false)
        }
        if (intent is UiIntent.CancelOperation) {
            trace.log(
                "operation.cancel.request",
                "device" to deviceKey(attachedDevice),
                "gen" to attachGeneration,
                "token" to intent.token.value,
            )
        }
        var acceptedOperationIntent = true
        val liveAttachmentGeneration = attachment.snapshot().generation
        if (intent is UiIntent.OperationBegan || intent is UiIntent.OperationUpdated) {
            val current = when (intent) {
                is UiIntent.OperationBegan -> intent.progress
                is UiIntent.OperationUpdated -> intent.progress
                else -> error("unreachable")
            }
            // A download targets app storage, not the stick, so an unplug must not
            // orphan its terminal event.
            val deviceIndependent = current.title is OperationTitle.DownloadVentoyRelease
            val operationGenerationMatches = deviceIndependent ||
                operationGenerations[current.token]?.let { generation ->
                    val stateDevice = state.device
                    generation == liveAttachmentGeneration &&
                        (stateDevice == null || stateDevice.attachGeneration == generation)
                } == true
            acceptedOperationIntent = operationGenerationMatches &&
                adjustedResult.state !== state && adjustedResult.state.operation == current
            if (acceptedOperationIntent) {
                val previous = state.operation
                if (previous?.state != current.state ||
                    previous?.title != current.title ||
                    previous?.token != current.token
                ) {
                    val detail = current.failure?.toString()
                        ?: current.resultMessage
                        ?: current.readScanResult?.toLogLine()
                        ?: current.smartResult?.toLogLine()
                    val message = "${current.label}: ${current.state}" +
                        if (detail.isNullOrBlank()) "" else " — $detail"
                    android.util.Log.i("UsbMultitool", message)
                    trace.log(
                        "operation",
                        "name" to current.label,
                        "state" to current.state,
                        "token" to current.token.value,
                        "bytes" to current.bytesTotal,
                        "device" to deviceKey(attachedDevice),
                        "gen" to liveAttachmentGeneration,
                        "detail" to detail,
                    )
                    // The single journal survives operation boundaries; this line is
                    // tagged with the running operation so the status dialog can show
                    // exactly that operation's tail.
                    val operationLine = logLine(message)
                    _journal.value = appendBoundedEntry(
                        _journal.value,
                        JournalEntry(operationLine, current.token, (_journal.value.lastOrNull()?.id ?: 0L) + 1L),
                    )
                }
            }
        }
        if (acceptedOperationIntent &&
            (intent is UiIntent.OperationBegan || intent is UiIntent.OperationUpdated)
        ) {
            stateFlow.value = adjustedResult.state
        } else if (intent !is UiIntent.OperationBegan && intent !is UiIntent.OperationUpdated) {
            stateFlow.value = adjustedResult.state
        }
        var completionGenerationAccepted = false
        val completionResult =
            (intent as? UiIntent.OperationUpdated)
                ?.takeIf {
                    when (it.progress.state) {
                        OperationState.Completed,
                        OperationState.Cancelled,
                        OperationState.Partial,
                        OperationState.Failed,
                        -> true
                        OperationState.Queued, OperationState.Running -> false
                    }
                }
                ?.let { terminalIntent ->
                    operationGenerations.remove(terminalIntent.progress.token)?.let { generation ->
                        val stateDevice = state.device
                        completionGenerationAccepted =
                            liveAttachmentGeneration == generation &&
                                (stateDevice == null || stateDevice.attachGeneration == generation)
                        UiReducer.reduce(
                            state,
                            UiIntent.OperationCompletionEffects(
                                token = terminalIntent.progress.token,
                                attachmentGeneration = generation,
                                title = terminalIntent.progress.title,
                                state = terminalIntent.progress.state,
                            ),
                        )
                    }
                }
        if (completionResult != null && completionGenerationAccepted) {
            stateFlow.value = completionResult.state
        }
        // Lifecycle-coarse mirror: Queued, first Running, terminal, DeviceChanged clear,
        // and operation-completion effects. Same-token/same-state samples are left alone so
        // an unrelated intent never rolls the 120 ms flow back to stale bytes.
        when (intent) {
            is UiIntent.OperationBegan,
            is UiIntent.OperationUpdated,
            is UiIntent.OperationCleared,
            is UiIntent.DeviceChanged,
            is UiIntent.OperationCompletionEffects,
            -> syncProgressFlow()
            else -> Unit
        }
        if (clearedBackupFolder != null) {
            // Bump even when no previous URI is known: the clear must supersede an initial
            // folder pick that is still suspended in provider I/O.
            val generation = SafBackupGrantLock.bump()
            if (clearedBackupUri != null) {
                releaseBackupFolderGrant(clearedBackupUri, generation)
            }
        }
        // Replacing the folder releases the previous grant once prefs point at the new tree.
        // SafBackupCoordinator performs the same release on its pick path; this guard covers
        // any state-only replacement and is idempotent when the coordinator already ran.
        val replacement = intent as? UiIntent.SetBackupFolder
        val replacedUri = replacement?.uri?.takeIf { it != state.backupFolderUri }
        if (replacement != null && replacedUri != null) {
            val previousUri =
                state.backupFolderUri
                    ?: languagePrefs.getString(BACKUP_FOLDER_URI_KEY, null)
            if (previousUri != null && previousUri != replacement.uri) {
                releaseBackupFolderGrant(previousUri, SafBackupGrantLock.currentGeneration())
            }
        }
        if (acceptedOperationIntent && intent is UiIntent.OperationBegan) {
            // Fence background measurement before any effects can start user I/O.
            filesystemUsage.cancel(markWaiting = true)
            filesystemUsage.resetPlan()
        }
        if (acceptedOperationIntent) {
            adjustedResult.effects.forEach { effect ->
                handleEffect(effect)
            }
        }
        if (completionGenerationAccepted) {
            completionResult?.effects?.forEach { effect -> handleEffect(effect) }
        }
        if (acceptedOperationIntent || completionGenerationAccepted) filesystemUsage.refresh(intent)
        if (state.tab != previousTab) {
            ShellTabPersistence.write(savedStateHandle, state.tab)
        }
        if (intent is UiIntent.DeviceChanged && state.actionsEnabled) {
            pendingBatchUpload?.let { pending ->
                pendingBatchUpload = null
                onIntent(pending)
            }
        }

    }
    /** Post an intent to the main dispatcher; disk workers must never mutate state directly. */
    internal fun onIntentDeferred(intent: UiIntent) {
        scope.launch(Dispatchers.Main.immediate) { onIntent(intent) }
    }

    private fun publishOperationStarted(
        handle: OperationHandle,
        title: OperationTitle,
        token: OperationToken,
        cancelable: Boolean,
    ) {
        scope.launch {
            while (handle.state == usb.operation.OperationState.Queued) {
                delay(PROGRESS_TICK_MS)
            }
            if (handle.state == usb.operation.OperationState.Running && state.operation?.token == token) {
                onIntent(
                    UiIntent.OperationUpdated(
                        OperationProgress(
                            state = OperationState.Running,
                            title = title,
                            token = token,
                            cancelable = cancelable,
                        ),
                    ),
                )
            }
        }
    }
    fun handleEffect(effect: UiEffect) {
        when (effect) {
            is UiEffect.SubmitDestructive -> destructive.run(effect)
            UiEffect.ReadScan -> readScan()
            UiEffect.SmartRead -> smartRead()
            is UiEffect.RangeProbe -> rangeProbe(effect)
            UiEffect.RescueBackup -> rescueBackup()
            UiEffect.CaptureGptBackup -> captureGptBackup()
            is UiEffect.RunExfatCheck -> runExfatCheck(effect.partitionId)

            is UiEffect.CancelOperation -> {
                val current = state.operation
                if (current?.token == effect.token &&
                    current.cancelable &&
                    (current.state == OperationState.Running || current.state == OperationState.Queued)
                ) {
                    val handle = activeHandles.firstOrNull { it.token == effect.token }
                    if (handle != null) {
                        handle.cancel()
                    } else if (current.title is OperationTitle.DownloadVentoyRelease) {
                        VentoyDownloadService.cancel(getApplication(), effect.token.value)
                    }
                }
            }
            is UiEffect.LoadFiles -> {
                listDirectory(effect.path)
            }
            is UiEffect.LoadFilesystemUsage -> {
                // Legacy selected-only effect funnels into the one batch owner.
                filesystemUsage.startBatch(listOf(effect.partitionId to effect.usageKey))
            }
            is UiEffect.LoadFilesystemUsageBatch -> {
                filesystemUsage.startBatch(effect.steps)
            }
            is UiEffect.EjectDevice -> runEject(effect.ejectGeneration)
            is UiEffect.RescanAfterEject -> rescanAfterEject(effect.ejectGeneration)
            UiEffect.ReconnectUsbVolume -> reconnectUsbVolume()

            is UiEffect.CreateFolder -> {
                createFolder(effect.path, effect.name)
            }
            is UiEffect.DeleteEntry -> {
                deleteEntry(effect.path, effect.name)
            }
            is UiEffect.RenameEntry -> {
                renameEntry(effect.path, effect.name, effect.newName, effect.binding)
            }
            is UiEffect.UploadFile -> {
                uploadFile(effect.path, effect.uri)
            }
            is UiEffect.DownloadFile -> downloadFile(effect.binding, effect.uri)
            is UiEffect.DownloadPickerReady -> safPicker.trySend(effect)
            is UiEffect.StageUsbImageForRawWrite -> {
                val binding = effect.binding
                if (binding != null) {
                    stageUsbImageForRawWrite(effect.path, effect.name, binding)
                } else {
                    onIntent(UiIntent.Status(UiMessage.Key(UiMessageKey.CannotStage)))
                }
            }

            is UiEffect.MeasureRawSource -> rawMeasurement.measure(effect)

            UiEffect.CancelRawSourceMeasure -> rawMeasurement.cancel()

            is UiEffect.LoadWindowsIsoCandidates -> {
                loadWindowsImageCandidates(effect.requestGeneration)
            }

            is UiEffect.InspectIsoImport -> {
                inspectImageImport(
                    effect.uri,
                    effect.requestGeneration,
                    effect.importKind,
                    effect.importDirectory,
                    effect.pickSessionId,
                )
            }

            UiEffect.CancelIsoImportInspection -> inspectionOwner.cancel(cancelUsb = false)

            is UiEffect.LaunchWindowsImport,
            is UiEffect.CancelPendingWindowsImport -> {
                safPicker.trySend(effect)
            }

            is UiEffect.ImportIso -> {
                importImage(effect.isoImport, effect.overwrite)
            }

            is UiEffect.LinkXml -> {
                val imagePaths = effect.imagePaths
                if (imagePaths.isEmpty()) {
                    val token = nextOperationToken()
                    onIntent(
                        UiIntent.OperationBegan(
                            OperationProgress(
                                state = OperationState.Queued,
                                title = OperationTitle.AutounattendXmlLink,
                                token = token,
                                cancelable = false,
                            ),
                        ),
                    )
                    onIntent(
                        UiIntent.OperationUpdated(
                            OperationProgress(
                                state = OperationState.Failed,
                                title = OperationTitle.AutounattendXmlLink,
                                token = token,
                                resultMessage = "No image selected for the Windows setup link",
                            ),
                        ),
                    )
                    return
                }
                val primaryImage = imagePaths.first()
                val confirmed = effect.confirmation
                val operationGeneration = attachGeneration
                val deviceIdentity = confirmed.identity.identity
                val linkTitle = OperationTitle.AutounattendXmlLink
                val op = object : DiskOperation(name = linkTitle.logLabel) {
                    @Volatile var result: String? = null

                    override suspend fun run() {
                        val raw = openRawDisk { live ->
                            require(live.generation == confirmed.identity.attachGeneration) {
                                "USB attach generation changed"
                            }
                            live.device ?: throw DiskException.Disconnected()
                        } ?: throw AttachmentChangedException()
                        val disk = raw.disk
                        val dev = raw.device
                        withCloseSuppressing(close = { disk.close() }) {
                            require(disk.geometry.capacityBytes == confirmed.identity.capacityBytes) { "confirmed capacity does not match live device" }
                            // Trust boundary: serial read must not swallow SecurityException into label-only.
                            val liveIdentity = UsbDeviceIdentity.identityStringFailClosed(dev)
                            require(liveIdentity == deviceIdentity) { "confirmed identity does not match live USB" }
                            val linked = VentoySetup.linkImages(
                                disk = disk,
                                imagePaths = imagePaths,
                                templatePath = effect.templatePath
                                    ?: throw IllegalStateException(
                                        "Select an existing XML template before linking",
                                    ),
                                overwrite = effect.linkOverwrite,
                                allowDestructiveTemplate = effect.allowDestructiveTemplate,
                                expectedTemplateSha256 = confirmed.templateSha256,
                                onMutation = { this.mutationAttempted = true },
                            )
                            if (mutationAttempted) commitReached = true
                            result = "Linked ${imagePaths.size} image(s) to ${linked.templatePath}"
                        }
                    }
                }
                val token = nextOperationToken()
                val handle = disk.submit(op, token)
                activeHandles.add(handle)
                onIntent(
                    UiIntent.OperationBegan(
                        OperationProgress(
                            state = OperationState.Queued,
                            title = OperationTitle.AutounattendXmlLink,
                            token = token,
                            cancelable = false,
                        ),
                    ),
                )
                publishOperationStarted(
                    handle,
                    OperationTitle.AutounattendXmlLink,
                    token,
                    cancelable = false,
                )
                scope.launch {
                    try {
                        val outcome = handle.await()
                        val result = outcome.toOperationResult()
                        val failure = (outcome as? usb.operation.OperationState.Failed)?.cause
                        onIntent(
                            UiIntent.OperationUpdated(
                                result.toProgress(
                                    token = token,
                                    title = OperationTitle.AutounattendXmlLink,
                                    cancelable = false,
                                    resultMessage = op.result,
                                ),
                            ),
                        )
                        var overwriteCause: Throwable? = failure
                        while (overwriteCause != null && overwriteCause !is usb.ventoy.VentoyOverwriteRequiredException) {
                            overwriteCause = overwriteCause.cause
                        }
                        if (overwriteCause is usb.ventoy.VentoyOverwriteRequiredException &&
                            state.operation?.token == token &&
                            attachmentLive(operationGeneration) &&
                            state.device?.identity == deviceIdentity
                        ) {
                            onIntent(
                                UiIntent.LinkOverwriteAvailable(
                                    fileName = primaryImage,
                                    imagePaths = imagePaths,
                                    templatePath = effect.templatePath,
                                    templateSha256 = confirmed.templateSha256,
                                    allowDestructiveTemplate = effect.allowDestructiveTemplate,
                                    expectedIdentity = deviceIdentity,
                                    expectedAttachGeneration = confirmed.identity.attachGeneration,
                                ),
                            )
                        }
                        if (result.state == OperationState.Completed && state.operation?.token == token) {
                            onIntent(UiIntent.LoadWindowsImageLinks)
                        }
                    } finally {
                        activeHandles.remove(handle)
                    }
                }
            }

            is UiEffect.LoadWindowsLinks -> {
                loadWindowsImageLinks(effect.requestGeneration)
            }

            is UiEffect.UnlinkXml -> {
                if (effect.imagePaths.isNotEmpty()) unlinkWindowsImages(effect.imagePaths)
            }

            UiEffect.SaveWindowsControls -> saveWindowsControls()

            is UiEffect.SaveVentoyPlugins -> saveVentoyPlugins(effect.plugins)

            is UiEffect.LoadAutounattend ->
                loadAutounattend(effect.xmlName, effect.requestGeneration)

            is UiEffect.LoadAutounattendCandidates ->
                loadAutounattendCandidates(effect.xmlName, effect.requestGeneration)

            is UiEffect.DeleteBatch -> deleteBatch(effect.selection)
            is UiEffect.DownloadBatch -> downloadBatch(effect.selection, effect.treeUri)
            is UiEffect.UploadBatchDocs -> uploadBatchDocs(effect)
            is UiEffect.UploadFolderBatch -> filesCoordinator.uploadBatchFolder(effect)
            is UiEffect.ContinueFilesBatch -> continueFilesBatch(effect.decision)
            is UiEffect.GenerateAutounattend -> generateAutounattend(effect)

            is UiEffect.WriteAutounattendRaw -> writeAutounattendRaw(effect)
            is UiEffect.CheckVentoyUpstream ->
                checkVentoyUpstream(effect.requestToken, effect.force)
            is UiEffect.FetchVentoyControlKeyCatalog ->
                fetchVentoyControlKeyCatalog(effect.requestToken, effect.release)
            is UiEffect.DownloadVentoyRelease ->
                downloadVentoyRelease(effect.upstreamVersion)
            is UiEffect.LoadVentoyGlobalSettings ->
                loadVentoyGlobalSettings(effect.requestToken, effect.source)
            is UiEffect.ReadVentoyPluginSections -> readVentoyPluginSections(effect)

            is UiEffect.LoadVentoyFolders ->
                loadVentoyFolders(effect.requestToken, effect.path)

            is UiEffect.CreateVentoyPersistence -> createVentoyPersistence(effect)

            is UiEffect.ComputeVentoyIsoSha256 -> computeVentoyIsoSha256(effect.path)

            is UiEffect.ApplyVentoyControls -> applyVentoyControls(effect)

            is UiEffect.BindAutounattend -> {
                if (effect.imagePaths.isNotEmpty()) {
                    bindAutounattend(
                        effect.xmlName,
                        effect.imagePaths,
                        effect.allowDestructiveTemplate,
                        effect.expectedTemplateSha256,
                        effect.overwrite,
                    )
                }
            }

            is UiEffect.UnbindAutounattend -> {
                if (effect.imagePaths.isNotEmpty()) {
                    unbindAutounattend(effect.xmlName, effect.imagePaths.first())
                }
            }
            is UiEffect.ReadFilePreview -> readFilePreview(effect)
            UiEffect.RunSelfTest -> runSelfTest()
            is UiEffect.RecheckVentoyInstalledRelease -> {
                // Post-update re-reads carry the confirmed attachment. If a different
                // identity/generation owns the UI by dispatch time, leave the newer
                // stick's facts untouched; its own probe already reads the new install.
                val expectedGeneration = effect.attachGeneration
                val expectedIdentity = effect.identity
                if (expectedGeneration != null) {
                    val live = state.device
                    if (live == null ||
                        live.attachGeneration != expectedGeneration ||
                        (expectedIdentity != null && live.identity != expectedIdentity)
                    ) {
                        return
                    }
                }
                refreshPartitions()
            }
        }
    }
    fun onSafImagePicked(uri: Uri) = safPickerHost.onSafImagePicked(uri)

    /** A canceled image picker leaves the current image and every derived fact untouched. */
    fun onSafImagePickCancelled() = safPickerHost.onSafImagePickCancelled()

    private fun readFilePreview(effect: UiEffect.ReadFilePreview) =
        safPickerHost.readFilePreview(effect)

    /**
     * Read-only inspection of the picked GPT backup, then one Set intent carrying the
     * result. The selected document is never modified; the stream is bounded before any
     * byte reaches validation. A newer pick bumps the generation, so a slow older result
     * cannot replace the current selection or its summary.
     */
    fun onGptBackupPicked(uri: Uri) {
        safBackup.onGptBackupPicked(uri, state)
    }

    /**
     * Manual restore-single-file picker. A `.map` name is decoded as a sector map; every
     * other document is inspected as a rescue image. The shared folder choice is cleared so
     * the visible path is the exact document the user picked.
     */
    fun onRescueFilePicked(uri: Uri, mapOnly: Boolean = false) {
        safBackup.onRescueFilePicked(uri, state, mapOnly)
    }


    fun onRescueArchiveFolderPicked(uri: Uri, quiet: Boolean = false) {
        safBackup.onRescueArchiveFolderPicked(uri, quiet, state)
    }

    fun onUsbDeviceAttached(
        device: UsbDevice?,
        hasPermission: Boolean,
        manager: UsbManager? = null,
    ) {
        if (device == null) return
        val key = deviceKey(device)
        val prevKey = deviceKey(attachedDevice)
        val isNewDevice = prevKey != null && prevKey != key
        val sameDevice = prevKey != null && prevKey == key
        if (sameDevice &&
            (state.isRunning ||
                state.reconnectInFlight ||
                state.ejectInFlight ||
                activeHandles.isNotEmpty())
        ) {
            // onStart re-probe must not wipe the known geometry during a running operation,
            // and a reconnect/eject close owns the attachment until its host result lands.
            return
        }
        if (sameDevice && state.presence == DevicePresence.Ready && !state.deviceBusy) {
            // Returning from a SAF picker must not re-probe a live attachment: the probe
            // resets partitions/path and can contend with the cached files mount, leaving
            // the Files tab empty exactly when the picker result is delivered. Permission
            // and recovery paths still proceed because their presence is not Ready.
            return
        }
        if (sameDevice && inspectionOwner.active?.let(::inspectionAttachmentStillHere) == true) {
            // A live phone-import inspection owns this attachment; a same-device re-probe
            // would flip presence to Busy and orphan its Inspected result. A real detach or
            // a different device never reaches this branch.
            return
        }
        if (isNewDevice) {
            inspectionOwner.cancel(cancelUsb = true)
            usb.operation.OperationLifecyclePolicy.cancelAll(activeHandles)
            activeHandle = null
        }
        // One volatile publish: the device and its generation become visible together, so
        // no reader can observe the new stick with the previous generation (or the reverse).
        val gen = attachment.publish(device, bumpGeneration = !sameDevice)
        trace.log(
            "usb.attach",
            "device" to key,
            "gen" to gen,
            "same" to sameDevice,
            "permission" to hasPermission,
        )
        // Same-device re-probes (onStart) repeat the trace line but not the journal line.
        if (!sameDevice) {
            onIntent(UiIntent.AppendLog(logLine("USB attached: $key, generation $gen")))
        }
        // Fence after the device switch: any mount still opening for the previous stick was
        // allocated at or below it and is closed below; a mount that can now succeed allocates
        // a larger epoch, so the delayed close never touches this attach's volume.
        val previousFence = filesSession.mountFence()
        if (isNewDevice) {
            scope.launch(Dispatchers.IO) { closeFilesVolumeUpToEpoch(previousFence) }
        }
        disk.onConnected(key)
        if (manager != null) {
            usbManager = manager
        }
        val mgr = usbManager
        // Stamp the live attach generation on transitional presence so DeviceChanged can
        // keep stick-scoped Ventoy/XML state across Busy → Ready on the same stick.
        val prior = state.device?.takeIf {
            sameDevice && it.identity == UsbDeviceIdentity.of(device).identity
        }
        val identity =
            UsbDeviceIdentity.of(
                device,
                capacityBytes = prior?.capacityBytes ?: 0uL,
                attachGeneration = gen,
            )
        if (!hasPermission || mgr == null) {
            onIntent(
                UiIntent.DeviceChanged(
                    presence = DevicePresence.PermissionRequired,
                    device = identity,
                    partitions = emptyList(),
                    files = emptyList(),
                ),
            )
            return
        }

        onIntent(
            UiIntent.DeviceChanged(
                presence = DevicePresence.Busy,
                device = identity,
                partitions = emptyList(),
                files = emptyList(),
            ),
        )
        onIntent(UiIntent.Status(UiMessage.Key(UiMessageKey.Probing)))

        var probeCloseFailure: Throwable? = null
        val op = object : DiskOperation(name = OperationTitle.ProbeDevice.logLabel) {
            // A probe is a short metadata read, not long I/O: no service notification.
            override val foregroundService: Boolean = false
            override suspend fun run() {
                val raw = openRawDisk { live ->
                    require(live.generation == gen) { "USB attach generation changed" }
                    require(deviceKey(live.device) == deviceKey(device)) { "USB device changed" }
                    live.device ?: throw DiskException.Disconnected()
                } ?: throw AttachmentChangedException()
                val disk = raw.disk
                var publish: (suspend () -> Unit)? = null
                val result = ProbePublication.run(
                    body = {
                    val capacity = disk.geometry.capacityBytes
                    val tableResult = runCatching { PartitionTable.read(disk) }
                    val failure = tableResult.exceptionOrNull()
                    val failurePresence = ProbeFailureClassifier.presenceOf(failure)
                    val isTransport = failurePresence == DevicePresence.Disconnected
                    val partitions = tableResult.getOrNull()?.let { mapPartitionTabs(disk, it.partitions) } ?: emptyList()
                    val wholeDiskVolume = mapWholeDiskTab(disk)
                    val installedRelease =
                        if (isTransport) {
                            usb.ventoy.VentoyInstalledVersion.Present(null)
                        } else {
                            readInstalledVentoyRelease(disk)
                        }
                    val metadataFingerprint = tableResult.getOrNull()?.let { table ->
                        fingerprintOrNull { usb.partition.metadataFingerprint(disk, usb.partition.metadataLbas(table)) }
                    }
                    val initializationMetadataFingerprintGpt = tableResult.getOrNull()?.let { table ->
                        fingerprintOrNull { usb.partition.metadataFingerprint(disk, usb.partition.initializationMetadataLbas(table, usb.partition.TableScheme.GPT)) }
                    }
                    val initializationMetadataFingerprintMbr = tableResult.getOrNull()?.let { table ->
                        fingerprintOrNull { usb.partition.metadataFingerprint(disk, usb.partition.initializationMetadataLbas(table, usb.partition.TableScheme.MBR)) }
                    }
                    publish = { withContext(Dispatchers.Main.immediate) {
                        if (!attachmentIs(gen, device)) {
                            return@withContext
                        }
                        // A device-independent download must not swallow a re-probe; only
                        // device-bound work keeps the old attachment's facts out.
                        val runningOnDevice = this@MainViewModel.state.operation?.let {
                            it.state == OperationState.Running &&
                                it.title !is OperationTitle.DownloadVentoyRelease
                        } == true
                        if (runningOnDevice) {
                            return@withContext
                        }
                        val probedIdentity =
                            UsbDeviceIdentity.of(
                                device,
                                capacityBytes = capacity,
                                attachGeneration = gen,
                            )
                        onIntent(
                            UiIntent.DeviceChanged(
                                presence = if (failure == null) DevicePresence.Ready else failurePresence,
                                device = if (isTransport) identity else probedIdentity,
                                partitions = partitions,
                                wholeDiskVolume = wholeDiskVolume,
                                freeRegions = tableResult.getOrNull()?.freeRegions?.map { usb.ui.FreeRegionUi(it.startLba, it.sectorCount) } ?: emptyList(),
                                sectorSize = disk.sectorSize,
                                files = emptyList(),
                                tableValid = !isTransport && tableResult.isSuccess,
                                partitionTableDamaged =
                                    !isTransport && tableResult.getOrNull()?.gptPrimaryDamaged == true,
                                partitionTableAmbiguous =
                                    !isTransport && tableResult.getOrNull()?.hybridAmbiguous == true,
                                partitionTableRecognition =
                                    tableResult.getOrNull()?.recognition
                                        ?: usb.partition.TableRecognition.UNRECOGNIZED,
                                partitionTableRecognized =
                                    !isTransport && tableResult.getOrNull()?.recognized == true,
                                partitionScheme = tableResult.getOrNull()?.scheme,
                                metadataFingerprint = metadataFingerprint,
                                initializationMetadataFingerprintGpt = initializationMetadataFingerprintGpt,
                                initializationMetadataFingerprintMbr = initializationMetadataFingerprintMbr,
                                rawGeometry =
                                    usb.partition.RawRangeGeometry.from(
                                        tableResult.getOrNull(),
                                        disk.geometry.sectorCount,
                                        disk.geometry.sectorSize,
                                    ),
                            ),
                        )
                        if (!isTransport) {
                            val read = installedRelease
                            onIntent(
                                UiIntent.SetVentoyInstalledRelease(
                                    release = (read as? usb.ventoy.VentoyInstalledVersion.Present)?.release,
                                    attachGeneration = gen,
                                    identity = probedIdentity.identity,
                                    error = (read as? usb.ventoy.VentoyInstalledVersion.ReadFailed)?.message,
                                ),
                            )
                        }

                        tableResult.onSuccess {
                            if (partitions.isEmpty()) {
                                onIntent(UiIntent.Status(UiMessage.Key(UiMessageKey.NoPartitionsFound)))
                            }
                            // DeviceChanged(Ready) already emits LoadFiles for the retained
                            // path; a second quiet list here would only race the first.
                        }.onFailure { err ->
                            val key = if (isTransport) {
                                UiMessageKey.CannotReadUsb
                            } else {
                                UiMessageKey.CannotReadPartitionTable
                            }
                            onIntent(UiIntent.Status(
                                UiMessage.Key(key, listOf(err.message ?: err.javaClass.simpleName)),
                            ))
                        }
                    } }
                        failure?.let { err ->
                            state = usb.operation.OperationState.Failed(err)
                            failureCause = err
                        }
                        failure
                    },
                    close = { disk.close() },
                    publish = { publish?.invoke() },
                )
                probeCloseFailure = result.closeFailure
                result.failure?.let { failure ->
                    state = usb.operation.OperationState.Failed(failure)
                    failureCause = failure
                    throw failure
                }
            }
        }
        val token = nextOperationToken()
        val handle = disk.submit(op, token)
        activeHandles.add(handle)
        scope.launch {
            try {
                when (val outcome = handle.await()) {
                    is usb.operation.OperationState.Failed -> {
                        withContext(Dispatchers.Main.immediate) {
                            if (attachmentIs(gen, device)) {
                                val classified = ProbeFailureClassifier.presenceOf(outcome.cause)
                                val closeFailed = probeCloseFailure != null
                                val isTransport = classified == DevicePresence.Disconnected
                                if (state.presence != DevicePresence.Ready ||
                                    classified != DevicePresence.Ready ||
                                    closeFailed
                                ) {
                                    onIntent(UiIntent.DeviceChanged(
                                        presence = when {
                                            classified == DevicePresence.Disconnected ->
                                                DevicePresence.Disconnected
                                            classified == DevicePresence.Busy ->
                                                DevicePresence.Busy
                                            classified == DevicePresence.PermissionRequired ->
                                                DevicePresence.PermissionRequired
                                            closeFailed -> DevicePresence.Busy
                                            else -> DevicePresence.Ready
                                        },
                                        device = identity,
                                        partitions = emptyList(),
                                        tableValid = false,
                                        retainExisting = false,
                                        rawGeometry = null,
                                    ))
                                }
                                val key = when {
                                    closeFailed -> UiMessageKey.VolumeSyncUnconfirmed
                                    isTransport -> UiMessageKey.CannotOpenUsb
                                    classified == DevicePresence.Busy -> UiMessageKey.DeviceBusy
                                    classified == DevicePresence.PermissionRequired ->
                                        UiMessageKey.PermissionRequired
                                    else -> UiMessageKey.CannotReadPartitionTable
                                }
                                val detail = buildString {
                                    append(outcome.cause.message ?: outcome.cause.javaClass.simpleName)
                                    probeCloseFailure?.let { closeFailure ->
                                        if (closeFailure !== outcome.cause && outcome.cause.suppressed.none { it === closeFailure }) {
                                            append("; release: ")
                                            append(closeFailure.message ?: closeFailure.javaClass.simpleName)
                                        }
                                    }
                                }
                                onIntent(UiIntent.Status(UiMessage.Key(key, listOf(detail))))
                            }
                        }
                    }
                    is usb.operation.OperationState.Cancelled -> {
                        withContext(Dispatchers.Main.immediate) {
                            if (attachmentIs(gen, device)) {
                                onIntent(UiIntent.DeviceChanged(
                                    presence = DevicePresence.Disconnected,
                                    device = identity,
                                    partitions = emptyList(),
                                    files = emptyList(),
                                ))
                                onIntent(UiIntent.Status(UiMessage.Key(UiMessageKey.ProbeCancelled)))
                            }
                        }
                    }
                    else -> Unit
                }
            } finally {
                activeHandles.remove(handle)
            }
        }
    }

    /**
     * Real `VENTOY_VERSION` from VTOYEFI, read-only. Absence, FAT/IO failure and
     * cancellation stay distinct; this never walks up to bundled bytes.
     */
    private fun readInstalledVentoyRelease(
        disk: usb.device.BlockDevice,
    ): usb.ventoy.VentoyInstalledVersion =
        try {
            usb.ventoy.classifyVentoyVersion(usb.ventoy.VentoyLayout.probe(disk))
        } catch (cancel: kotlinx.coroutines.CancellationException) {
            throw cancel
        } catch (unsupported: usb.ventoy.UnsupportedSectorSizeException) {
            usb.ventoy.VentoyInstalledVersion.Present(null)
        } catch (failure: Throwable) {
            usb.ventoy.VentoyInstalledVersion.ReadFailed(
                failure.message ?: failure.javaClass.simpleName,
            )
        }

    fun refreshPartitions() {
        val snap = attachment.snapshot()
        val dev = snap.device ?: return
        if (usbManager == null) return
        val gen = snap.generation
        val op = object : DiskOperation(name = OperationTitle.RefreshPartitions.logLabel) {
            override val foregroundService: Boolean = false
            override suspend fun run() {
                val raw = openRawDisk { live ->
                    require(live.generation == gen) { "USB attach generation changed" }
                    require(deviceKey(live.device) == deviceKey(dev)) { "USB device changed" }
                    live.device ?: throw DiskException.Disconnected()
                } ?: throw AttachmentChangedException()
                val disk = raw.disk
                try {
                    val capacity = disk.geometry.capacityBytes
                    val tableResult = runCatching { PartitionTable.read(disk) }
                    val failure = tableResult.exceptionOrNull()
                    val failurePresence = ProbeFailureClassifier.presenceOf(failure)
                    val isTransport = failurePresence == DevicePresence.Disconnected
                    val partitions = tableResult.getOrNull()?.let { mapPartitionTabs(disk, it.partitions) } ?: emptyList()
                    val wholeDiskVolume = mapWholeDiskTab(disk)
                    val installedRelease =
                        if (isTransport) {
                            usb.ventoy.VentoyInstalledVersion.Present(null)
                        } else {
                            readInstalledVentoyRelease(disk)
                        }
                    val metadataFingerprint = tableResult.getOrNull()?.let { table ->
                        fingerprintOrNull { usb.partition.metadataFingerprint(disk, usb.partition.metadataLbas(table)) }
                    }
                    val initializationMetadataFingerprintGpt = tableResult.getOrNull()?.let { table ->
                        fingerprintOrNull { usb.partition.metadataFingerprint(disk, usb.partition.initializationMetadataLbas(table, usb.partition.TableScheme.GPT)) }
                    }
                    val initializationMetadataFingerprintMbr = tableResult.getOrNull()?.let { table ->
                        fingerprintOrNull { usb.partition.metadataFingerprint(disk, usb.partition.initializationMetadataLbas(table, usb.partition.TableScheme.MBR)) }
                    }
                    withContext(Dispatchers.Main.immediate) {
                        if (!attachmentIs(gen, dev)) {
                            return@withContext
                        }
                        val identity =
                            UsbDeviceIdentity.of(
                                dev,
                                capacityBytes = capacity,
                                attachGeneration = gen,
                            )
                        onIntent(
                            UiIntent.DeviceChanged(
                                presence = if (failure == null) DevicePresence.Ready else failurePresence,
                                device = identity,
                                partitions = partitions,
                                wholeDiskVolume = wholeDiskVolume,
                                freeRegions = tableResult.getOrNull()?.freeRegions?.map { usb.ui.FreeRegionUi(it.startLba, it.sectorCount) } ?: emptyList(),
                                sectorSize = disk.sectorSize,
                                files = emptyList(),
                                tableValid = !isTransport && tableResult.isSuccess,
                                partitionTableDamaged =
                                    !isTransport && tableResult.getOrNull()?.gptPrimaryDamaged == true,
                                partitionTableAmbiguous =
                                    !isTransport && tableResult.getOrNull()?.hybridAmbiguous == true,
                                partitionTableRecognized =
                                    !isTransport && tableResult.getOrNull()?.recognized == true,
                                partitionScheme = tableResult.getOrNull()?.scheme,
                                partitionTableRecognition =
                                    tableResult.getOrNull()?.recognition
                                        ?: usb.partition.TableRecognition.UNRECOGNIZED,
                                metadataFingerprint = metadataFingerprint,
                                initializationMetadataFingerprintGpt = initializationMetadataFingerprintGpt,
                                initializationMetadataFingerprintMbr = initializationMetadataFingerprintMbr,
                                rawGeometry =
                                    usb.partition.RawRangeGeometry.from(
                                        tableResult.getOrNull(),
                                        disk.geometry.sectorCount,
                                        disk.geometry.sectorSize,
                                    ),
                            ),
                        )
                        if (!isTransport) {
                            val read = installedRelease
                            onIntent(
                                UiIntent.SetVentoyInstalledRelease(
                                    release = (read as? usb.ventoy.VentoyInstalledVersion.Present)?.release,
                                    attachGeneration = gen,
                                    identity = identity.identity,
                                    error = (read as? usb.ventoy.VentoyInstalledVersion.ReadFailed)?.message,
                                ),
                            )
                        }

                        tableResult.onFailure { err ->
                            val key = if (isTransport) {
                                UiMessageKey.CannotReadUsb
                            } else {
                                UiMessageKey.CannotReadPartitionTable
                            }
                            onIntent(UiIntent.Status(
                                UiMessage.Key(key, listOf(err.message ?: err.javaClass.simpleName)),
                            ))
                        }
                    }
                    failure?.let { err ->
                        state = usb.operation.OperationState.Failed(err)
                        failureCause = err
                    }
                } finally {
                    try {
                        disk.close()
                    } catch (closeErr: Throwable) {
                        val primary = failureCause
                        if (primary != null) {
                            if (primary !== closeErr) primary.addSuppressed(closeErr)
                        } else {
                            throw closeErr
                        }
                    }
                }
            }
        }
        val token = nextOperationToken()
        val handle = disk.submit(op, token)
        activeHandles.add(handle)
        scope.launch {
            try {
                val outcome = handle.await()
                if (outcome is usb.operation.OperationState.Failed) {
                    withContext(Dispatchers.Main.immediate) {
                        if (attachmentIs(gen, dev)) {
                            val classified = ProbeFailureClassifier.presenceOf(outcome.cause)
                            onIntent(
                                UiIntent.DeviceChanged(
                                    presence = classified,
                                    device = state.device
                                        ?: UsbDeviceIdentity.of(dev, attachGeneration = gen),
                                    partitions = emptyList(),
                                    files = emptyList(),
                                    tableValid = false,
                                ),
                            )
                            val key = when (classified) {
                                DevicePresence.Disconnected -> UiMessageKey.CannotReadUsb
                                DevicePresence.Busy -> UiMessageKey.DeviceBusy
                                DevicePresence.PermissionRequired -> UiMessageKey.PermissionRequired
                                else -> UiMessageKey.CannotReadPartitionTable
                            }
                            onIntent(UiIntent.Status(
                                UiMessage.Key(
                                    key,
                                    listOf(outcome.cause.message ?: outcome.cause.javaClass.simpleName),
                                ),
                            ))
                        }
                    }
                }
            } finally {
                activeHandles.remove(handle)
            }
        }
    }

    fun onUsbDeviceDetached(device: UsbDevice? = null) {
        val live = attachment.snapshot()
        if (device == null && live.device == null) return
        if (device != null && device.deviceId != live.device?.deviceId) return
        val detachedKey = deviceKey(device ?: live.device)
        val detachedGeneration = attachment.publish(null, bumpGeneration = true)
        if (detachedKey != null) {
            trace.log("usb.detach", "device" to detachedKey, "gen" to detachedGeneration)
            onIntent(
                UiIntent.AppendLog(
                    logLine("USB detached: $detachedKey, generation $detachedGeneration"),
                ),
            )
        }
        pendingBatchUpload = null
        filesystemUsage.resetPlan()
        filesystemUsage.cancel(markWaiting = false)
        inspectionOwner.cancel(cancelUsb = true)
        usb.operation.OperationLifecyclePolicy.cancelAll(activeHandles)
        // Keep handles registered until their workers finish real close; cancellation is not close.
        activeHandle = null
        filesCoordinator.clearParked()
        // No mount can start while attachedDevice is null, so every mount allocated up to this
        // fence belongs to the detached stick. The close below runs on IO; a new attach that
        // bumps the generation first (pending permission) still cannot hide this stale mount.
        val detachedFence = filesSession.mountFence()
        scope.launch(Dispatchers.IO) { closeFilesVolumeUpToEpoch(detachedFence) }
        disk.onDisconnected()
        onIntent(UiIntent.DeviceChanged(presence = DevicePresence.Disconnected))
    }

    /**
     * Close the mount allocated at or before [fence], never a newer one. Epoch (not attach
     * generation) identifies the volume, so a new attach before this close runs cannot make
     * it skip the stale mount or close the fresh mount. Same serialization as any files op.
     * A close/sync failure stays latched inside the session; detach has no UI to report to.
     */
    private fun closeFilesVolumeUpToEpoch(fence: Long) {
        if (fence <= 0L) return
        val result = filesSession.withLock { filesSession.closeIfEpochAtMostLocked(fence) }
        trace.log("volume.close.epoch", "fence" to fence, "result" to result)
    }

    /**
     * App-scoped eject on IO: pin attachment+generation, run the session eject under
     * the files lock, fence stale completions, never auto-reopen. Mounted path uses
     * the explicit sync/close order; unmounted path opens the pinned raw disk only to
     * sync/close it. A foreign claim owner yields busy without touching the device.
     */
    private fun runEject(ejectGeneration: Long) {
        val live = attachment.snapshot()
        val pin = currentAttachmentPin()
        val liveDevice = state.device
        val pinIdentity = liveDevice?.identity
        val pinGeneration = live.generation
        if (pin == null || liveDevice == null || pinIdentity == null) {
            onIntent(
                UiIntent.EjectResulted(
                    ejectGeneration = ejectGeneration,
                    identity = pinIdentity,
                    attachGeneration = pinGeneration,
                    succeeded = false,
                    busy = false,
                    message = null,
                ),
            )
            return
        }
        if (state.isRunning || state.operation?.state == OperationState.Queued ||
            disk.hasOutstandingWork() || activeHandles.isNotEmpty()
        ) {
            onIntent(
                UiIntent.EjectResulted(
                    ejectGeneration = ejectGeneration,
                    identity = pinIdentity,
                    attachGeneration = pinGeneration,
                    succeeded = false,
                    busy = true,
                ),
            )
            return
        }
        scope.launch(Dispatchers.IO) {
            val result: CloseEpochResult = filesSession.withLock {
                filesSession.ejectLocked(
                    pin = pin,
                    openEjectedDisk = { lease -> usbOpenBoundary.openEjectedDisk(lease, pin) },
                    releaseEjectedLease = { lease -> lease.confirmHigherLevelClose() },
                )
            }
            trace.log("volume.eject", "result" to result, "gen" to pinGeneration)
            withContext(Dispatchers.Main.immediate) {
                if (!attachmentIs(pinGeneration, live.device)) {
                    // Stale completion for a detached/swapped stick: never attribute
                    // the old eject verdict to the new device. A confirmed failure
                    // still surfaces its cause (claim stays latched fail-closed);
                    // busy/stale stays a rescan prompt with nothing touched.
                    if (result is CloseEpochResult.ClosedFailed) {
                        onIntent(UiIntent.Status(UiMessage.Raw(
                            result.error.message ?: result.error.javaClass.simpleName,
                        )))
                    }
                    onIntent(
                        UiIntent.EjectResulted(
                            ejectGeneration = ejectGeneration,
                            identity = pinIdentity,
                            attachGeneration = pinGeneration,
                            succeeded = false,
                        ),
                    )
                    return@withContext
                }
                when (result) {
                    is CloseEpochResult.ClosedOk ->
                        onIntent(
                            UiIntent.EjectResulted(
                                ejectGeneration = ejectGeneration,
                                identity = pinIdentity,
                                attachGeneration = pinGeneration,
                                succeeded = true,
                            ),
                        )
                    is CloseEpochResult.ClosedFailed ->
                        onIntent(
                            UiIntent.EjectResulted(
                                ejectGeneration = ejectGeneration,
                                identity = pinIdentity,
                                attachGeneration = pinGeneration,
                                succeeded = false,
                                message = result.error.message ?: result.error.javaClass.simpleName,
                            ),
                        )
                    is CloseEpochResult.NotOwned ->
                        onIntent(
                            UiIntent.EjectResulted(
                                ejectGeneration = ejectGeneration,
                                identity = pinIdentity,
                                attachGeneration = pinGeneration,
                                succeeded = false,
                                busy = true,
                            ),
                        )
                }
            }
        }
    }
    /**
     * Explicit rescan after a successful eject: clear the session eject marker, then
     * run a fresh probe through the normal attach path. Never called automatically;
     * a latched unconfirmed close still refuses remount.
     */
    private fun rescanAfterEject(ejectGeneration: Long) {
        val pin = currentAttachmentPin()
        val live = attachment.snapshot()
        val cleared = filesSession.withLock { filesSession.consumeEjectedForRescan(pin) }
        if (!cleared) {
            onIntent(UiIntent.EjectResulted(
                ejectGeneration = ejectGeneration,
                identity = state.device?.identity,
                attachGeneration = live.generation,
                succeeded = false,
            ))
            return
        }
        val device = live.device
        if (device == null) {
            onIntent(UiIntent.Status(UiMessage.Key(UiMessageKey.NoDevice)))
            return
        }
        onUsbDeviceAttached(device, hasPermission = usbManager?.hasPermission(device) == true)
    }

    /**
     * Explicit reopen after a VolumeSyncUnconfirmed release. Refuses while another disk
     * operation owns the stick; a latched close failure on the same attachment is
     * surfaced, never silently cleared, and an absent device is reported as NoDevice.
     */
    private fun reconnectUsbVolume() {
        if (reconnectInFlight) {
            onIntent(UiIntent.Status(UiMessage.Key(UiMessageKey.WaitForOperation)))
            return
        }
        val pin = currentAttachmentPin()
        // Fence the close to mounts that existed when the user asked to reconnect, so a
        // new attach or operation that mounts while close runs is never torn down.
        val fence = filesSession.mountFence()
        reconnectInFlight = true
        scope.launch {
            try {
                val closeResult = withContext(Dispatchers.IO) {
                    closeFilesVolumeAtFence(fence)
                }
                if (closeResult is CloseEpochResult.NotOwned) return@launch
                val closeErr =
                    (closeResult as? CloseEpochResult.ClosedFailed)?.error ?: unconfirmedVentoyClose
                if (closeErr != null) {
                    if (currentAttachmentPin() == pin) {
                        val device = attachment.snapshot().device
                        onIntent(
                            UiIntent.Status(
                                UiMessage.Key(
                                    if (device != null) {
                                        UiMessageKey.VolumeSyncUnconfirmed
                                    } else {
                                        UiMessageKey.NoDevice
                                    },
                                ),
                            ),
                        )
                    }
                    return@launch
                }
                // Attachment changed while closing: its own attach/detach handling owns
                // the new state; never confirm or re-probe the previous stick.
                if (currentAttachmentPin() != pin) return@launch
                withContext(Dispatchers.IO) {
                    // Ordinary non-eject release: consume the marker but do not require it to be set.
                    filesSession.withLock { filesSession.consumeEjectedForRescan(pin) }
                }
                if (currentAttachmentPin() != pin) return@launch
                val device = attachment.snapshot().device
                if (device == null) {
                    onIntent(UiIntent.Status(UiMessage.Key(UiMessageKey.NoDevice)))
                    return@launch
                }
                // Close succeeded and the device is live again: the latch has served its purpose.
                onIntent(UiIntent.VolumeSyncConfirmed)
                // Release the reconnect flight before the intentional re-probe; otherwise
                // onUsbDeviceAttached treats this same-device probe as a duplicate.
                reconnectInFlight = false
                onIntent(UiIntent.ReconnectUsbFinished)
                onUsbDeviceAttached(
                    device,
                    hasPermission = usbManager?.hasPermission(device) == true,
                    manager = usbManager,
                )
            } finally {
                reconnectInFlight = false
                onIntent(UiIntent.ReconnectUsbFinished)
            }
        }
    }

    /**
     * Close the live files mount only if it was allocated at or before [fence], while
     * still surfacing an already latched close failure when no mount remains. Runs under
     * the session lock so a concurrent mount cannot slip between the epoch check and close.
     */
    private fun closeFilesVolumeAtFence(fence: Long): CloseEpochResult {
        val result =
            filesSession.withLock {
                if (filesSession.mountEpochLocked() == null) {
                    filesSession.close()?.let { CloseEpochResult.ClosedFailed(it) }
                        ?: CloseEpochResult.ClosedOk
                } else {
                    filesSession.closeIfEpochAtMostLocked(fence)
                }
            }
        trace.log("volume.close.fence", "fence" to fence, "result" to result)
        return result
    }

    /** Drop the mounted volume (and its USB claim) without blocking user code. */
    /**
     * Drop the mounted files volume. Returns a close/sync failure if one occurred.
     * When [reportStatus] is true and the UI is still alive, posts a visible status line
     * (detach/onCleared use false — no crash, no orphaned status after clear).
     */
    private fun closeFilesVolume(reportStatus: Boolean = false): Throwable? {
        val error = filesSession.close()
        // A close failure is latched inside the session; the trace keeps the first cause.
        trace.log("volume.close", "error" to error?.message, "latched" to (error != null))
        if (error != null && reportStatus) {
            post(
                UiIntent.Status(
                    UiMessage.Key(
                        UiMessageKey.VolumeSyncUnconfirmed,
                        listOf(error.message ?: error.javaClass.simpleName),
                    ),
                ),
            )
        }
        return error
    }

    private fun openRawDisk(
        revalidate: (AttachmentState.Snapshot<UsbDevice>) -> UsbDevice? = { it.device },
    ): UsbOpenBoundary.RawUsbSession? = usbOpenBoundary.openRawDisk(revalidate)

    /** Runs [action] with the partition selected at submit time, or reports why not. */
    private inline fun withPartitionId(action: (String) -> Unit) {
        val partitionId = state.selectedPartitionId
        if (partitionId == null) {
            onIntent(UiIntent.Status(UiMessage.Key(UiMessageKey.SelectPartitionFirst)))
        } else {
            action(partitionId)
        }
    }

    /** Runs [action] with the selected partition, refusing writes it must not take. */
    private inline fun withWritablePartitionId(action: (String) -> Unit) =
        withPartitionId { partitionId ->
            val block = UiReducer.writeBlockMessage(state)
            if (block == null) action(partitionId) else onIntent(UiIntent.Status(block))
        }

    fun listDirectory(path: String) = filesCoordinator.list(path)

    private fun createFolder(path: String, name: String) {
        filesCoordinator.createFolder(path, name)
    }

    private fun deleteEntry(path: String, name: String) {
        filesCoordinator.deleteEntry(path, name)
    }

    private fun deleteBatch(selection: FilesBatchSelection) {
        filesCoordinator.deleteBatch(selection)
    }

    private fun renameEntry(path: String, from: String, to: String, binding: PartitionBinding) {
        filesCoordinator.renameEntry(path, from, to, binding)
    }

    private fun uploadFile(path: String, uri: String) {
        filesCoordinator.uploadFile(path, uri)
    }

    /**
     * Stream [name] from the mounted USB volume into app filesDir/staging, then release the
     * volume so the user can confirm a destructive raw write on the (same) disk.
     */
    private fun stageUsbImageForRawWrite(path: String, name: String, binding: PartitionBinding) {
        val filesDir = getApplication<Application>().filesDir
        val pin = currentAttachmentPin()
        // Holder: publish SetStaged only after copy+sync+close succeed; onSuccess runs on Main.
        val stagedPathHolder = arrayOfNulls<String>(1)
        val stagedPublished = java.util.concurrent.atomic.AtomicBoolean(false)
        submitFilesOperation(
            title = OperationTitle.StageForRawWrite(name),
            onSuccessWithToken = { stageToken ->
                val stagedPath = stagedPathHolder[0]
                if (stagedPath != null && state.operation?.token == stageToken) {
                    val stagedFile = java.io.File(stagedPath)
                    val compressedMagic =
                        runCatching {
                            java.io.FileInputStream(stagedFile).use {
                                usb.image.ImageFormatNames.readCompressedMagic(it)
                            }
                        }.getOrDefault(false)
                    onIntent(
                        UiIntent.SetStagedRawImage(
                            path = stagedPath,
                            label = name,
                            sizeBytes = stagedFile.length(),
                            compressedMagic = compressedMagic,
                        ),
                    )
                    stagedPublished.set(
                        state.operation?.token == stageToken &&
                            !state.isRunning &&
                            state.pendingDecision == null &&
                            state.stagedRawImagePath == stagedPath
                    )
                    if (stagedPublished.get()) pendingRawStagingPath = null
                }
            },
            onTerminal = { outcome, terminalToken ->
                // Late-cancel race after last isActive check: executor may still mark
                // Cancelled/Failed without throwing — drop unpublished staged copy.
                // Never throw from terminal callback (would crash Main handler).
                if (outcome !is usb.operation.OperationState.Completed || !stagedPublished.get()) {
                    val orphan = stagedPathHolder[0]
                    stagedPathHolder[0] = null
                    if (pendingRawStagingPath == orphan) pendingRawStagingPath = null
                    try {
                        ImageStaging.deleteIfManaged(filesDir, orphan)
                    } catch (err: Throwable) {
                        // Keep the terminal state and its cause; expose cleanup as suppressed
                        // plus a persistent log line so the warning is not lost.
                        (outcome as? usb.operation.OperationState.Failed)
                            ?.cause
                            ?.addSuppressed(err)
                        val detail = err.message ?: err.javaClass.simpleName
                        onIntent(UiIntent.AppendLog(logLine("Upload cleanup failed: $detail")))
                        if (state.operation?.token == terminalToken) {
                            onIntent(
                                UiIntent.Status(
                                    UiMessage.Key(
                                        UiMessageKey.DeleteStagingFailed,
                                        listOf(detail),
                                    ),
                                ),
                            )
                        }
                    }
                }
            },
        ) { operation ->
            val cleanup: () -> Unit = {
                if (!stagedPublished.get()) {
                    val orphan = stagedPathHolder[0]
                    stagedPathHolder[0] = null
                    if (pendingRawStagingPath == orphan) pendingRawStagingPath = null
                    if (orphan != null) {
                        try {
                            ImageStaging.deleteIfManaged(filesDir, orphan)
                        } catch (failure: Throwable) {
                            operation.failureCause = operation.failureCause ?: failure
                            traceEvent("staging.cleanup_failed", "path" to orphan, "error" to (failure.message ?: failure.javaClass.simpleName))
                        }
                    }
                }
            }
            operation.onInactive(cleanup)
            require(binding.matches(state)) { "raw source target changed" }
            val target = fatChildPath(path, name)
            val volume = filesSession.volumeForLocked(pin, binding.partitionId)
            val size = volume.stat(target).size
            operation.bytesTotal = size
            ImageStaging.requireUsableSpaceEstimate(filesDir, size)
            try {
                val stagedCopy = stageRawImageChunks(
                    filesDir = filesDir,
                    volume = volume,
                    sourcePath = target,
                    sourceSize = size,
                    sourceName = name,
                    operation = operation,
                    chunkBytes = TransferTuning.jniCapBytes,
                )
                stagedPathHolder[0] = stagedCopy.absolutePath
                pendingRawStagingPath = stagedCopy.absolutePath
                if (!operation.isActive()) cleanup()
            } finally {
                val closeErr = closeFilesVolume(reportStatus = false)
                if (closeErr != null) {
                    cleanup()
                    throw usb.fs.mergeCloseFailure(null, closeErr, null)
                }
            }
        }
    }

    // ---------------------------------------------------------------------
    // Source choosers: raw image, Ventoy link candidates, and phone import.
    // ---------------------------------------------------------------------

    private fun loadWindowsImageCandidates(generation: Long) {
        val expected = attachment.snapshot()
        val expectedAttach = expected.generation
        val expectedKey = deviceKey(expected.device)
        val identity = state.device?.identity
        windowsImageHandle?.cancel()
        val op = object : DiskOperation(OperationTitle.ListDataPartitionFiles.logLabel) {
            override val foregroundService: Boolean = false

            override suspend fun run() {
                val raw = openRawDisk { live ->
                    require(live.generation == expectedAttach) { "USB attach generation changed" }
                    require(deviceKey(live.device) == expectedKey) { "USB device changed" }
                    live.device ?: throw DiskException.Disconnected()
                } ?: throw AttachmentChangedException()
                val disk = raw.disk
                withCloseSuppressing(close = { disk.close() }) {
                    val listing = usb.ventoy.VentoySetup.withDataVolume(disk) { volume ->
                        usb.image.RawSourceChooser.list(
                            volume = volume,
                            root = "/",
                            maxEntries = 1000,
                            maxDepth = 5,
                            isActive = { isActive() },
                        )
                    }
                    if (attachmentMatches(expectedAttach, expectedKey) &&
                        this@MainViewModel.state.device?.identity == identity
                    ) {
                        post(
                            UiIntent.WindowsIsoCandidatesLoaded(
                                generation = generation,
                                identity = identity,
                                candidates = listing.candidates.map {
                                    usb.ui.RawSourceCandidate(
                                        path = it.path,
                                        name = it.name,
                                        sizeBytes = it.sizeBytes,
                                        partitionId = "1",
                                    )
                                },
                                error = listing.unreadable.firstOrNull()?.let {
                                    "${listing.unreadable.size} folder(s) could not be read"
                                },
                            ),
                        )
                    }
                }
            }
        }
        val token = nextOperationToken()
        val handle = disk.submit(op, token)
        windowsImageHandle = handle
        activeHandles.add(handle)
        scope.launch {
            try {
                val outcome = handle.await()
                val failed = outcome as? usb.operation.OperationState.Failed
                val cancelled = outcome is usb.operation.OperationState.Cancelled
                if ((failed != null || cancelled) &&
                    attachmentMatches(expectedAttach, expectedKey) &&
                    state.device?.identity == identity
                ) {
                    // A cancelled listing (for example a probe-driven cancel) must also
                    // settle the null-candidates loading state, or the UI spins forever.
                    val message = failed?.cause?.let {
                        it.message ?: it.javaClass.simpleName
                    }
                    post(
                        UiIntent.WindowsIsoCandidatesLoaded(
                            generation = generation,
                            identity = identity,
                            candidates = emptyList(),
                            error = message,
                        ),
                    )
                }
            } finally {
                activeHandles.remove(handle)
            }
        }
    }

    private fun loadWindowsImageLinks(generation: Long) {
        val expected = attachment.snapshot()
        val expectedAttach = expected.generation
        val expectedKey = deviceKey(expected.device)
        val identity = state.device?.identity
        val source = state.ventoySettingsSource
        val sourceKey = source.cacheKey()
        val op = object : DiskOperation(OperationTitle.ReadXmlBindings.logLabel) {
            override val foregroundService: Boolean = false

            override suspend fun run() {
                val links =
                    if (source is VentoySettingsSource.Document) {
                        usb.ventoy.WindowsSetup.parseLinks(
                            strictUtf8(readSettingsDocumentBytes(source)),
                        )
                    } else {
                        val raw = openRawDisk { live ->
                            require(live.generation == expectedAttach) { "USB attach generation changed" }
                            require(deviceKey(live.device) == expectedKey) { "USB device changed" }
                            live.device ?: throw DiskException.Disconnected()
                        } ?: throw AttachmentChangedException()
                        val disk = raw.disk
                        withCloseSuppressing(close = { disk.close() }) {
                            when (source) {
                                is VentoySettingsSource.UsbFile ->
                                    usb.ventoy.VentoySetup.readLinksAt(disk, source.path)
                                else -> usb.ventoy.VentoySetup.readLinks(disk)
                            }
                        }
                    }
                if (attachmentMatches(expectedAttach, expectedKey) &&
                    this@MainViewModel.state.device?.identity == identity &&
                    this@MainViewModel.state.ventoySettingsSource.sameTarget(source)
                ) {
                    post(
                        UiIntent.WindowsImageLinksLoaded(
                            generation = generation,
                            identity = identity,
                            links = links.map {
                                usb.ui.WindowsImageLink(it.image, it.templates)
                            },
                            sourceKey = sourceKey,
                        ),
                    )
                }
            }
        }
        val token = nextOperationToken()
        val handle = disk.submit(op, token)
        activeHandles.add(handle)
        scope.launch {
            try {
                val outcome = handle.await()
                if (outcome is usb.operation.OperationState.Failed &&
                    attachmentMatches(expectedAttach, expectedKey) &&
                    state.device?.identity == identity &&
                    state.ventoySettingsSource.sameTarget(source)
                ) {
                    val message = outcome.cause.message ?: outcome.cause.javaClass.simpleName
                    post(
                        UiIntent.WindowsImageLinksLoaded(
                            generation = generation,
                            identity = identity,
                            links = emptyList(),
                            error = message,
                            sourceKey = sourceKey,
                        ),
                    )
                }
            } finally {
                activeHandles.remove(handle)
            }
        }
    }

    private fun inspectImageImport(
        uri: String,
        generation: Long,
        kind: usb.ui.WindowsImportKind,
        destinationDirectory: String?,
        pickSessionId: String?,
    ) {
        val ticket =
            InspectionTicket(
                generation = generation,
                attachGeneration = attachGeneration,
                deviceKey = deviceKey(attachedDevice),
                identity = state.device?.identity,
            )
        val resolver = getApplication<Application>().contentResolver
        val document = Uri.parse(uri)
        if (!inspectionOwner.begin(ticket)) {
            // The reducer gate normally prevents a second inspection; fail closed with a
            // visible reason instead of leaving only a cleared guard.
            post(UiIntent.Status(UiMessage.Key(UiMessageKey.ImportInspectionBusy)))
            post(UiIntent.WindowsIsoImportSafFinished(generation))
            return
        }
        fun reportAttachmentChanged() {
            post(
                UiIntent.Status(
                    UiMessage.Key(UiMessageKey.AttachmentChangedReselectFile),
                ),
            )
        }
        // The disk is closed (or was never opened) before this runs, and the slot is freed
        // before Finished is posted: the guard that Finished ends can therefore go away only
        // once the slot is free, so a next import admitted right after it is never reported as
        // Busy. The reducer generation-gates a late Finished, so it cannot clear a newer guard.
        fun finishInspection() {
            inspectionOwner.release(ticket)
            post(UiIntent.WindowsIsoImportFinished(generation))
        }
        // Same ordering for the SAF-only endings: no disk was opened, so freeing the slot first
        // keeps the gap between this post and the coroutine end from reporting Busy.
        fun finishSafInspection() {
            inspectionOwner.release(ticket)
            post(UiIntent.WindowsIsoImportSafFinished(generation))
        }
        // SAF metadata/template reads are slow and need no USB: run them first, off the
        // single disk worker, so the queue is not blocked on ContentResolver I/O.
        val safJob =
            scope.launch(Dispatchers.IO) {
                try {
                val name: String
                val sizeBytes: Long?
                val directory: String
                val target: String
                val markers: List<String>
                try {
                    val (reportedName, reportedSize) = contentInfo(resolver, document)
                    sizeBytes = reportedSize
                    val rawName = reportedName ?: document.lastPathSegment
                        ?: throw IllegalArgumentException("picker returned no file name")
                    name = usb.ventoy.VentoyIsoLibrary.requireImportName(rawName)
                    directory =
                        destinationDirectory?.let {
                            usb.ventoy.VentoyIsoLibrary.normalizeDirectory(it)
                        } ?: if (kind == usb.ui.WindowsImportKind.XmlTemplate) {
                            "/ventoy"
                        } else {
                            "/ISO"
                        }
                    target = if (directory == "/") "/$name" else "$directory/$name"
                    require(
                        !target.equals("/ventoy/ventoy.json", ignoreCase = true),
                    ) { "refusing to overwrite the Ventoy config with a template" }
                    markers =
                        if (kind == usb.ui.WindowsImportKind.XmlTemplate) {
                            inspectPhoneTemplate(resolver, document)
                        } else {
                            emptyList()
                        }
                } catch (failure: Throwable) {
                    if (inspectionOwner.owned(ticket)) {
                        post(
                            UiIntent.WindowsIsoImportRejected(
                                problem = importInspectionProblem(failure),
                                reason = failure.message ?: failure.javaClass.simpleName,
                                generation = generation,
                            ),
                        )
                    } else if (!inspectionAttachmentStillHere(ticket)) {
                        reportAttachmentChanged()
                    }
                    finishSafInspection()
                    return@launch
                }
                if (!inspectionOwner.owned(ticket)) {
                    // Cancelled or replugged during the read: no USB work at all.
                    if (!inspectionAttachmentStillHere(ticket)) reportAttachmentChanged()
                    finishSafInspection()
                    return@launch
                }
                post(UiIntent.WindowsIsoImportUsbStarted(generation))
                val runEntered = java.util.concurrent.atomic.AtomicBoolean(false)
                val op =
                    object : DiskOperation(name = "Inspect phone import") {
                        override suspend fun run() {
                            runEntered.set(true)
                            try {
                                inspectImageImportOnDisk(
                                    ticket = ticket,
                                    uri = uri,
                                    kind = kind,
                                    name = name,
                                    sizeBytes = sizeBytes,
                                    directory = directory,
                                    target = target,
                                    markers = markers,
                                    destinationDirectory = destinationDirectory,
                                    pickSessionId = pickSessionId,
                                )
                            } finally {
                                // The disk is closed here; only now may the USB guard end.
                                finishInspection()
                            }
                        }
                    }
                val token = nextOperationToken()
                val handle =
                    try {
                        disk.submit(op, token)
                    } catch (failure: Throwable) {
                        finishInspection()
                        return@launch
                    }
                inspectionOwner.trackUsbHandle(ticket, handle)
                try {
                    handle.await()
                } finally {
                    inspectionOwner.trackUsbHandle(ticket, null)
                    if (!runEntered.get()) {
                        // The op was rejected/cancelled before run() started, so it cannot post
                        // the closing Finished itself; only this fallback may end the guard.
                        finishInspection()
                    }
                }
                } finally {
                    // Safe net: free the slot even if this job stopped before any finish path.
                    inspectionOwner.release(ticket)
                }
            }
        // Registers the job for its own ticket; if a cancel or a newer import took the slot
        // while this job was launching, the owner cancels it instead of storing an orphan.
        inspectionOwner.trackSafJob(ticket, safJob)
    }

    /**
     * One phone-file inspection body, executed on the disk controller queue so no list or
     * import mount can interleave with the direct session it opens.
     */
    private fun inspectImageImportOnDisk(
        ticket: InspectionTicket,
        uri: String,
        kind: usb.ui.WindowsImportKind,
        name: String,
        sizeBytes: Long?,
        directory: String,
        target: String,
        markers: List<String>,
        destinationDirectory: String?,
        pickSessionId: String?,
    ) {
        fun reportAttachmentChanged() {
            post(
                UiIntent.Status(
                    UiMessage.Key(UiMessageKey.AttachmentChangedReselectFile),
                ),
            )
        }
        if (!inspectionOwner.owned(ticket)) {
            // Queued while the picker was cancelled or the stick was replaced.
            if (!inspectionAttachmentStillHere(ticket)) reportAttachmentChanged()
            return
        }
        try {
                // Ownership and attachment are revalidated after the mount close (which can
                // take seconds): a cancel/replug during the queue wait or the close must
                // never open a stale device.
                val raw = openRawDisk { live ->
                    when {
                        !inspectionOwner.owned(ticket) -> {
                            if (!inspectionAttachmentStillHere(ticket)) reportAttachmentChanged()
                            null
                        }
                        live.device == null ||
                            live.generation != ticket.attachGeneration ||
                            deviceKey(live.device) != ticket.deviceKey -> {
                            reportAttachmentChanged()
                            null
                        }
                        else -> live.device
                    }
                } ?: return
                val disk = raw.disk
                val resolvedTargetName: String
                val exists: Boolean
                val inspectPart1Start: ULong?
                val inspectPart1Count: ULong?
                var primaryFailure: Throwable? = null
                try {
                    val inspectProbe = usb.ventoy.VentoyLayout.probe(disk)
                    inspectPart1Start = inspectProbe?.part1StartLba
                    inspectPart1Count = inspectProbe?.part1SectorCount
                    val pair =
                        usb.ventoy.VentoySetup.withDataVolume(disk) { volume ->
                            if (destinationDirectory != null && directory != "/") {
                                val chosen = volume.statOrNull(directory)
                                if (chosen == null || !chosen.isDirectory) {
                                    throw usb.ventoy.ImportDirectoryMissingException(
                                        "import folder \"$directory\" does not exist on the Ventoy partition",
                                    )
                                }
                            }
                            if (kind == usb.ui.WindowsImportKind.XmlTemplate) {
                                // WIN-06: never collide with an existing template; number from image stem.
                                val imageHint =
                                    state.windowsSelectedImages.firstOrNull() ?: name
                                val allocated =
                                    usb.ventoy.VentoySetup.allocateXmlPath(
                                        volume = volume,
                                        imagePath = imageHint,
                                        directory = directory,
                                    )
                                val allocatedName = allocated.substringAfterLast('/')
                                allocatedName to false
                            } else {
                                name to (volume.statOrNull(target) != null)
                            }
                        }
                    resolvedTargetName = pair.first
                    exists = pair.second
                } catch (failure: Throwable) {
                    primaryFailure = failure
                    throw failure
                } finally {
                    usb.fs.closeSuppressingInto(primaryFailure) { disk.close() }
                }
                if (inspectionOwner.owned(ticket)) {
                    post(
                        UiIntent.WindowsIsoImportInspected(
                            uri = uri,
                            name = name,
                            sizeBytes = sizeBytes,
                            targetName = resolvedTargetName,
                            exists = exists,
                            generation = ticket.generation,
                            kind = kind,
                            templateMarkers = markers,
                            directory = directory,
                            pickSessionId = pickSessionId,
                            partitionStartLba = inspectPart1Start,
                            partitionSectorCount = inspectPart1Count,
                        ),
                    )
                    if (markers.isNotEmpty()) {
                        post(
                            UiIntent.Status(
                                UiMessage.Key(
                                    UiMessageKey.TemplateDestructiveSections,
                                    listOf(markers.joinToString(", ")),
                                ),
                            ),
                        )
                    }
                } else if (!inspectionAttachmentStillHere(ticket)) {
                    // The stick changed under the picker: say so instead of dropping the result.
                    reportAttachmentChanged()
                }
                // Cancelled mid-probe: the result belongs to an obsolete dialog; stay silent.
            } catch (failure: Throwable) {
                if (!inspectionOwner.owned(ticket)) {
                    // Cancel/replug while probing: never publish a result for it.
                    if (!inspectionAttachmentStillHere(ticket)) reportAttachmentChanged()
                    return
                }
                val folderMissing = failure is usb.ventoy.ImportDirectoryMissingException
                val problem = importInspectionProblem(failure)
                post(
                    UiIntent.WindowsIsoImportRejected(
                        problem = problem,
                        reason = failure.message ?: failure.javaClass.simpleName,
                        generation = ticket.generation,
                    ),
                )
                if (folderMissing) {
                    // The chosen folder vanished between listing and inspection: say why and
                    // reopen the folder picker instead of leaving only a generic I/O error.
                    post(
                        UiIntent.Status(
                            failure.message?.let(UiMessage::Raw)
                                ?: UiMessage.Key(UiMessageKey.ImportFolderMissing),
                        ),
                    )
                    post(
                        UiIntent.ReopenImportFolderPick(
                            kind = kind,
                            identity = ticket.identity,
                            attachGeneration = ticket.attachGeneration,
                            requestGeneration = ticket.generation,
                        ),
                    )
                }
            }
    }

    private fun importInspectionProblem(failure: Throwable): UnreadableProblem =
        when (failure) {
            is usb.ventoy.NotUnattendRootException -> UnreadableProblem.NotUnattendRoot
            is usb.ventoy.TemplateTooLargeException -> UnreadableProblem.TooLarge
            is usb.ventoy.EmptyTemplateException -> UnreadableProblem.Empty
            is usb.ventoy.InvalidTemplateException -> UnreadableProblem.MalformedXml
            is usb.ventoy.ImportDirectoryMissingException -> UnreadableProblem.IoFailure
            is java.io.IOException -> UnreadableProblem.IoFailure
            else -> UnreadableProblem.MalformedXml
        }

    private fun inspectPhoneTemplate(
        resolver: android.content.ContentResolver,
        document: android.net.Uri,
    ): List<String> {
        val limit = usb.ventoy.VentoySetup.MAX_TEMPLATE_BYTES
        val input = resolver.openInputStream(document)
            ?: throw java.io.FileNotFoundException("cannot open $document")
        val bytes =
            input.use { stream ->
                val output = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(64 * 1024)
                var total = 0L
                while (true) {
                    val read = stream.read(buffer)
                    if (read <= 0) break
                    total += read
                    if (total > limit) {
                        throw usb.ventoy.TemplateTooLargeException(
                            "XML template is larger than $limit bytes; refusing to inspect it",
                        )
                    }
                    output.write(buffer, 0, read)
                }
                output.toByteArray()
            }
        if (bytes.isEmpty()) throw usb.ventoy.EmptyTemplateException("XML template is empty")
        return usb.ventoy.WindowsTemplate.inspect(bytes, requireUnattendRoot = true).destructiveMarkers
    }

    private fun importImage(proposal: usb.ui.IsoImportProposal, overwrite: Boolean) {
        if (attachGeneration != proposal.attachGeneration ||
            state.device?.identity != proposal.identity
        ) {
            onIntent(UiIntent.Status(UiMessage.Key(UiMessageKey.AttachmentChangedReselectFile)))
            return
        }
        if (proposal.exists && !overwrite) {
            onIntent(UiIntent.Status(UiMessage.Key(UiMessageKey.OverwriteNotConfirmed)))
            return
        }
        if (!proposal.exists && overwrite) {
            onIntent(UiIntent.Status(UiMessage.Key(UiMessageKey.OverwriteNotConfirmed)))
            return
        }
        val resolver = getApplication<Application>().contentResolver
        val opTitle = OperationTitle.ImportTarget(proposal.targetName)
        val label = opTitle.logLabel
        val expected = attachment.snapshot()
        val expectedAttach = expected.generation
        val expectedKey = deviceKey(expected.device)
        val expectedIdentity = proposal.identity
        val expectedPickSession = proposal.pickSessionId
        val op = object : DiskOperation(name = label) {
            @Volatile var result: String? = null
            @Volatile var copiedPath: String? = null

            override suspend fun run() {
                expectedPickSession?.let { session ->
                    require(this@MainViewModel.state.filesPickMode?.sessionId == session) {
                        "Pick session changed before the copy"
                    }
                }
                val raw = openRawDisk { live ->
                    require(live.generation == expectedAttach) {
                        "USB attach generation changed before the copy"
                    }
                    require(deviceKey(live.device) == expectedKey) {
                        "USB device changed before the copy"
                    }
                    require(this@MainViewModel.state.device?.identity == expectedIdentity) {
                        "USB identity changed before the copy"
                    }
                    live.device ?: throw DiskException.Disconnected()
                } ?: throw AttachmentChangedException()
                val disk = raw.disk
                withCloseSuppressing(close = { disk.close() }) {
                    val probe = usb.ventoy.VentoyLayout.probe(disk)
                        ?: throw usb.ventoy.IncompatibleVentoyException(
                            "No Ventoy data partition on this disk",
                        )
                    proposal.partitionStartLba?.let { expected ->
                        require(probe.part1StartLba == expected) {
                            "Ventoy data partition start changed since the file was chosen"
                        }
                    }
                    proposal.partitionSectorCount?.let { expected ->
                        require(probe.part1SectorCount == expected) {
                            "Ventoy data partition size changed since the file was chosen"
                        }
                    }
                    val sectorSize = disk.sectorSize.toULong()
                    val maxBytes =
                        if (probe.part1SectorCount <= Long.MAX_VALUE.toULong() / sectorSize) {
                            (probe.part1SectorCount * sectorSize).toLong()
                        } else {
                            Long.MAX_VALUE
                        }
                    bytesTotal = proposal.sizeBytes ?: -1L
                    val outcome = usb.ventoy.VentoySetup.withDataVolume(disk) { volume ->
                        require(
                            attachmentMatches(expectedAttach, expectedKey) &&
                                this@MainViewModel.state.device?.identity == expectedIdentity,
                        ) {
                            "USB attachment changed before the copy reached the write"
                        }
                        expectedPickSession?.let { session ->
                            require(this@MainViewModel.state.filesPickMode?.sessionId == session) {
                                "Pick session changed before the copy reached the write"
                            }
                        }
                        val input = resolver.openInputStream(Uri.parse(proposal.uri))
                            ?: throw java.io.FileNotFoundException("cannot open ${proposal.uri}")
                        usb.ventoy.VentoyIsoLibrary.import(
                            volume = volume,
                            input = input,
                            rawName = proposal.targetName,
                            operation = this,
                            overwrite = overwrite,
                            expectedSize = proposal.sizeBytes,
                            maxBytes = maxBytes,
                            importDirectory = proposal.directory,
                            onCleanupFailure = { cleanup ->
                                val detail = cleanup.message ?: cleanup.javaClass.simpleName
                                post(UiIntent.AppendLog(logLine("Import cleanup: $detail")))
                            },
                        )
                    }
                    copiedPath = outcome.targetPath
                    result = "Imported ${outcome.bytes} bytes to ${outcome.targetPath}"
                }
            }
        }
        val token = nextOperationToken()
        val handle = disk.submit(op, token)
        activeHandle = handle
        activeHandles.add(handle)
        onIntent(
            UiIntent.OperationBegan(
                OperationProgress(
                    state = OperationState.Queued,
                    title = opTitle,
                    token = token,
                    bytesTotal = proposal.sizeBytes ?: -1L,
                    cancelable = true,
                ),
            ),
        )
        scope.launch {
            val ticker = launch {
                // Only the first Running transition rebuilds the reducer; later samples
                // ride [progressFlow].
                var runningPublished = false
                while (true) {
                    delay(PROGRESS_TICK_MS)
                    if (handle.state == usb.operation.OperationState.Running) {
                        val progress = OperationProgress(
                            state = OperationState.Running,
                            title = opTitle,
                            token = token,
                            bytesDone = op.bytesDone,
                            bytesTotal = op.bytesTotal,
                            bytesPerSecond = op.currentBytesPerSecond(),
                            cancelable = true,
                        )
                        if (runningPublished) {
                            publishLiveProgress(progress)
                        } else {
                            runningPublished = true
                            onIntent(UiIntent.OperationUpdated(progress))
                        }
                    }
                }
            }
            try {
                val outcome = handle.await()
                ticker.cancel()
                val result = outcome.toOperationResult(op.failureCause)
                val message = result.toMessage()
                onIntent(
                    UiIntent.OperationUpdated(
                        result.toProgress(
                            token = token,
                            title = opTitle,
                            bytesDone = op.bytesDone,
                            bytesTotal = op.bytesTotal,
                            cancelable = false,
                            resultMessage = op.result,
                        ),
                    ),
                )
                if (state.operation?.token == token && result.state == OperationState.Completed) {
                    val importStart = proposal.partitionStartLba
                    val importCount = proposal.partitionSectorCount
                    val importIdentity = proposal.identity
                    val templateStale =
                        attachGeneration != proposal.attachGeneration ||
                            state.device?.identity != proposal.identity ||
                            importIdentity == null ||
                            importStart == null ||
                            importCount == null
                    if (proposal.kind == usb.ui.WindowsImportKind.XmlTemplate && templateStale) {
                        onIntent(
                            UiIntent.Status(
                                UiMessage.Key(UiMessageKey.AttachmentChangedReselectTemplate),
                            ),
                        )
                    } else if (proposal.kind == usb.ui.WindowsImportKind.XmlTemplate &&
                        importIdentity != null && importStart != null && importCount != null
                    ) {
                        onIntent(
                            UiIntent.WindowsTemplateImported(
                                path = "${proposal.directory.trimEnd('/')}/${proposal.targetName}",
                                identity = importIdentity,
                                attachGeneration = proposal.attachGeneration,
                                partitionStartLba = importStart,
                                partitionSectorCount = importCount,
                            ),
                        )
                    } else {
                        op.copiedPath?.let { target ->
                            onIntent(
                                UiIntent.FilesPickCopySucceeded(
                                    path = target,
                                    sizeBytes = proposal.sizeBytes,
                                    pickSessionId = proposal.pickSessionId,
                                ),
                            )
                        }
                    }
                    onIntent(UiIntent.LoadWindowsImageLinks)
                } else if (state.operation?.token == token && message != null) {
                    onIntent(UiIntent.Status(UiMessage.Raw(message)))
                    if (op.failureCause is usb.ventoy.ImportDirectoryMissingException) {
                        // The cached folder list just proved stale: re-read it and reopen the
                        // picker for the same import kind on this exact attachment.
                        onIntent(
                            UiIntent.ReopenImportFolderPick(
                                kind = proposal.kind,
                                identity = proposal.identity,
                                attachGeneration = proposal.attachGeneration,
                                // The failed terminal already bumped the inspection generation
                                // (catalog invalidation); capture the live one, not the pre-import id.
                                requestGeneration = state.isoImportGeneration,
                            ),
                        )
                    }
                }
            } finally {
                ticker.cancel()
                if (activeHandle === handle) activeHandle = null
                activeHandles.remove(handle)
            }
        }
    }

    private fun unlinkWindowsImages(paths: List<String>) {
        val opTitle = OperationTitle.RemoveXmlBindings
        val label = opTitle.logLabel
        val op = object : DiskOperation(name = label) {
            @Volatile var result: String? = null

            override suspend fun run() {
                val raw = openRawDisk() ?: throw DiskException.Disconnected()
                val disk = raw.disk
                withCloseSuppressing(close = { disk.close() }) {
                    val changed = usb.ventoy.VentoySetup.unlinkImages(
                        disk = disk,
                        imagePaths = paths,
                        onMutation = { mutationAttempted = true },
                    )
                    if (mutationAttempted) commitReached = true
                    result =
                        if (changed) {
                            "Removed ${paths.size} binding(s); image and XML files were kept"
                        } else {
                            "No matching binding was present; nothing changed"
                        }
                }
            }
        }
        val token = nextOperationToken()
        val handle = disk.submit(op, token)
        activeHandle = handle
        activeHandles.add(handle)
        onIntent(
            UiIntent.OperationBegan(
                OperationProgress(
                    state = OperationState.Queued,
                    title = opTitle,
                    token = token,
                    cancelable = true,
                ),
            ),
        )
        publishOperationStarted(handle, opTitle, token, cancelable = true)
        scope.launch {
            try {
                val outcome = handle.await()
                val result = outcome.toOperationResult(op.failureCause)
                val message = result.toMessage()
                onIntent(
                    UiIntent.OperationUpdated(
                        result.toProgress(
                            token = token,
                            title = opTitle,
                            cancelable = false,
                            resultMessage = op.result,
                        ),
                    ),
                )
                if (state.operation?.token == token && result.state == OperationState.Completed) {
                    onIntent(UiIntent.LoadWindowsImageLinks)
                } else if (state.operation?.token == token && message != null) {
                    onIntent(UiIntent.Status(UiMessage.Raw(message)))
                }
            } finally {
                if (activeHandle === handle) activeHandle = null
                activeHandles.remove(handle)
            }
        }
    }

    private fun saveWindowsControls() {
        val bypass = state.vtoyBypassChecks
        val localAccount = state.vtoyLocalAccount
        if (bypass == null && localAccount == null) {
            onIntent(
                UiIntent.Status(
                    UiMessage.Key(UiMessageKey.NoVentoyControlChange),
                ),
            )
            return
        }
        val opTitle = OperationTitle.SaveGlobalWindowsControls
        val label = opTitle.logLabel
        val op = object : DiskOperation(name = label) {
            @Volatile var result: String? = null

            override suspend fun run() {
                val raw = openRawDisk() ?: throw DiskException.Disconnected()
                val disk = raw.disk
                withCloseSuppressing(close = { disk.close() }) {
                    usb.ventoy.VentoySetup.saveControls(
                        disk = disk,
                        options = usb.ventoy.SetupOptions(
                            bypassChecks = bypass,
                            localAccount = localAccount,
                        ),
                        onMutation = { mutationAttempted = true },
                    )
                    if (mutationAttempted) commitReached = true
                    result = "Global controls saved: " +
                        "VTOY_WIN11_BYPASS_CHECK=${bypass ?: "unchanged"}, " +
                        "VTOY_WIN11_BYPASS_NRO=${localAccount ?: "unchanged"}"
                }
            }
        }
        val token = nextOperationToken()
        val handle = disk.submit(op, token)
        activeHandles.add(handle)
        onIntent(
            UiIntent.OperationBegan(
                OperationProgress(
                    state = OperationState.Queued,
                    title = opTitle,
                    token = token,
                    cancelable = false,
                ),
            ),
        )
        publishOperationStarted(handle, opTitle, token, cancelable = false)
        scope.launch {
            try {
                val outcome = handle.await()
                val result = outcome.toOperationResult(op.failureCause)
                val message = result.toMessage()
                onIntent(
                    UiIntent.OperationUpdated(
                        result.toProgress(
                            token = token,
                            title = opTitle,
                            cancelable = false,
                            resultMessage = op.result,
                        ),
                    ),
                )
                if (state.operation?.token == token && message != null) onIntent(UiIntent.Status(UiMessage.Raw(message)))
            } finally {
                activeHandles.remove(handle)
            }
        }
    }

    private fun saveVentoyPlugins(plugins: VentoyPluginSettings) {
        if (plugins.isEmpty) {
            onIntent(UiIntent.Status(UiMessage.Key(UiMessageKey.NoVentoyPluginField)))
            return
        }
        val opTitle = OperationTitle.SaveVentoyPlugins
        val op = object : DiskOperation(name = opTitle.logLabel) {
            @Volatile var result: String? = null

            override suspend fun run() {
                val raw = openRawDisk() ?: throw DiskException.Disconnected()
                val disk = raw.disk
                withCloseSuppressing(close = { disk.close() }) {
                    usb.ventoy.VentoySetup.editConfig(
                        disk = disk,
                        transform = { existing ->
                            usb.ventoy.VentoyPlugins.applyEdits(
                                existingJson = existing,
                                edits = usb.ventoy.VentoyPlugins.Edits(
                                    themeFile = plugins.themeFile.takeIf { it.isNotBlank() },
                                    removeTheme = plugins.removeTheme,
                                    menuAlias = if (plugins.menuAliasImage.isNotBlank() &&
                                        plugins.menuAliasLabel.isNotBlank()
                                    ) {
                                        usb.ventoy.VentoyPlugins.MenuAlias(
                                            imagePath = plugins.menuAliasImage,
                                            alias = plugins.menuAliasLabel,
                                        )
                                    } else {
                                        null
                                    },
                                    removeMenuAlias = plugins.removeMenuAlias,
                                    autoMemdiskImage = plugins.autoMemdiskImage.takeIf { it.isNotBlank() },
                                    removeAutoMemdisk = plugins.removeAutoMemdisk,
                                    injection = if (plugins.injectionImage.isNotBlank() &&
                                        plugins.injectionArchive.isNotBlank()
                                    ) {
                                        usb.ventoy.VentoyPlugins.Injection(
                                            imagePath = plugins.injectionImage,
                                            archivePath = plugins.injectionArchive,
                                        )
                                    } else {
                                        null
                                    },
                                    removeInjection = plugins.removeInjection,
                                ),
                            )
                        },
                        onMutation = { mutationAttempted = true },
                    )
                    if (mutationAttempted) commitReached = true
                    result = "ventoy.json plugin fields saved"
                }
            }
        }
        val token = nextOperationToken()
        val handle = disk.submit(op, token)
        activeHandles.add(handle)
        onIntent(
            UiIntent.OperationBegan(
                OperationProgress(
                    state = OperationState.Queued,
                    title = opTitle,
                    token = token,
                    cancelable = false,
                ),
            ),
        )
        publishOperationStarted(handle, opTitle, token, cancelable = false)
        scope.launch {
            try {
                val outcome = handle.await()
                val result = outcome.toOperationResult(op.failureCause)
                val message = result.toMessage()
                onIntent(
                    UiIntent.OperationUpdated(
                        result.toProgress(
                            token = token,
                            title = opTitle,
                            cancelable = false,
                            resultMessage = op.result,
                        ),
                    ),
                )
                if (state.operation?.token == token && message != null) {
                    onIntent(UiIntent.Status(UiMessage.Raw(message)))
                }
            } finally {
                activeHandles.remove(handle)
            }
        }
    }

    private fun loadAutounattend(xmlName: String, generation: Long) {
        val expected = attachment.snapshot()
        val expectedAttach = expected.generation
        val expectedKey = deviceKey(expected.device)
        val op = object : DiskOperation(OperationTitle.ReadUnattendXml.logLabel) {
            override val foregroundService: Boolean = false

            override suspend fun run() {
                val raw = openRawDisk { live ->
                    require(live.generation == expectedAttach) { "USB attach generation changed" }
                    require(deviceKey(live.device) == expectedKey) { "USB device changed" }
                    live.device ?: throw DiskException.Disconnected()
                } ?: throw AttachmentChangedException()
                val disk = raw.disk
                withCloseSuppressing(close = { disk.close() }) {
                    val read = usb.ventoy.VentoySetup.readAutounattend(disk, xmlName)
                    if (attachmentMatches(expectedAttach, expectedKey)) {
                        post(
                            UiIntent.AutounattendLoaded(
                                xmlName = xmlName,
                                state = read.state,
                                bindings =
                                    if (read.bindings.isEmpty()) {
                                        emptyList()
                                    } else {
                                        read.bindings
                                    },
                                generation = generation,
                            ),
                        )
                    }
                }
            }
        }
        val token = nextOperationToken()
        val handle = disk.submit(op, token)
        activeHandles.add(handle)
        scope.launch {
            try {
                val outcome = handle.await()
                if (outcome is usb.operation.OperationState.Failed &&
                    attachmentMatches(expectedAttach, expectedKey)
                ) {
                    val message = outcome.cause.message ?: outcome.cause.javaClass.simpleName
                    val problem =
                        when (outcome.cause) {
                            is usb.ventoy.VentoySetup.TemplateTooLargeException ->
                                UnreadableProblem.TooLarge
                            is java.io.IOException -> UnreadableProblem.IoFailure
                            else -> UnreadableProblem.MalformedXml
                        }
                    post(
                        UiIntent.AutounattendLoaded(
                            xmlName = xmlName,
                            state = AutounattendState.Unreadable(
                                problem = problem,
                                reason = message,
                                sourcePath = usb.ventoy.VentoySetup.xmlPath(xmlName),
                            ),
                            bindings = emptyList(),
                            generation = generation,
                        ),
                    )
                }
            } finally {
                activeHandles.remove(handle)
            }
        }
    }

    private fun isVentoyImagePath(path: String): Boolean =
        path.substringAfterLast('.', "").lowercase(Locale.ROOT) in
            setOf("iso", "img", "vhd", "vhdx", "wim")

    private fun loadAutounattendCandidates(xmlName: String, generation: Long) {
        val expected = attachment.snapshot()
        val expectedAttach = expected.generation
        val expectedKey = deviceKey(expected.device)
        val source = state.ventoySettingsSource
        val op = object : DiskOperation(OperationTitle.ListVentoyImages.logLabel) {
            override val foregroundService: Boolean = false

            override suspend fun run() {
                val raw = openRawDisk { live ->
                    require(live.generation == expectedAttach) { "USB attach generation changed" }
                    require(deviceKey(live.device) == expectedKey) { "USB device changed" }
                    live.device ?: throw DiskException.Disconnected()
                } ?: throw AttachmentChangedException()
                val disk = raw.disk
                withCloseSuppressing(close = { disk.close() }) {
                    val templatePath = usb.ventoy.VentoySetup.xmlPath(xmlName)
                    val links =
                        when (source) {
                            is VentoySettingsSource.Document ->
                                usb.ventoy.WindowsSetup.parseLinks(
                                    strictUtf8(readSettingsDocumentBytes(source)),
                                )
                            is VentoySettingsSource.UsbFile ->
                                usb.ventoy.VentoySetup.readLinksAt(disk, source.path)
                            VentoySettingsSource.Default ->
                                usb.ventoy.VentoySetup.readLinks(disk)
                        }
                    val result =
                        usb.ventoy.VentoySetup.withDataVolume(disk) { volume ->
                            val (roots, limitedBy) =
                                usb.ventoy.VentoySetup.readSearchScope(volume)
                            val listing = usb.image.RawSourceChooser.list(
                                volume = volume,
                                root = "/",
                                maxEntries = 1000,
                                maxDepth = 5,
                                isActive = { isActive() },
                            )
                            val bindings =
                                listing.candidates
                                    .filter { isVentoyImagePath(it.path) }
                                    .map { file ->
                                    val linked =
                                        links.any { link ->
                                            link.image.equals(file.path, ignoreCase = true) &&
                                                link.templates.any {
                                                    it.equals(templatePath, ignoreCase = true)
                                                }
                                        }
                                    AutounattendBinding(
                                        imagePath = file.path,
                                        bound = linked,
                                    )
                                }
                            usb.ui.AutounattendImageCandidates(
                                images = bindings,
                                searchScope = roots,
                                scopeLimitedBy = limitedBy,
                                truncated = listing.truncated,
                                error =
                                    listing.unreadable.firstOrNull()?.let {
                                        "${listing.unreadable.size} folder(s) could not be read"
                                    },
                            )
                        }
                    if (attachmentMatches(expectedAttach, expectedKey) &&
                        this@MainViewModel.state.ventoySettingsSource.sameTarget(source)
                    ) {
                        post(
                            UiIntent.AutounattendCandidatesLoaded(
                                xmlName,
                                result,
                                generation = generation,
                            ),
                        )
                    }
                }
            }
        }
        val token = nextOperationToken()
        val handle = disk.submit(op, token)
        activeHandles.add(handle)
        scope.launch {
            try {
                val outcome = handle.await()
                if (outcome is usb.operation.OperationState.Failed &&
                    attachmentMatches(expectedAttach, expectedKey) &&
                    this@MainViewModel.state.ventoySettingsSource.sameTarget(source)
                ) {
                    val message = outcome.cause.message ?: outcome.cause.javaClass.simpleName
                    post(
                        UiIntent.AutounattendCandidatesLoaded(
                            xmlName,
                            usb.ui.AutounattendImageCandidates(
                                images = emptyList(),
                                searchScope = emptyList(),
                                scopeLimitedBy = null,
                                error = message,
                            ),
                            generation = generation,
                        ),
                    )
                }
            } finally {
                activeHandles.remove(handle)
            }
        }
    }

    private fun writeAutounattendRaw(effect: UiEffect.WriteAutounattendRaw) {
        val xmlName = effect.xmlName
        val renameFromXmlName = effect.renameFromXmlName
        val expected = attachment.snapshot()
        val expectedAttach = expected.generation
        val expectedKey = deviceKey(expected.device)
        val opTitle = OperationTitle.WriteUnattendXml
        val op = object : DiskOperation(name = opTitle.logLabel) {
            @Volatile var result: String? = null
            override suspend fun run() {
                val raw = openRawDisk { live ->
                    require(live.generation == expectedAttach) { "USB attach generation changed" }
                    require(deviceKey(live.device) == expectedKey) { "USB device changed" }
                    live.device ?: throw DiskException.Disconnected()
                } ?: throw AttachmentChangedException()
                val disk = raw.disk
                withCloseSuppressing(close = { disk.close() }) {
                    usb.ventoy.VentoySetup.writeAutounattendRaw(
                        disk = disk, xmlName = xmlName, rawBytes = effect.rawBytes,
                        overwriteXml = effect.overwriteXml,
                        allowDestructiveTemplate = effect.allowDestructiveTemplate,
                        expectedTemplateSha256 = effect.expectedTemplateSha256,
                        renameFromXmlName = renameFromXmlName,
                        onMutation = { mutationAttempted = true },
                    )
                    if (mutationAttempted) commitReached = true
                    result = "Wrote ${usb.ventoy.VentoySetup.xmlPath(xmlName)}"
                }
            }
        }
        val token = nextOperationToken()
        val handle = disk.submit(op, token)
        activeHandles.add(handle)
        onIntent(UiIntent.OperationBegan(OperationProgress(
            state = OperationState.Queued, title = opTitle, token = token, cancelable = false,
        )))
        publishOperationStarted(handle, opTitle, token, cancelable = false)
        scope.launch {
            try {
                val outcome = handle.await()
                val result = outcome.toOperationResult(op.failureCause)
                val message = result.toMessage()
                onIntent(UiIntent.OperationUpdated(result.toProgress(
                    token = token, title = opTitle,
                    cancelable = false, resultMessage = op.result,
                )))
                if (state.operation?.token == token && result.state == OperationState.Completed) {
                    onIntent(UiIntent.LoadAutounattend(xmlName))
                } else if (state.operation?.token == token && message != null) {
                    onIntent(UiIntent.Status(UiMessage.Raw(message)))
                }
            } finally { activeHandles.remove(handle) }
        }
    }

    private fun generateAutounattend(effect: UiEffect.GenerateAutounattend) {
        val xmlName = effect.xmlName
        val renameFromXmlName = effect.renameFromXmlName
        val params = effect.autounattendParams
        val imagePaths = effect.imagePaths
        val overwriteXml = effect.overwriteXml
        val expected = attachment.snapshot()
        val expectedAttach = expected.generation
        val expectedKey = deviceKey(expected.device)
        val expectedIdentity = state.device?.identity
        val expectedPart1 = state.partitions.firstOrNull { it.id == "1" }
        val expectedPart1Start = expectedPart1?.startLba
        val expectedPart1Count = expectedPart1?.sectorCount
        val opTitle = OperationTitle.GenerateUnattendXml
        val label = opTitle.logLabel
        val op = object : DiskOperation(name = label) {
            @Volatile var result: String? = null
            @Volatile var generatedXmlPath: String? = null

            override suspend fun run() {
                val raw = openRawDisk { live ->
                    require(live.generation == expectedAttach) { "USB attach generation changed" }
                    require(deviceKey(live.device) == expectedKey) { "USB device changed" }
                    live.device ?: throw DiskException.Disconnected()
                } ?: throw AttachmentChangedException()
                val disk = raw.disk
                withCloseSuppressing(close = { disk.close() }) {
                    // Probe under the same claim: physical part-1 geometry must match the
                    // pre-op snapshot before allocation or any write. Null pre-op means
                    // unprovable — refuse rather than writing to an unknown layout.
                    val writeProbe = usb.ventoy.VentoyLayout.probe(disk)
                        ?: throw usb.ventoy.IncompatibleVentoyException(
                            "No Ventoy data partition on this disk",
                        )
                    expectedPart1Start?.let { expected ->
                        require(writeProbe.part1StartLba == expected) {
                            "Ventoy data partition start changed since the write was confirmed"
                        }
                    } ?: throw AttachmentChangedException()
                    expectedPart1Count?.let { expected ->
                        require(writeProbe.part1SectorCount == expected) {
                            "Ventoy data partition size changed since the write was confirmed"
                        }
                    } ?: throw AttachmentChangedException()
                    // Never invent a plan hash when the effect carries null.
                    val confirmedPlan = effect.expectedPlanSha256
                    if (confirmedPlan != null) {
                        val proposed =
                            usb.ventoy.autounattendPlanSha256(xmlName, params, imagePaths)
                        if (confirmedPlan != proposed) {
                            throw usb.ventoy.VentoySetup.PlanChangedException(
                                "The generation plan changed; confirm it again",
                            )
                        }
                    }
                    val writeName: String =
                        if (!overwriteXml) {
                            xmlName
                        } else {
                            xmlName
                        }
                    // Resolve once; GenerateResult keeps basename only.
                    val resolvedWrite = usb.ventoy.VentoySetup.xmlPath(writeName)
                    // Pass confirmed plan through. create-new may change the path component;
                    // generateAutounattend still receives the confirmed hash (or null) and
                    // must not treat a resealed path as a new confirmation.
                    // When create-new allocates a different name, reseal only after the
                    // original confirmation checked above; null stays null.
                    val writePlan =
                        if (!overwriteXml && confirmedPlan != null) {
                            usb.ventoy.autounattendPlanSha256(resolvedWrite, params, imagePaths)
                        } else {
                            confirmedPlan
                        }
                    usb.ventoy.VentoySetup.generateAutounattend(
                        disk = disk,
                        xmlName = resolvedWrite,
                        params = params,
                        imagePaths = imagePaths,
                        overwriteXml = overwriteXml,
                        allowDestructiveTemplate = effect.allowDestructiveTemplate,
                        expectedTemplateSha256 = effect.expectedTemplateSha256,
                        renameFromXmlName = renameFromXmlName,
                        expectedPlanSha256 = writePlan,
                        // Preserve imported layouts without editor-only capacity metadata; validate size only on explicit layout Set.
                        requireDeclaredDiskSize = params.intents.diskLayout == usb.ventoy.XmlFieldIntent.Set,
                        onMutation = { mutationAttempted = true },
                    )
                    if (mutationAttempted) commitReached = true
                    generatedXmlPath = resolvedWrite
                    result = "Wrote $resolvedWrite"
                }
            }
        }
        val token = nextOperationToken()
        val handle = disk.submit(op, token)
        activeHandles.add(handle)
        onIntent(
            UiIntent.OperationBegan(
                OperationProgress(
                    state = OperationState.Queued,
                    title = opTitle,
                    token = token,
                    cancelable = false,
                ),
            ),
        )
        publishOperationStarted(handle, opTitle, token, cancelable = false)
        scope.launch {
            try {
                val outcome = handle.await()
                val result = outcome.toOperationResult(op.failureCause)
                val message = result.toMessage()
                onIntent(
                    UiIntent.OperationUpdated(
                        result.toProgress(
                            token = token,
                            title = opTitle,
                            cancelable = false,
                            resultMessage = op.result,
                        ),
                    ),
                )
                if (state.operation?.token == token && result.state == OperationState.Completed) {
                    val live = state.partitions.firstOrNull { it.id == "1" }
                    val start = expectedPart1Start
                    val count = expectedPart1Count
                    val identity = expectedIdentity
                    val generatedStale =
                        attachGeneration != expectedAttach ||
                            identity == null ||
                            state.device?.identity != identity ||
                            start == null ||
                            count == null ||
                            live == null ||
                            live.startLba != start ||
                            live.sectorCount != count
                    op.generatedXmlPath?.let { path ->
                        if (!generatedStale && identity != null && start != null && count != null) {
                            onIntent(
                                UiIntent.WindowsTemplateImported(
                                    path = path,
                                    identity = identity,
                                    attachGeneration = expectedAttach,
                                    partitionStartLba = start,
                                    partitionSectorCount = count,
                                ),
                            )
                        } else {
                            onIntent(
                                UiIntent.Status(
                                    UiMessage.Key(UiMessageKey.AttachmentChangedReselectTemplate),
                                ),
                            )
                        }
                    }
                    onIntent(UiIntent.LoadWindowsImageLinks)
                } else if (state.operation?.token == token && message != null) {
                    onIntent(UiIntent.Status(UiMessage.Raw(message)))
                }
            } finally {
                activeHandles.remove(handle)
            }
        }
    }


    private fun checkVentoyUpstream(requestToken: Long, force: Boolean = false) {
        // One successful server answer is reused for a day; a manual refresh (force)
        // always asks the network so a new upstream release is detectable.
        if (!force) ventoyUpstreamCache.readRelease()?.let { cached ->
            onIntent(
                UiIntent.SetVentoyUpstreamRelease(
                    requestToken = requestToken,
                    tag = cached,
                    pinned = VentoyDownloader.pinnedSourceOrNull(cached) != null,
                ),
            )
            return
        }
        scope.launch {
            val outcome = runCatching {
                withContext(Dispatchers.IO) {
                    upstreamReleaseChecker()
                        ?: throw IllegalStateException("upstream latest release unavailable")
                }
            }
            outcome.fold(
                onSuccess = { tag ->
                    ventoyUpstreamCache.saveRelease(tag)
                    onIntent(
                        UiIntent.SetVentoyUpstreamRelease(
                            requestToken = requestToken,
                            tag = tag,
                            pinned = VentoyDownloader.pinnedSourceOrNull(tag) != null,
                        ),
                    )
                },
                onFailure = { failure ->
                    onIntent(
                        UiIntent.SetVentoyUpstreamRelease(
                            requestToken = requestToken,
                            tag = null,
                            error = failure.message ?: failure.javaClass.simpleName,
                        ),
                    )
                },
            )
        }
    }

    /**
     * Manual Plugson control-key catalog refresh. Runs on Dispatchers.IO and never opens
     * or claims the USB device. Failure posts an error without clearing a previous catalog;
     * success never writes ventoy.json — the user still stages and taps Write.
     */
    private fun fetchVentoyControlKeyCatalog(requestToken: Long, release: String) {
        scope.launch {
            val outcome = runCatching {
                withContext(Dispatchers.IO) {
                    usb.ventoy.VentoyControlKeyCatalogClient.fetch(release = release)
                }
            }
            outcome.fold(
                onSuccess = { result ->
                    when (result) {
                        is usb.ventoy.VentoyControlKeyCatalogResult.Ok ->
                            onIntent(
                                UiIntent.SetVentoyControlKeyCatalog(
                                    requestToken = requestToken,
                                    catalog = result.catalog,
                                ),
                            )
                        is usb.ventoy.VentoyControlKeyCatalogResult.Failed ->
                            onIntent(
                                UiIntent.SetVentoyControlKeyCatalog(
                                    requestToken = requestToken,
                                    error = result.message,
                                ),
                            )
                    }
                },
                onFailure = { failure ->
                    onIntent(
                        UiIntent.SetVentoyControlKeyCatalog(
                            requestToken = requestToken,
                            error = failure.message ?: failure.javaClass.simpleName,
                        ),
                    )
                },
            )
        }
    }

    /**
     * Starts the up-to-512 MiB archive download in the shared operation slot. The
     * foreground service still owns the bytes, but the title, progress flow, and cancel
     * action now come from the normal operation pipeline.
     */
    private fun downloadVentoyRelease(upstreamVersion: String?) {
        val token = nextOperationToken()
        ventoyDownloadMeter = DiskOperation(name = "Ventoy download")
        ventoyDownloadBytesDone = 0L
        ventoyDownloadBytesTotal = 0L
        onIntent(
            UiIntent.OperationBegan(
                OperationProgress(
                    state = OperationState.Queued,
                    title = OperationTitle.DownloadVentoyRelease(upstreamVersion),
                    token = token,
                    cancelable = true,
                ),
            ),
        )
        VentoyDownloadService.start(getApplication(), token.value, upstreamVersion)
    }

    private fun onVentoyDownloadEvent(
        event: VentoyDownloadService.VentoyDownloadEvent,
    ) {
        val app = getApplication<Application>()
        val token = OperationToken(event.requestToken)
        val operation = state.operation
        if (operation?.token != token ||
            operation.title !is OperationTitle.DownloadVentoyRelease
        ) {
            return
        }
        val terminal = operation.state == OperationState.Completed ||
            operation.state == OperationState.Cancelled ||
            operation.state == OperationState.Partial ||
            operation.state == OperationState.Failed
        fun progress(
            state: OperationState,
            bytesPerSecond: Long = 0L,
            resultMessage: String? = null,
        ) = OperationProgress(
            state = state,
            title = operation.title,
            token = token,
            bytesDone = ventoyDownloadBytesDone,
            bytesTotal = ventoyDownloadBytesTotal,
            bytesPerSecond = bytesPerSecond,
            resultMessage = resultMessage,
            cancelable = true,
        )
        when (event) {
            is VentoyDownloadService.VentoyDownloadEvent.Progress -> {
                if (terminal) return
                ventoyDownloadBytesDone = event.bytes.coerceAtLeast(0L)
                ventoyDownloadBytesTotal = event.total.coerceAtLeast(0L)
                val meter = ventoyDownloadMeter
                meter?.report(event.bytes)
                val sample =
                    progress(
                        state = OperationState.Running,
                        bytesPerSecond = meter?.currentBytesPerSecond() ?: 0L,
                    )
                if (operation.state == OperationState.Queued) {
                    // The first Running sample is lifecycle-coarse state; later bytes go
                    // straight to the progress flow so the shell is not rebuilt per tick.
                    onIntent(UiIntent.OperationUpdated(sample))
                } else {
                    publishLiveProgress(sample)
                }
            }
            is VentoyDownloadService.VentoyDownloadEvent.Completed -> {
                onIntent(UiIntent.VentoyReleaseDownloaded(token, event.provenance))
                if (!terminal) {
                    onIntent(
                        UiIntent.OperationUpdated(progress(OperationState.Completed)),
                    )
                    // The download was started only to install it: continue into the
                    // normal destructive confirmation, never a silent write. A stale
                    // terminal (duplicate event) skips this, and the token fence makes
                    // it one-shot.
                    continueVentoyUpdateAfterDownload(token, event.provenance.release)
                }
            }
            is VentoyDownloadService.VentoyDownloadEvent.StoreChanged -> {
                val message =
                    when (event.kind) {
                        VentoyDownloadService.VentoyStoreChange.PromotionUnconfirmed ->
                            app.getString(
                                R.string.ventoy_promotion_unconfirmed,
                                event.requestedRelease,
                                event.provenance.release,
                            )
                        VentoyDownloadService.VentoyStoreChange.PublishedUnconfirmed ->
                            app.getString(
                                R.string.ventoy_download_unconfirmed,
                                event.provenance.release,
                            )
                        VentoyDownloadService.VentoyStoreChange.Recovered ->
                            app.getString(
                                R.string.ventoy_download_recovered,
                                event.requestedRelease,
                                event.provenance.release,
                            )
                    }
                onIntent(
                    UiIntent.VentoyReleaseStoreChanged(token, event.provenance, message),
                )
                if (!terminal) {
                    onIntent(
                        UiIntent.OperationUpdated(
                            progress(OperationState.Completed, resultMessage = message),
                        ),
                    )
                }
            }
            is VentoyDownloadService.VentoyDownloadEvent.StoreUnknown -> {
                val message =
                    app.getString(
                        R.string.ventoy_download_unknown,
                        event.requestedRelease,
                    )
                onIntent(UiIntent.VentoyReleaseStoreUnknown(token, message))
                if (!terminal) {
                    onIntent(
                        UiIntent.OperationUpdated(
                            progress(OperationState.Failed, resultMessage = message),
                        ),
                    )
                }
            }
            is VentoyDownloadService.VentoyDownloadEvent.Cancelled -> {
                if (!terminal) {
                    onIntent(
                        UiIntent.OperationUpdated(progress(OperationState.Cancelled)),
                    )
                }
            }
            is VentoyDownloadService.VentoyDownloadEvent.Failed -> {
                if (!terminal) {
                    val message =
                        app.getString(R.string.ventoy_download_failed) +
                            "\n" + event.message
                    onIntent(
                        UiIntent.OperationUpdated(
                            progress(OperationState.Failed, resultMessage = message),
                        ),
                    )
                }
            }
        }
    }

    /**
     * Opens the single Update confirmation a verified newer download implies. Skipped
     * for first installs, equal/older or non-numeric releases, 4Kn media, a detached
     * stick, an open decision, and any duplicate/replayed completion for the same token.
     * The action is still confirmed by the user — nothing is written here.
     */
    private fun continueVentoyUpdateAfterDownload(token: OperationToken, release: String) {
        if (ventoyUpdateAfterDownloadToken == token) return
        val current = state
        // A rejected stale token leaves the previous store; never continue from it.
        if (current.downloadedVentoyRelease?.release != release) return
        ventoyUpdateAfterDownloadToken = token
        if (!ventoyUpdateAfterDownloadAllowed(current)) return
        onIntent(UiIntent.RequestDestructive(DestructiveAction.VENTOY_UPDATE))
    }

    /**
     * Resolves exactly the release named in the confirmation. No external-storage or
     * bundled fallback is allowed: a missing/changed store aborts before any write.
     */
    private fun ventoyAssetsForInstall(source: usb.ventoy.VentoyReleaseSource?): VentoyAssets {
        val app = getApplication<Application>()
        return usb.ventoy.VentoyInstallAssets.resolve(
            source = source,
            loadBundled = { VentoyAssets.loadFromAssets(app.assets, strict = true) },
            loadStored = { usb.ventoy.VentoyReleaseStore.load(app.filesDir) },
        )
    }

    private fun loadVentoyGlobalSettings(
        requestToken: Long,
        source: VentoySettingsSource,
    ) {
        if (source is VentoySettingsSource.Document) {
            loadVentoySettingsDocument(requestToken, source)
            return
        }
        val expected = attachment.snapshot()
        val expectedAttach = expected.generation
        val expectedKey = deviceKey(expected.device)
        val expectedEpoch = state.ventoyCacheEpoch
        val op = object : DiskOperation(OperationTitle.ReadVentoyGlobalSettings.logLabel) {
            override val foregroundService: Boolean = false

            override suspend fun run() {
                val raw = openRawDisk { live ->
                    require(live.generation == expectedAttach) { "USB attach generation changed" }
                    require(deviceKey(live.device) == expectedKey) { "USB device changed" }
                    live.device ?: throw DiskException.Disconnected()
                } ?: throw AttachmentChangedException()
                val disk = raw.disk
                withCloseSuppressing(close = { disk.close() }) {
                    val probe = VentoyLayout.probe(disk)
                    val snapshot =
                        if (source is VentoySettingsSource.UsbFile) {
                            VentoySetup.readGlobalSettingsSnapshotAt(disk, source.path)
                        } else null
                    val settings = snapshot?.settings ?: VentoySetup.readGlobalSettings(disk)
                    val pinnedSource =
                        if (source is VentoySettingsSource.UsbFile) source.copy(snapshotSha256 = snapshot!!.sha256)
                        else source
                    if (attachmentMatches(expectedAttach, expectedKey) &&
                        this@MainViewModel.state.ventoySettingsSource.sameTarget(source) &&
                        isActive()
                    ) {
                        post(
                            UiIntent.VentoyGlobalSettingsLoaded(
                                settings,
                                epoch = expectedEpoch,
                                requestToken = requestToken,
                                source = pinnedSource,
                                partitionId = if (probe != null) "1" else null,
                                partitionStartLba = probe?.part1StartLba,
                                partitionSectorCount = probe?.part1SectorCount,
                            ),
                        )
                    }
                }
            }
        }
        val token = nextOperationToken()
        val handle = disk.submit(op, token)
        activeHandles.add(handle)
        scope.launch {
            try {
                val outcome = handle.await()
                if (outcome is usb.operation.OperationState.Failed &&
                    attachmentMatches(expectedAttach, expectedKey) &&
                    this@MainViewModel.state.ventoySettingsSource.sameTarget(source) &&
                    outcome.cause !is kotlinx.coroutines.CancellationException
                ) {
                    val message = outcome.cause.message ?: outcome.cause.javaClass.simpleName
                    post(
                        UiIntent.VentoyGlobalSettingsLoaded(
                            if (outcome.cause is usb.ventoy.IncompatibleVentoyException &&
                                source is VentoySettingsSource.Default
                            ) {
                                // No Ventoy layout is the honest "no ventoy.json yet" state,
                                // not a read failure. A chosen file never becomes Missing just
                                // because the data partition vanished.
                                VentoyGlobalSettings.Missing
                            } else {
                                VentoyGlobalSettings.ReadError(message)
                            },
                            epoch = expectedEpoch,
                            requestToken = requestToken,
                            source = source,
                        ),
                    )
                }
            } finally {
                activeHandles.remove(handle)
            }
        }
    }

    /**
     * Read-only mirror of the default ventoy.json plugin sections. Runs without a foreground
     * service and without creating the file; a real read failure clears the snapshot so the
     * editor cannot merge against a file it never saw.
     */
    private fun readVentoyPluginSections(effect: UiEffect.ReadVentoyPluginSections) {
        val expected = attachment.snapshot()
        val expectedAttach = expected.generation
        val expectedKey = deviceKey(expected.device)
        val expectedEpoch = effect.epoch
        val op = object : DiskOperation(OperationTitle.ReadVentoyGlobalSettings.logLabel) {
            override val foregroundService: Boolean = false

            override suspend fun run() {
                val raw = openRawDisk { live ->
                    require(live.generation == expectedAttach) { "USB attach generation changed" }
                    require(deviceKey(live.device) == expectedKey) { "USB device changed" }
                    live.device ?: throw DiskException.Disconnected()
                } ?: throw AttachmentChangedException()
                withCloseSuppressing(close = { raw.disk.close() }) {
                    val document = usb.ventoy.VentoySetup.readPlugins(raw.disk)
                    if (attachmentMatches(expectedAttach, expectedKey) && isActive()) {
                        post(
                            UiIntent.SetVentoyPluginSections(
                                requestToken = effect.requestToken,
                                epoch = expectedEpoch,
                                sections = VentoyPluginSectionsUi(
                                    hasTheme = document.theme != null,
                                    themeFile = document.theme?.file,
                                    menuAlias = document.menuAlias.map {
                                        VentoyPluginAliasUi(it.imagePath, it.alias)
                                    },
                                    autoMemdisk = document.autoMemdisk,
                                    injection = document.injection.map {
                                        VentoyPluginInjectionUi(it.imagePath, it.archivePath)
                                    },
                                ),
                            ),
                        )
                    }
                }
            }
        }
        val token = nextOperationToken()
        val handle = disk.submit(op, token)
        activeHandles.add(handle)
        scope.launch {
            try {
                val outcome = handle.await()
                if (outcome is usb.operation.OperationState.Failed &&
                    attachmentMatches(expectedAttach, expectedKey) &&
                    outcome.cause !is kotlinx.coroutines.CancellationException
                ) {
                    val message = outcome.cause.message ?: outcome.cause.javaClass.simpleName
                    post(
                        UiIntent.SetVentoyPluginSections(
                            requestToken = effect.requestToken,
                            epoch = expectedEpoch,
                            error = message,
                        ),
                    )
                }
            } finally {
                activeHandles.remove(handle)
            }
        }
    }

    /** Phone document is read-only import source; validated bytes are pinned by hash. */
    private fun loadVentoySettingsDocument(
        requestToken: Long,
        source: VentoySettingsSource.Document,
    ) {
        val expectedAttach = attachGeneration
        val expectedKey = deviceKey(attachedDevice)
        val expectedEpoch = state.ventoyCacheEpoch
        val op = object : DiskOperation(OperationTitle.ReadVentoyGlobalSettings.logLabel) {
            override val foregroundService: Boolean = false

            override suspend fun run() {
                val bytes = readSettingsDocumentBytes(source)
                val text = strictUtf8(bytes)
                val settings =
                    try {
                        VentoySetup.parseGlobalSettings(text)
                    } catch (failure: Exception) {
                        VentoyGlobalSettings.ReadError(
                            failure.message ?: failure.javaClass.simpleName,
                        )
                    }
                val pinned = source.copy(snapshotSha256 = sha256(bytes))
                if (attachGeneration == expectedAttach &&
                    deviceKey(attachedDevice) == expectedKey &&
                    this@MainViewModel.state.ventoySettingsSource.sameTarget(source) &&
                    isActive()
                ) {
                    post(
                        UiIntent.VentoyGlobalSettingsLoaded(
                            settings,
                            epoch = expectedEpoch,
                            requestToken = requestToken,
                            source = pinned,
                        ),
                    )
                }
            }
        }
        val token = nextOperationToken()
        val handle = disk.submit(op, token)
        activeHandles.add(handle)
        scope.launch {
            try {
                val outcome = handle.await()
                if (outcome is usb.operation.OperationState.Failed &&
                    attachGeneration == expectedAttach &&
                    deviceKey(attachedDevice) == expectedKey &&
                    this@MainViewModel.state.ventoySettingsSource.sameTarget(source) &&
                    outcome.cause !is kotlinx.coroutines.CancellationException
                ) {
                    post(
                        UiIntent.VentoyGlobalSettingsLoaded(
                            VentoyGlobalSettings.ReadError(
                                outcome.cause.message ?: outcome.cause.javaClass.simpleName,
                            ),
                            epoch = expectedEpoch,
                            requestToken = requestToken,
                            source = source,
                        ),
                    )
                }
            } finally {
                activeHandles.remove(handle)
            }
        }
    }

    /** Read/validate one SAF document; every failure is a distinct ReadError, never Empty. */
    private fun readSettingsDocument(
        source: VentoySettingsSource.Document,
    ): VentoyGlobalSettings =
        try {
            usb.ventoy.VentoySetup.parseGlobalSettings(readSettingsDocumentText(source))
        } catch (failure: Exception) {
            VentoyGlobalSettings.ReadError(
                failure.message ?: failure.javaClass.simpleName,
            )
        }

    /**
     * Read the exact document bytes without parsing. Used by both the validation read and the
     * in-place merge, so the write path re-reads immediately before it opens the output stream.
     */
    private fun readSettingsDocumentText(
        source: VentoySettingsSource.Document,
    ): String {
        val resolver = getApplication<Application>().contentResolver
        val uri =
            try {
                Uri.parse(source.uri)
            } catch (failure: Exception) {
                throw usb.ventoy.VentoySettingsDocumentException(
                    "selected settings document URI is invalid: " +
                        (failure.message ?: "parse failed"),
                    failure,
                )
            }
        val type =
            try {
                resolver.getType(uri)
            } catch (failure: Exception) {
                throw usb.ventoy.VentoySettingsDocumentException(
                    "selected settings document type could not be read: " +
                        (failure.message ?: failure.javaClass.simpleName),
                    failure,
                )
            }
        if (type == DocumentsContract.Document.MIME_TYPE_DIR) {
            throw usb.ventoy.VentoySettingsDocumentException(
                "selected settings document is a directory, not a file",
            )
        }
        var displayName: String? = null
        var expectedBytes: Long? = null
        try {
            resolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                null,
                null,
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (nameIndex >= 0 && !cursor.isNull(nameIndex)) {
                        displayName = cursor.getString(nameIndex)
                    }
                    val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) {
                        expectedBytes = cursor.getLong(sizeIndex)
                    }
                }
            }
        } catch (failure: Exception) {
            // Metadata is advisory; reading the stream still decides. Do not fake a size.
        }
        if (expectedBytes != null && expectedBytes!! > VentoySettingsDocument.MAX_BYTES) {
            throw usb.ventoy.VentoySettingsDocumentException(
                "selected settings document is $expectedBytes bytes; " +
                    "limit is ${VentoySettingsDocument.MAX_BYTES}",
            )
        }
        return try {
            val input =
                resolver.openInputStream(uri)
                    ?: throw usb.ventoy.VentoySettingsDocumentException(
                        "selected settings document could not be opened",
                    )
            input.use { VentoySettingsDocument.read(it, expectedBytes) }
        } catch (failure: java.io.FileNotFoundException) {
            throw usb.ventoy.VentoySettingsDocumentException(
                "selected settings document is no longer available: " +
                    (failure.message ?: displayName ?: source.uri),
                failure,
            )
        } catch (failure: SecurityException) {
            throw usb.ventoy.VentoySettingsDocumentException(
                "no permission to read the selected settings document; choose it again",
                failure,
            )
        } catch (failure: usb.ventoy.VentoySettingsDocumentException) {
            throw failure
        } catch (failure: Exception) {
            throw usb.ventoy.VentoySettingsDocumentException(
                "selected settings document could not be read: " +
                    (failure.message ?: failure.javaClass.simpleName),
                failure,
            )
        }
    }
    private fun readSettingsDocumentBytes(source: VentoySettingsSource.Document): ByteArray {
        val resolver = getApplication<Application>().contentResolver
        val uri = Uri.parse(source.uri)
        val expectedBytes = resolver.query(
            uri,
            arrayOf(OpenableColumns.SIZE),
            null,
            null,
            null,
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                val index = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (index >= 0 && !cursor.isNull(index)) cursor.getLong(index) else null
            } else null
        }
        if (expectedBytes != null && expectedBytes > VentoySettingsDocument.MAX_BYTES) {
            throw VentoySettingsDocumentException("selected settings document exceeds ${VentoySettingsDocument.MAX_BYTES} bytes")
        }
        return resolver.openInputStream(uri)?.use {
            VentoySettingsDocument.readBytes(it, expectedBytes)
        } ?: throw VentoySettingsDocumentException("selected settings document could not be opened")
    }

    private fun loadVentoyFolders(requestToken: Long, path: String) {
        val expected = attachment.snapshot()
        val expectedAttach = expected.generation
        val expectedKey = deviceKey(expected.device)
        val expectedEpoch = state.ventoyCacheEpoch
        val op = object : DiskOperation(OperationTitle.ListVentoyFolders.logLabel) {
            override val foregroundService: Boolean = false

            override suspend fun run() {
                val raw = openRawDisk { live ->
                    require(live.generation == expectedAttach) { "USB attach generation changed" }
                    require(deviceKey(live.device) == expectedKey) { "USB device changed" }
                    live.device ?: throw DiskException.Disconnected()
                } ?: throw AttachmentChangedException()
                val disk = raw.disk
                withCloseSuppressing(close = { disk.close() }) {
                    val folders = usb.ventoy.VentoySetup.listSubdirectories(disk, path)
                    if (attachmentMatches(expectedAttach, expectedKey)) {
                        post(
                            UiIntent.VentoyFoldersLoaded(
                                folders,
                                epoch = expectedEpoch,
                                requestToken = requestToken,
                                path = path,
                            ),
                        )
                    }
                }
            }
        }
        val token = nextOperationToken()
        val handle = disk.submit(op, token)
        activeHandles.add(handle)
        scope.launch {
            try {
                val outcome = handle.await()
                if (outcome is usb.operation.OperationState.Failed &&
                    attachmentMatches(expectedAttach, expectedKey)
                ) {
                    val problem =
                        (outcome.cause as? usb.ventoy.VentoySetup.FolderUnavailableException)
                            ?.problem
                            ?: usb.ventoy.FolderReadProblem.Unreadable
                    post(
                        UiIntent.VentoyFoldersLoaded(
                            emptyList(),
                            problem,
                            epoch = expectedEpoch,
                            requestToken = requestToken,
                            path = path,
                        ),
                    )
                }
            } finally {
                activeHandles.remove(handle)
            }
        }
    }

    private fun settingsSuffix(selected: Int, written: Boolean): String =
        when {
            selected == 0 -> "; no global settings chosen"
            !written -> "; selected global settings made no change"
            else -> "; $selected global setting" + (if (selected == 1) " saved" else "s saved")
        }

    private fun applyVentoyControls(effect: UiEffect.ApplyVentoyControls) {
        val source = effect.source
        if (source is VentoySettingsSource.Document) {
            applyVentoyControlsDocument(effect, source)
            return
        }
        val expected = attachment.snapshot()
        val expectedAttach = expected.generation
        val expectedKey = deviceKey(expected.device)
        val expectedIdentity = state.ventoySettingsSourceIdentity
        if (!state.ventoySettingsSource.sameTarget(source)) {
            onIntent(UiIntent.Status(UiMessage.Key(UiMessageKey.SettingsSourceStale)))
            return
        }
        val title = OperationTitle.SetVentoyGlobalSetting
        val op = object : DiskOperation(title.logLabel) {
            @Volatile var result: String? = null

            override suspend fun run() {
                require(effect.attachGeneration == null || effect.attachGeneration == expectedAttach) {
                    "USB attach generation changed"
                }
                require(effect.identity == null || expectedIdentity == effect.identity) {
                    "settings source belongs to another attachment"
                }
                require(effect.partitionId == null || effect.partitionId == "1") {
                    "Ventoy data partition changed"
                }
                require(this@MainViewModel.state.ventoySettingsSource.sameTarget(source)) {
                    "settings source changed"
                }
                val raw = openRawDisk { live ->
                    require(live.generation == expectedAttach) { "USB attach generation changed" }
                    require(deviceKey(live.device) == expectedKey) { "USB device changed" }
                    live.device ?: throw DiskException.Disconnected()
                } ?: throw AttachmentChangedException()
                val disk = raw.disk
                withCloseSuppressing(close = { disk.close() }) {
                    val probe = VentoyLayout.probe(disk)
                        ?: throw IllegalStateException("Ventoy data partition is unavailable")
                    require(effect.partitionStartLba == null || effect.partitionStartLba == probe.part1StartLba) {
                        "Ventoy data partition start changed"
                    }
                    require(effect.partitionSectorCount == null || effect.partitionSectorCount == probe.part1SectorCount) {
                        "Ventoy data partition size changed"
                    }
                    val changed =
                        when (source) {
                            VentoySettingsSource.Default ->
                                VentoySetup.applyGlobalControls(
                                    disk = disk,
                                    settings = effect.settings,
                                    onMutation = { mutationAttempted = true },
                                )
                            is VentoySettingsSource.UsbFile ->
                                VentoySetup.applyImportedFile(
                                    disk = disk,
                                    sourcePath = source.path,
                                    expectedSha256 = source.snapshotSha256,
                                    settings = effect.settings,
                                    onMutation = { mutationAttempted = true },
                                )
                            is VentoySettingsSource.Document -> error("handled by import path")
                        }
                    if (mutationAttempted) commitReached = true
                    result =
                        if (changed) {
                            "Applied ${effect.settings.size} Ventoy global setting" +
                                if (effect.settings.size == 1) "" else "s"
                        } else {
                            "No Ventoy setting changed"
                        }
                }
            }
        }
        val token = nextOperationToken()
        val handle = disk.submit(op, token)
        activeHandles.add(handle)
        onIntent(
            UiIntent.OperationBegan(
                OperationProgress(
                    state = OperationState.Queued,
                    title = title,
                    token = token,
                    cancelable = false,
                ),
            ),
        )
        publishOperationStarted(handle, title, token, cancelable = false)
        scope.launch {
            try {
                val outcome = handle.await()
                val result = outcome.toOperationResult(op.failureCause)
                val message = result.toMessage()
                onIntent(
                    UiIntent.OperationUpdated(
                        result.toProgress(
                            token = token,
                            title = title,
                            cancelable = false,
                            resultMessage = op.result,
                        ),
                    )
                )
                if (state.operation?.token == token && result.state != OperationState.Completed && message != null) {
                    onIntent(UiIntent.Status(UiMessage.Raw(message)))
                }
            } finally {
                activeHandles.remove(handle)
            }
        }
    }

    /** Import validated phone JSON into the stick default config; never writes phone URI. */
    private fun applyVentoyControlsDocument(
        effect: UiEffect.ApplyVentoyControls,
        source: VentoySettingsSource.Document,
    ) {
        val expected = attachment.snapshot()
        val expectedAttach = expected.generation
        val expectedKey = deviceKey(expected.device)
        val expectedIdentity = state.ventoySettingsSourceIdentity
        if (!state.ventoySettingsSource.sameTarget(source)) {
            onIntent(UiIntent.Status(UiMessage.Key(UiMessageKey.SettingsSourceStale)))
            return
        }
        val title = OperationTitle.SetVentoyGlobalSetting
        val op = object : DiskOperation(title.logLabel) {
            @Volatile var result: String? = null

            override suspend fun run() {
                require(effect.attachGeneration == null || effect.attachGeneration == expectedAttach) {
                    "USB attach generation changed"
                }
                require(effect.identity == null || expectedIdentity == effect.identity) {
                    "settings source belongs to another attachment"
                }
                require(effect.partitionId == null || effect.partitionId == "1") {
                    "Ventoy data partition changed"
                }
                val importedBytes = readSettingsDocumentBytes(source)
                val imported = strictUtf8(importedBytes)
                val actualHash = sha256(importedBytes)
                require(source.snapshotSha256 == null || source.snapshotSha256 == actualHash) {
                    "phone settings changed after validation; choose the file again"
                }
                require(attachmentMatches(expectedAttach, expectedKey)) {
                    "USB device changed"
                }
                val raw = openRawDisk { live ->
                    require(live.generation == expectedAttach) { "USB attach generation changed" }
                    require(deviceKey(live.device) == expectedKey) { "USB device changed" }
                    live.device ?: throw DiskException.Disconnected()
                } ?: throw AttachmentChangedException()
                val disk = raw.disk
                withCloseSuppressing(close = { disk.close() }) {
                    val probe = VentoyLayout.probe(disk)
                        ?: throw IllegalStateException("Ventoy data partition is unavailable")
                    require(effect.partitionStartLba == null || effect.partitionStartLba == probe.part1StartLba) {
                        "Ventoy data partition start changed"
                    }
                    require(effect.partitionSectorCount == null || effect.partitionSectorCount == probe.part1SectorCount) {
                        "Ventoy data partition size changed"
                    }
                    val changed = VentoySetup.applyImportedDocument(
                        disk = disk,
                        importedJson = imported,
                        settings = effect.settings,
                        onMutation = { mutationAttempted = true },
                    )
                    if (mutationAttempted) commitReached = true
                    result = if (changed) {
                        "Imported Ventoy global settings to ${VentoySetup.CONFIG_PATH}"
                    } else {
                        "No Ventoy setting changed"
                    }
                }
            }
        }
        val token = nextOperationToken()
        val handle = disk.submit(op, token)
        activeHandles.add(handle)
        onIntent(
            UiIntent.OperationBegan(
                OperationProgress(
                    state = OperationState.Queued,
                    title = title,
                    token = token,
                    cancelable = false,
                ),
            ),
        )
        publishOperationStarted(handle, title, token, cancelable = false)
        scope.launch {
            try {
                val outcome = handle.await()
                val result = outcome.toOperationResult(op.failureCause)
                val message = result.toMessage()
                onIntent(
                    UiIntent.OperationUpdated(
                        result.toProgress(
                            token = token,
                            title = title,
                            cancelable = false,
                            resultMessage = op.result,
                        ),
                    )
                )
                if (state.operation?.token == token && result.state != OperationState.Completed && message != null) {
                    onIntent(UiIntent.Status(UiMessage.Raw(message)))
                }
            } finally {
                activeHandles.remove(handle)
            }
        }
    }

    /**
     * Shared host runner for Ventoy volume effects: one raw claim, first Running through
     * the reducer, 120 ms samples on [progressFlow], and terminal handling in one place.
     */
    /**
     * Mount/use/close one Ventoy FAT volume under the higher-level close hold. Volume then
     * disk close in order; the first failure is primary and later ones suppressed. The
     * higher-level close is confirmed only when both closes succeeded; otherwise the
     * failure is latched in [unconfirmedVentoyClose] and never cleared automatically.
     */
    private fun <T> withVentoyVolume(
        disk: UsbDisk,
        mount: () -> FatVolume,
        block: (FatVolume) -> T,
    ): T {
        disk.beginHigherLevelClose()
        var volume: FatVolume? = null
        var failure: Throwable? = null
        var result: T? = null
        try {
            volume = mount()
            result = block(volume)
        } catch (t: Throwable) {
            failure = t
        }
        val mounted = volume
        var volumeClosed = mounted == null
        if (mounted != null) {
            try {
                mounted.close()
                volumeClosed = true
            } catch (t: Throwable) {
                if (failure == null) failure = t else if (failure !== t) failure.addSuppressed(t)
            }
        }
        var diskClosed = false
        try {
            disk.close()
            diskClosed = true
        } catch (t: Throwable) {
            if (failure == null) failure = t else if (failure !== t) failure.addSuppressed(t)
        }
        // Release the higher-level hold whenever both closes succeeded, even when the
        // operation body failed; otherwise the USB claim would leak forever.
        if (volumeClosed && diskClosed) disk.confirmHigherLevelClose()
        if (failure != null) {
            if (!volumeClosed || !diskClosed) {
                if (unconfirmedVentoyClose == null) unconfirmedVentoyClose = failure
            }
            throw failure
        }
        @Suppress("UNCHECKED_CAST")
        return result as T
    }

    private fun submitVentoyOperation(
        title: OperationTitle,
        cancelable: Boolean,
        isoShaPath: String? = null,
        onCompleted: (() -> Unit)? = null,
        body: (DiskOperation, UsbDisk, OperationToken) -> Pair<String, String?>,
    ) {
        val token = nextOperationToken()
        // Captured on the main thread immediately before submission; the worker reads the
        // values after DiskController publishes the submission.
        var pinGen = 0L
        var pinDevice: UsbDevice? = null
        val op = object : DiskOperation(title.logLabel) {
            @Volatile var result: String? = null
            @Volatile var resultSha: String? = null

            override suspend fun run() {
                unconfirmedVentoyClose?.let {
                    throw IllegalStateException(
                        "Ventoy volume close unconfirmed; reconnect before retrying",
                        it,
                    )
                }
                val raw = openRawDisk { live ->
                    if (live.generation == pinGen && live.device == pinDevice) {
                        live.device
                    } else {
                        null
                    }
                } ?: throw DiskException.Disconnected()
                val disk = raw.disk
                withCloseSuppressing(close = { disk.close() }) {
                    val (message, sha) = body(this, disk, token)
                    result = message
                    resultSha = sha
                }
            }
        }
        // Pin the attachment immediately before submission: a swapped stick must fail the
        // revalidation lambda, and late outcomes are fenced below.
        val pinSnapshot = attachment.snapshot()
        pinGen = pinSnapshot.generation
        pinDevice = pinSnapshot.device
        val handle = disk.submit(op, token)
        if (cancelable) activeHandle = handle
        activeHandles.add(handle)
        onIntent(
            UiIntent.OperationBegan(
                OperationProgress(
                    state = OperationState.Queued,
                    title = title,
                    token = token,
                    cancelable = cancelable,
                ),
            ),
        )
        publishOperationStarted(handle, title, token, cancelable)
        scope.launch {
            val ticker = launch {
                while (true) {
                    delay(PROGRESS_TICK_MS)
                    if (handle.state == usb.operation.OperationState.Running) {
                        publishLiveProgress(
                            OperationProgress(
                                state = OperationState.Running,
                                title = title,
                                token = token,
                                bytesDone = op.bytesDone,
                                bytesTotal = op.bytesTotal,
                                bytesPerSecond = op.currentBytesPerSecond(),
                                cancelable = cancelable,
                            ),
                        )
                    }
                }
            }
            try {
                val outcome = handle.await()
                ticker.cancel()
                val result = outcome.toOperationResult(op.failureCause)
                if (isoShaPath != null &&
                    state.operation?.token == token &&
                    attachmentIs(pinGen, pinDevice)
                ) {
                    // Clear the hashing spinner even on early open/probe/mount failures.
                    val sha =
                        op.resultSha.takeIf { result.state == OperationState.Completed }
                    onIntent(UiIntent.VentoyIsoSha256Resulted(isoShaPath, sha))
                }
                onIntent(
                    UiIntent.OperationUpdated(
                        result.toProgress(
                            token = token,
                            title = title,
                            bytesDone = op.bytesDone,
                            bytesTotal = op.bytesTotal,
                            cancelable = cancelable,
                            resultMessage = op.result,
                        ),
                    ),
                )
                if (state.operation?.token == token && result.state == OperationState.Completed) {
                    onCompleted?.invoke()
                }
            } finally {
                ticker.cancel()
                if (activeHandle === handle) activeHandle = null
                activeHandles.remove(handle)
            }
        }
    }

    /** Create one persistence `.dat` on the Ventoy data partition and bind it in JSON. */
    private fun createVentoyPersistence(effect: UiEffect.CreateVentoyPersistence) {
        val draft = effect.draft
        val preset =
            PersistencePreset.entries.firstOrNull { it.id == draft.preset.id }
                ?: PersistencePreset.CUSTOM
        val spec =
            VentoyPersistenceSpec(
                isoPath = draft.isoPath,
                datPath = draft.datPath,
                sizeMiB = draft.sizeMiB.toLong(),
                preset = preset,
                label = draft.label,
                createPersistenceConf = draft.createPersistenceConf,
                autosel = draft.autosel,
            )
        val title = OperationTitle.CreateVentoyPersistence(spec.datPath)
        submitVentoyOperation(
            title = title,
            cancelable = true,
            onCompleted = {
                onIntent(UiIntent.LoadVentoyGlobalSettings)
                onIntent(UiIntent.LoadVentoyFolders)
            },
        ) { op, disk, _ ->
            val probe =
                VentoyLayout.probe(disk)
                    ?: throw IllegalStateException("no Ventoy layout on this disk")
            val partition =
                VirtualPartition(
                    startLba = probe.part1StartLba,
                    sectorCount = probe.part1SectorCount,
                    disk = disk,
                )
            // Persistence creation writes the .dat and ventoy.json: track both.
            val traffic = partition.withWriteTracking { op.mutationAttempted = true }
            withVentoyVolume(
                disk = disk,
                mount = {
                    requireLinkedEngine("FatFs") {
                        FatFs.mount(
                            BlockDeviceFatCallback(traffic),
                            traffic.sectorSize,
                            traffic.sectorCount.toLong(),
                        )
                    }
                },
            ) { fat ->
                op.bytesTotal = spec.sizeMiB * 1024L * 1024L
                val json =
                    VentoyPersistence.createAndBind(
                        volume = fat,
                        spec = spec,
                        isCancelled = { !op.isActive() },
                        onProgress = { done, total ->
                            op.bytesTotal = total
                            op.report(done)
                        },
                    )
                fat.sync()
                op.commitReached = true
                ("Persistence ${spec.datPath} created and bound " +
                    "(ventoy.json ${json.length} chars)") to null
            }
        }
    }

    /** Read-only SHA-256 of one Ventoy image; the answer precedes the terminal update. */
    private fun computeVentoyIsoSha256(path: String) {
        val title = OperationTitle.ComputeIsoSha256(path)
        submitVentoyOperation(
            title = title,
            cancelable = true,
            isoShaPath = path,
        ) { op, disk, _ ->
            val probe =
                VentoyLayout.probe(disk)
                    ?: throw IllegalStateException("no Ventoy layout on this disk")
            val partition =
                VirtualPartition(
                    startLba = probe.part1StartLba,
                    sectorCount = probe.part1SectorCount,
                    disk = disk,
                )
            val sha =
                withVentoyVolume(
                    disk = disk,
                    mount = {
                        requireLinkedEngine("FatFs") {
                            FatFs.mount(
                                BlockDeviceFatCallback(partition),
                                partition.sectorSize,
                                partition.sectorCount.toLong(),
                            )
                        }
                    },
                ) { volume ->
                    VentoyIsoLibrary.computeSha256(
                        volume = volume,
                        path = path,
                        isCancelled = { !op.isActive() },
                        onProgress = { done, total ->
                            op.bytesTotal = total
                            op.report(done)
                        },
                    )
                }
            "SHA-256 $path: $sha" to sha
        }
    }

    private fun bindAutounattend(
        xmlName: String,
        imagePaths: List<String>,
        allowDestructiveTemplate: Boolean,
        expectedTemplateSha256: String?,
        overwrite: Boolean,
    ) {
        // Pinned like generate and raw write: a different stick between tap and run must fail,
        // not silently edit another disk that happens to hold the same path.
        val expected = attachment.snapshot()
        val expectedAttach = expected.generation
        val expectedKey = deviceKey(expected.device)
        val bindTitle = OperationTitle.BindImagesToUnattendXml
        val op = object : DiskOperation(bindTitle.logLabel) {
            override suspend fun run() {
                val raw = openRawDisk { live ->
                    require(live.generation == expectedAttach) { "USB attach generation changed" }
                    require(deviceKey(live.device) == expectedKey) { "USB device changed" }
                    live.device ?: throw DiskException.Disconnected()
                } ?: throw AttachmentChangedException()
                val disk = raw.disk
                withCloseSuppressing(close = { disk.close() }) {
                    usb.ventoy.VentoySetup.bindImages(
                        disk = disk,
                        xmlName = xmlName,
                        imagePaths = imagePaths,
                        allowDestructiveTemplate = allowDestructiveTemplate,
                        expectedTemplateSha256 = expectedTemplateSha256,
                        overwrite = overwrite,
                        onMutation = { mutationAttempted = true },
                    )
                    if (mutationAttempted) commitReached = true
                }
            }
        }
        submitBindingOperation(op, bindTitle, xmlName)
    }

    private fun unbindAutounattend(xmlName: String, imagePath: String) {
        val expected = attachment.snapshot()
        val expectedAttach = expected.generation
        val expectedKey = deviceKey(expected.device)
        val unbindTitle = OperationTitle.UnbindImageFromUnattendXml
        val op = object : DiskOperation(unbindTitle.logLabel) {
            override suspend fun run() {
                val raw = openRawDisk { live ->
                    require(live.generation == expectedAttach) { "USB attach generation changed" }
                    require(deviceKey(live.device) == expectedKey) { "USB device changed" }
                    live.device ?: throw DiskException.Disconnected()
                } ?: throw AttachmentChangedException()
                val disk = raw.disk
                withCloseSuppressing(close = { disk.close() }) {
                    // false means nothing was written: reporting "Completed" there would claim
                    // a change that never happened.
                    val removed = usb.ventoy.VentoySetup.unbindImage(
                        disk = disk,
                        xmlName = xmlName,
                        imagePath = imagePath,
                        onMutation = { mutationAttempted = true },
                    )
                    require(removed) {
                        "No binding for $imagePath in $xmlName; nothing was changed"
                    }
                    if (mutationAttempted) commitReached = true
                }
            }
        }
        submitBindingOperation(op, unbindTitle, xmlName)
    }

    private fun submitBindingOperation(op: DiskOperation, title: OperationTitle, xmlName: String) {
        val token = nextOperationToken()
        val handle = disk.submit(op, token)
        activeHandles.add(handle)
        onIntent(
            UiIntent.OperationBegan(
                OperationProgress(
                    state = OperationState.Queued,
                    title = title,
                    token = token,
                    cancelable = false,
                ),
            ),
        )
        publishOperationStarted(handle, title, token, cancelable = false)
        scope.launch {
            try {
                val outcome = handle.await()
                val result = outcome.toOperationResult(op.failureCause)
                val message = result.toMessage()
                onIntent(
                    UiIntent.OperationUpdated(
                        result.toProgress(
                            token = token,
                            title = title,
                            cancelable = false,
                        ),
                    ),
                )
                if (state.operation?.token == token && result.state == OperationState.Completed) {
                    onIntent(UiIntent.LoadWindowsImageLinks)
                    onIntent(UiIntent.ClearWindowsSelection)
                } else if (state.operation?.token == token && message != null) {
                    onIntent(UiIntent.Status(UiMessage.Raw(message)))
                }
            } finally {
                activeHandles.remove(handle)
            }
        }
    }
    internal fun stageDownloadForPicker(binding: FilesDownloadBinding) {
        safPicker.stageDownload(binding, state)
    }

    internal fun claimPickerLaunch(requestId: Long, binding: FilesDownloadBinding): Boolean =
        safPicker.claimLaunch(requestId, binding)

    internal fun pickerLaunchFailed(
        binding: FilesDownloadBinding,
        requestId: Long = pendingDownloadRequestId,
    ) {
        safPicker.launchFailed(binding, requestId)
    }

    internal fun submitDownloadResult(binding: FilesDownloadBinding, uri: Uri): Boolean =
        safPicker.submitResult(binding, uri, state)

    /** Process-death re-arm for the download slot; request id becomes 1. */
    internal fun restorePendingDownload(binding: FilesDownloadBinding): Boolean =
        safPicker.restorePending(binding)

    /** A CreateDocument result that will not be streamed must not leave an empty file. */
    internal fun discardPickedDownload(uri: Uri) {
        safPicker.discard(uri)
    }

    internal fun downloadFile(binding: FilesDownloadBinding, uri: String) {
        filesCoordinator.downloadFile(binding, uri)
    }

    private fun downloadBatch(selection: FilesBatchSelection, treeUri: String) {
        filesCoordinator.downloadBatch(selection, treeUri)
    }

    private fun uploadBatchDocs(effect: UiEffect.UploadBatchDocs) {
        filesCoordinator.uploadBatchDocs(effect)
    }

    private fun continueFilesBatch(decision: FilesConflictDecision) {
        filesCoordinator.continueBatch(decision)
    }
    private fun contentLastModified(resolver: ContentResolver, uri: Uri): Long? =
        safPickerHost.contentLastModified(resolver, uri)

    private fun contentInfo(resolver: ContentResolver, uri: Uri): Pair<String?, Long?> =
        safPickerHost.contentInfo(resolver, uri)

    /**
     * Enqueue one real FAT operation on the shared disk thread. The mounted volume and
     * the volume side of a mutation are serialized by the files session lock; [onSuccess] re-lists
     * the affected directory after a mutation so the UI never shows invented entries.
     *
     * O2: on body failure after a real [FilesVolumeSession.volumeForLocked] acquire, the mount
     * is closed under the same lock before unlock — never a deferred launch that could close B.
     * Fail-before-acquire leaves the RO cache of another op untouched. Success keeps RO cache.
     */
    private fun submitFilesOperation(
        title: OperationTitle,
        bytesTotal: Long = -1L,
        /**
         * Bound failure intent (FilesListFailed).
         * Quiet work must supply this so errors never land as free Status on op B.
         */
        listFailure: ((OperationFailure?, String?) -> UiIntent)? = null,
        onSuccess: (() -> Unit)? = null,
        onSuccessWithToken: ((OperationToken) -> Unit)? = null,
        onTerminal: ((usb.operation.OperationState, OperationToken) -> Unit)? = null,
        quiet: Boolean = listFailure != null,
        foregroundService: Boolean = true,
        body: (DiskOperation) -> Unit,
    ): OperationHandle {
        val label = title.logLabel
        val submission = filesOperationRunner.create(
            name = label,
            bytesTotal = bytesTotal,
            foregroundService = foregroundService,
            body = body,
        )
        val operation = submission.operation
        val token = nextOperationToken()
        val handle = disk.submit(operation, token)
        if (!quiet) activeHandle = handle
        activeHandles.add(handle)
        if (FilesOperationPolicy.publishOperationProgress(quiet)) {
            onIntent(
                UiIntent.OperationBegan(
                    OperationProgress(
                        state = OperationState.Queued,
                        title = title,
                        token = token,
                        bytesTotal = bytesTotal,
                    ),
                ),
            )
        }
        scope.launch {
            val ticker = launch {
                var lastLogAt = android.os.SystemClock.elapsedRealtime()
                var lastLogged = -1L
                // First Running sample updates the reducer; later samples stay on the flow.
                var runningPublished = false
                while (true) {
                    delay(PROGRESS_TICK_MS)
                    if (handle.state == usb.operation.OperationState.Running) {
                        if (FilesOperationPolicy.publishOperationProgress(quiet)) {
                            val progress = OperationProgress(
                                state = OperationState.Running,
                                title = title,
                                token = token,
                                bytesDone = operation.bytesDone,
                                bytesTotal = operation.bytesTotal,
                                bytesPerSecond = operation.currentBytesPerSecond(),
                            )
                            if (runningPublished) {
                                publishLiveProgress(progress)
                            } else {
                                runningPublished = true
                                onIntent(UiIntent.OperationUpdated(progress))
                            }
                        }
                        val now = android.os.SystemClock.elapsedRealtime()
                        if (now - lastLogAt >= LOG_TICK_MS && operation.bytesDone != lastLogged && state.operation?.token == token) {
                            lastLogAt = now
                            lastLogged = operation.bytesDone
                            val total = operation.bytesTotal
                            val detail = if (total > 0) " ${(lastLogged.toDouble() / total * 100).toInt().coerceIn(0, 100)}%" else " $lastLogged bytes"
                            val message = "$label$detail"
                            android.util.Log.i("UsbMultitool", message)
                            onIntent(UiIntent.AppendLog(logLine(message)))
                        }
                    }
                }
            }
            try {
                val outcome = handle.await()
                ticker.cancel()
                val plan =
                    FilesOperationPolicy.planTerminal(
                        quiet = quiet,
                        hasBoundFailure = listFailure != null,
                    )
                fun publishCloseDiagnostics(cause: Throwable?) {
                    val stillCurrent = activeHandle === handle || quiet
                    when (
                        val d =
                            FilesOperationPolicy.planCloseDiagnostic(
                                primary = cause,
                                quiet = quiet,
                                hasBoundFailure = listFailure != null,
                                opStillCurrent = stillCurrent || activeHandle === handle,
                                explicitClose = submission.closeFailure,
                            )
                    ) {
                        usb.files.CloseDiagnosticPublish.None -> Unit
                        is usb.files.CloseDiagnosticPublish.LogOnly ->
                            onIntent(UiIntent.AppendLog(logLine(d.message)))
                    }
                }
                when (outcome) {
                    is usb.operation.OperationState.Failed -> {
                        val cause = outcome.cause
                        val failure = cause.toOperationFailure()
                        val message = FilesOperationPolicy.technicalDetail(cause)
                        if (plan.postBoundFailure) {
                            onIntent(listFailure!!(failure, message))
                        } else if (state.operation?.token == token) {
                            if (plan.postStatus) {
                                onIntent(UiIntent.Status(UiMessage.Raw(message)))
                            } else {
                                onIntent(UiIntent.AppendLog(logLine("$label failed: $message")))
                            }
                        }
                        if (plan.postOperationProgress) {
                            onIntent(
                                UiIntent.OperationUpdated(
                                    OperationProgress(
                                        state = OperationState.Failed,
                                        title = title,
                                        token = token,
                                        failure = failure,
                                    ),
                                )
                            )
                        }
                        publishCloseDiagnostics(cause)
                        onTerminal?.invoke(outcome, token)
                    }
                    is usb.operation.OperationState.Cancelled -> {
                        if (plan.postBoundFailure) {
                            onIntent(listFailure!!(null, "Cancelled"))
                        }
                        if (plan.postOperationProgress) {
                            onIntent(
                                UiIntent.OperationUpdated(
                                    OperationProgress(
                                        state = OperationState.Cancelled,
                                        title = title,
                                        token = token,
                                    ),
                                ),
                            )
                        }
                        // RO cancel: executor drops failureCause; close still logged via closeDiagnostic.
                        // Terminal stays Cancelled — never promote to Failed for close-on-cancel.
                        publishCloseDiagnostics(operation.failureCause)
                        onTerminal?.invoke(outcome, token)
                    }
                    is usb.operation.OperationState.Partial -> {
                        // withWritableVolume already closed under lock; do not close again.
                        val cause = operation.failureCause
                        val failure = cause?.toOperationFailure()
                        val message =
                            FilesOperationPolicy.technicalDetail(
                                cause ?: Exception("Incomplete operation"),
                            )
                        if (plan.postBoundFailure) {
                            onIntent(listFailure!!(failure, message))
                        } else if (state.operation?.token == token && plan.postStatus) {
                            onIntent(UiIntent.Status(UiMessage.Raw(message)))
                        }
                        if (plan.postOperationProgress) {
                            onIntent(
                                UiIntent.OperationUpdated(
                                    OperationProgress(
                                        state = OperationState.Partial,
                                        title = title,
                                        token = token,
                                        bytesDone = operation.bytesDone,
                                        bytesTotal = operation.bytesTotal,
                                        failure = failure,
                                    ),
                                ),
                            )
                        }
                        publishCloseDiagnostics(cause)
                        onTerminal?.invoke(outcome, token)
                    }
                    else -> {
                        if (plan.postOperationProgress) {
                            onIntent(
                                UiIntent.OperationUpdated(
                                    OperationProgress(
                                        state = OperationState.Completed,
                                        title = title,
                                        token = token,
                                        bytesDone = operation.bytesDone,
                                        bytesTotal = operation.bytesTotal,
                                    ),
                                ),
                            )
                        }
                        if (state.operation?.token == token) onSuccess?.invoke()
                        onSuccessWithToken?.invoke(token)
                        onTerminal?.invoke(outcome, token)
                    }
                }
            } finally {
                ticker.cancel()
                if (activeHandle === handle) activeHandle = null
                activeHandles.remove(handle)
            }
        }
        return handle
    }

    /**
     * Read-only disk work. The mounted FAT volume is closed first because it holds the
     * USB claim; [body] then runs on the shared disk thread and returns the summary shown
     * to the user. Structured extras (e.g. read-scan numbers) go on [ReadOnlySink].
     * Nothing here writes to the stick.
     */
    internal class ReadOnlySink {
        @Volatile var readScanResult: ReadScanOutcome? = null
        @Volatile var smartResult: SmartOutcome? = null
    }


    internal fun submitReadOnlyDiskOperation(
        title: OperationTitle,
        cancelable: Boolean = true,
        /**
         * Runs on the disk thread before any USB claim is taken (SAF create/probe and slow
         * provider I/O must not hold the claim). Throw to abort; [onOpenFailure] cleans up.
         */
        beforeClaim: (() -> Unit)? = null,
        /**
         * Runs after the files mount is closed and before the raw USB open with the **same**
         * attachment snapshot the open is pinned to: revalidate against this value only, so
         * the check and the open cannot observe two different publishes. Throw to abort; the
         * USB claim is released and nothing is opened.
         */
        beforeOpen: ((AttachmentState.Snapshot<UsbDevice>) -> Unit)? = null,
        onOpenFailure: (() -> Unit)? = null,
        /** Receives the operation token before submission; result intents fence on it. */
        onToken: ((OperationToken) -> Unit)? = null,
        body: (UsbDisk, DiskOperation, ReadOnlySink) -> String,
    ) {
        val sink = ReadOnlySink()
        val label = title.logLabel
        val operation = object : DiskOperation(name = label) {
            @Volatile var result: String? = null

            override suspend fun run() {
                var cleanupAttempted = false
                var beforeOpenSucceeded = false
                val raw = try {
                    beforeClaim?.let {
                        cleanupAttempted = true
                        it()
                    }
                    openRawDisk { live ->
                        beforeOpen?.invoke(live)
                        beforeOpenSucceeded = true
                        live.device ?: throw DiskException.Disconnected()
                    } ?: throw DiskException.Disconnected()
                } catch (failure: Throwable) {
                    if (cleanupAttempted || beforeOpenSucceeded) {
                        runCatching { onOpenFailure?.invoke() }.onFailure(failure::addSuppressed)
                    }
                    throw failure
                }
                val disk = raw.disk
                withCloseSuppressing(close = { disk.close() }) {
                    result = body(disk, this, sink)
                }
            }
        }
        val token = nextOperationToken()
        onToken?.invoke(token)
        val handle = disk.submit(operation, token)
        if (cancelable) activeHandle = handle
        activeHandles.add(handle)
        onIntent(
            UiIntent.OperationBegan(
                OperationProgress(
                    state = OperationState.Queued,
                    title = title,
                    token = token,
                    cancelable = cancelable,
                ),
            ),
        )
        scope.launch {
            val ticker = launch {
                // One reducer round-trip for the Queued -> Running transition; every
                // later 120 ms sample goes to [progressFlow] only.
                var runningPublished = false
                while (true) {
                    delay(PROGRESS_TICK_MS)
                    if (handle.state == usb.operation.OperationState.Running) {
                        val progress = OperationProgress(
                            state = OperationState.Running,
                            title = title,
                            token = token,
                            bytesDone = operation.bytesDone,
                            bytesTotal = operation.bytesTotal,
                            bytesPerSecond = operation.currentBytesPerSecond(),
                            cancelable = cancelable,
                        )
                        if (runningPublished) {
                            publishLiveProgress(progress)
                        } else {
                            runningPublished = true
                            onIntent(UiIntent.OperationUpdated(progress))
                        }
                    }
                }
            }
            val logTicker = launch {
                var lastLogged = -1L
                while (true) {
                    delay(LOG_TICK_MS)
                    if (handle.state == usb.operation.OperationState.Running && state.operation?.token == token) {
                        val done = operation.bytesDone
                        val total = operation.bytesTotal
                        if (done != lastLogged) {
                            lastLogged = done
                            val pct = if (total > 0) " ${(done.toDouble() / total * 100).toInt().coerceIn(0, 100)}%" else ""
                            val message = "$label$pct"
                            android.util.Log.i("UsbMultitool", message)
                            onIntent(UiIntent.AppendLog(logLine(message)))
                        }
                    }
                }
            }
            try {
                val outcome = handle.await()
                ticker.cancel()
                logTicker.cancel()
                val result = outcome.toOperationResult(operation.failureCause)
                val progress = result.toProgress(
                    token = token,
                    title = title,
                    bytesDone = operation.bytesDone,
                    bytesTotal = operation.bytesTotal,
                    bytesPerSecond = operation.currentBytesPerSecond(),
                    currentFile = operation.currentFile,
                    cancelable = cancelable,
                    resultMessage = operation.result?.takeIf { it.isNotEmpty() },
                    readScanResult = sink.readScanResult,
                    smartResult = sink.smartResult,
                )
                when (outcome) {
                    is usb.operation.OperationState.Failed -> {
                        val message = result.toMessage()
                            ?: outcome.cause.message
                            ?: outcome.cause.javaClass.simpleName
                        if (state.operation?.token == token) {
                            onIntent(UiIntent.Status(UiMessage.Raw(message)))
                        }
                        onIntent(UiIntent.OperationUpdated(progress))
                        if (state.operation?.token == token) {
                            scope.launch(Dispatchers.IO) { runCatching { closeFilesVolume(reportStatus = true) } }
                        }
                    }
                    else -> {
                        onIntent(UiIntent.OperationUpdated(progress))
                    }
                }
            } finally {
                ticker.cancel()
                logTicker.cancel()
                if (activeHandle === handle) activeHandle = null
                activeHandles.remove(handle)
            }
        }
    }

    /**
     * App-owned external directory (`Android/data/<package>/files`): no storage permission
     * needed and the exact path can be reported. Fails loudly instead of inventing a path.
     */
    internal fun requireBackupFolder(): SafBackupFolder =
        safBackup.requireBackupFolder(state) as SafBackupFolder

    private fun backupDirectory(): File =
        getApplication<Application>().getExternalFilesDir(null)
            ?: throw IllegalStateException(
                "external files directory is unavailable; cannot save the backup",
            )

    /** Read the selected SAF document, bounded by the size this device needs. */
        private fun readTextDocument(
        uriString: String,
        maxChars: Int = RescueMap.MAX_ENCODED_CHARS,
    ): String {
        val resolver = getApplication<Application>().contentResolver
        val uri = Uri.parse(uriString)
        resolver.openInputStream(uri).use { input ->
            require(input != null) { "cannot open $uriString" }
            val reader = input.bufferedReader(Charsets.UTF_8)
            val sb = StringBuilder()
            val buf = CharArray(8192)
            var total = 0
            while (true) {
                val n = reader.read(buf)
                if (n < 0) break
                total += n
                require(total <= maxChars) {
                    "document exceeds $maxChars characters: $uriString"
                }
                sb.append(buf, 0, n)
            }
            return sb.toString()
        }
    }

    private fun strictUtf8(bytes: ByteArray): String =
        try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
                .decode(java.nio.ByteBuffer.wrap(bytes)).toString()
        } catch (failure: java.nio.charset.CharacterCodingException) {
            throw VentoySettingsDocumentException("selected settings document is not valid UTF-8", failure)
        }
    private fun readBackupBlob(uri: String, maxBytes: Int): ByteArray =
        safBackup.readBlob(uri, maxBytes)

    internal fun timestamp(): String =
        SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())

    private fun logLine(message: String): String {
        val ts = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
        return "[$ts] $message"
    }

    /** Disk thread -> main thread hop for result intents. */
    private fun post(intent: UiIntent) {
        scope.launch { onIntent(intent) }
    }
    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun UsbFsDirEntry.toFileEntry(): FileEntry =
        FileEntry(
            name = name,
            isDirectory = isDirectory,
            sizeBytes = size.coerceAtLeast(0L).toULong(),
        )

}
