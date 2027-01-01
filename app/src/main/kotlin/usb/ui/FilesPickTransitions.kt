package usb.ui

/**
 * Pure transitions of the shared Files picker: the install image, a raw-write source and a
 * Ventoy config file all browse through one session. [UiReducer.reduce] stays the only
 * entry point; this object holds no state and performs no I/O.
 *
 * A [FilesPickMode] pins identity, attach generation, partition and geometry at Begin.
 * Every exit replaces the session id, so a late SAF or copy result can never join the next
 * session, and a pin that no longer matches aborts without writing.
 */
internal object FilesPickTransitions {
    fun begin(state: AppUiState, intent: UiIntent.BeginFilesPick): ReduceResult {
        if (state.filesPickMode != null) {
            return ReduceResult(
                state.withStatus(UiMessage.Key(UiMessageKey.FilesPickActive)),
            )
        }
        if (!state.actionsEnabled) {
            return ReduceResult(state.withStatus(UiReducer.presenceMessage(state.presence)))
        }
        if (state.pendingDecision is PendingDecision.IsoOverwrite ||
            state.isoImportSafInFlight != null ||
            state.isoImportUsbInFlight != null
        ) {
            return ReduceResult(
                state.withStatus(UiMessage.Key(UiMessageKey.WaitForOperation)),
            )
        }
        val device =
            state.device
                ?: return ReduceResult(
                    state.withStatus(UiReducer.presenceMessage(state.presence)),
                )
        if (intent.expectedIdentity != null || intent.expectedAttachGeneration != null) {
            if (device.identity != intent.expectedIdentity ||
                device.attachGeneration != intent.expectedAttachGeneration
            ) {
                return ReduceResult(state.withStatus(UiMessage.Key(UiMessageKey.TargetChanged)))
            }
        }
        val explicit = intent.partitionId
        val partition =
            when {
                explicit != null -> state.filesVolumes.firstOrNull { it.id == explicit }
                // Raw write must never pin the synthetic whole-disk files volume.
                intent.purpose == FilesPickPurpose.RawSource -> state.selectedPartition()
                else -> state.ventoyDataPartition()
            }
        val path = safePickPath(intent.initialPath)
        return when {
            partition == null ->
                ReduceResult(
                    state.withStatus(UiMessage.Key(
                                if (intent.purpose == FilesPickPurpose.RawSource) {
                                    UiMessageKey.SelectPartitionFirst
                                } else {
                                    UiMessageKey.VentoyDataPartitionMissing
                                },
                            )),
                )
            partition.startLba == null || partition.sectorCount == null ->
                ReduceResult(
                    state.withStatus(UiMessage.Key(UiMessageKey.PartitionGeometryUnknown)),
                )
            intent.purpose == FilesPickPurpose.WindowsImage && partition.readOnly ->
                ReduceResult(
                    state.withStatus(UiReducer.message(UiMessageKey.ReadOnlyPartition, partition.name)),
                )
            path == null ->
                ReduceResult(
                    state.withStatus(UiMessage.Key(UiMessageKey.FilesPickTargetInvalid)),
                )
            else -> {
                val session = newFilesPickSession()
                val mode =
                    FilesPickMode(
                        sessionId = session,
                        purpose = intent.purpose,
                        launchSource = intent.launchSource,
                        returnTab = intent.returnTab,
                        target = intent.target,
                        identity = device.identity,
                        attachGeneration = device.attachGeneration,
                        partitionId = partition.id,
                        startLba = partition.startLba,
                        sectorCount = partition.sectorCount,
                    )
                ReduceResult(
                    state.copy(
                        pendingFilesPickPartitionId = null,
                        tab = ShellTab.Files,
                        filesPickSession = session,
                        filesPickMode = mode,
                        selectedPartitionId = partition.id,
                        deferredIsoImport = null,
                        isoImportError = null,
                        isoImportSafInFlight = null,
                        isoImportGeneration = state.isoImportGeneration + 1,
                        filesScreen = state.filesScreen.copy(
                            currentPath = path,
                            files = emptyList(),
                            filesListingState = FilesListingState.Loading,
                            filesFailure = null,
                            filePreview = null,
                            filesListGeneration = state.filesScreen.filesListGeneration + 1L,
                            selection = FilesSelection(
                                directory = path,
                                identity = device.identity,
                                attachGeneration = device.attachGeneration,
                                partitionId = partition.id,
                                startLba = partition.startLba,
                                sectorCount = partition.sectorCount,
                                // A parked batch conflict belongs to the host, not this
                                // screen; carrying it keeps its dialog reachable.
                                conflict = state.filesScreen.selection.conflict,
                            ),
                        )
                    ),
                    effects = buildList {
                        add(UiEffect.LoadFiles(path = path))
                        if (intent.launchSource == FilesPickLaunchSource.Phone &&
                            intent.purpose == FilesPickPurpose.WindowsImage
                        ) {
                            add(
                                UiEffect.LaunchWindowsImport(
                                    directory = path,
                                    pickSessionId = session,
                                    identity = device.identity,
                                    attachGeneration = device.attachGeneration,
                                    partitionId = partition.id,
                                    startLba = requireNotNull(partition.startLba),
                                    sectorCount = requireNotNull(partition.sectorCount),
                                ),
                            )
                        }
                    },
                )
            }
        }
    }
    fun selectPartition(state: AppUiState, partitionId: String): ReduceResult =
        selectPartition(state, partitionId, confirmed = false)

    /**
     * The user confirmed abandoning the active inspection/copy for [pendingFilesPickPartitionId].
     * Answering always clears the request, even when the target stopped being selectable
     * while the dialog was open; the switch itself revalidates pin, geometry and support.
     */
    fun confirmPendingPartitionSwitch(state: AppUiState): ReduceResult {
        val pendingId = state.pendingFilesPickPartitionId ?: return ReduceResult(state)
        val answered = state.copy(pendingFilesPickPartitionId = null)
        if (state.filesPickMode == null) return ReduceResult(answered)
        return selectPartition(answered, pendingId, confirmed = true)
    }

    /** Declining keeps the pinned volume and the active work; only the request is dropped. */
    fun dismissPendingPartitionSwitch(state: AppUiState): ReduceResult =
        if (state.pendingFilesPickPartitionId == null) {
            ReduceResult(state)
        } else {
            ReduceResult(state.copy(pendingFilesPickPartitionId = null))
        }

    private fun selectPartition(
        state: AppUiState,
        partitionId: String,
        confirmed: Boolean,
    ): ReduceResult {
        val mode = state.filesPickMode ?: return ReduceResult(state)
        if (!mode.matches(state)) return abortPinLost(state)
        val partition = state.filesVolumes.firstOrNull { it.id == partitionId }
            ?: return ReduceResult(state.withStatus(UiMessage.Key(UiMessageKey.FilesPickTargetInvalid)))
        if (partition.startLba == null || partition.sectorCount == null) {
            return ReduceResult(state.withStatus(UiMessage.Key(UiMessageKey.PartitionGeometryUnknown)))
        }
        // Unsupported volumes are refused up front, not after browsing them: every
        // non-raw purpose confirms only on the writable Ventoy data partition (the
        // same rule confirmFile/confirmFolder enforce), so VTOYEFI and any other
        // partition can never be pinned here. A raw source may sit on any real
        // partition, EFI included, but never on the synthetic whole-disk volume.
        val unsupported =
            if (mode.purpose == FilesPickPurpose.RawSource) {
                partition.wholeDisk
            } else {
                partition.id != "1" || partition.readOnly || partition.isEfiType ||
                    partition.isVtoyEfiRole || partition.wholeDisk
            }
        if (unsupported) {
            return ReduceResult(
                state.withStatus(
                    UiMessage.Key(
                        if (mode.purpose == FilesPickPurpose.RawSource) {
                            UiMessageKey.FilesPickTargetInvalid
                        } else {
                            UiMessageKey.VentoyDataPartitionRequired
                        },
                    ),
                ),
            )
        }
        if (partition.id == mode.partitionId) {
            // Reselecting the pinned volume answers a pending switch dialog with "stay".
            return if (state.pendingFilesPickPartitionId == null) {
                ReduceResult(state)
            } else {
                ReduceResult(state.copy(pendingFilesPickPartitionId = null))
            }
        }
        val hostInspection = state.isoImportSafInFlight != null || state.isoImportUsbInFlight != null
        val activeCopy =
            state.operation?.state == OperationState.Running ||
                state.operation?.state == OperationState.Queued
        if (!confirmed && (hostInspection || activeCopy) &&
            state.pendingDecision == null && state.deviceReady
        ) {
            // Switching now would silently cancel the inspection/copy below. Park the
            // request instead: no repin, no cancel effects, pinned volume untouched.
            return ReduceResult(
                state.copy(pendingFilesPickPartitionId = partition.id).withStatus(null),
            )
        }
        if (!confirmed && !state.actionsEnabled) {
            return ReduceResult(state.withStatus(UiReducer.presenceMessage(state.presence)))
        }
        val session = newFilesPickSession()
        return ReduceResult(
            state.copy(
                pendingFilesPickPartitionId = null,
                filesPickSession = session,
                filesPickMode = mode.copy(sessionId = session, partitionId = partition.id,
                    startLba = partition.startLba, sectorCount = partition.sectorCount),
                selectedPartitionId = partition.id,
                deferredIsoImport = null,
                isoImportError = null,
                isoImportSafInFlight = null,
                isoImportGeneration = state.isoImportGeneration + 1,
                filesScreen = state.filesScreen.copy(
                    currentPath = "/",
                    files = emptyList(),
                    filesFailure = null,
                    filesListGeneration = state.filesScreen.filesListGeneration + 1L,
                    filesListingState = FilesListingState.Loading,
                    selection = FilesSelection(
                        directory = "/",
                        identity = mode.identity,
                        attachGeneration = mode.attachGeneration,
                        partitionId = partition.id,
                        startLba = partition.startLba,
                        sectorCount = partition.sectorCount,
                    ),
                )
            ).withoutDecisionIf { it is PendingDecision.IsoOverwrite }.withStatus(null),
            effects = buildList {
                add(UiEffect.CancelPendingWindowsImport(mode.sessionId))
                if (hostInspection) add(UiEffect.CancelIsoImportInspection)
                add(UiEffect.LoadFiles(path = "/"))
            },
        )
    }


    fun cancel(state: AppUiState): ReduceResult {
        val mode =
            state.filesPickMode
                ?: return ReduceResult(state)
        val blocked = filesPickExitBlock(state)
        if (blocked != null) {
            return ReduceResult(state.withStatus(blocked))
        }
        val hostInspection =
            state.isoImportSafInFlight != null || state.isoImportUsbInFlight != null
        return settleListingAfterExit(
            ReduceResult(
                clearNames(state).copy(
                    pendingFilesPickPartitionId = null,
                    tab = mode.returnTab,
                    filesPickSession = newFilesPickSession(),
                    filesPickMode = null,
                    deferredIsoImport = null,
                    isoImportError = null,
                    isoImportSafInFlight = null,
                    // The USB guard ends only when the host reports the closed disk (Finished).
                    isoImportGeneration = state.isoImportGeneration + 1,
                ).withoutDecisionIf { it is PendingDecision.IsoOverwrite }.withStatus(if (hostInspection) {
                            UiMessage.Key(UiMessageKey.ImportInspectionCancelling)
                        } else {
                            null
                        }),
                effects =
                    buildList {
                        if (hostInspection) add(UiEffect.CancelIsoImportInspection)
                        add(UiEffect.CancelPendingWindowsImport(mode.sessionId))
                    },
            )
        )
    }

    /** Drop the pick row when the session ends so the browser never inherits a tick. */
    private fun clearNames(state: AppUiState): AppUiState =
        state.copy(
            filesScreen = state.filesScreen.copy(
                selection = state.filesScreen.selection.copy(names = emptySet()),
            ),
        )

    /** The pin no longer names the live attachment/partition: close it, write nothing. */
    fun abortPinLost(state: AppUiState): ReduceResult {
        val mode =
            state.filesPickMode
                ?: return ReduceResult(state)
        val hostInspection =
            state.isoImportSafInFlight != null || state.isoImportUsbInFlight != null
        return settleListingAfterExit(
            ReduceResult(
                clearNames(state).copy(
                    pendingFilesPickPartitionId = null,
                    tab = mode.returnTab,
                    filesPickSession = newFilesPickSession(),
                    filesPickMode = null,
                    deferredIsoImport = null,
                    isoImportError = null,
                    isoImportSafInFlight = null,
                    isoImportGeneration = state.isoImportGeneration + 1,
                ).withoutDecisionIf { it is PendingDecision.IsoOverwrite }
                    .withStatus(UiMessage.Key(UiMessageKey.FilesPickTargetInvalid)),
                effects =
                    buildList {
                        if (hostInspection) add(UiEffect.CancelIsoImportInspection)
                        add(UiEffect.CancelPendingWindowsImport(mode.sessionId))
                    },
            )
        )
    }

    /**
     * A pick may abort while its own root listing is still marked Loading. Leaving that
     * marker behind makes the next Files entry skip reloading (it only reloads a non-Loading
     * browse state) and show an endless spinner. Restart from root when Files is visible,
     * otherwise invalidate to Stale so the next entry reloads.
     */
    private fun settleListingAfterExit(result: ReduceResult): ReduceResult {
        val state = result.state
        if (state.filesScreen.filesListingState != FilesListingState.Loading) return result
        val next =
            if (state.tab == ShellTab.Files && state.actionsEnabled) {
                OperationReducer.filesReload(state)
            } else {
                ReduceResult(
                    state.copy(
                        filesScreen = state.filesScreen.copy(
                            filesListingState = FilesListingState.Stale,
                        )
                    )
                )
            }
        return ReduceResult(next.state, result.effects + next.effects)
    }

    fun confirmFile(state: AppUiState, name: String): ReduceResult {
        val mode =
            state.filesPickMode
                ?: return ReduceResult(state)
        if (mode.target != FilesPickTarget.File) {
            return ReduceResult(
                state.withStatus(UiMessage.Key(UiMessageKey.FilesPickTargetInvalid)),
            )
        }
        if (!mode.matches(state)) return abortPinLost(state)
        if (!state.actionsEnabled) {
            return ReduceResult(state.withStatus(UiReducer.presenceMessage(state.presence)))
        }
        // A stale or failed listing cannot confirm a row; Loaded includes valid empty folders.
        if (state.filesScreen.filesListingState != FilesListingState.Loaded) {
            return ReduceResult(
                state.withStatus(UiMessage.Key(UiMessageKey.FilesPickTargetInvalid)),
            )
        }
        val entry = state.filesScreen.files.firstOrNull { it.name == name && !it.isDirectory }
        if (entry == null) {
            return ReduceResult(
                state.withStatus(UiMessage.Key(UiMessageKey.FilesPickTargetInvalid)),
            )
        }
        if (mode.purpose != FilesPickPurpose.RawSource && mode.partitionId != "1") {
            return ReduceResult(state.withStatus(UiMessage.Key(UiMessageKey.VentoyDataPartitionRequired)))
        }
        // Derive the confirmed result from the shared selection, but keep the intent's
        // name authoritative: a direct caller may confirm without a UI tick, and the
        // entry above was revalidated against the live listing.
        val selected = state.filesScreen.selection
            .let {
                if (it.directory != state.filesScreen.currentPath) {
                    it.copy(directory = state.filesScreen.currentPath, names = emptySet())
                } else {
                    it
                }
            }
            .let { if (entry.name in it.names) it else it.copy(names = setOf(entry.name)) }
        val selection = selected.toPickSelection(mode, entry)
        if (selection == null) {
            return ReduceResult(
                state.withStatus(UiMessage.Key(UiMessageKey.FilesPickTargetInvalid)),
            )
        }
        if (mode.purpose == FilesPickPurpose.RawSource) {
            val device =
                state.device
                    ?: return abortPinLost(state)
            val binding =
                PartitionBinding(
                    device = device,
                    partitionId = mode.partitionId,
                    startLba = mode.startLba,
                    sectorCount = mode.sectorCount,
                )
            return finishFilesPick(
                state = state,
                mode = mode,
                selection = selection,
                status = UiMessage.Key(UiMessageKey.StagingFile, listOf(entry.name)),
                effect =
                    UiEffect.StageUsbImageForRawWrite(
                        path = state.filesScreen.currentPath,
                        name = entry.name,
                        binding = binding,
                    ),
            )
        }
        return finishFilesPick(state, mode, selection)
    }

    fun confirmFolder(state: AppUiState): ReduceResult {
        val mode =
            state.filesPickMode
                ?: return ReduceResult(state)
        if (mode.target != FilesPickTarget.Folder) {
            return ReduceResult(
                state.withStatus(UiMessage.Key(UiMessageKey.FilesPickTargetInvalid)),
            )
        }
        if (!mode.matches(state)) return abortPinLost(state)
        if (!state.actionsEnabled) {
            return ReduceResult(state.withStatus(UiReducer.presenceMessage(state.presence)))
        }
        val path = safePickPath(state.filesScreen.currentPath)
        if (path == null || state.filesScreen.filesListingState != FilesListingState.Loaded) {
            return ReduceResult(
                state.withStatus(UiMessage.Key(UiMessageKey.FilesPickTargetInvalid)),
            )
        }
        if (mode.purpose != FilesPickPurpose.RawSource && mode.partitionId != "1") {
            return ReduceResult(state.withStatus(UiMessage.Key(UiMessageKey.VentoyDataPartitionRequired)))
        }
        // Folder picks confirm the open directory itself; the row selection (if any) is
        // irrelevant and the shared selection only supplies the directory.
        val selection = state.filesScreen.selection
            .copy(directory = path, names = emptySet())
            .toPickSelection(mode)
        if (selection == null) {
            return ReduceResult(
                state.withStatus(UiMessage.Key(UiMessageKey.FilesPickTargetInvalid)),
            )
        }
        return finishFilesPick(state = state, mode = mode, selection = selection)
    }

    fun copySucceeded(
        state: AppUiState,
        rawPath: String,
        sizeBytes: Long?,
        pickSessionId: String?,
    ): ReduceResult {
        val mode =
            state.filesPickMode
                ?: return ReduceResult(state)
        if (mode.purpose != FilesPickPurpose.WindowsImage ||
            mode.target != FilesPickTarget.File
        ) {
            return ReduceResult(
                state.withStatus(UiMessage.Key(UiMessageKey.FilesPickActive)),
            )
        }
        if (pickSessionId != mode.sessionId) {
            // A copy started by an older session must never select into this one.
            return ReduceResult(
                state.withStatus(UiMessage.Key(UiMessageKey.FilesPickTargetInvalid)),
            )
        }
        if (!mode.matches(state)) return abortPinLost(state)
        val path = safePickPath(rawPath)
        val leaf = path?.substringAfterLast('/').orEmpty()
        if (path == null ||
            leaf.isEmpty() ||
            fatChildPath(state.filesScreen.currentPath, leaf) != path
        ) {
            return ReduceResult(
                state.withStatus(UiMessage.Key(UiMessageKey.FilesPickTargetInvalid)),
            )
        }
        return finishFilesPick(
            state = state,
            mode = mode,
            selection =
                mode.selection(
                    path = path,
                    name = leaf,
                    sizeBytes = sizeBytes?.takeIf { it >= 0L }?.toULong() ?: 0UL,
                    isDirectory = false,
                ),
        )
    }

    /** Results are kept per purpose, so choosing one picker target never erases another. */
    fun clearSelection(state: AppUiState, purpose: FilesPickPurpose?): ReduceResult =
        if (state.filesPickSelections.isEmpty()) {
            ReduceResult(state)
        } else {
            ReduceResult(
                state.copy(
                    filesPickSelections =
                        if (purpose == null) {
                            emptyMap()
                        } else {
                            state.filesPickSelections - purpose
                        },
                ),
            )
        }

    private fun finishFilesPick(
        state: AppUiState,
        mode: FilesPickMode,
        selection: FilesPickSelection,
        status: UiMessage? = null,
        effect: UiEffect? = null,
    ): ReduceResult {
        if (!mode.matches(state)) return abortPinLost(state)
        val hostInspection =
            state.isoImportSafInFlight != null || state.isoImportUsbInFlight != null
        val staleInspection =
            hostInspection ||
                state.pendingDecision is PendingDecision.IsoOverwrite ||
                state.deferredIsoImport != null ||
                state.isoImportError != null
        return ReduceResult(
            clearNames(state).copy(
                pendingFilesPickPartitionId = null,
                tab = mode.returnTab,
                filesPickSession = newFilesPickSession(),
                filesPickMode = null,
                filesPickSelections = state.filesPickSelections + (mode.purpose to selection),
                deferredIsoImport = null,
                isoImportError = null,
                isoImportSafInFlight = null,
                // The USB guard itself is released only by host Finished after disk close.
                isoImportGeneration =
                    if (staleInspection) {
                        state.isoImportGeneration + 1
                    } else {
                        state.isoImportGeneration
                    },
            ).withStatus(status),
            effects =
                buildList {
                    effect?.let(::add)
                    if (hostInspection) add(UiEffect.CancelIsoImportInspection)
                },
        )
    }
}

/**
 * A picker may not disappear under a running/queued operation or a destructive
 * confirmation: the copy progress and its outcome must stay visible.
 */
internal fun filesPickExitBlock(state: AppUiState): UiMessage? =
    when {
        state.operation?.state == OperationState.Running ||
            state.operation?.state == OperationState.Queued ->
            UiMessage.Key(UiMessageKey.WaitForOperation)
        state.hasPendingDecision -> UiMessage.Key(UiMessageKey.WaitForOperation)
        else -> null
    }

/**
 * UUID rather than a process counter: a SAF result can survive process death, while a
 * new process would restart a counter and accidentally reuse its token.
 *
 * Deliberately the only non-deterministic value in a pick state transition: tests must
 * assert token equality/inequality or pinned fields, never a concrete UUID. Everything
 * else (path, identity, geometry, selection) stays reproducible.
 */
internal fun newFilesPickSession(): String = java.util.UUID.randomUUID().toString()

/**
 * Paths are absolute on the pinned partition. `.`/`..` and NUL are refused so a picker
 * cannot climb out of the listed folder even if an intent is forged.
 */
internal fun safePickPath(path: String): String? {
    if ('\u0000' in path) return null
    val normalized = normalizeFatPath(path)
    val segments = normalized.split('/').filter { it.isNotEmpty() }
    if (segments.any { it == "." || it == ".." }) return null
    return normalized
}
