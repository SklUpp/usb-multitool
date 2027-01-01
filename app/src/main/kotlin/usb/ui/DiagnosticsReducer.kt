package usb.ui


import usb.service.OperationToken

/**
 * Feature reducer extracted from [UiReducer]; behavior preserved verbatim.
 */
internal object DiagnosticsReducer {
    /** Blocking reason for a check/repair target, or null when the request is valid. */
    private fun exfatCheckProblem(state: AppUiState, partitionId: String): UiMessage? {
        if (!state.actionsEnabled) return UiReducer.presenceMessage(state.presence)
        val partition = state.partitions.firstOrNull { it.id == partitionId }
            ?: return UiMessage.Key(UiMessageKey.SelectPartitionFirst)
        if (partition.filesystemId != usb.fs.FilesystemId.EXFAT) {
            return UiMessage.Key(UiMessageKey.ExfatPartitionRequired)
        }
        return null
    }

    /** Outcomes from a previous attachment or a different operation are never applied. */
    private fun resultBelongsToActiveOperation(
        state: AppUiState,
        attachGeneration: Long,
        deviceIdentity: String?,
        operationToken: OperationToken,
    ): Boolean {
        val device = state.device ?: return false
        if (device.attachGeneration != attachGeneration) return false
        if (device.identity != deviceIdentity) return false
        // A dismissed operation must never accept its late result: require the exact token.
        val operation = state.operation ?: return false
        return operation.token == operationToken
    }

    fun reduce(state: AppUiState, intent: UiIntent): ReduceResult? = when (intent) {
        is UiIntent.SetBackupFolder ->
            RescueBackupTransitions.setBackupFolder(state, intent)
        is UiIntent.SetBackupFile ->
            RescueBackupTransitions.setBackupFile(state, intent)
        UiIntent.StartReadScan -> RescueBackupTransitions.startReadScan(state)
        UiIntent.StartSmartRead -> RescueBackupTransitions.startSmartRead(state)

        is UiIntent.RunExfatCheck ->
            exfatCheckProblem(state, intent.partitionId)?.let { ReduceResult(state.withStatus(it)) }
                ?: ReduceResult(
                    // Keep the previous outcome until the fresh result replaces it: a
                    // failed or cancelled check must not erase the last known verdict.
                    state,
                    effects = listOf(UiEffect.RunExfatCheck(intent.partitionId)),
                )

        is UiIntent.ExfatCheckResulted ->
            if (!resultBelongsToActiveOperation(
                    state,
                    intent.attachGeneration,
                    intent.deviceIdentity,
                    intent.operationToken,
                )
            ) {
                ReduceResult(state)
            } else {
                ReduceResult(state.copy(exfatCheckOutcome = intent.outcome))
            }

        is UiIntent.RequestExfatRepair -> {
            val device = state.device
            val problem = exfatCheckProblem(state, intent.partitionId)
            if (device == null || !state.actionsEnabled) {
                ReduceResult(state.withStatus(UiReducer.presenceMessage(state.presence)))
            } else if (problem != null) {
                ReduceResult(state.withStatus(problem))
            } else if (
                state.exfatCheckOutcome
                    ?.takeIf { it.partitionId == intent.partitionId }
                    ?.let { it.clean || it.repaired } != false
            ) {
                // Only a fresh dirty check for this exact partition justifies a repair:
                // a clean or completed-repair outcome, another partition's outcome, or
                // no outcome at all refuses here and stays visible unchanged.
                ReduceResult(state.withStatus(UiMessage.Key(UiMessageKey.ExfatCheckRequired)))
            } else {
                val target = state.partitions.first { it.id == intent.partitionId }
                val protection = when {
                    state.partitionTableAmbiguous ->
                        UiMessage.Key(UiMessageKey.PartitionTableAmbiguous)
                    !state.isEfiWriteAllowed(target) ->
                        UiReducer.message(UiMessageKey.ReadOnlyPartition, target.name)
                    else -> null
                }
                if (protection != null) {
                    ReduceResult(state.withStatus(protection))
                } else {
                    // Keep the check outcome while the confirmation is open: Cancel must
                    // return to the same "Repair" decision instead of forcing a new fsck.
                    // The outcome is dropped only when the repair actually starts.
                    ReduceResult(
                        state.withDecision(PendingDecision.Destructive(DestructiveConfirmation.request(
                                device = device,
                                action = DestructiveAction.EXFAT_REPAIR,
                                targetPartitionName = target.name,
                                target = target,
                            ),
                        )).withStatus(null),
                    )
                }
            }
        }

        UiIntent.RequestF3Probe -> {
            val device = state.device
            if (device == null || !state.actionsEnabled) {
                ReduceResult(state.withStatus(UiReducer.presenceMessage(state.presence)))
            } else {
                ReduceResult(
                    state.copy(
                        f3Result = null,
                    ).withDecision(PendingDecision.Destructive(DestructiveConfirmation.request(
                            device = device,
                            action = DestructiveAction.F3_CAPACITY_PROBE,
                        )),
                    ).withStatus(null),
                )
            }
        }

        is UiIntent.F3ProbeResulted ->
            if (!resultBelongsToActiveOperation(
                    state,
                    intent.attachGeneration,
                    intent.deviceIdentity,
                    intent.operationToken,
                )
            ) {
                ReduceResult(state)
            } else {
                ReduceResult(state.copy(f3Result = intent.outcome))
            }

        UiIntent.StartRescueBackup -> RescueBackupTransitions.startRescueBackup(state)
        UiIntent.CaptureGptBackup -> RescueBackupTransitions.captureGptBackup(state)

        UiIntent.RunSelfTest ->
            if (state.operation?.state == OperationState.Queued || state.operation?.state == OperationState.Running) {
                ReduceResult(state.withStatus(UiMessage.Key(UiMessageKey.OperationInProgress)))
            } else {
                ReduceResult(
                    state.withStatus(UiMessage.Key(UiMessageKey.SelfTestStarting)),
                    effects = listOf(UiEffect.RunSelfTest),
                )
            }

        is UiIntent.SetRescueArchiveTree ->
            ReduceResult(state.copy(rescueArchiveTreeUri = intent.treeUri))
        UiIntent.ResetRescueSelection -> ReduceResult(
            state.copy(
                rescueArchiveTreeUri = null,
                rescueImageUri = null,
                rescueImageInspection = null,
                rescueMapUri = null,
                rescueMapInspection = null,
            ).withoutDecision(),
        )
        UiIntent.ResetGptSelection -> ReduceResult(
            state.copy(
                backupUri = null,
                backupInspection = null,
            ).withoutDecision(),
        )
        is UiIntent.SetRescueImage ->
            RescueBackupTransitions.setRescueImage(state, intent)
        is UiIntent.SetRescueMap ->
            RescueBackupTransitions.setRescueMap(state, intent)

        else -> null
    }

    /**
     * Refuse the destructive GPT confirmation when the selected file failed bounded
     * validation or no longer matches the live geometry. A missing inspection is treated
     * as unavailable, not as a pass; the restore path still revalidates against the disk.
     */
    internal fun gptRestoreInspectionProblem(state: AppUiState): UiMessage? {
        val uri = state.backupUri ?: return null
        val inspection = state.backupInspection?.takeIf { it.uri == uri } ?: return null
        inspection.error?.let {
            return UiMessage.Key(
                UiMessageKey.SourceInspectionRejected,
                listOf(inspection.displayName, it),
            )
        }
        val summary = inspection.summary
            ?: return UiMessage.Key(
                UiMessageKey.SourceInspectionRejected,
                listOf(inspection.displayName, "backup details unavailable"),
            )
        if (summary.sectorSize != state.diskSectorSize) {
            return UiMessage.Key(
                UiMessageKey.GptBackupSectorSizeMismatch,
                listOf(summary.sectorSize.toString(), state.diskSectorSize.toString()),
            )
        }
        val liveSectors = liveSectorCount(state) ?: return null
        if (summary.originalSectorCount != liveSectors) {
            return UiMessage.Key(
                UiMessageKey.GptBackupDiskMismatch,
                listOf(summary.originalSectorCount.toString(), liveSectors.toString()),
            )
        }
        return null
    }

    /**
     * Refuse the destructive rescue confirmation when a bounded inspection failed or the
     * map cannot apply to the live disk. A raw ISO/IMG is a stream prefix: a known size
     * shorter than map sectors × sector size is blocked, extra trailing bytes are allowed.
     * Compressed sources never compare their stored (encoded) size. Overflow of
     * sectors × sector size is refused. This proves geometry agreement, never physical
     * media integrity.
     */
    internal fun rescueRestoreInspectionProblem(state: AppUiState): UiMessage? {
        val imageUri = state.rescueImageUri ?: return null
        val mapUri = state.rescueMapUri ?: return null
        val image = state.rescueImageInspection?.takeIf { it.uri == imageUri }
        val map = state.rescueMapInspection?.takeIf { it.uri == mapUri }
        if (image == null && map == null) return null
        map?.error?.let {
            return UiMessage.Key(
                UiMessageKey.SourceInspectionRejected,
                listOf(map.displayName, it),
            )
        }
        val summary = map?.summary
            ?: return map?.let {
                UiMessage.Key(
                    UiMessageKey.SourceInspectionRejected,
                    listOf(it.displayName, "map details unavailable"),
                )
            }
        if (summary.kind == usb.diagnostics.MapKind.COPY && summary.nonTriedSectors > 0UL) {
            return UiMessage.Key(
                UiMessageKey.RescueMapPartialCopy,
                listOf(summary.nonTriedSectors.toString()),
            )
        }
        val mapSectorSize = summary.sectorSize
            ?: return UiMessage.Key(UiMessageKey.RescueMapSectorSizeUnknown)
        if (mapSectorSize != state.diskSectorSize) {
            return UiMessage.Key(
                UiMessageKey.RescueMapSectorSizeMismatch,
                listOf(mapSectorSize.toString(), state.diskSectorSize.toString()),
            )
        }
        liveSectorCount(state)?.let { live ->
            if (summary.sectorCount > live) {
                return UiMessage.Key(
                    UiMessageKey.RescueMapDiskTooSmall,
                    listOf(summary.sectorCount.toString(), live.toString()),
                )
            }
        }
        // Magic decides raw vs compressed before SIZE is used. Compressed sources are
        // decoded by the stream; a raw image may be longer than the map requirement
        // (restore reads only mapped sectors), but must never be shorter.
        val sectorSize = summary.sectorSize ?: state.diskSectorSize.takeIf { it > 0 }
        if (sectorSize != null) {
            val actual = image?.sizeBytes?.takeIf { it >= 0L }
            when (rescueImageLengthIssue(actual, summary.sectorCount, sectorSize, image?.format)) {
                RescueImageLengthIssue.SHORT ->
                    return UiMessage.Key(
                        UiMessageKey.RescueMapImageTooShort,
                        listOf(
                            actual.toString(),
                            usb.diagnostics.BackupArchive.expectedImageBytes(
                                summary.sectorCount,
                                sectorSize,
                            ).toString(),
                        ),
                    )
                RescueImageLengthIssue.OVERFLOW ->
                    return UiMessage.Key(UiMessageKey.RescueMapImageGeometryOverflow)
                null -> Unit
            }
        }
        // A COPY map's identity is the source disk. Restoring onto a replacement disk is
        // the primary disaster-recovery path and RescueRestorePrep pins the destination,
        // discards inherited progress when identity differs, and rewrites all sectors.
        // The confirmation shows the source identity difference instead of blocking.
        return null
    }

    /** Live sector count when the attachment exposes it; null keeps the check unavailable. */
    internal fun liveSectorCount(state: AppUiState): ULong? {
        state.rawGeometry?.diskSectorCount?.let { return it }
        val capacity = state.device?.capacityBytes ?: return null
        val sectorSize = state.diskSectorSize
        if (capacity == 0UL || sectorSize <= 0) return null
        return capacity / sectorSize.toULong()
    }
}
