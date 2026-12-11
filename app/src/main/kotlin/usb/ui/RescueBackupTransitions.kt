package usb.ui

import usb.operation.DestructiveConfirmation

/**
 * Pure transitions of the Rescue/Backup screen: chosen archive and map files, plus the
 * read-only disk work behind them. [UiReducer.reduce] stays the only entry point; this
 * object holds no state and performs no I/O.
 */
internal object RescueBackupTransitions {
    fun setBackupFolder(state: AppUiState, intent: UiIntent.SetBackupFolder): ReduceResult =
        ReduceResult(
            state.copy(
                backupFolderUri = intent.uri,
                backupFolderName = intent.name,
                backupFolderUsable = intent.uri != null && intent.usable,
            ).withStatus(when {
                        intent.uri == null -> UiMessage.Key(UiMessageKey.ChooseBackupFolder)
                        intent.usable -> UiReducer.message(
                            UiMessageKey.BackupFolderReady,
                            intent.name ?: normalizedRestorePath(intent.uri.orEmpty()),
                        )
                        else -> UiMessage.Key(UiMessageKey.BackupFolderPermissionLost)
                    }),
        )

    fun setBackupFile(state: AppUiState, intent: UiIntent.SetBackupFile): ReduceResult {
        return if (intent.requestId < state.backupSelectionGeneration) {
            ReduceResult(state)
        } else {
            val clearConfirm =
                state.pendingConfirmation?.action == DestructiveAction.GPT_RESTORE
            val inspection = intent.inspection?.takeIf { it.uri == intent.uri }
            ReduceResult(
                state.copy(
                    backupUri = intent.uri,
                    backupInspection = inspection,
                    backupSelectionGeneration = intent.requestId,
                    pendingConfirmation =
                        if (clearConfirm) null else state.pendingConfirmation,
                ).withStatus(when {
                            intent.uri == null -> UiMessage.Key(UiMessageKey.BackupCleared)
                            inspection?.failure != null -> UiMessage.Failure(inspection.failure!!)
                            inspection != null && inspection.error != null -> UiReducer.message(
                                UiMessageKey.SourceInspectionRejected,
                                inspection.displayName,
                                inspection.error!!,
                            )
                            else -> UiReducer.message(
                                UiMessageKey.BackupReady,
                                DestructiveConfirmation.displayLabel(intent.uri).orEmpty(),
                            )
                        }),
            )
        }
    }

    fun startReadScan(state: AppUiState): ReduceResult =
        nonDestructiveEffect(state, UiEffect.ReadScan)

    fun startSmartRead(state: AppUiState): ReduceResult =
        if (!state.actionsEnabled) {
            ReduceResult(state.withStatus(UiReducer.presenceMessage(state.presence)))
        } else {
            ReduceResult(
                state.withStatus(UiMessage.Key(UiMessageKey.SmartReadStarting)),
                effects = listOf(UiEffect.SmartRead),
            )
        }



    fun startRescueBackup(state: AppUiState): ReduceResult =
        createBackupEffect(state, UiEffect.RescueBackup)

    fun captureGptBackup(state: AppUiState): ReduceResult =
        createBackupEffect(state, UiEffect.CaptureGptBackup)

    fun setRescueImage(state: AppUiState, intent: UiIntent.SetRescueImage): ReduceResult {
        return if (intent.requestId < state.rescueImageSelectionGeneration) {
            ReduceResult(state)
        } else {
            val clearConfirm =
                state.pendingConfirmation?.action == DestructiveAction.RESCUE_RESTORE
            ReduceResult(
                state.copy(
                    rescueImageUri = intent.uri,
                    rescueImageInspection =
                        intent.inspection?.takeIf { it.uri == intent.uri },
                    rescueImageSelectionGeneration = intent.requestId,
                    pendingConfirmation =
                        if (clearConfirm) null else state.pendingConfirmation,
                ).withStatus(if (intent.uri == null) {
                            UiMessage.Key(UiMessageKey.RescueImageCleared)
                        } else {
                            UiReducer.message(
                                UiMessageKey.RescueImageReady,
                                DestructiveConfirmation.displayLabel(intent.uri).orEmpty(),
                            )
                        }),
            )
        }
    }

    fun setRescueMap(state: AppUiState, intent: UiIntent.SetRescueMap): ReduceResult {
        return if (intent.requestId < state.rescueMapSelectionGeneration) {
            ReduceResult(state)
        } else {
            val clearConfirm =
                state.pendingConfirmation?.action == DestructiveAction.RESCUE_RESTORE
            val inspection = intent.inspection?.takeIf { it.uri == intent.uri }
            ReduceResult(
                state.copy(
                    rescueMapUri = intent.uri,
                    rescueMapInspection = inspection,
                    rescueMapSelectionGeneration = intent.requestId,
                    pendingConfirmation =
                        if (clearConfirm) null else state.pendingConfirmation,
                ).withStatus(when {
                            intent.uri == null -> UiMessage.Key(UiMessageKey.RescueMapCleared)
                            inspection?.failure != null -> UiMessage.Failure(inspection.failure!!)
                            inspection != null && inspection.error != null -> UiReducer.message(
                                UiMessageKey.SourceInspectionRejected,
                                inspection.displayName,
                                inspection.error!!,
                            )
                            else -> UiReducer.message(
                                UiMessageKey.RescueMapReady,
                                DestructiveConfirmation.displayLabel(intent.uri).orEmpty(),
                            )
                        }),
            )
        }
    }

    /**
     * Rescue image and GPT copy write into the shared backup tree. [backupFolderUsable] is
     * only the UI/reducer snapshot; the Activity still verifies the live grant before I/O.
     * Restore, wipe, and other folder-free work stay on [nonDestructiveEffect].
     */
    private fun createBackupEffect(state: AppUiState, effect: UiEffect): ReduceResult {
        if (!state.actionsEnabled) {
            return ReduceResult(state.withStatus(UiReducer.presenceMessage(state.presence)))
        }
        if (!state.backupFolderUsable) {
            return ReduceResult(
                state.withStatus(UiMessage.Key(UiMessageKey.ChooseBackupFolder)),
            )
        }
        return ReduceResult(state, effects = listOf(effect))
    }

    /** Read-only disk work still needs a ready device; otherwise report why nothing ran. */
    private fun nonDestructiveEffect(state: AppUiState, effect: UiEffect): ReduceResult =
        if (!state.actionsEnabled) {
            ReduceResult(state.withStatus(UiReducer.presenceMessage(state.presence)))
        } else {
            ReduceResult(state, effects = listOf(effect))
        }
}
