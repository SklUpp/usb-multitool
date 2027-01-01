package usb.multitool

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import androidx.core.view.WindowInsetsControllerCompat
import android.provider.OpenableColumns
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import usb.device.MassStorageDiscovery
import usb.device.UsbPermissionPolicy
import usb.service.DiskController
import usb.ui.AppShell
import usb.ui.AppUiState
import usb.ui.BackupFolderAction
import usb.ui.BackupFolderLaunch
import usb.ui.BackupFolderLaunchQueue
import usb.ui.PendingBackupFolderAction
import usb.ui.DevicePresence
import usb.ui.DiagnosticsExportFormat
import usb.ui.DiagnosticsReportExporter
import usb.ui.OperationState
import usb.ui.diagnosticsReportFacts
import usb.ui.UiEffect
import usb.ui.UiIntent
import usb.ui.UiMessage
import usb.ui.UiMessageKey
import usb.ui.WindowsImportPickerCoordinator
import usb.diagnostics.Diagnostics
import usb.diagnostics.redactTrace
import usb.ui.FilesBatchSelection
import usb.ui.UiAttachmentPin
import usb.ui.PickerSlot
import usb.ui.PickerVerdict
import usb.ui.UploadTarget
import usb.ui.matches
import usb.ui.safePickPath
import usb.ui.stageVerdict

/**
 * Whether the USB receiver must stay registered across onStop: a running/queued disk
 * operation, an in-flight eject/reconnect, or a durable safety latch/eject marker that a
 * synthetic background detach would silently clear without a real detach or app restart.
 */
internal fun attachmentNeedsLiveReceiver(state: AppUiState): Boolean {
    val operationState = state.operation?.state
    return operationState == OperationState.Running ||
        operationState == OperationState.Queued ||
        state.ejectInFlight ||
        state.reconnectInFlight ||
        state.ejected ||
        state.volumeSyncUnconfirmed != null
}

class MainActivity : ComponentActivity() {
    private val viewModel by lazy {
        // Composition root: the only production place that resolves the disk singleton.
        ViewModelProvider(
            this,
            viewModelFactory {
                initializer {
                    MainViewModel(application, createSavedStateHandle(), DiskController.get())
                }
            },
        )[MainViewModel::class.java]
    }

    /** Collects reducer picker cancellations while this Activity instance is alive. */
    private val pickerEventsScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { /* result handled by state */ }

    /**
     * POST_NOTIFICATIONS is requested at most once per Activity session, when a
     * foreground operation starts, instead of on every launch.
     */
    private var notificationPermissionRequested = false

    /**
     * The single SAF launch/result owner. Every OpenDocument/OpenDocumentTree/
     * OpenMultipleDocuments/CreateDocument request in this Activity goes through it so
     * request generations, cancellation and process-death routing live in one place.
     */
    private val safPicks = SafPickerFunnel(this)

    private fun documentDisplayName(uri: Uri): String? =
        runCatching {
            contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME),
                null,
                null,
                null,
            )?.use { cursor ->
                if (!cursor.moveToFirst()) return@use null
                val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (index < 0) null else cursor.getString(index)
            }
        }.getOrNull()

    /** Common SAF tree for image+map folders and GPT copies. */
    private val backupFolderLaunches by lazy {
        BackupFolderLaunchQueue(viewModel.backupFolderLaunchToken)
    }

    /** Backup picker queue owns action pin and process-death marker lifecycle. */

    private enum class BackupTargetCheck { Attached, Changed, Unverifiable }

    /** A system picker is still outstanding; the receiver must stay live across onStop. */
    private fun hasOutstandingPicker(): Boolean =
        safPicks.hasPending() ||
            backupFolderLaunches.pending != null ||
            batchDownloadPicker.pending != null ||
            batchUploadPicker.pending != null ||
            windowsImportCoordinator.pending != null ||
            windowsImportLaunchOutstanding

    /** True while the receiver must stay live across onStop. */
    private fun mustKeepAttachmentLive(): Boolean =
        attachmentNeedsLiveReceiver(viewModel.state)

    /** Drop batch targets bound to the previous attachment; called with onSelectionCleared. */
    private fun clearSelectionDependentPickers() {
        batchDownloadPicker.clear()
        batchUploadPicker.clear()
        safPicks.cancel(SafPickKind.BatchDownload)
        safPicks.cancel(SafPickKind.BatchUploadDocuments)
        safPicks.cancel(SafPickKind.BatchUploadFolder)
    }

    /**
     * True only when onStop actually unregistered the receiver while a device was live.
     * onStart then forces one detach/probe cycle so a same-key replug, UAS-only replacement
     * or detach that happened in the background is observed instead of reusing stale state.
     */
    private var reconcileAttachmentOnStart = false

    /**
     * The receiver is unregistered between onStop/onStart when no picker/operation is
     * outstanding, so state.device may predate the picker. Enumerate the live device and
     * require the pinned key, identity, serial and the current state generation before
     * anything is persisted or dispatched. Without a serial a same-key replug is
     * unobservable, so that target is rejected as unverifiable.
     */
    private fun checkBackupTarget(pending: PendingBackupFolderAction): BackupTargetCheck {
        if (pending.action == BackupFolderAction.ChangeFolder) {
            return BackupTargetCheck.Attached
        }
        val live = liveBackupDevice(pending) ?: return BackupTargetCheck.Changed
        val liveKey = UsbPermissionPolicy.key(live.deviceId, live.deviceName)
        val liveIdentity = UsbDeviceIdentity.identityString(live)
        if (pending.identity != liveIdentity) return BackupTargetCheck.Changed
        val liveSerial =
            UsbDeviceIdentity.serialNumber(live)?.trim()?.takeIf { it.isNotEmpty() }
                ?: return BackupTargetCheck.Unverifiable
        val attachment = viewModel.attachmentSnapshot()
        if (attachment.device == null) return BackupTargetCheck.Changed
        return if (pending.accepts(liveIdentity, attachment.generation, liveKey, liveSerial)) {
            BackupTargetCheck.Attached
        } else {
            BackupTargetCheck.Changed
        }
    }

    private fun backupTargetMessage(check: BackupTargetCheck): UiMessageKey =
        if (check == BackupTargetCheck.Unverifiable) {
            UiMessageKey.BackupFolderTargetUnverifiable
        } else {
            UiMessageKey.BackupFolderTargetChanged
        }

    /** The exact pinned device, enumerated live instead of read from stale attach state. */
    private fun liveBackupDevice(pending: PendingBackupFolderAction): UsbDevice? {
        val pinnedKey = pending.deviceKey ?: return null
        return (getSystemService(Context.USB_SERVICE) as? UsbManager)
            ?.deviceList
            ?.values
            ?.firstOrNull {
                UsbPermissionPolicy.key(it.deviceId, it.deviceName) == pinnedKey &&
                    MassStorageDiscovery.findBotInterface(it) != null
            }
    }

    /**
     * SAF `CreateDocument` target for the redacted trace (`trace.log.1` + `trace.log`).
     * Falls back to the in-memory journal when no trace file exists yet, so the export is
     * never an empty file on a fresh install.
     */
    private fun onTraceExportPicked(uri: Uri) {
        val fallbackLines = viewModel.journalLines.toList()
        pickerEventsScope.launch {
            val written = withContext(Dispatchers.IO) {
                runCatching {
                    // The ViewModel's live logger: snapshot() flushes its queued
                    // events first; a fresh instance would miss everything still
                    // buffered in the VM logger's actor.
                    val traceText = viewModel.traceLogger.snapshot()
                    val text = traceText.ifBlank {
                        redactTrace(fallbackLines.joinToString("\n"))
                    }
                    contentResolver.openOutputStream(uri)?.use { out ->
                        out.write(text.toByteArray(Charsets.UTF_8))
                    } ?: error("cannot open the export target")
                }.isSuccess
            }
            viewModel.onIntent(
                UiIntent.Status(
                    UiMessage.Key(
                        if (written) UiMessageKey.TraceExported else UiMessageKey.TraceExportFailed,
                    ),
                ),
            )
        }
    }

    /** SAF writing of a SMART report snapshotted at launch time; runs off main. */
    private fun onDiagnosticsExportPicked(uri: Uri, text: String) {
        pickerEventsScope.launch {
            val written = withContext(Dispatchers.IO) {
                runCatching {
                    contentResolver.openOutputStream(uri)?.use { out ->
                        out.write(text.toByteArray(Charsets.UTF_8))
                    } ?: error("cannot open the export target")
                }.isSuccess
            }
            viewModel.onIntent(
                UiIntent.Status(
                    UiMessage.Key(
                        if (written) {
                            UiMessageKey.DiagnosticsExportDone
                        } else {
                            UiMessageKey.DiagnosticsExportFailed
                        },
                    ),
                ),
            )
        }
    }

    private fun exportStamp(): String =
        java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US)
            .format(java.util.Date())

    private fun exportDiagnostics(format: DiagnosticsExportFormat) {
        val live = viewModel.state
        val facts = diagnosticsReportFacts(live)
        val text = DiagnosticsReportExporter.render(
            format = format,
            smart = live.smartResult,
            device = live.device,
            logLines = viewModel.journalLines,
            facts = facts,
        )
        val result = safPicks.launch(
            SafLaunchRequest.CreateDocument(
                kind = SafPickKind.DiagnosticsExport,
                mime = SafCreateMime.Binary,
                suggestedName = "usb-multitool-diagnostics-${exportStamp()}.${format.extension}",
            ) { outcome ->
                when (outcome) {
                    is SafOutcome.Picked -> onDiagnosticsExportPicked(outcome.uri, text)
                    is SafOutcome.Dismissed ->
                        if (outcome.reason == SafDismissReason.LaunchFailed) {
                            safPickerUnavailable()
                        }
                    is SafOutcome.PickedMany -> Unit
                }
            },
        )
        if (result == SafLaunchResult.Busy) {
            viewModel.onIntent(UiIntent.Status(UiMessage.Key(UiMessageKey.ImportPickerBusy)))
        }
    }

    /** Request code of the launch handed to the Activity Result callback; fences stale results. */
    private var windowsImportLaunchCode: Int = -1
    /** A system picker is still outstanding even if our pending context was invalidated. */
    private var windowsImportLaunchOutstanding = false

    /** Windows SAF picker queue, timeout, recreation state, and result fencing. */
    private val windowsImportCoordinator: WindowsImportPickerCoordinator by lazy {
        WindowsImportPickerCoordinator(
            // Activity Result callbacks carry no request code; the in-memory queue already
            // serializes one pending picker. No durable allocator is needed.
            queue = usb.ui.WindowsImportLaunchQueue(),
            onTimeout = { context ->
                context.pickSessionId?.let { session ->
                    viewModel.onIntent(
                        UiIntent.WindowsImportPickerFinished(
                            pickSessionId = session,
                            cancelled = false,
                            failure = UiMessageKey.ImportPickerTimedOut,
                            launchSource = context.launchSource,
                        ),
                    )
                } ?: viewModel.onIntent(UiIntent.Status(UiMessage.Key(UiMessageKey.ImportPickerTimedOut)))
                releaseWindowsImportLaunch()
            },
            onInvalidated = { context ->
                val session = context.pickSessionId
                if (session != null && viewModel.state.filesPickMode?.sessionId == session) {
                    viewModel.onIntent(
                        UiIntent.WindowsImportPickerFinished(
                            pickSessionId = session,
                            cancelled = false,
                            failure = UiMessageKey.FilesPickTargetInvalid,
                            launchSource = context.launchSource,
                        ),
                    )
                }
                releaseWindowsImportLaunch()
            },
        )
    }

    /**
     * Retire our side of a Windows pick exactly once: clear the restored launch gate and
     * drop the funnel latch so the next import is not reported busy forever.
     */
    private fun releaseWindowsImportLaunch() {
        windowsImportLaunchOutstanding = false
        windowsImportLaunchCode = -1
        safPicks.cancel(SafPickKind.WindowsImport)
    }

    /** Shared by the funnel and the recovery test seam. */
    internal fun onWindowsImportResult(uri: Uri?) {
        windowsImportLaunchOutstanding = false
        val expected = windowsImportLaunchCode
        windowsImportLaunchCode = -1
        // No launch id means this callback cannot be attributed to a pending launch.
        if (expected < 0) return
        val context = windowsImportCoordinator.takePendingResult(expected) ?: return
        val session = context.pickSessionId
        if (uri == null) {
            viewModel.traceEvent("picker.windows_import.cancel", "kind" to context.kind.name)
            session?.let {
                viewModel.onIntent(
                    UiIntent.WindowsImportPickerFinished(
                        pickSessionId = it,
                        cancelled = true,
                        launchSource = context.launchSource,
                    ),
                )
            }
            return
        }
        val liveDevice = viewModel.state.device
        val livePartition = context.partitionId?.let { id ->
            viewModel.state.partitions.firstOrNull { it.id == id }
        }
        if (context.identity != liveDevice?.identity ||
            context.attachGeneration != (liveDevice?.attachGeneration ?: 0L) ||
            (context.partitionId != null &&
                (livePartition == null ||
                    livePartition.startLba != context.startLba ||
                    livePartition.sectorCount != context.sectorCount))
        ) {
            session?.let {
                viewModel.onIntent(
                    UiIntent.WindowsImportPickerFinished(
                        pickSessionId = it,
                        cancelled = false,
                        failure = UiMessageKey.FilesPickTargetInvalid,
                        launchSource = context.launchSource,
                    ),
                )
            } ?: viewModel.onIntent(UiIntent.Status(UiMessage.Key(UiMessageKey.FilesPickTargetInvalid)))
            return
        }
        // One-off pick: the transient read grant suffices; do not retain it.
        viewModel.onIntent(
            UiIntent.RequestImportWindowsIso(
                uri = uri.toString(),
                kind = context.kind,
                directory = context.directory,
                pickSessionId = context.pickSessionId,
                expectedIdentity = context.identity,
                expectedAttachGeneration = context.attachGeneration,
            ),
        )
    }

    /** Launch reducer-owned phone effect only while exact session/pin/path remains live. */
    private fun launchPinnedWindowsImport(effect: UiEffect.LaunchWindowsImport) {
        fun liveMatches(): Boolean {
            val current = viewModel.state
            val mode = current.filesPickMode ?: return false
            val device = current.device ?: return false
            val partition = current.partitions.firstOrNull { it.id == effect.partitionId }
                ?: return false
            return mode.sessionId == effect.pickSessionId &&
                mode.purpose == usb.ui.FilesPickPurpose.WindowsImage &&
                mode.matches(current) &&
                current.filesScreen.currentPath == safePickPath(effect.directory) &&
                device.identity == effect.identity &&
                device.attachGeneration == effect.attachGeneration &&
                partition.startLba == effect.startLba &&
                partition.sectorCount == effect.sectorCount
        }
        if (!liveMatches()) return
        if (windowsImportLaunchOutstanding) {
            viewModel.onIntent(
                UiIntent.WindowsImportPickerFinished(
                    effect.pickSessionId,
                    cancelled = false,
                    failure = UiMessageKey.ImportPickerBusy,
                    launchSource = usb.ui.FilesPickLaunchSource.Phone,
                ),
            )
            return
        }
        val start = windowsImportCoordinator.begin(
            kind = effect.kind,
            directory = effect.directory,
            pickSessionId = effect.pickSessionId,
            identity = effect.identity,
            attachGeneration = effect.attachGeneration,
            partitionId = effect.partitionId,
            startLba = effect.startLba,
            sectorCount = effect.sectorCount,
            launchSource = usb.ui.FilesPickLaunchSource.Phone,
        )
        when (start) {
            usb.ui.WindowsImportLaunch.Busy -> {
                viewModel.onIntent(
                    UiIntent.WindowsImportPickerFinished(
                        effect.pickSessionId,
                        cancelled = false,
                        failure = UiMessageKey.ImportPickerBusy,
                        launchSource = usb.ui.FilesPickLaunchSource.Phone,
                    ),
                )
                return
            }
            usb.ui.WindowsImportLaunch.Exhausted -> {
                viewModel.onIntent(
                    UiIntent.WindowsImportPickerFinished(
                        effect.pickSessionId,
                        cancelled = false,
                        failure = UiMessageKey.ImportPickerExhausted,
                        launchSource = usb.ui.FilesPickLaunchSource.Phone,
                    ),
                )
                return
            }
            usb.ui.WindowsImportLaunch.StorageFailed -> {
                viewModel.onIntent(
                    UiIntent.WindowsImportPickerFinished(
                        effect.pickSessionId,
                        cancelled = false,
                        failure = UiMessageKey.ImportPickerUnavailable,
                        launchSource = usb.ui.FilesPickLaunchSource.Phone,
                    ),
                )
                return
            }
            is usb.ui.WindowsImportLaunch.Starting ->
                windowsImportLaunchCode = start.context.requestCode
        }
        if (!liveMatches()) {
            windowsImportLaunchCode = -1
            windowsImportCoordinator.cancelByPickSession(effect.pickSessionId)
            viewModel.onIntent(
                UiIntent.WindowsImportPickerFinished(
                    effect.pickSessionId,
                    cancelled = false,
                    failure = UiMessageKey.FilesPickTargetInvalid,
                    launchSource = usb.ui.FilesPickLaunchSource.Phone,
                ),
            )
            return
        }
        windowsImportLaunchOutstanding = true
        when (
            launchSaf(
                SafLaunchRequest.OpenDocument(
                    SafPickKind.WindowsImport,
                    arrayOf("*/*"),
                    ::handleSafOutcome,
                ),
            )
        ) {
            SafLaunchResult.Launched -> Unit
            SafLaunchResult.Failed ->
                // The dismissal handler retired the coordinator and published the failure.
                Unit
            SafLaunchResult.Busy -> {
                windowsImportCoordinator.launchFailed()
                releaseWindowsImportLaunch()
                viewModel.onIntent(
                    UiIntent.WindowsImportPickerFinished(
                        effect.pickSessionId,
                        cancelled = false,
                        failure = UiMessageKey.ImportPickerBusy,
                        launchSource = usb.ui.FilesPickLaunchSource.Phone,
                    ),
                )
            }
        }
    }

    /** Fails closed if a picker is already open; stores context before launching. */
    private fun launchWindowsImport(
        kind: usb.ui.WindowsImportKind,
        directory: String?,
        pickSessionId: String?,
    ) {
        if (windowsImportLaunchOutstanding) {
            viewModel.onIntent(UiIntent.Status(UiMessage.Key(UiMessageKey.ImportPickerBusy)))
            return
        }
        val start = windowsImportCoordinator.begin(
            kind = kind,
            directory = directory,
            pickSessionId = pickSessionId,
            identity = viewModel.state.device?.identity,
            attachGeneration = viewModel.state.device?.attachGeneration ?: 0L,
        )
        if (start == usb.ui.WindowsImportLaunch.Busy) {
            viewModel.onIntent(UiIntent.Status(UiMessage.Key(UiMessageKey.ImportPickerBusy)))
            return
        }
        if (start == usb.ui.WindowsImportLaunch.Exhausted) {
            viewModel.onIntent(UiIntent.Status(UiMessage.Key(UiMessageKey.ImportPickerExhausted)))
            return
        }
        if (start == usb.ui.WindowsImportLaunch.StorageFailed) {
            viewModel.onIntent(UiIntent.Status(UiMessage.Key(UiMessageKey.ImportPickerUnavailable)))
            return
        }
        windowsImportLaunchCode =
            (start as usb.ui.WindowsImportLaunch.Starting).context.requestCode
        windowsImportLaunchOutstanding = true
        when (
            launchSaf(
                SafLaunchRequest.OpenDocument(
                    SafPickKind.WindowsImport,
                    arrayOf("*/*"),
                    ::handleSafOutcome,
                ),
            )
        ) {
            SafLaunchResult.Launched -> Unit
            SafLaunchResult.Failed ->
                // The dismissal handler retired the coordinator and published the failure.
                Unit
            SafLaunchResult.Busy -> {
                windowsImportCoordinator.launchFailed()
                releaseWindowsImportLaunch()
            }
        }
    }
    /** Multi/dir download pin before OpenDocumentTree; cleared on detach/result. */
    private val batchDownloadPicker: PickerSlot<FilesBatchSelection>
        get() = viewModel.safPicker.batchDownload
    /** Upload pin before OpenMultipleDocuments; cleared on detach/result. */
    private val batchUploadPicker: PickerSlot<UploadTarget>
        get() = viewModel.safPicker.batchUpload
    private fun onBatchDownloadPicked(uri: Uri) {
        val selection = batchDownloadPicker.clear()
        if (selection == null) {
            viewModel.onIntent(UiIntent.Status(UiMessage.Key(UiMessageKey.FilesPickTargetInvalid)))
            return
        }
        if (selection.stageVerdict(viewModel.state) != PickerVerdict.Ok) {
            viewModel.onIntent(UiIntent.Status(UiMessage.Key(UiMessageKey.FilesPickTargetInvalid)))
            return
        }
        // One-off batch target: transient write grant is enough.
        viewModel.onIntent(UiIntent.DownloadBatch(selection, uri.toString()))
    }

    private fun onBatchUploadDocumentsPicked(uris: List<Uri>) {
        val target = batchUploadPicker.clear()
        if (uris.isEmpty()) {
            viewModel.onIntent(
                UiIntent.Status(UiMessage.Key(UiMessageKey.UploadSelectionEmpty)),
            )
            return
        }
        // One-off multi-document pick: transient read grants only.
        if (target == null) {
            viewModel.onIntent(UiIntent.Status(UiMessage.Key(UiMessageKey.FilesPickTargetInvalid)))
            return
        }
        if (target.verdict(viewModel.state) != PickerVerdict.Ok) {
            viewModel.onIntent(UiIntent.Status(UiMessage.Key(UiMessageKey.TargetChanged)))
            return
        }
        viewModel.queueBatchUpload(
            UiIntent.UploadBatchDocs(
                directory = target.directory,
                uris = uris.map { it.toString() },
                attachment = target.attachment,
            ),
        )
    }

    private fun onBatchUploadFolderPicked(uri: Uri) {
        val target = batchUploadPicker.clear()
        if (target == null) {
            viewModel.onIntent(UiIntent.Status(UiMessage.Key(UiMessageKey.FilesPickTargetInvalid)))
            return
        }
        // One-off folder pick: transient read grants for the tree are enough.
        viewModel.onIntent(
            UiIntent.UploadFolderBatch(
                treeUri = uri.toString(),
                directory = target.directory,
                attachment = target.attachment,
            ),
        )
    }

    private fun launchBatchUploadFolder() {
        if (batchUploadPicker.pending != null) {
            viewModel.onIntent(UiIntent.Status(UiMessage.Key(UiMessageKey.FilesPickActive)))
            return
        }
        val live = viewModel.state
        val device = live.device
        val partition = live.selectedPartition()
        if (device == null || partition == null) {
            viewModel.onIntent(UiIntent.Status(UiMessage.Key(UiMessageKey.TargetChanged)))
            return
        }
        val target = UploadTarget(
            directory = live.filesScreen.currentPath,
            attachment = UiAttachmentPin(device, partition),
        )
        batchUploadPicker.clear()
        if (batchUploadPicker.stage(target) == null) {
            viewModel.onIntent(UiIntent.Status(UiMessage.Key(UiMessageKey.FilesPickActive)))
            return
        }
        when (
            launchSaf(
                SafLaunchRequest.OpenTree(SafPickKind.BatchUploadFolder, ::handleSafOutcome),
            )
        ) {
            SafLaunchResult.Launched -> Unit
            SafLaunchResult.Busy,
            SafLaunchResult.Failed -> batchUploadPicker.clear()
        }
    }

    private fun launchBatchUpload() {
        if (batchUploadPicker.pending != null) {
            viewModel.onIntent(UiIntent.Status(UiMessage.Key(UiMessageKey.FilesPickActive)))
            return
        }
        val live = viewModel.state
        val device = live.device
        val partition = live.selectedPartition()
        if (device == null || partition == null) {
            viewModel.onIntent(UiIntent.Status(UiMessage.Key(UiMessageKey.TargetChanged)))
            return
        }
        val target = UploadTarget(
            directory = live.filesScreen.currentPath,
            attachment = UiAttachmentPin(device, partition),
        )
        batchUploadPicker.clear()
        if (batchUploadPicker.stage(target) == null) {
            viewModel.onIntent(UiIntent.Status(UiMessage.Key(UiMessageKey.FilesPickActive)))
            return
        }
        when (
            launchSaf(
                SafLaunchRequest.OpenMultipleDocuments(
                    SafPickKind.BatchUploadDocuments,
                    arrayOf("*/*"),
                    ::handleSafOutcome,
                ),
            )
        ) {
            SafLaunchResult.Launched -> Unit
            SafLaunchResult.Busy,
            SafLaunchResult.Failed -> batchUploadPicker.clear()
        }
    }

    private val usbAttachController by lazy {
        UsbAttachController(
            context = this,
            listener =
                object : UsbAttachController.Listener {
                    override fun onAttached(
                        device: UsbDevice,
                        hasPermission: Boolean,
                        manager: UsbManager,
                    ) {
                        viewModel.onUsbDeviceAttached(device, hasPermission, manager)
                    }

                    override fun onDetached(device: UsbDevice?) {
                        viewModel.onUsbDeviceDetached(device)
                    }

                    override fun onPermissionResult(
                        device: UsbDevice?,
                        granted: Boolean,
                        manager: UsbManager?,
                    ) {
                        if (device != null && manager != null) {
                            viewModel.onUsbDeviceAttached(device, granted, manager)
                        }
                    }

                    override fun onSelectionCleared() {
                        clearSelectionDependentPickers()
                    }

                    override fun onUasOnlyAttached(device: UsbDevice) {
                        viewModel.onIntent(
                            UiIntent.Status(UiMessage.Key(UiMessageKey.UasDeviceUnsupported)),
                        )
                    }
                },
        )
    }

    private fun onDownloadPicked(uri: Uri) {
        val binding = viewModel.pendingDownloadBinding
        if (binding == null) {
            viewModel.discardPickedDownload(uri)
            viewModel.onIntent(UiIntent.Status(UiMessage.Key(UiMessageKey.StaleStagedImage)))
            return
        }
        viewModel.submitDownloadResult(binding, uri)
    }

    /** Applies a chosen backup tree, re-checking the pinned action before any write starts. */
    private fun onBackupFolderPicked(uri: Uri) {
        // Consumed for every result (including cancel) so a stale context cannot outlive it.
        val pending = backupFolderLaunches.take()
        pickerEventsScope.launch {
            // Fail closed before touching the grant/folder: the stick may have been swapped
            // while the system picker was in front.
            if (pending != null) {
                val check = checkBackupTarget(pending)
                if (check != BackupTargetCheck.Attached) {
                    backupFolderLaunches.clearLostAction()
                    viewModel.onIntent(
                        UiIntent.Status(UiMessage.Key(backupTargetMessage(check))),
                    )
                    return@launch
                }
            }
            // Grant persistence and provider queries are binder I/O (Dispatchers.IO inside).
            if (!viewModel.onBackupFolderPicked(uri)) {
                return@launch
            }
            if (pending == null) {
                // The action died with the old process: keep the folder choice but say so.
                if (backupFolderLaunches.takeLostAction()) {
                    viewModel.onIntent(
                        UiIntent.Status(UiMessage.Key(UiMessageKey.BackupFolderActionLost)),
                    )
                }
                return@launch
            }
            // Persisting the grant/querying the tree took time; re-check before the write starts.
            val check = checkBackupTarget(pending)
            if (check != BackupTargetCheck.Attached) {
                viewModel.onIntent(
                    UiIntent.Status(UiMessage.Key(backupTargetMessage(check))),
                )
                return@launch
            }
            viewModel.requestPinnedBackupAction(pending.action, pending)
        }
    }

    private fun onBackupFolderDismissed() {
        backupFolderLaunches.take()
        backupFolderLaunches.clearLostAction()
    }

    /**
     * Single launch entry for every SAF request. Busy is reported here; launch failure is
     * published by the funnel as a typed dismissal so the purpose handler can retire its
     * own pending context.
     */
    private fun launchSaf(request: SafLaunchRequest): SafLaunchResult {
        val result = safPicks.launch(request)
        if (result == SafLaunchResult.Busy) {
            viewModel.onIntent(UiIntent.Status(UiMessage.Key(UiMessageKey.ImportPickerBusy)))
        }
        return result
    }

    private fun safPickerUnavailable() {
        viewModel.onIntent(UiIntent.Status(UiMessage.Key(UiMessageKey.ImportPickerUnavailable)))
    }

    /** Typed result dispatcher: the funnel already selected exactly one pending purpose. */
    private fun handleSafOutcome(outcome: SafOutcome) {
        when (outcome) {
            is SafOutcome.Picked -> handleSafPicked(outcome)
            is SafOutcome.PickedMany -> handleSafPickedMany(outcome)
            is SafOutcome.Dismissed -> handleSafDismissed(outcome)
        }
    }

    private fun handleSafPicked(outcome: SafOutcome.Picked) {
        when (outcome.kind) {
            SafPickKind.Image -> viewModel.onSafImagePicked(outcome.uri)
            SafPickKind.RescueFolder ->
                viewModel.onRescueArchiveFolderPicked(outcome.uri, quiet = false)
            SafPickKind.RescueFile ->
                viewModel.onRescueFilePicked(outcome.uri, mapOnly = false)
            SafPickKind.RescueMap ->
                viewModel.onRescueFilePicked(outcome.uri, mapOnly = true)
            SafPickKind.GptBackup -> viewModel.onGptBackupPicked(outcome.uri)
            SafPickKind.VentoySettings -> onVentoySettingsPicked(outcome.uri)
            SafPickKind.BackupFolder -> onBackupFolderPicked(outcome.uri)
            SafPickKind.WindowsImport -> onWindowsImportResult(outcome.uri)
            SafPickKind.BatchDownload -> onBatchDownloadPicked(outcome.uri)
            SafPickKind.BatchUploadDocuments -> Unit
            SafPickKind.BatchUploadFolder -> onBatchUploadFolderPicked(outcome.uri)
            SafPickKind.Download -> onDownloadPicked(outcome.uri)
            SafPickKind.TraceExport -> onTraceExportPicked(outcome.uri)
            // The request-specific closure owns the report payload.
            SafPickKind.DiagnosticsExport -> Unit
        }
    }

    private fun handleSafPickedMany(outcome: SafOutcome.PickedMany) {
        when (outcome.kind) {
            SafPickKind.BatchUploadDocuments -> onBatchUploadDocumentsPicked(outcome.uris)
            else -> Unit
        }
    }

    private fun handleSafDismissed(outcome: SafOutcome.Dismissed) {
        val launchFailed = outcome.reason == SafDismissReason.LaunchFailed
        when (outcome.kind) {
            SafPickKind.Image ->
                if (launchFailed) {
                    safPickerUnavailable()
                } else {
                    viewModel.onSafImagePickCancelled()
                }
            SafPickKind.RescueFolder,
            SafPickKind.RescueFile,
            SafPickKind.RescueMap,
            SafPickKind.GptBackup,
            SafPickKind.VentoySettings,
            SafPickKind.TraceExport -> if (launchFailed) safPickerUnavailable()
            SafPickKind.BackupFolder ->
                if (launchFailed) {
                    backupFolderLaunches.cancel()
                    safPickerUnavailable()
                } else {
                    onBackupFolderDismissed()
                }
            SafPickKind.WindowsImport ->
                if (launchFailed) {
                    windowsImportCoordinator.launchFailed()
                    releaseWindowsImportLaunch()
                    safPickerUnavailable()
                } else {
                    onWindowsImportResult(null)
                }
            SafPickKind.BatchDownload -> {
                batchDownloadPicker.clear()
                if (launchFailed) safPickerUnavailable()
            }
            SafPickKind.BatchUploadDocuments,
            SafPickKind.BatchUploadFolder -> {
                batchUploadPicker.clear()
                if (launchFailed) safPickerUnavailable()
            }
            SafPickKind.Download -> {
                val binding = viewModel.pendingDownloadBinding
                if (binding != null) {
                    viewModel.pickerLaunchFailed(binding)
                } else {
                    viewModel.onIntent(
                        UiIntent.Status(UiMessage.Key(UiMessageKey.StaleStagedImage)),
                    )
                }
                if (launchFailed) safPickerUnavailable()
            }
            // The request-specific closure owns the report payload.
            SafPickKind.DiagnosticsExport -> Unit
        }
    }

    private fun onVentoySettingsPicked(uri: Uri) {
        pickerEventsScope.launch {
            val displayName = withContext(Dispatchers.IO) { documentDisplayName(uri) }
            viewModel.onIntent(
                UiIntent.SelectVentoySettingsDocument(
                    uri = uri.toString(),
                    displayName = displayName,
                ),
            )
        }
    }

    /**
     * Records the pinned action before the picker opens. [BackupFolderAction.ChangeFolder]
     * first cancels a pending write action: a manual folder change must never resume an
     * earlier backup against a stick the user was no longer looking at.
     */
    private fun openBackupFolderPicker(action: BackupFolderAction) {
        if (action == BackupFolderAction.ChangeFolder) backupFolderLaunches.cancel()
        backupFolderLaunches.clearLostAction()
        val live = viewModel.attachmentSnapshot()
        val device = live.device
        val start =
            backupFolderLaunches.begin(
                action = action,
                identity = device?.let { UsbDeviceIdentity.identityString(it) },
                attachGeneration = live.generation,
                deviceKey =
                    device?.let { UsbPermissionPolicy.key(it.deviceId, it.deviceName) },
                serialNumber =
                    device?.let { UsbDeviceIdentity.serialNumber(it) }?.trim(),
            )
        when (start) {
            is BackupFolderLaunch.Starting -> {
                when (
                    launchSaf(
                        SafLaunchRequest.OpenTree(
                            SafPickKind.BackupFolder,
                            ::handleSafOutcome,
                        ),
                    )
                ) {
                    SafLaunchResult.Launched -> Unit
                    SafLaunchResult.Failed ->
                        // The dismissal handler cancelled the queued action and reported it.
                        Unit
                    SafLaunchResult.Busy -> backupFolderLaunches.cancel()
                }
            }
            BackupFolderLaunch.Busy ->
                viewModel.onIntent(
                    UiIntent.Status(UiMessage.Key(UiMessageKey.ImportPickerBusy)),
                )
            BackupFolderLaunch.NoTarget ->
                viewModel.onIntent(
                    UiIntent.Status(UiMessage.Key(UiMessageKey.BackupFolderTargetChanged)),
                )
            BackupFolderLaunch.Unverifiable ->
                viewModel.onIntent(
                    UiIntent.Status(
                        UiMessage.Key(UiMessageKey.BackupFolderTargetUnverifiable),
                    ),
                )
        }
    }

    /**
     * Edge-to-edge through Activity 1.10: transparent scrims with automatic light/dark
     * icon detection. Runtime theme changes still update the controller below.
     */
    private fun configureSystemBars(darkTheme: Boolean) {
        val dark = { _: android.content.res.Resources -> darkTheme }
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(
                android.graphics.Color.TRANSPARENT,
                android.graphics.Color.TRANSPARENT,
                dark,
            ),
            navigationBarStyle = SystemBarStyle.auto(
                android.graphics.Color.TRANSPARENT,
                android.graphics.Color.TRANSPARENT,
                dark,
            ),
        )
        applySystemBarIconAppearance(darkTheme)
    }

    /** Resolves System mode against the current uiMode so bar icons match the Compose theme. */
    private fun resolveDarkTheme(): Boolean {
        val systemDark =
            (resources.configuration.uiMode and
                android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
                android.content.res.Configuration.UI_MODE_NIGHT_YES
        return viewModel.state.isDarkTheme(systemDark)
    }

    private fun applySystemBarIconAppearance(darkTheme: Boolean) {
        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = !darkTheme
            isAppearanceLightNavigationBars = !darkTheme
        }
    }

    /** Set on IO once [usb.diagnostics.PerformancePreferences.load] has applied the knobs. */
    @Volatile private var performancePreferencesLoaded = false

    private var startupSplashCallback: (() -> Unit)? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        // Hold the launch splash until ui_prefs (ViewModel startupDone) and the
        // performance knobs are both applied, so first paint never flashes the
        // default theme/language/transfer tuning. The deadline bounds the hold if
        // a startup read ever stalls.
        val splashScreen = installSplashScreen()
        val splashStartedAt = SystemClock.uptimeMillis()
        super.onCreate(savedInstanceState)
        splashScreen.setKeepOnScreenCondition {
            val startupReady = performancePreferencesLoaded && viewModel.startupDone
            !startupReady && SystemClock.uptimeMillis() - splashStartedAt < SPLASH_MAX_WAIT_MS
        }
        // The library evaluates the condition from OnPreDrawListener, but readiness does
        // not itself schedule a traversal: re-check at the deadline and when the async
        // performance prefs finish, so an idle first frame cannot pin the splash.
        val splashDecor = window.decorView
        splashDecor.postDelayed({ splashDecor.postInvalidate() }, SPLASH_MAX_WAIT_MS + 50L)
        val startupReadyCallback: () -> Unit = { splashDecor.postInvalidate() }
        startupSplashCallback = startupReadyCallback
        viewModel.onStartupDone = startupReadyCallback
        if (viewModel.startupDone) splashDecor.postInvalidate()
        configureSystemBars(resolveDarkTheme())
        // Transfer knobs are read once per operation, so persisted values must be live
        // before the first disk action; the SharedPreferences read stays off the main thread.
        pickerEventsScope.launch(Dispatchers.IO) {
            try {
                usb.diagnostics.PerformancePreferences.load(applicationContext)
            } finally {
                performancePreferencesLoaded = true
                splashDecor.postInvalidate()
            }
        }
        // Restored so a configuration change during a running operation does not prompt again.
        notificationPermissionRequested =
            savedInstanceState?.getBoolean(STATE_NOTIFICATION_PERMISSION_REQUESTED, false) ?: false
        reconcileAttachmentOnStart =
            savedInstanceState?.getBoolean(STATE_RECONCILE_ATTACHMENT_ON_START, false) ?: false
        // A re-delivered CreateDocument result arrives after the activity is recreated
        // (rotation/process death); without this it would find no pending name and drop it.
        if (viewModel.safPicker.restore(savedInstanceState)) {
            viewModel.onIntent(UiIntent.Status(UiMessage.Key(UiMessageKey.StaleStagedImage)))
        }
        val savedState = savedInstanceState
        // Windows picker state is restored as one fenced context; coordinator owns its
        // request-code, timeout, and saved-state invariants.
        val windowsImportRestore = windowsImportCoordinator.restore(savedInstanceState)
        when (windowsImportRestore) {
            WindowsImportPickerCoordinator.RestoreResult.Unavailable ->
                viewModel.onIntent(
                    UiIntent.Status(UiMessage.Key(UiMessageKey.ImportPickerUnavailable)),
                )
            WindowsImportPickerCoordinator.RestoreResult.Ignored,
            WindowsImportPickerCoordinator.RestoreResult.Restored -> Unit
        }
        // Restore the outstanding gate even if the coordinator no longer has a pending
        // context: the old system picker result may still arrive and must clear the gate.
        windowsImportLaunchCode =
            savedInstanceState?.getInt(STATE_WINDOWS_IMPORT_LAUNCH_CODE, -1) ?: -1
        windowsImportLaunchOutstanding =
            (savedInstanceState?.getBoolean(STATE_WINDOWS_IMPORT_OUTSTANDING, false) ?: false) &&
                windowsImportLaunchCode >= 0
        // A system result re-delivered after recreation is routed by its saved purpose, not
        // by whichever screen is visible. Export payloads are not recoverable and stay inert.
        safPicks.restore(savedState) { kind ->
            if (kind == SafPickKind.DiagnosticsExport) {
                null
            } else {
                { outcome -> handleSafOutcome(outcome) }
            }
        }
        pickerEventsScope.launch {
            viewModel.pickerEvents.collect { event ->
                when (event) {
                    is UiEffect.DownloadPickerReady -> {
                        if (!viewModel.claimPickerLaunch(event.requestId, event.binding)) return@collect
                        when (
                            launchSaf(
                                SafLaunchRequest.CreateDocument(
                                    kind = SafPickKind.Download,
                                    mime = SafCreateMime.Binary,
                                    suggestedName = event.suggestedName,
                                    onOutcome = ::handleSafOutcome,
                                ),
                            )
                        ) {
                            SafLaunchResult.Launched -> Unit
                            SafLaunchResult.Failed ->
                                // The dismissal handler released the claimed slot.
                                Unit
                            SafLaunchResult.Busy ->
                                viewModel.pickerLaunchFailed(event.binding, event.requestId)
                        }
                    }
                    is UiEffect.CancelPendingWindowsImport -> {
                        if (windowsImportCoordinator.cancelByPickSession(event.pickSessionId)) {
                            releaseWindowsImportLaunch()
                        }
                    }
                    is UiEffect.LaunchWindowsImport -> launchPinnedWindowsImport(event)
                    else -> Unit
                }
            }
        }
        if (backupFolderLaunches.restoreState(savedState)) {
            viewModel.onIntent(
                UiIntent.Status(UiMessage.Key(UiMessageKey.BackupFolderActionLost)),
            )
        }
        setContent {
            val state by viewModel.uiState.collectAsStateWithLifecycle()
            val operationActive = state.operation?.state == OperationState.Running ||
                state.operation?.state == OperationState.Queued
            androidx.compose.runtime.DisposableEffect(operationActive) {
                if (operationActive) {
                    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
                onDispose {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
            }
            LaunchedEffect(state.operation?.token, state.operation?.state) {
                onOperationStateChanged(state.operation?.state)
            }
            val darkTheme = state.isDarkTheme(androidx.compose.foundation.isSystemInDarkTheme())
            SideEffect { applySystemBarIconAppearance(darkTheme) }
            // Every callback below is remembered (or a bound method reference cached by
            // remember): setContent recomposes on each state change, and a fresh lambda
            // instance per composition would look like a changed parameter to AppShell,
            // defeating its skippable parameters and recomposing the whole shell.
            AppShell(
                state = state,
                progressFlow = viewModel.progressFlow,
                journalFlow = viewModel.journal,
                onIntent = remember { viewModel::onIntent },
                onPickImage = remember {
                    {
                        // A raw image may be called anything; filtering by MIME hid real files.
                        launchSaf(
                            SafLaunchRequest.OpenDocument(
                                SafPickKind.Image,
                                arrayOf("*/*"),
                                ::handleSafOutcome,
                            ),
                        )
                    }
                },
                onRequestUsbPermission = remember { usbAttachController::requestPermissionForAttached },
                onRequestDownload = remember {
                    { binding ->
                        viewModel.stageDownloadForPicker(binding)
                    }
                },
                onRequestBatchDownload = remember {
                    { selection ->
                    if (batchDownloadPicker.pending != null) {
                        viewModel.onIntent(
                            UiIntent.Status(UiMessage.Key(UiMessageKey.FilesPickActive)),
                        )
                    } else {
                        batchDownloadPicker.clear()
                        if (batchDownloadPicker.stage(selection) == null) {
                            viewModel.onIntent(
                                UiIntent.Status(UiMessage.Key(UiMessageKey.FilesPickActive)),
                            )
                        } else {
                            when (
                                launchSaf(
                                    SafLaunchRequest.OpenTree(
                                        SafPickKind.BatchDownload,
                                        ::handleSafOutcome,
                                    ),
                                )
                            ) {
                                SafLaunchResult.Launched -> Unit
                                SafLaunchResult.Busy,
                                SafLaunchResult.Failed -> batchDownloadPicker.clear()
                            }
                        }
                    }
                    }
                },
                onRequestBatchUpload = remember { { launchBatchUpload() } },
                onRequestBatchUploadFolder = remember { { launchBatchUploadFolder() } },
                onPickWindowsFile = remember {
                    { kind, directory ->
                        // Images and XML templates may have any name or MIME type; filtering hid
                        // real files, and the host validates the content, not the extension.
                        launchWindowsImport(kind, directory, pickSessionId = null)
                    }
                },
                onPickWindowsImage = remember {
                    { directory, sessionId ->
                        launchWindowsImport(
                            usb.ui.WindowsImportKind.Image,
                            directory,
                            sessionId,
                        )
                    }
                },
                onPickVentoySettingsFile = remember {
                    {
                        // Any name and MIME type: the engine validates the JSON, not the label.
                        launchSaf(
                            SafLaunchRequest.OpenDocument(
                                SafPickKind.VentoySettings,
                                arrayOf("*/*"),
                                ::handleSafOutcome,
                            ),
                        )
                    }
                },
                onPickBackupFolder = remember {
                    { openBackupFolderPicker(BackupFolderAction.ChangeFolder) }
                },
                onPickRescueFile = remember {
                    {
                        launchSaf(
                            SafLaunchRequest.OpenDocument(
                                SafPickKind.RescueFile,
                                arrayOf("*/*"),
                                ::handleSafOutcome,
                            ),
                        )
                    }
                },
                onPickRescueFolder = remember {
                    {
                        launchSaf(
                            SafLaunchRequest.OpenTree(
                                SafPickKind.RescueFolder,
                                ::handleSafOutcome,
                            ),
                        )
                    }
                },
                onPickRescueMap = remember {
                    {
                        launchSaf(
                            SafLaunchRequest.OpenDocument(
                                SafPickKind.RescueMap,
                                arrayOf("*/*"),
                                ::handleSafOutcome,
                            ),
                        )
                    }
                },
                onPickGptFile = remember {
                    {
                        launchSaf(
                            SafLaunchRequest.OpenDocument(
                                SafPickKind.GptBackup,
                                arrayOf("*/*"),
                                ::handleSafOutcome,
                            ),
                        )
                    }
                },
                onStartRescueBackup = remember {
                    { viewModel.startCreateWithBackupFolder(BackupFolderAction.RescueBackup) }
                },
                onCreateGptCopy = remember {
                    { viewModel.startCreateWithBackupFolder(BackupFolderAction.GptCopy) }
                },
                // Live persisted-grant check for the Diagnostics create buttons; the write
                // path still re-verifies it in requireBackupFolder() before opening the disk.
                backupFolderGrantValid = remember { viewModel::hasUsableBackupFolder },
                onExportTrace = remember {
                    {
                        launchSaf(
                            SafLaunchRequest.CreateDocument(
                                kind = SafPickKind.TraceExport,
                                mime = SafCreateMime.Text,
                                suggestedName = "usb-multitool-trace-${exportStamp()}.log",
                                onOutcome = ::handleSafOutcome,
                            ),
                        )
                    }
                },
                onExportDiagnostics = remember {
                    { format: DiagnosticsExportFormat -> exportDiagnostics(format) }
                },
            )
        }
    }
    override fun onResume() {
        super.onResume()
        // A timed-out or invalidated picker never delivers a result; without this sweep
        // its reserved lane would answer Busy to every later request on that contract.
        safPicks.releaseRetired()
        val live = viewModel.state.device
        windowsImportCoordinator.onResume(
            identity = live?.identity,
            attachGeneration = live?.attachGeneration ?: 0L,
            pickSessionId = viewModel.state.filesPickMode?.sessionId,
            partitionId = viewModel.state.filesPickMode?.partitionId,
            startLba = viewModel.state.filesPickMode?.startLba,
            sectorCount = viewModel.state.filesPickMode?.sectorCount,
        )
        backupFolderLaunches.pending?.let { pending ->
            if (pending.action == BackupFolderAction.ChangeFolder) {
                // Nothing to resume: the result itself only rebinds the folder. Retiring the
                // context here keeps a lost manual picker from blocking the next backup.
                backupFolderLaunches.cancel()
                return@let
            }
            val check = checkBackupTarget(pending)
            if (check != BackupTargetCheck.Attached) {
                backupFolderLaunches.cancel()
                viewModel.onIntent(
                    UiIntent.Status(UiMessage.Key(backupTargetMessage(check))),
                )
            }
        }
    }

    override fun onPause() {
        // The picker itself is in front; do not expire a context the user is browsing.
        windowsImportCoordinator.onPause()
        super.onPause()
    }

    override fun onDestroy() {
        if (viewModel.onStartupDone === startupSplashCallback) {
            viewModel.onStartupDone = null
        }
        usbAttachController.stop()
        windowsImportCoordinator.onDestroy()
        pickerEventsScope.cancel()
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        windowsImportCoordinator.saveState(outState)
        outState.putInt(STATE_WINDOWS_IMPORT_LAUNCH_CODE, windowsImportLaunchCode)
        outState.putBoolean(STATE_WINDOWS_IMPORT_OUTSTANDING, windowsImportLaunchOutstanding)
        viewModel.safPicker.save(outState)
        backupFolderLaunches.saveState(outState)
        outState.putBoolean(STATE_NOTIFICATION_PERMISSION_REQUESTED, notificationPermissionRequested)
        outState.putBoolean(
            STATE_RECONCILE_ATTACHMENT_ON_START,
            !hasOutstandingPicker() &&
                !mustKeepAttachmentLive() &&
                viewModel.attachmentSnapshot().device != null,
        )
        safPicks.save(outState)
    }

    override fun onStart() {
        super.onStart()
        usbAttachController.start()
        val reconcile = reconcileAttachmentOnStart
        reconcileAttachmentOnStart = false
        val before = viewModel.attachmentSnapshot()
        // Probe first: the same device keeps its generation (screens, drafts and
        // listings survive a Recents round-trip). Synthetic detach happens only
        // when nothing is attached; picker state bound to a vanished/changed
        // device is dropped. On a picker return the receiver stayed registered,
        // so reconcile is false and the cached state is preserved as before.
        // Durable safety latches keep the receiver live and must never be
        // cleared by a synthetic detach without a real detach/restart.
        if (!usbAttachController.probeAttachedDevice(intent)) {
            viewModel.onUsbDeviceDetached()
            if (reconcile && !mustKeepAttachmentLive()) clearSelectionDependentPickers()
            viewModel.onIntent(UiIntent.DeviceChanged(DevicePresence.Absent))
            return
        }
        if (reconcile && before.device != null &&
            viewModel.attachmentSnapshot().device?.deviceName != before.device?.deviceName
        ) {
            clearSelectionDependentPickers()
        }
    }

    override fun onStop() {
        // Keep the receiver registered while a system picker, disk operation, in-flight
        // eject/reconnect, or durable safety latch still needs the attachment identity.
        // In the ordinary background case, stop it and let the next onStart probe
        // first: same device keeps its session, changed/vanished device reconciles.
        if (!hasOutstandingPicker() && !mustKeepAttachmentLive()) {
            reconcileAttachmentOnStart = viewModel.attachmentSnapshot().device != null
            usbAttachController.stop()
        }
        super.onStop()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (!usbAttachController.probeAttachedDevice(intent)) {
            viewModel.onUsbDeviceDetached()
            viewModel.onIntent(UiIntent.DeviceChanged(DevicePresence.Absent))
        }
    }

    internal fun onOperationStateChanged(operationState: OperationState?) {
        if (operationState != OperationState.Running && operationState != OperationState.Queued) return
        if (notificationPermissionRequested) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionRequested = true
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
    companion object {
        /** Upper bound for holding the splash screen on startup preferences. */
        private const val SPLASH_MAX_WAIT_MS = 3_000L

        private const val STATE_NOTIFICATION_PERMISSION_REQUESTED =
            "usb.multitool.NOTIFICATION_PERMISSION_REQUESTED"
        private const val STATE_RECONCILE_ATTACHMENT_ON_START =
            "usb.multitool.RECONCILE_ATTACHMENT_ON_START"
        private const val STATE_WINDOWS_IMPORT_LAUNCH_CODE =
            "usb.multitool.WINDOWS_IMPORT_LAUNCH_CODE"
        private const val STATE_WINDOWS_IMPORT_OUTSTANDING =
            "usb.multitool.WINDOWS_IMPORT_OUTSTANDING"

        // USB permission action/token/counter live on UsbAttachController.
        // Picker STATE_PENDING_* keys live on SafPickerCoordinator.

    }
}
