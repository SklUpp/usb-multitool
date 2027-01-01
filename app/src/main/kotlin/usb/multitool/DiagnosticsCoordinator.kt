package usb.multitool

import usb.partition.GptCriticalBackup
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import usb.device.TransferTuning
import usb.diagnostics.BackupArchive
import usb.diagnostics.Diagnostics
import usb.diagnostics.RescueArchiveOperations
import usb.diagnostics.RescueMap
import usb.diagnostics.RescueRangePolicy
import usb.service.OperationToken
import usb.partition.GptBackup
import usb.saf.SafArchiveTarget
import usb.saf.SafBackupFolder
import usb.saf.SafPositionalImage
import usb.ui.DeviceIdentity
import usb.ui.DevicePresence
import usb.ui.ExfatCheckOutcome
import usb.ui.OperationProgress
import usb.ui.OperationState
import usb.ui.OperationTitle
import usb.ui.ReadScanOutcome
import usb.ui.SmartOutcome
import usb.ui.UiEffect
import usb.ui.UiIntent
import usb.ui.UiMessage
import usb.ui.UiMessageKey
import usb.ui.toOperationFailure
import java.io.IOException

/**
 * Host-side diagnostics effects extracted from [MainViewModel.handleEffect].
 *
 * Every entry point here is read-only on the stick; only [captureGptBackup] writes, and
 * it writes solely to the SAF backup folder. Results are posted back through the same
 * reducer intents the inline handlers used, so fencing and persistence are unchanged.
 */
internal fun MainViewModel.readScan() =
    submitReadOnlyDiskOperation(OperationTitle.ReadScan) { disk, operation, sink ->
        val report = Diagnostics.readScan(disk, operation = operation)
        sink.readScanResult = ReadScanOutcome.from(report, disk.geometry.sectorCount)
        // UI formats from sink; empty resultMessage avoids frozen language string.
        ""
    }

internal fun MainViewModel.smartRead() =
    submitReadOnlyDiskOperation(OperationTitle.SmartRead) { disk, operation, sink ->
        val telemetry = disk.readSmartTelemetry { operation.isActive() }
        sink.smartResult = SmartOutcome.from(telemetry)
        // UI formats from sink; empty resultMessage avoids frozen language string.
        ""
    }

internal fun MainViewModel.rangeProbe(effect: UiEffect.RangeProbe) {
    val start = effect.startLba
    val count = effect.sectorCount
    val device = state.device
    val attachment =
        device?.let {
            usb.image.RangeProbeAttachment(it.identity, it.attachGeneration)
        }
    submitReadOnlyDiskOperation(OperationTitle.CheckRawRange) { disk, _, _ ->
        val result =
            usb.image.RangeProbe.sample(
                disk = disk,
                range = usb.partition.RawWriteRange(start, count),
                attachment = attachment,
                requestId = effect.probeRequestId,
            )
        onIntentDeferred(UiIntent.RangeProbeResulted(result))
        "Range probe: ${result.finding}, " +
            "${result.sampledSectors.size} sector(s) sampled"
    }
}

internal fun MainViewModel.rescueBackup() {
    var preparedFolder: SafBackupFolder? = null
    submitReadOnlyDiskOperation(
        OperationTitle.RescueBackup,
        // Preflight that needs no disk geometry runs before the USB claim: the folder
        // handle (creates nothing) plus the stable-serial gate, so a serial-less stick
        // fails fast. SAF artifacts are created only inside the claimed section, after
        // the geometry-based free-space check, so a refusal leaves no empty archive
        // folder/image behind. Only the attachment-pin revalidation stays pre-open.
        beforeClaim = {
            preparedFolder = requireBackupFolder()
            requireRescueDeviceIdentity(state.device)
        },
        beforeOpen = { snapshot -> backupActions.requirePinned(snapshot) },
    ) { disk, operation, _ ->
        val folder = requireNotNull(preparedFolder)
        var prepared: SafPositionalImage? = null
        var preparedArchive: Uri? = null
        var preparedImage: Uri? = null
        var setupComplete = false
        try {
            // Re-check inside the claim (the pin fences the same device): a refusal
            // here still precedes any SAF creation.
            val deviceId = requireRescueDeviceIdentity(state.device)
            val sectorSize = disk.geometry.sectorSize
            val need = RescueRangePolicy.requireSignedBytes(
                disk.geometry.sectorCount,
                disk.geometry.sectorSize,
            )
            operation.bytesTotal = need
            requireRescueFreeSpace(folder.availableBytes(), need)
            val folderName =
                BackupArchive.folderName("${timestamp()}-${System.nanoTime()}")
            // createExclusiveSubfolder returns the tree-scoped archive URI; the
            // display name is the created folder name, not the URI document-id segment.
            val archive = folder.createExclusiveSubfolder(folderName)
            preparedArchive = archive
            val imageUri = folder.createExclusiveFile(
                archive,
                BackupArchive.IMAGE_NAME,
                "application/octet-stream",
            )
            preparedImage = imageUri
            val image = folder.openPositionalImage(imageUri)
            prepared = image
            val preparedTarget = SafArchiveTarget(
                image,
                usb.diagnostics.CheckpointPublisher(
                    store = usb.saf.SafCheckpointStore(folder, archive),
                    baseName = BackupArchive.MAP_NAME,
                ),
            )
            setupComplete = true
            val copyMap = RescueMap.forCopy(
                disk.geometry.sectorCount,
                sectorSize = sectorSize,
                identity = deviceId.identity,
            )
            RescueArchiveOperations.copy(
                disk = disk,
                target = preparedTarget,
                map = copyMap,
                operation = operation,
                checkpointTargetBytes = TransferTuning.rescueCheckpointBytes,
            )
            val copied = copyMap.copied.sumOf { it.last - it.first + 1UL }
            val unreadable = copyMap.failed.sumOf { it.last - it.first + 1UL }
            val note = if (copyMap.partial) {
                " (partial/incomplete — map kept; re-run backup)"
            } else ""
            scope.launch(Dispatchers.Main.immediate) {
                onRescueArchiveFolderPicked(folder.treeUri, quiet = true)
            }
            "Rescue backup: archive $folderName: " +
                "(${BackupArchive.IMAGE_NAME} + ${BackupArchive.MAP_NAME}): " +
                "$copied copied, $unreadable unreadable of ${copyMap.sectorCount} sectors$note"
        } catch (failure: Throwable) {
            when {
                // Nothing was created: a preflight refusal (serial/space) or a
                // subfolder creation that failed validation before returning (its
                // own exception already carries the retained URI, if any).
                preparedArchive == null -> Unit
                !setupComplete -> {
                    runCatching { prepared?.close() }.onFailure(failure::addSuppressed)
                    failure.addSuppressed(
                        IOException(
                            "SAF backup retained after setup failure: " +
                                "$preparedArchive" +
                                (preparedImage?.let { ", $it" } ?: ""),
                        ),
                    )
                }
                !operation.mutationAttempted -> {
                    prepared?.let { runCatching { it.close() }.onFailure(failure::addSuppressed) }
                    failure.addSuppressed(
                        IOException(
                            "SAF backup retained after failure: " +
                                "$preparedArchive${preparedImage?.let { ", $it" } ?: ""}",
                        ),
                    )
                }
                else -> Unit
            }
            throw failure
        } finally {
            runCatching { prepared?.close() }
        }
    }
}

/**
 * Fail-closed stable-identity gate for rescue maps, with the historical messages:
 * without a USB serial a backup/restore map would be ambiguous across same-model
 * sticks. Returns [device] when acceptable. Runs before any SAF creation.
 */
internal fun requireRescueDeviceIdentity(device: DeviceIdentity?): DeviceIdentity {
    val resolved = device
        ?: throw IllegalStateException("no device identity for rescue map")
    if (!resolved.hasStableSerial) {
        throw IllegalStateException(
            "USB serial unavailable; refuse rescue map without stable identity " +
                "(resume and backup maps would be ambiguous across same-model sticks)",
        )
    }
    return resolved
}

/**
 * Fail-closed free-space gate against the provider estimate: known free bytes below
 * [needBytes] refuse before any SAF artifact is created. Null or negative means the
 * provider estimate is unknown (the folder's `availableBytes()` never yields a
 * negative), so the check is skipped rather than guessed, as before.
 */
internal fun requireRescueFreeSpace(availableBytes: Long?, needBytes: Long) {
    if (availableBytes != null && availableBytes >= 0L && availableBytes < needBytes) {
        throw IOException(
            "not enough free space in the selected folder: " +
                "usable=$availableBytes, need≈$needBytes (provider estimate)",
        )
    }
}

internal fun MainViewModel.captureGptBackup() =
    submitReadOnlyDiskOperation(
        OperationTitle.GptCriticalBackup,
        beforeOpen = backupActions::requirePinned,
    ) { disk, operation, _ ->
        val folder = requireBackupFolder()
        val blob = GptBackup.backupCriticalSectors(disk)
        val geo = GptBackup.criticalGeometry(disk)
        val info = GptCriticalBackup.inspectCaptured(
            blob = blob,
            disk = disk,
            primarySectors = geo.primarySectors,
            backupSectors = geo.backupSectors,
        )
        val name = BackupArchive.gptFileName("${timestamp()}-${System.nanoTime()}")
        val fileUri = folder.createRootFile(name, "application/octet-stream")
        val output = folder.openSyncedOutput(fileUri)
        var touched = false
        var closed = false
        try {
            operation.bytesTotal = blob.size.toLong()
            output.output.write(blob)
            touched = true
            operation.mutationAttempted = true
            output.sync()
            operation.report(blob.size.toLong())
            output.close()
            closed = true
        } catch (failure: Throwable) {
            if (touched) {
                when (operation.state) {
                    is usb.operation.OperationState.Partial,
                    is usb.operation.OperationState.Failed -> Unit
                    else -> {
                        operation.state = usb.operation.OperationState.Partial
                        if (operation.failureCause == null) {
                            operation.failureCause = failure
                        }
                    }
                }
            }
            throw failure
        } finally {
            if (!closed) runCatching { output.close() }
        }
        "GPT critical backup saved: $name (${blob.size} bytes, " +
            "${info.partitions} partitions, backup header at LBA " +
            "${info.backup.currentLba})"
    }

/**
 * Read-only exFAT fsck on exactly [partitionId]. The partition view maps the region
 * inside the claimed disk, so the engine never sees absolute LBAs and nothing is
 * written; the result carries the attach generation and operation token it belongs to.
 */
internal fun MainViewModel.runExfatCheck(partitionId: String) {
    val device = state.device
    val attachGeneration = device?.attachGeneration ?: attachmentSnapshot().generation
    val identity = device?.identity
    var token: OperationToken? = null
    submitReadOnlyDiskOperation(
        OperationTitle.ExfatCheck,
        onToken = { token = it },
    ) { disk, _, _ ->
        val table = usb.partition.PartitionTable.read(disk)
        val index = partitionId.toIntOrNull()
            ?: throw IllegalArgumentException("invalid partition id $partitionId")
        val target = table.partitions.getOrNull(index - 1)
            ?: throw IllegalArgumentException("partition $partitionId no longer exists")
        val partition = usb.partition.VirtualPartition(
            startLba = target.startLba,
            sectorCount = target.sectorCount,
            disk = disk,
        )
        val filesystem = usb.fs.Filesystem.probe(partition)
        require(filesystem == usb.fs.FilesystemId.EXFAT) {
            "partition $partitionId is ${filesystem.name}, not exFAT"
        }
        val result = usb.fs.ExfatFsck.check(partition)
        onIntentDeferred(
            UiIntent.ExfatCheckResulted(
                attachGeneration = attachGeneration,
                deviceIdentity = identity,
                operationToken = requireNotNull(token),
                outcome = ExfatCheckOutcome(
                    partitionId = partitionId,
                    clean = result == usb.fs.ExfatFsck.Result.NoErrors,
                    repaired = false,
                    summary = when (result) {
                        usb.fs.ExfatFsck.Result.NoErrors -> "No errors"
                        usb.fs.ExfatFsck.Result.Corrected -> "Corrected"
                        usb.fs.ExfatFsck.Result.ErrorsLeft -> "Errors remain"
                        usb.fs.ExfatFsck.Result.OperationError -> "Check failed"
                    },
                ),
            ),
        )
        // UI renders the structured outcome; keep the journal line short.
        "exFAT check: ${result.name}"
    }
}

internal fun MainViewModel.runSelfTest() {
    if (state.operation?.state == OperationState.Queued || state.operation?.state == OperationState.Running) return
    val dev = attachedDevice
    val mgr = usbManager
    if (dev != null && mgr != null && state.presence == DevicePresence.Ready) {
        submitReadOnlyDiskOperation(OperationTitle.SelfTest, cancelable = false) { disk, _, _ ->
            val report = usb.diagnostics.SelfTestRunner.runAll(disk)
            check(report.allPassed) { report.summary() }
            report.summary()
        }
    } else {
        val token = nextOperationToken()
        val selfTestGeneration = attachmentSnapshot().generation
        scope.launch {
            onIntent(
                UiIntent.OperationBegan(
                    OperationProgress(
                        state = OperationState.Queued,
                        title = OperationTitle.SelfTestRunning,
                        token = token,
                        cancelable = false,
                    ),
                ),
            )
            try {
                onIntent(
                    UiIntent.OperationUpdated(
                        OperationProgress(
                            state = OperationState.Running,
                            title = OperationTitle.SelfTest,
                            token = token,
                            cancelable = false,
                        ),
                    ),
                )
                val report = withContext(Dispatchers.Default) {
                    usb.diagnostics.SelfTestRunner.runAll(disk = null)
                }
                val summary = report.summary()
                val targetState = if (report.allPassed) OperationState.Completed else OperationState.Failed
                onIntent(
                    UiIntent.OperationUpdated(
                        OperationProgress(
                            state = targetState,
                            title = OperationTitle.SelfTest,
                            token = token,
                            resultMessage = summary,
                            cancelable = false,
                        ),
                    ),
                )
                if (state.operation?.token == token &&
                    attachmentSnapshot().generation == selfTestGeneration
                ) onIntent(UiIntent.Status(UiMessage.Raw(summary)))
            } catch (t: Throwable) {
                onIntent(
                    UiIntent.OperationUpdated(
                        OperationProgress(
                            state = OperationState.Failed,
                            title = OperationTitle.SelfTest,
                            token = token,
                            failure = t.toOperationFailure(),
                            cancelable = false,
                        ),
                    ),
                )
            }
        }
    }
}
