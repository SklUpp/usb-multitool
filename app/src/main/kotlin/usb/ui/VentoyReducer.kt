package usb.ui


import usb.ventoy.Autounattend
import usb.ventoy.AutounattendParams
import usb.ventoy.AutounattendProblem
import usb.ventoy.AutounattendState
import usb.ventoy.XmlFieldIntent
import usb.ventoy.DiskLayout
import usb.ventoy.VentoyControlCatalog
import usb.ventoy.VentoyControlSetting
import usb.ventoy.XmlPath
import usb.ventoy.normalizeVentoyFilePath
import usb.ventoy.autounattendPlanSha256
import usb.ventoy.diskLayoutInstallTargetPartitionId
import usb.ventoy.diskLayoutRemainingMb
import usb.ventoy.diskLayoutTotalMb

/**
 * Feature reducer extracted from [UiReducer]; behavior preserved verbatim.
 */
internal object VentoyReducer {
    fun reduce(state: AppUiState, intent: UiIntent): ReduceResult? = when (intent) {
        is UiIntent.SetVtoyBypassChecks ->
            VentoyTransitions.setVtoyBypassChecks(state, intent)
        is UiIntent.SetVtoyLocalAccount ->
            VentoyTransitions.setVtoyLocalAccount(state, intent)

        is UiIntent.RequestCreateVentoyPersistence -> {
            val draft = intent.draft
            when {
                !state.actionsEnabled ->
                    ReduceResult(state.withStatus(UiReducer.presenceMessage(state.presence)))
                state.ventoyDataPartition() == null ->
                    ReduceResult(state.withStatus(UiMessage.Key(UiMessageKey.VentoyDataPartitionMissing)))
                draft.datPath.isBlank() || draft.label.isBlank() ||
                    draft.sizeMiB <= 0 ->
                    ReduceResult(state.withStatus(UiMessage.Key(UiMessageKey.PersistenceInvalid)))
                draft.preset.needsPersistenceConf && !draft.createPersistenceConf ->
                    ReduceResult(state.withStatus(UiMessage.Key(UiMessageKey.PersistenceNeedsConf)))
                draft.sizeMiB >= 4096 ->
                    ReduceResult(state.withStatus(UiMessage.Key(UiMessageKey.PersistenceTooLarge)))
                else ->
                    ReduceResult(
                        state,
                        effects = listOf(UiEffect.CreateVentoyPersistence(draft)),
                    )
            }
        }

        is UiIntent.ComputeVentoyIsoSha256 -> {
            val path = intent.path
            when {
                !state.actionsEnabled ->
                    ReduceResult(state.withStatus(UiReducer.presenceMessage(state.presence)))
                path.isBlank() ->
                    ReduceResult(state.withStatus(UiMessage.Key(UiMessageKey.IsoHashFailed)))
                state.ventoyIsoHashingPath == path -> ReduceResult(state)
                else ->
                    ReduceResult(
                        state.copy(ventoyIsoHashingPath = path),
                        effects = listOf(UiEffect.ComputeVentoyIsoSha256(path)),
                    )
            }
        }

        is UiIntent.VentoyIsoSha256Resulted -> {
            if (state.ventoyIsoHashingPath != intent.path) {
                ReduceResult(state)
            } else {
                val digest = intent.sha256?.takeIf { it.isNotBlank() }?.uppercase()
                val hashes = if (digest == null) {
                    state.ventoyIsoSha256 - intent.path
                } else {
                    state.ventoyIsoSha256 + (intent.path to digest)
                }
                ReduceResult(
                    state.copy(
                        ventoyIsoHashingPath = null,
                        ventoyIsoSha256 = hashes,
                    ),
                )
            }
        }

        is UiIntent.LinkOverwriteAvailable -> {
            val device = state.device
            val stalePin =
                device != null &&
                    ((intent.expectedIdentity != null && intent.expectedIdentity != device.identity) ||
                        (intent.expectedAttachGeneration != null &&
                            intent.expectedAttachGeneration != device.attachGeneration))
            when {
                !state.actionsEnabled || device == null ->
                    ReduceResult(state.withStatus(UiMessage.Key(UiMessageKey.NoDeviceForLink)))
                stalePin ->
                    ReduceResult(state.withStatus(UiMessage.Key(UiMessageKey.LinkMismatch)))
                else -> {
                    val paths =
                        intent.imagePaths.takeIf { it.isNotEmpty() } ?: listOf(intent.fileName)
                    ReduceResult(
                        state.withDecision(
                            PendingDecision.Destructive(
                                DestructiveConfirmation.request(
                                    device = device,
                                    action = DestructiveAction.VENTOY_LINK_XML,
                                    isoName = intent.fileName,
                                    linkOverwrite = true,
                                    imagePaths = paths,
                                    templatePath = intent.templatePath,
                                    allowDestructiveTemplate = intent.allowDestructiveTemplate,
                                    templateSha256 = intent.templateSha256,
                                ),
                            ),
                        ).withStatus(null),
                    )
                }
            }
        }

        UiIntent.LoadWindowsIsoCandidates -> {
            val device = state.device
            when {
                !state.actionsEnabled ->
                    ReduceResult(
                        state.withStatus(if (state.isRunning ||
                                    state.operation?.state == OperationState.Queued ||
                                    state.pendingDecision != null
                                ) {
                                    UiMessage.Key(UiMessageKey.WaitForOperation)
                                } else {
                                    UiReducer.presenceMessage(state.presence)
                                }),
                    )
                device == null ->
                    ReduceResult(state.withStatus(UiReducer.presenceMessage(state.presence)))
                else -> {
                    val generation = state.windowsIsoCandidatesGeneration + 1
                    ReduceResult(
                        state.copy(
                            windowsIsoCandidates = null,
                            windowsIsoCandidatesGeneration = generation,
                            windowsIsoCandidatesError = null,
                        ),
                        effects = listOf(
                            UiEffect.LoadWindowsIsoCandidates(
                                requestGeneration = generation,
                            ),
                        ),
                    )
                }
            }
        }

        is UiIntent.WindowsIsoCandidatesLoaded -> {
            val device = state.device
            if (device == null ||
                intent.generation != state.windowsIsoCandidatesGeneration ||
                intent.identity != device.identity
            ) {
                ReduceResult(state)
            } else {
                val files =
                    intent.candidates
                        .asSequence()
                        .filter { it.path.startsWith("/") && it.path != "/" && it.name.isNotBlank() }
                        .distinctBy { it.path.lowercase() }
                        .sortedBy { it.path.lowercase() }
                        .toList()
                // Only fires while Ventoy tab open (or manual refresh).
                ReduceResult(
                    state.copy(
                        windowsIsoCandidates = files,
                        // Presence sentinel only: the UI shows a localized sentence and
                        // never renders this technical detail verbatim.
                        windowsIsoCandidatesError = intent.error,
                        // Only a new error bumps; null keeps the carried message and sequence.
                        // The engine detail stays out of the user-visible status.
                        statusMessage = intent.error?.let {
                            UiMessage.Key(UiMessageKey.VentoyIsoCandidatesLoadFailed)
                        } ?: state.statusMessage,
                        statusSequence =
                            if (intent.error != null) state.statusSequence + 1 else state.statusSequence,
                    ),
                )
            }
        }

        is UiIntent.SelectWindowsIso -> {
            val device = state.device
            val selected =
                state.windowsIsoCandidates?.firstOrNull {
                    it.path.equals(intent.isoName, ignoreCase = true) ||
                        it.name.equals(intent.isoName, ignoreCase = true)
                }
            when {
                !state.actionsEnabled ->
                    ReduceResult(state.withStatus(UiReducer.presenceMessage(state.presence)))
                device == null ->
                    ReduceResult(state.withStatus(UiMessage.Key(UiMessageKey.NoDeviceForLink)))
                selected == null ->
                    ReduceResult(
                        state.withStatus(UiMessage.Key(
                            UiMessageKey.VentoyIsoNotOnDataPartition,
                            listOf(intent.isoName),
                        )),
                    )
                else -> {
                    ReduceResult(
                        state.withDecision(
                            PendingDecision.Destructive(
                                DestructiveConfirmation.request(
                                    device = device,
                                    action = DestructiveAction.VENTOY_LINK_XML,
                                    isoName = selected.path,
                                    linkOverwrite = false,
                                ),
                            ),
                        ).withStatus(null),
                    )
                }
            }
        }

        is UiIntent.RequestImportWindowsIso -> {
            val uri = intent.uri.trim()
            val pick = state.filesPickMode
            val pickProblem =
                if (pick == null) {
                    // Images exist only inside the simplified picker. A late/duplicate
                    // result after its closure must never fall back to the default
                    // /ISO folder; XML templates keep their independent flow.
                    if (intent.kind == WindowsImportKind.Image) {
                        UiMessage.Key(UiMessageKey.FilesPickTargetInvalid)
                    } else {
                        null
                    }
                } else {
                    val directory = safePickPath(intent.directory ?: state.filesScreen.currentPath)
                    when {
                        pick.purpose != FilesPickPurpose.WindowsImage ||
                            intent.kind != WindowsImportKind.Image ->
                            UiMessage.Key(UiMessageKey.FilesPickActive)
                        intent.pickSessionId != pick.sessionId ->
                            UiMessage.Key(UiMessageKey.FilesPickTargetInvalid)
                        !pick.matches(state) -> UiMessage.Key(UiMessageKey.FilesPickTargetInvalid)
                        directory == null || directory != safePickPath(state.filesScreen.currentPath) ->
                            UiMessage.Key(UiMessageKey.FilesPickTargetInvalid)
                        else -> null
                    }
                }
            val staleContext =
                intent.expectedAttachGeneration != null &&
                    (
                        state.device?.identity != intent.expectedIdentity ||
                            state.device?.attachGeneration !=
                            intent.expectedAttachGeneration
                    )
            val importDirectory = pick?.let { state.filesScreen.currentPath } ?: intent.directory
            if (staleContext || pickProblem != null) {
                ReduceResult(
                    state.withStatus(pickProblem
                                ?: UiMessage.Key(UiMessageKey.FilesPickTargetInvalid)),
                )
            } else when {
                !state.actionsEnabled ||
                    state.pendingDecision is PendingDecision.IsoOverwrite ||
                    state.isoImportSafInFlight != null ||
                    state.isoImportUsbInFlight != null ->
                    ReduceResult(
                        state.withStatus(if (state.isoImportSafInFlight != null ||
                                    state.isoImportUsbInFlight != null ||
                                    state.isRunning ||
                                    state.operation?.state == OperationState.Queued ||
                                    state.pendingDecision != null
                                ) {
                                    UiMessage.Key(UiMessageKey.WaitForOperation)
                                } else {
                                    UiReducer.presenceMessage(state.presence)
                                }),
                    )
                state.device == null ->
                    ReduceResult(state.withStatus(UiReducer.presenceMessage(state.presence)))
                uri.isEmpty() ->
                    ReduceResult(state.withStatus(UiMessage.Key(UiMessageKey.SelectIsoFile)))
                else -> {
                    val generation = state.isoImportGeneration + 1
                    ReduceResult(
                        state.copy(
                            deferredIsoImport = null,
                            isoImportError = null,
                            isoImportSafInFlight = generation,
                            isoImportGeneration = generation,
                        ).withoutDecisionIf { it is PendingDecision.IsoOverwrite },
                        effects = listOf(
                            UiEffect.InspectIsoImport(
                                uri = uri,
                                requestGeneration = generation,
                                importKind = intent.kind,
                                importDirectory = importDirectory,
                                pickSessionId = pick?.sessionId,
                            ),
                        ),
                    )
                }
            }
        }

        is UiIntent.WindowsIsoImportRejected ->
            if (intent.generation != state.isoImportGeneration) {
                // A cancelled/replaced inspection must not overwrite the live result nor
                // release the in-flight guard of the newer one.
                ReduceResult(state)
            } else {
                ReduceResult(
                    state.copy(
                        isoImportError = intent.problem,
                    ).withoutDecisionIf { it is PendingDecision.IsoOverwrite },
                )
            }

        is UiIntent.WindowsIsoImportSafFinished ->
            if (state.isoImportSafInFlight != intent.generation) {
                ReduceResult(state)
            } else {
                // The blocking read ended; a stuck provider no longer blocks new imports.
                ReduceResult(state.copy(isoImportSafInFlight = null))
            }

        is UiIntent.WindowsIsoImportUsbStarted -> {
            val started = state.isoImportSafInFlight == intent.generation
            if (!started || intent.generation != state.isoImportGeneration) {
                ReduceResult(state)
            } else {
                ReduceResult(
                    state.copy(
                        isoImportSafInFlight = null,
                        isoImportUsbInFlight = intent.generation,
                    ),
                )
            }
        }

        is UiIntent.WindowsIsoImportFinished -> {
            val usbDone = state.isoImportUsbInFlight == intent.generation
            val safDone = state.isoImportSafInFlight == intent.generation
            if (!usbDone && !safDone) {
                ReduceResult(state)
            } else {
                // Disk is closed now; the deferred folder read may be released by the
                // wrapper in this same reduce.
                ReduceResult(
                    state.copy(
                        isoImportUsbInFlight = if (usbDone) null else state.isoImportUsbInFlight,
                        isoImportSafInFlight = if (safDone) null else state.isoImportSafInFlight,
                    ),
                )
            }
        }

        is UiIntent.WindowsIsoImportInspected -> {
            val device = state.device
            val pick = state.filesPickMode
            val pickMismatch =
                if (intent.pickSessionId == null) {
                    // A non-picker inspection must not land inside a live picker.
                    pick != null
                } else {
                    // A stale UI may carry an inspect probe taken after a real disk
                    // change. The probe must fully agree with the original pick pin;
                    // otherwise refuse before any proposal or write.
                    val geometryMismatch =
                        intent.partitionStartLba != pick?.startLba ||
                            intent.partitionSectorCount != pick?.sectorCount
                    pick == null ||
                        pick.sessionId != intent.pickSessionId ||
                        pick.purpose != FilesPickPurpose.WindowsImage ||
                        !pick.matches(state) ||
                        geometryMismatch ||
                        safePickPath(intent.directory ?: state.filesScreen.currentPath) !=
                        safePickPath(state.filesScreen.currentPath)
                }
            if (device == null || intent.generation != state.isoImportGeneration) {
                // Stale result for a cancelled/replaced inspection: keep the live guard.
                ReduceResult(state)
            } else if (pickMismatch) {
                // The pinned folder or attachment moved while the SAF read was in flight.
                // Drop the result and disown its generation; nothing is written.
                ReduceResult(
                    state.copy(
                        deferredIsoImport = null,
                        isoImportSafInFlight = null,
                        isoImportGeneration = state.isoImportGeneration + 1,
                    ).withoutDecisionIf { it is PendingDecision.IsoOverwrite }
                        .withStatus(UiMessage.Key(UiMessageKey.FilesPickTargetInvalid)),
                    effects =
                        if (state.isoImportSafInFlight != null ||
                            state.isoImportUsbInFlight != null
                        ) {
                            listOf(UiEffect.CancelIsoImportInspection)
                        } else {
                            emptyList()
                        },
                )
            } else {
                val proposal =
                    IsoImportProposal(
                        uri = intent.uri,
                        name = intent.name,
                        targetName = intent.targetName,
                        sizeBytes = intent.sizeBytes,
                        exists = intent.exists,
                        identity = device.identity,
                        attachGeneration = device.attachGeneration,
                        requestGeneration = intent.generation,
                        kind = intent.kind,
                        directory =
                            intent.directory
                                ?: if (intent.kind == WindowsImportKind.XmlTemplate) {
                                    "/ventoy"
                                } else {
                                    "/ISO"
                                },
                        templateMarkers = intent.templateMarkers,
                        // Pick-owned imports keep the original pick pin: the probe
                        // above already proved agreement, and the host fences the
                        // copy on the same values. Folder-dialog flows have no
                        // pick, so the inspect-time probe is their pin.
                        partitionStartLba = pick?.startLba ?: intent.partitionStartLba,
                        partitionSectorCount = pick?.sectorCount ?: intent.partitionSectorCount,
                        pickSessionId = intent.pickSessionId,
                    )
                if (intent.exists) {
                    // No write until the user explicitly accepts replacement. Kept even
                    // during a same-stick probe: the dialog itself waits for actionsEnabled.
                    ReduceResult(
                        state.copy(
                            deferredIsoImport = null,
                            isoImportError = null,
                        ).withDecision(PendingDecision.IsoOverwrite(proposal))
                            .withStatus(UiMessage.Key(
                                UiMessageKey.VentoyImportExists,
                                listOf(importTarget(proposal.directory, intent.targetName)),
                            )),
                    )
                } else if (!state.actionsEnabled) {
                    // A same-stick probe turned the UI non-actionable after the SAF read
                    // started. Hold the result; the wrapper starts the import on the first
                    // quiet actionable intent instead of losing the user's pick.
                    ReduceResult(
                        state.copy(
                            deferredIsoImport = proposal,
                            isoImportError = null,
                        ).withoutDecisionIf { it is PendingDecision.IsoOverwrite }
                            .withStatus(UiMessage.Key(
                                UiMessageKey.VentoyImportWaiting,
                                listOf(intent.targetName),
                            )),
                    )
                } else {
                    ReduceResult(
                        state.copy(
                            deferredIsoImport = null,
                        ).withoutDecisionIf { it is PendingDecision.IsoOverwrite }
                            .withStatus(UiMessage.Key(
                                UiMessageKey.ImportingInto,
                                listOf(intent.targetName, proposal.directory),
                            )),
                        effects = listOf(
                            UiEffect.ImportIso(
                                isoImport = proposal,
                                overwrite = false,
                                requestGeneration = intent.generation,
                            ),
                        ),
                    )
                }
            }
        }

        UiIntent.CancelIsoImportInspection ->
            // Abandon an in-flight inspection and disown the SAF read, so a stuck provider
            // cannot block a new import. The USB guard stays until the host reports the
            // closed disk (WindowsIsoImportFinished). A scanned-result dialog is dismissed
            // separately by DismissDecision.
            ReduceResult(
                state.copy(
                    deferredIsoImport = null,
                    isoImportError = null,
                    isoImportSafInFlight = null,
                    isoImportGeneration = state.isoImportGeneration + 1,
                ).withoutDecisionIf { it is PendingDecision.IsoOverwrite },
            )

        is UiIntent.ReopenImportFolderPick -> {
            val device = state.device
            // Detach/permission probe means no attachment owns the failure; a running
            // operation still pins the same attachment and only defers the re-read.
            val attachmentStillShown =
                device != null &&
                    device.identity == intent.identity &&
                    device.attachGeneration == intent.attachGeneration &&
                    intent.requestGeneration == state.isoImportGeneration &&
                    (
                        state.presence == DevicePresence.Ready ||
                            (state.presence == DevicePresence.Busy && state.isRunning)
                    )
            if (!attachmentStillShown) {
                // Another attachment now owns the screen; a stale failure must not
                // reopen the picker over it.
                ReduceResult(state)
            } else {
                // The cached folder list is proven stale: drop it, restart from the root
                // (the old folder itself may be the one that vanished) and invalidate
                // every in-flight answer under a new token. A busy/confirming UI only
                // defers the re-read and the picker demand; neither may start USB work
                // or open a dialog over a destructive confirmation.
                val token = state.ventoyFoldersRequest + 1L
                val path = "/"
                val loadNow = state.actionsEnabled
                if (state.filesPickMode != null) {
                    // The picker's own folder vanished: restart the Files listing from
                    // root and keep the pin. No Ventoy folder cache is involved.
                    val base = state.copy(
                        pendingImportFolderPick = if (loadNow) intent.kind else null,
                        deferredImportFolderPick = if (loadNow) null else intent.kind,
                        pendingImportFolderPickLoad = !loadNow,
                        filesScreen = state.filesScreen.copy(
                            currentPath = path,
                            filesListGeneration = state.filesScreen.filesListGeneration + 1L,
                            filesListingState = FilesListingState.Stale,
                        ),
                    )
                    if (loadNow) OperationReducer.filesStart(base) else ReduceResult(base)
                } else {
                    ReduceResult(
                        state.copy(
                            ventoyFolderPath = path,
                            ventoyFolders = null,
                            ventoyFoldersError = null,
                            ventoyFoldersLoading = loadNow,
                            ventoyFoldersPending = false,
                            ventoyFoldersRequest = token,
                            pendingImportFolderPick = if (loadNow) intent.kind else null,
                            deferredImportFolderPick = if (loadNow) null else intent.kind,
                            pendingImportFolderPickLoad = !loadNow,
                        ),
                        effects =
                            if (loadNow) {
                                listOf(
                                    UiEffect.LoadVentoyFolders(
                                        requestToken = token,
                                        path = path,
                                    ),
                                )
                            } else {
                                emptyList()
                            },
                    )
                }
            }
        }

        UiIntent.ImportFolderPickOpened ->
            // Consume only the UI demand: a deferred folder read keeps its own flag and
            // kind, so a terminal/confirmation release still fires afterwards.
            ReduceResult(state.copy(pendingImportFolderPick = null))

        UiIntent.SaveWindowsControls ->
            if (!state.actionsEnabled) {
                ReduceResult(state.withStatus(UiReducer.presenceMessage(state.presence)))
            } else {
                ReduceResult(
                    state,
                    effects = listOf(UiEffect.SaveWindowsControls),
                )
            }

        is UiIntent.ToggleWindowsImage -> {
            if (!state.actionsEnabled) {
                ReduceResult(state.withStatus(UiReducer.presenceMessage(state.presence)))
            } else {
                // Same source the bindings UI renders; windowsIsoCandidates is template picker only.
                val image =
                    state.autounattendCandidates?.images?.firstOrNull {
                        it.imagePath == intent.path
                    }
                when {
                    image == null ->
                        ReduceResult(
                            state.withStatus(UiMessage.Key(UiMessageKey.VentoyImageMissing)),
                        )
                    // Bound rows use Unbind; problem rows stay untoggleable.
                    image.bound || image.problem != null ->
                        ReduceResult(state)
                    else -> {
                        val already = state.windowsSelectedImages.any { it == image.imagePath }
                        val selected =
                            if (already) {
                                state.windowsSelectedImages.filterNot { it == image.imagePath }
                            } else {
                                state.windowsSelectedImages + image.imagePath
                            }
                        ReduceResult(state.copy(windowsSelectedImages = selected))
                    }
                }
            }
        }

        UiIntent.ClearWindowsSelection ->
            ReduceResult(state.copy(windowsSelectedImages = emptyList()))

        is UiIntent.SetWindowsLinkTarget ->
            ReduceResult(
                state.copy(
                    windowsLinkTargetImage = intent.image
                        ?.trim()
                        ?.takeIf { it.isNotBlank() },
                ),
            )

        UiIntent.SelectWindowsTemplate -> {
            // Atomic consume: the only accepted provenance is the reducer-held confirmed
            // pick. Intent fields cannot inject a path because there are none.
            val picked = state.filesPickSelections[FilesPickPurpose.WindowsTemplate]
            val normalized =
                try {
                    picked?.takeIf { !it.isDirectory }?.let { normalizeVentoyFilePath(it.path) }
                } catch (_: IllegalArgumentException) {
                    null
                }
            val device = state.device
            val livePartition =
                picked?.let { selection ->
                    state.filesVolumes.firstOrNull {
                        it.id == selection.partitionId &&
                            it.startLba == selection.startLba &&
                            it.sectorCount == selection.sectorCount
                    }
                }
            val stalePin =
                picked == null ||
                    picked.purpose != FilesPickPurpose.WindowsTemplate ||
                    picked.isDirectory ||
                    normalized == null ||
                    device == null ||
                    picked.identity != device.identity ||
                    picked.attachGeneration != device.attachGeneration ||
                    livePartition == null ||
                    livePartition.id != "1" ||
                    picked.partitionId != "1"
            if (!state.actionsEnabled) {
                ReduceResult(state.withStatus(UiReducer.presenceMessage(state.presence)))
            } else if (stalePin || normalized == null) {
                ReduceResult(
                    state.withStatus(UiMessage.Key(UiMessageKey.FilesPickTargetInvalid)),
                )
            } else {
                // Single-use token: clear the consumed entry in the same transition so a
                // replayed intent cannot re-select without a fresh explicit confirm.
                // Content is validated by the XML read (Autounattend.read/inspect); no
                // extension filter is applied.
                val generation = state.autounattendRequestGeneration + 1
                ReduceResult(
                    state.copy(
                        windowsTemplatePath = normalized,
                        windowsTemplatePin = picked,
                        autounattendState = AutounattendState.Missing,
                        autounattendBindings = null,
                        autounattendCandidates = null,
                        autounattendRequestGeneration = generation,
                        autounattendLoadInFlight = true,
                        // A newly selected template is new bytes until inspected;
                        // any earlier acknowledgement must not carry over.
                        autounattendDestructiveAckSha256 = null,
                        autounattendDestructiveAckDeviceIdentity = null,
                        autounattendDestructiveAckAttachGeneration = null,
                        filesPickSelections =
                            state.filesPickSelections - FilesPickPurpose.WindowsTemplate,
                    ),
                    effects = listOf(
                        UiEffect.LoadAutounattend(
                            xmlName = normalized,
                            requestGeneration = generation,
                        ),
                        UiEffect.LoadAutounattendCandidates(
                            xmlName = normalized,
                            requestGeneration = generation,
                        ),
                    ),
                )
            }
        }

        UiIntent.ClearWindowsTemplate ->
            ReduceResult(
                state.copy(
                    windowsTemplatePath = null,
                    windowsTemplatePin = null,
                    autounattendState = AutounattendState.Missing,
                    autounattendBindings = null,
                    autounattendCandidates = null,
                    autounattendRequestGeneration = state.autounattendRequestGeneration + 1,
                    autounattendLoadInFlight = false,
                    autounattendDestructiveAckSha256 = null,
                    autounattendDestructiveAckDeviceIdentity = null,
                    autounattendDestructiveAckAttachGeneration = null,
                ),
            )

        is UiIntent.WindowsTemplateImported -> {
            // Phone copy (or generated file) landed via host-verified write. Pin is still
            // revalidated: stale attachment or partition-1 geometry refuses, and write
            // errors stay on OperationUpdated — this branch never masks them.
            val normalized =
                try {
                    normalizeVentoyFilePath(intent.path)
                } catch (_: IllegalArgumentException) {
                    null
                }
            val device = state.device
            val livePartition1 =
                state.partitions.firstOrNull { it.id == "1" }
            val stalePin =
                normalized == null ||
                    device == null ||
                    intent.identity != device.identity ||
                    intent.attachGeneration != device.attachGeneration ||
                    livePartition1 == null ||
                    intent.partitionStartLba != livePartition1.startLba ||
                    intent.partitionSectorCount != livePartition1.sectorCount
            if (!state.actionsEnabled) {
                ReduceResult(state.withStatus(UiReducer.presenceMessage(state.presence)))
            } else if (stalePin || normalized == null) {
                ReduceResult(
                    state.withStatus(UiMessage.Key(UiMessageKey.FilesPickTargetInvalid)),
                )
            } else {
                val generation = state.autounattendRequestGeneration + 1
                // Provenance for every template: retention revalidates this pin against
                // live attachment + part-1 geometry on every DeviceChanged.
                val pin = FilesPickSelection(
                    purpose = FilesPickPurpose.WindowsTemplate,
                    path = normalized,
                    name = normalized.substringAfterLast('/'),
                    sizeBytes = 0uL,
                    isDirectory = false,
                    identity = intent.identity,
                    attachGeneration = intent.attachGeneration,
                    partitionId = "1",
                    startLba = intent.partitionStartLba,
                    sectorCount = intent.partitionSectorCount,
                )
                ReduceResult(
                    state.copy(
                        windowsTemplatePath = normalized,
                        windowsTemplatePin = pin,
                        autounattendState = AutounattendState.Missing,
                        autounattendBindings = null,
                        autounattendCandidates = null,
                        autounattendRequestGeneration = generation,
                        autounattendLoadInFlight = true,
                        // Imported/generated bytes replace the acknowledged ones.
                        autounattendDestructiveAckSha256 = null,
                        autounattendDestructiveAckDeviceIdentity = null,
                        autounattendDestructiveAckAttachGeneration = null,
                    ),
                    effects = listOf(
                        UiEffect.LoadAutounattend(
                            xmlName = normalized,
                            requestGeneration = generation,
                        ),
                        UiEffect.LoadAutounattendCandidates(
                            xmlName = normalized,
                            requestGeneration = generation,
                        ),
                    ),
                )
            }
        }

        is UiIntent.RequestLinkWindowsImages -> {
            val device = state.device
            val selected = state.windowsSelectedImages
            val known =
                selected.isNotEmpty() &&
                    selected.all { path ->
                        state.autounattendCandidates?.images?.any {
                            it.imagePath == path && !it.bound && it.problem == null
                        } == true
                    }
            when {
                !state.actionsEnabled ->
                    ReduceResult(state.withStatus(UiReducer.presenceMessage(state.presence)))
                device == null ->
                    ReduceResult(state.withStatus(UiMessage.Key(UiMessageKey.NoDeviceForLink)))
                selected.isEmpty() ->
                    ReduceResult(state.withStatus(UiMessage.Key(UiMessageKey.SelectImageFirst)))
                (intent.templatePath ?: state.windowsTemplatePath) == null ->
                    ReduceResult(
                        state.withStatus(UiMessage.Key(UiMessageKey.SelectXmlTemplate)),
                    )
                !known ->
                    ReduceResult(
                        state.withStatus(UiMessage.Key(UiMessageKey.VentoyImageListChanged)),
                    )
                else -> {
                    val paths = selected
                    ReduceResult(
                        state.withDecision(
                            PendingDecision.Destructive(
                                DestructiveConfirmation.request(
                                    device = device,
                                    action = DestructiveAction.VENTOY_LINK_XML,
                                    isoName = paths.first(),
                                    imagePaths = paths,
                                    templatePath = intent.templatePath ?: state.windowsTemplatePath,
                                    allowDestructiveTemplate = intent.allowDestructiveTemplate,
                                    templateSha256 = intent.expectedTemplateSha256,
                                ),
                            ),
                        ).withStatus(null),
                    )
                }
            }
        }

        UiIntent.LoadWindowsImageLinks -> {
            val device = state.device
            when {
                !state.actionsEnabled ->
                    ReduceResult(
                        state.withStatus(if (state.isRunning ||
                                    state.operation?.state == OperationState.Queued ||
                                    state.pendingDecision != null
                                ) {
                                    UiMessage.Key(UiMessageKey.WaitForOperation)
                                } else {
                                    UiReducer.presenceMessage(state.presence)
                                }),
                    )
                device == null ->
                    ReduceResult(state.withStatus(UiReducer.presenceMessage(state.presence)))
                else -> {
                    val generation = state.windowsImageLinksGeneration + 1
                    ReduceResult(
                        state.copy(
                            windowsImageLinks = null,
                            windowsImageLinksGeneration = generation,
                            windowsImageLinksIdentity = device.identity,
                            windowsImageLinksSource = null,
                        ),
                        effects = listOf(
                            UiEffect.LoadWindowsLinks(
                                requestGeneration = generation,
                            ),
                        ),
                    )
                }
            }
        }

        is UiIntent.WindowsImageLinksLoaded -> {
            val device = state.device
            if (device == null ||
                intent.generation != state.windowsImageLinksGeneration ||
                intent.identity != device.identity ||
                (intent.sourceKey != null &&
                    intent.sourceKey != state.ventoySettingsSource.cacheKey())
            ) {
                ReduceResult(state)
            } else {
                val links =
                    intent.links.filter {
                        it.image.startsWith("/") &&
                            it.image != "/" &&
                            it.templates.isNotEmpty()
                    }
                val pendingRemoval = state.windowsPendingRemoval
                val removed = if (intent.error == null) {
                    pendingRemoval - links.map { it.image }.toSet()
                } else {
                    emptySet()
                }
                ReduceResult(
                    state.copy(
                        windowsImageLinks = links,
                        windowsImageLinksSource =
                            intent.sourceKey ?: state.ventoySettingsSource.cacheKey(),
                        windowsSelectedImages = state.windowsSelectedImages - removed,
                        windowsLinkTargetImage =
                            state.windowsLinkTargetImage?.takeUnless { it in removed },
                        windowsPendingRemoval =
                            if (intent.error == null) emptySet() else pendingRemoval,
                        // Only a new error bumps; null keeps the carried message and sequence.
                        // The engine detail stays out of the user-visible status.
                        statusMessage = intent.error?.let {
                            UiMessage.Key(UiMessageKey.VentoyImageLinksLoadFailed)
                        } ?: state.statusMessage,
                        statusSequence =
                            if (intent.error != null) state.statusSequence + 1 else state.statusSequence,
                    ),
                )
            }
        }

        is UiIntent.RequestUnlinkWindowsImages -> {
            val device = state.device
            val known =
                intent.imagePaths.isNotEmpty() &&
                    intent.imagePaths.all { path ->
                        state.windowsImageLinks?.any { it.image == path } == true
                    }
            when {
                !state.actionsEnabled ->
                    ReduceResult(state.withStatus(UiReducer.presenceMessage(state.presence)))
                device == null ->
                    ReduceResult(state.withStatus(UiMessage.Key(UiMessageKey.NoDeviceForLink)))
                !known ->
                    ReduceResult(
                        state.withStatus(UiMessage.Key(UiMessageKey.VentoyBindingsChanged)),
                    )
                else ->
                    ReduceResult(
                        state.withDecision(PendingDecision.WindowsUnlink(intent.imagePaths))
                            .withStatus(UiMessage.Key(
                                UiMessageKey.VentoyUnlinkConfirm,
                                listOf(intent.imagePaths.size),
                            )),
                    )
            }
        }

        UiIntent.LoadAutounattendCandidatesOnly -> {
            if (!state.actionsEnabled || state.device == null) ReduceResult(state)
            else {
                // Candidates refresh shares the template generation: bumping it here
                // would discard an in-flight AutounattendLoaded result.
                val generation = state.autounattendRequestGeneration
                val xmlName = state.windowsTemplatePath ?: "/ventoy/autounattend.xml"
                ReduceResult(
                    state.copy(autounattendCandidates = null),
                    effects = listOf(
                        UiEffect.LoadAutounattendCandidates(
                            xmlName,
                            generation,
                        ),
                    ),
                )
            }
        }
        is UiIntent.LoadAutounattend ->
            if (!state.actionsEnabled) {
                ReduceResult(state.withStatus(UiReducer.presenceMessage(state.presence)))
            } else {
                val generation = state.autounattendRequestGeneration + 1
                // The document and the whole-partition image list are two asynchronous
                // reads of the same state: they must share one generation, or the later
                // result is dropped as stale and the tab claims the file does not exist.
                ReduceResult(
                    state.copy(
                        windowsTemplatePath = intent.xmlName,
                        windowsTemplatePin = state.windowsTemplatePin?.takeIf { it.path.equals(intent.xmlName, true) },
                        autounattendRequestGeneration = generation,
                        autounattendLoadInFlight = true,
                    ),
                    effects = listOf(
                        UiEffect.LoadAutounattend(
                            xmlName = intent.xmlName,
                            requestGeneration = generation,
                        ),
                        UiEffect.LoadAutounattendCandidates(
                            xmlName = intent.xmlName,
                            requestGeneration = generation,
                        ),
                    ),
                )
            }

        is UiIntent.AutounattendLoaded ->
            if (intent.generation != state.autounattendRequestGeneration) {
                ReduceResult(state)
            } else {
                // Keep the acknowledgement only for the exact bytes it was given
                // on; a different (or unreadable/missing) reload drops it.
                val loadedSha =
                    (intent.state as? AutounattendState.Parsed)?.document?.templateSha256
                val keepAck =
                    loadedSha != null && loadedSha == state.autounattendDestructiveAckSha256
                ReduceResult(
                    state.copy(
                        autounattendState = intent.state,
                        autounattendBindings = intent.bindings,
                        autounattendLoadInFlight = false,
                        autounattendDestructiveAckSha256 =
                            if (keepAck) state.autounattendDestructiveAckSha256 else null,
                        autounattendDestructiveAckDeviceIdentity =
                            if (keepAck) state.autounattendDestructiveAckDeviceIdentity else null,
                        autounattendDestructiveAckAttachGeneration =
                            if (keepAck) {
                                state.autounattendDestructiveAckAttachGeneration
                            } else {
                                null
                            },
                    ),
                )
            }

        is UiIntent.AutounattendCandidatesLoaded ->
            if (intent.generation != state.autounattendRequestGeneration) {
                ReduceResult(state)
            } else {
                val live =
                    intent.candidates.images
                        .asSequence()
                        .filter { !it.bound && it.problem == null }
                        .map { it.imagePath }
                        .toSet()
                ReduceResult(
                    state.copy(
                        autounattendCandidates = intent.candidates,
                        windowsSelectedImages =
                            state.windowsSelectedImages.filter { it in live },
                    ),
                )
            }

        is UiIntent.RequestGenerateAutounattend -> {
            val layout = intent.params.diskLayout
            val device = state.device
            val loadedTarget =
                when (val loaded = state.autounattendState) {
                    is AutounattendState.Parsed -> loaded.document.sourcePath
                    is AutounattendState.Unreadable -> loaded.sourcePath
                    AutounattendState.Missing -> null
                }
            val sameTarget = loadedTarget != null && UiReducer.sameXmlTarget(loadedTarget, intent.xmlName)
            val planSha256 =
                autounattendPlanSha256(intent.xmlName, intent.params, intent.imagePaths)
            val planMatches = intent.planSha256 == null || intent.planSha256 == planSha256
            val layoutProblems =
                if (layout != null && layout.writeLayout && intent.params.intents.diskLayout == XmlFieldIntent.Set) {
                    targetLayoutProblems(layout)
                } else emptyList()
            when {
                device == null ->
                    ReduceResult(state.withStatus(UiReducer.presenceMessage(state.presence)))
                !state.actionsEnabled ->
                    ReduceResult(state.withStatus(UiReducer.presenceMessage(state.presence)))
                !planMatches ->
                    ReduceResult(
                        state.withStatus(UiMessage.Key(UiMessageKey.VentoyGenerationPlanChanged)),
                    )
                layoutProblems.isNotEmpty() ->
                    ReduceResult(
                        state.withStatus(layoutProblemMessage(layoutProblems)),
                    )
                state.autounattendState is AutounattendState.Unreadable && sameTarget ->
                    ReduceResult(
                        state.withStatus(UiMessage.Key(UiMessageKey.VentoyXmlCannotExtend)),
                    )
                state.autounattendState is AutounattendState.Parsed &&
                    sameTarget && !intent.overwriteXml ->
                    ReduceResult(
                        state.withStatus(UiMessage.Key(UiMessageKey.XmlOverwriteRequired)),
                    )
                // F4: replacing an existing Parsed XML needs an explicit destructive confirm
                // (source name on the dialog) before layout ack or generate.
                state.autounattendState is AutounattendState.Parsed &&
                    sameTarget && intent.overwriteXml && device != null -> {
                    val pendingGen =
                        PendingAutounattendGeneration(
                            xmlName = intent.xmlName,
                            params = intent.params,
                            imagePaths = intent.imagePaths,
                            overwriteXml = true,
                            allowDestructiveTemplate = intent.allowDestructiveTemplate,
                            identity = device.identity,
                            attachGeneration = device.attachGeneration,
                            expectedTemplateSha256 = intent.expectedTemplateSha256,
                            expectedPlanSha256 = planSha256,
                        )
                    ReduceResult(
                        state.withDecision(
                            PendingDecision.Destructive(
                                confirmation =
                                    DestructiveConfirmation.request(
                                        device,
                                        DestructiveAction.VENTOY_UNATTEND_XML_WRITE,
                                        xmlTargetName = intent.xmlName,
                                    ),
                                payload = DestructivePayload.Generation(pendingGen),
                            ),
                        ).withStatus(UiMessage.Key(UiMessageKey.ConfirmXmlOverwrite)),
                    )
                }
                device != null && layout != null && layout.writeLayout ->
                    ReduceResult(
                        state.withDecision(
                            PendingDecision.DiskLayout(
                                confirmation = layoutConfirmation(layout, planSha256),
                                generation =
                                    PendingAutounattendGeneration(
                                        xmlName = intent.xmlName,
                                        params = intent.params,
                                        imagePaths = intent.imagePaths,
                                        overwriteXml = intent.overwriteXml,
                                        allowDestructiveTemplate = intent.allowDestructiveTemplate,
                                        identity = device.identity,
                                        attachGeneration = device.attachGeneration,
                                        expectedTemplateSha256 = intent.expectedTemplateSha256,
                                        expectedPlanSha256 = planSha256,
                                        renameFromXmlName = intent.renameFromXmlName,
                                    ),
                            ),
                        ).withStatus(UiMessage.Key(UiMessageKey.ConfirmTargetLayout)),
                    )
                else ->
                    ReduceResult(
                        state.withStatus(UiMessage.Key(UiMessageKey.GeneratingUnattendXml)),
                        effects = listOf(
                            UiEffect.GenerateAutounattend(
                                xmlName = intent.xmlName,
                                autounattendParams = intent.params,
                                imagePaths = intent.imagePaths,
                                overwriteXml = intent.overwriteXml,
                                allowDestructiveTemplate = intent.allowDestructiveTemplate,
                                expectedTemplateSha256 = intent.expectedTemplateSha256,
                                expectedPlanSha256 = planSha256,
                                renameFromXmlName = intent.renameFromXmlName,
                            ),
                        ),
                    )
            }
        }

        is UiIntent.RequestWriteAutounattendRaw -> {
            val device = state.device
            val loadedTarget =
                when (val loaded = state.autounattendState) {
                    is AutounattendState.Parsed -> loaded.document.sourcePath
                    is AutounattendState.Unreadable -> loaded.sourcePath
                    AutounattendState.Missing -> null
                }
            val sameTarget = loadedTarget != null && UiReducer.sameXmlTarget(loadedTarget, intent.xmlName)
            val attachmentStale =
                intent.identity != null &&
                    (device == null ||
                        intent.identity != device.identity ||
                        intent.attachGeneration != device.attachGeneration)
            when {
                device == null || !state.actionsEnabled ->
                    ReduceResult(state.withStatus(UiReducer.presenceMessage(state.presence)))
                attachmentStale ->
                    ReduceResult(
                        state.withStatus(UiMessage.Key(UiMessageKey.TargetChanged)),
                    )
                state.autounattendState is AutounattendState.Parsed &&
                    sameTarget && !intent.overwriteXml ->
                    ReduceResult(
                        state.withStatus(UiMessage.Key(UiMessageKey.XmlOverwriteRequired)),
                    )
                state.autounattendState is AutounattendState.Parsed &&
                    sameTarget && intent.overwriteXml ->
                    ReduceResult(
                        state.withDecision(
                            PendingDecision.Destructive(
                                confirmation =
                                    DestructiveConfirmation.request(
                                        device,
                                        DestructiveAction.VENTOY_UNATTEND_XML_WRITE,
                                        xmlTargetName = intent.xmlName,
                                    ),
                                payload =
                                    DestructivePayload.RawWrite(
                                        PendingAutounattendRawWrite(
                                            xmlName = intent.xmlName,
                                            rawBytes = intent.rawBytes,
                                            overwriteXml = true,
                                            allowDestructiveTemplate = intent.allowDestructiveTemplate,
                                            identity = intent.identity ?: device.identity,
                                            attachGeneration =
                                                if (intent.identity != null) {
                                                    intent.attachGeneration
                                                } else {
                                                    device.attachGeneration
                                                },
                                            expectedTemplateSha256 = intent.expectedTemplateSha256,
                                        ),
                                    ),
                            ),
                        ).withStatus(UiMessage.Key(UiMessageKey.ConfirmXmlOverwrite)),
                    )
                else ->
                    ReduceResult(
                        state.withStatus(UiMessage.Key(UiMessageKey.WritingUnattendXml)),
                        effects = listOf(
                            UiEffect.WriteAutounattendRaw(
                                xmlName = intent.xmlName,
                                rawBytes = intent.rawBytes,
                                overwriteXml = intent.overwriteXml,
                                allowDestructiveTemplate = intent.allowDestructiveTemplate,
                                expectedTemplateSha256 = intent.expectedTemplateSha256,
                                renameFromXmlName = intent.renameFromXmlName,
                            ),
                        ),
                    )
            }
        }

        UiIntent.LoadVentoyGlobalSettings -> VentoyTransitions.loadVentoyGlobalSettings(state)
        is UiIntent.SelectVentoySettingsUsbFile ->
            VentoyTransitions.selectVentoySettingsUsbFile(state, intent)
        is UiIntent.SelectVentoySettingsDocument ->
            VentoyTransitions.selectVentoySettingsDocument(state, intent)
        UiIntent.UseDefaultVentoySettingsFile ->
            VentoyTransitions.useDefaultVentoySettingsFile(state)
        UiIntent.LoadVentoyFolders -> VentoyTransitions.loadVentoyFolders(state)
        is UiIntent.OpenVentoyFolder ->
            VentoyTransitions.openVentoyFolder(state, intent)
        UiIntent.VentoyFolderUp -> VentoyTransitions.ventoyFolderUp(state)
        is UiIntent.VentoyFoldersLoaded ->
            VentoyTransitions.ventoyFoldersLoaded(state, intent)
        is UiIntent.VentoyGlobalSettingsLoaded ->
            VentoyTransitions.ventoyGlobalSettingsLoaded(state, intent)
        is UiIntent.StageVentoyControl ->
            VentoyTransitions.stageVentoyControl(state, intent)
        is UiIntent.DiscardStagedVentoyControl ->
            VentoyTransitions.discardStagedVentoyControl(state, intent)
        is UiIntent.CommitVentoyControls -> {
            if (intent.duplicateKeys.isNotEmpty()) {
                ReduceResult(state.withStatus(UiMessage.Key(
                    UiMessageKey.DuplicateVentoyKeys,
                    listOf(intent.duplicateKeys.joinToString()),
                )))
            } else {
                mergeCommittedVentoyControls(
                    state,
                    intent.removedKeys,
                    intent.settings,
                    intent.discardedKeys,
                )?.let { issue ->
                    ReduceResult(state.withStatus(issue.toUiMessage()))
                } ?: ReduceResult(
                    state.copy(
                        pendingVentoyControls = mergeVentoyControlPending(
                            state.pendingVentoyControls,
                            intent.removedKeys,
                            intent.settings,
                            intent.discardedKeys,
                        ),
                    ).withStatus(null),
                )
            }
        }
        is UiIntent.RestoreVentoyControls ->
            ReduceResult(state.copy(pendingVentoyControls = intent.settings).withStatus(null))
        UiIntent.RequestApplyVentoyControls -> VentoyTransitions.requestApplyVentoyControls(state)

        UiIntent.LoadVentoyPluginSections -> {
            if (state.ventoyPluginSectionsLoading) {
                ReduceResult(state)
            } else {
                val token = state.ventoyPluginSectionsRequest + 1L
                ReduceResult(
                    state.copy(
                        ventoyPluginSectionsRequest = token,
                        ventoyPluginSectionsLoading = true,
                        ventoyPluginSectionsError = null,
                    ),
                    effects = listOf(
                        UiEffect.ReadVentoyPluginSections(
                            requestToken = token,
                            epoch = state.ventoyCacheEpoch,
                        ),
                    ),
                )
            }
        }

        is UiIntent.SetVentoyPluginSections ->
            if (intent.requestToken != state.ventoyPluginSectionsRequest ||
                intent.epoch != state.ventoyCacheEpoch
            ) {
                ReduceResult(state)
            } else {
                ReduceResult(
                    state.copy(
                        ventoyPluginSectionsLoading = false,
                        // A failed read must not leave an older file's sections to merge into.
                        ventoyPluginSections = if (intent.error == null) intent.sections else null,
                        ventoyPluginSectionsError = intent.error,
                        ventoyPluginSectionsRevision = if (intent.error == null) {
                            state.ventoyPluginSectionsRevision + 1L
                        } else {
                            state.ventoyPluginSectionsRevision
                        },
                    ),
                )
            }

        UiIntent.RefreshVentoyControlKeyCatalog -> {
            if (state.ventoyControlKeyCatalogLoading) {
                ReduceResult(state)
            } else {
                val token = state.ventoyControlKeyCatalogRequest + 1L
                ReduceResult(
                    state.copy(
                        ventoyControlKeyCatalogRequest = token,
                        ventoyControlKeyCatalogLoading = true,
                        // Keep prior catalog; failure must not look like empty keys.
                        ventoyControlKeyCatalogError = null,
                    ),
                    effects = listOf(
                        UiEffect.FetchVentoyControlKeyCatalog(
                            requestToken = token,
                            release = state.upstreamVentoyRelease
                                ?: usb.ventoy.VentoyAssets.PINNED_RELEASE,
                        ),
                    ),
                )
            }
        }

        is UiIntent.SetVentoyControlKeyCatalog ->
            if (intent.requestToken != state.ventoyControlKeyCatalogRequest) {
                ReduceResult(state)
            } else {
                ReduceResult(
                    state.copy(
                        ventoyControlKeyCatalog = intent.catalog ?: state.ventoyControlKeyCatalog,
                        ventoyControlKeyCatalogError =
                            intent.error?.trim()?.takeIf { it.isNotEmpty() },
                        ventoyControlKeyCatalogLoading = false,
                    ),
                )
            }


        is UiIntent.CheckVentoyUpstream -> {
            val token = state.ventoyUpstreamRequest + 1L
            ReduceResult(
                state.copy(
                    ventoyUpstreamRequest = token,
                    ventoyUpstreamChecking = true,
                    // A failed re-check must end as n/a, never as the previous answer.
                    upstreamVentoyRelease = null,
                    upstreamVentoyPinned = null,
                ),
                effects = listOf(
                    UiEffect.CheckVentoyUpstream(requestToken = token, force = intent.force),
                ),
            )
        }

        is UiIntent.SetVentoyUpstreamRelease ->
            if (intent.requestToken != state.ventoyUpstreamRequest) {
                ReduceResult(state)
            } else {
                ReduceResult(
                    state.copy(
                        upstreamVentoyRelease = intent.tag?.trim()?.takeIf { it.isNotEmpty() },
                        upstreamVentoyError = intent.error?.trim()?.takeIf { it.isNotEmpty() },
                        upstreamVentoyPinned =
                            intent.tag?.trim()?.takeIf { it.isNotEmpty() }
                                ?.let { intent.pinned },
                        ventoyUpstreamChecking = false,
                    ),
                )
            }

        UiIntent.RequestDownloadVentoyRelease ->
            if (state.deviceBusy) {
                ReduceResult(state)
            } else if (state.upstreamVentoyPinned == false) {
                // Never download an unpinned archive from a bare recovery tap: the UI must
                // route through the confirmation dialog, and a stale tap explains why not.
                ReduceResult(
                    state.withStatus(
                        UiMessage.Key(UiMessageKey.VentoyRecoveryNeedsPinnedRelease),
                    ),
                )
            } else {
                ReduceResult(
                    state,
                    effects = listOf(
                        UiEffect.DownloadVentoyRelease(
                            upstreamVersion = state.upstreamVentoyRelease,
                        ),
                    ),
                )
            }

        is UiIntent.ConfirmVentoyReleaseDownload -> {
            val current = state.upstreamVentoyRelease
            val currentPinned = state.upstreamVentoyPinned
            if (state.deviceBusy ||
                intent.upstreamRequest != state.ventoyUpstreamRequest ||
                current == null ||
                current != intent.release ||
                currentPinned != intent.pinned
            ) {
                ReduceResult(state)
            } else {
                ReduceResult(
                    state,
                    effects = listOf(
                        UiEffect.DownloadVentoyRelease(upstreamVersion = intent.release),
                    ),
                )
            }
        }

        is UiIntent.VentoyReleaseDownloaded ->
            if (state.operation?.token != intent.operationToken) {
                ReduceResult(state)
            } else {
                ReduceResult(
                    state.copy(
                        ventoyStoreState =
                            usb.ventoy.VentoyReleaseStoreState.Verified(intent.provenance),
                        ventoyStoreRevision = state.ventoyStoreRevision + 1L,
                    ),
                )
            }

        is UiIntent.VentoyReleaseStoreChanged ->
            if (state.operation?.token != intent.operationToken) {
                ReduceResult(state)
            } else {
                ReduceResult(
                    state.copy(
                        ventoyStoreState =
                            usb.ventoy.VentoyReleaseStoreState.Verified(intent.provenance),
                        ventoyStoreRevision = state.ventoyStoreRevision + 1L,
                    ),
                )
            }

        is UiIntent.VentoyReleaseStoreUnknown ->
            if (state.operation?.token != intent.operationToken) {
                ReduceResult(state)
            } else {
                ReduceResult(
                    state.copy(
                        ventoyStoreState = usb.ventoy.VentoyReleaseStoreState.Unknown,
                        ventoyStoreRevision = state.ventoyStoreRevision + 1L,
                    ),
                )
            }

        is UiIntent.SetVentoyBundledRelease ->
            ReduceResult(
                state.copy(
                    bundledVentoyRelease =
                        intent.release?.trim()?.takeIf { it.isNotEmpty() },
                ),
            )

        is UiIntent.SetVentoyStoreState ->
            if (intent.revision != state.ventoyStoreRevision) {
                ReduceResult(state)
            } else {
                ReduceResult(
                    state.copy(ventoyStoreState = intent.storeState)
                )
            }

        is UiIntent.SetVentoyInstalledRelease -> {
            val device = state.device
            val matches =
                device != null &&
                    device.attachGeneration == intent.attachGeneration &&
                    device.identity == intent.identity
            if (!matches) {
                ReduceResult(state)
            } else {
                val error = intent.error?.trim()?.takeIf { it.isNotEmpty() }
                ReduceResult(
                    state.copy(
                        installedVentoyRelease =
                            if (error == null) {
                                intent.release?.trim()?.takeIf { it.isNotEmpty() }
                            } else {
                                null
                            },
                        installedVentoyReadError = error,
                    ),
                )
            }
        }

        UiIntent.RecheckVentoyInstalledRelease ->
            when {
                !state.actionsEnabled ->
                    ReduceResult(state.withStatus(UiReducer.presenceMessage(state.presence)))
                state.installedVentoyReadError == null -> ReduceResult(state)
                else ->
                    // Hide the Retry row before the probe lands so repeated taps cannot
                    // queue duplicate full probes. A repeated failure republishes the
                    // error through SetVentoyInstalledRelease, restoring the row.
                    ReduceResult(
                        state.copy(installedVentoyReadError = null),
                        effects = listOf(UiEffect.RecheckVentoyInstalledRelease()),
                    )
            }

        is UiIntent.RequestBindAutounattend ->
            if (!state.actionsEnabled) {
                ReduceResult(state.withStatus(UiReducer.presenceMessage(state.presence)))
            } else {
                ReduceResult(
                    state,
                    effects = listOf(
                        UiEffect.BindAutounattend(
                            xmlName = intent.xmlName,
                            imagePaths = intent.imagePaths,
                            allowDestructiveTemplate = intent.allowDestructiveTemplate,
                            expectedTemplateSha256 = intent.expectedTemplateSha256,
                            overwrite = intent.overwrite,
                        ),
                    ),
                )
            }

        is UiIntent.RequestUnbindAutounattend ->
            if (!state.actionsEnabled) {
                ReduceResult(state.withStatus(UiReducer.presenceMessage(state.presence)))
            } else {
                ReduceResult(
                    state,
                    effects = listOf(
                        UiEffect.UnbindAutounattend(
                            xmlName = intent.xmlName,
                            imagePaths = listOf(intent.imagePath),
                        ),
                    ),
                )
            }

        is UiIntent.AutounattendBindingsLoaded ->
            ReduceResult(
                state.copy(
                    autounattendBindings = intent.bindings,
                    // Only a new error bumps; null keeps the carried message and sequence.
                    // The engine detail stays out of the user-visible status.
                    statusMessage = intent.error?.let {
                        UiMessage.Key(UiMessageKey.VentoyBindingsLoadFailed)
                    } ?: state.statusMessage,
                    statusSequence =
                        if (intent.error != null) state.statusSequence + 1 else state.statusSequence,
                ),
            )

        is UiIntent.SetAutounattendDestructiveAck -> {
            if (!intent.acked) {
                ReduceResult(
                    state.copy(
                        autounattendDestructiveAckSha256 = null,
                        autounattendDestructiveAckDeviceIdentity = null,
                        autounattendDestructiveAckAttachGeneration = null,
                    ),
                )
            } else {
                // Stamp only the live parsed template on the live attachment. A set
                // arriving after a reload/detach finds no matching document (or a
                // different SHA) and is refused fail-closed.
                val document = (state.autounattendState as? AutounattendState.Parsed)?.document
                val device = state.device
                val sha = document?.templateSha256
                if (document == null || sha == null || device == null) {
                    ReduceResult(state)
                } else {
                    ReduceResult(
                        state.copy(
                            autounattendDestructiveAckSha256 = sha,
                            autounattendDestructiveAckDeviceIdentity = device.identity,
                            autounattendDestructiveAckAttachGeneration = device.attachGeneration,
                        ),
                    )
                }
            }
        }

        else -> null
    }

    /**
     * Bare names resolve under /ventoy; a full path is itself. Display-only path join —
     * rewrite gate uses [sameXmlTarget] / [XmlPath.resolve].
     */
    /**
     * Confirm the target-PC layout acknowledgement. Validation runs against the state with
     * the decision cleared, so the dialog never suppresses its own confirm.
     */
    internal fun confirmDiskLayout(
        state: AppUiState,
        decision: PendingDecision.DiskLayout,
    ): ReduceResult {
        val base = state.withoutDecision()
        val pending = decision.generation
        return when {
            pending.identity != base.device?.identity ||
                pending.attachGeneration != base.device?.attachGeneration ->
                ReduceResult(
                    base.withStatus(UiMessage.Key(UiMessageKey.VentoyAttachmentChanged)),
                )
            !base.actionsEnabled ->
                ReduceResult(base.withStatus(UiReducer.presenceMessage(base.presence)))
            else -> {
                val layout = pending.params.diskLayout
                val layoutProblems =
                    if (layout != null && layout.writeLayout &&
                        pending.params.intents.diskLayout == XmlFieldIntent.Set
                    ) {
                        targetLayoutProblems(layout)
                    } else {
                        emptyList()
                    }
                val plan = autounattendPlanSha256(
                    pending.xmlName,
                    pending.params,
                    pending.imagePaths,
                )
                val snapshotMatches =
                    decision.confirmation.planSha256 == plan &&
                        (pending.expectedPlanSha256 == null ||
                            pending.expectedPlanSha256 == plan)
                when {
                    layoutProblems.isNotEmpty() ->
                        ReduceResult(base.withStatus(layoutProblemMessage(layoutProblems)))
                    !snapshotMatches ->
                        ReduceResult(
                            base.withStatus(
                                UiMessage.Key(UiMessageKey.VentoyGenerationPlanChanged),
                            ),
                        )
                    else -> ReduceResult(
                        base.withStatus(UiMessage.Key(UiMessageKey.GeneratingUnattendXmlLayout)),
                        effects = listOf(
                            UiEffect.GenerateAutounattend(
                                xmlName = pending.xmlName,
                                autounattendParams = pending.params,
                                imagePaths = pending.imagePaths,
                                overwriteXml = pending.overwriteXml,
                                allowDestructiveTemplate = pending.allowDestructiveTemplate,
                                expectedTemplateSha256 = pending.expectedTemplateSha256,
                                expectedPlanSha256 = pending.expectedPlanSha256,
                                renameFromXmlName = pending.renameFromXmlName,
                            ),
                        ),
                    )
                }
            }
        }
    }

    /** Confirm removing the selected image bindings from ventoy.json. */
    internal fun confirmWindowsUnlink(
        state: AppUiState,
        paths: List<String>,
    ): ReduceResult {
        val base = state.withoutDecision()
        return when {
            paths.isEmpty() -> ReduceResult(base)
            !base.actionsEnabled ->
                ReduceResult(base.withStatus(UiReducer.presenceMessage(base.presence)))
            base.device == null ->
                ReduceResult(base.withStatus(UiMessage.Key(UiMessageKey.NoDeviceForLink)))
            else -> ReduceResult(
                base.copy(
                    windowsPendingRemoval = base.windowsPendingRemoval + paths.toSet(),
                ).withStatus(UiMessage.Key(
                    UiMessageKey.VentoyUnlinking,
                    listOf(paths.size),
                )),
                effects = listOf(UiEffect.UnlinkXml(imagePaths = paths)),
            )
        }
    }

    /**
     * Confirm the inspected overwrite decision. Validation runs against the state with the
     * decision already cleared, so the dialog itself never blocks its own confirm.
     */
    internal fun confirmIsoOverwrite(
        state: AppUiState,
        proposal: IsoImportProposal,
    ): ReduceResult {
        val base = state.withoutDecision()
        val device = base.device
        val pick = base.filesPickMode
        val proposalSession = proposal.pickSessionId
        val pickMoved =
            when {
                proposalSession == null -> pick != null
                pick == null -> true
                pick.sessionId != proposalSession -> true
                pick.purpose != FilesPickPurpose.WindowsImage -> true
                !pick.matches(base) -> true
                else ->
                    safePickPath(proposal.directory) !=
                        safePickPath(base.filesScreen.currentPath)
            }
        return when {
            device == null ->
                ReduceResult(base)
            pickMoved ->
                ReduceResult(
                    base.withStatus(UiMessage.Key(UiMessageKey.FilesPickTargetInvalid)),
                )
            !base.actionsEnabled ->
                ReduceResult(base.withStatus(UiReducer.presenceMessage(base.presence)))
            proposal.identity != device.identity ||
                proposal.attachGeneration != device.attachGeneration ||
                proposal.requestGeneration != base.isoImportGeneration ->
                ReduceResult(
                    base.withStatus(UiMessage.Key(UiMessageKey.AttachmentChangedReselectIso)),
                )
            else -> ReduceResult(
                base.withStatus(UiMessage.Key(
                    UiMessageKey.ImportingInto,
                    listOf(proposal.targetName, proposal.directory),
                )),
                effects = listOf(
                    UiEffect.ImportIso(
                        isoImport = proposal,
                        overwrite = proposal.exists,
                        requestGeneration = proposal.requestGeneration,
                    ),
                ),
            )
        }
    }

    internal fun importTarget(directory: String, name: String): String =
        if (directory == "/") "/$name" else "$directory/$name"

    /**
     * Editor policy: a target layout must carry the declared disk size, so the sum can be
     * checked before any confirmation. The XML writer keeps the weaker default because the
     * declared size is not part of the Windows layout.
     */
    internal fun targetLayoutProblems(layout: DiskLayout): List<AutounattendProblem> =
        Autounattend.validate(
            AutounattendParams(diskLayout = layout),
            requireDeclaredDiskSize = true,
        ).problems

    internal fun layoutProblemMessage(
        problems: List<AutounattendProblem>,
    ): UiMessage.InvalidTargetLayout =
        UiMessage.InvalidTargetLayout(problems.distinct())

    /** Immutable snapshot of exactly what the acknowledgement dialog shows. */
    internal fun layoutConfirmation(
        layout: DiskLayout,
        planSha256: String,
    ): DiskLayoutConfirmation =
        DiskLayoutConfirmation(
            diskId = layout.diskId,
            partitionCount = layout.partitions.size,
            writeLayout = layout.writeLayout,
            planSha256 = planSha256,
            partitions = layout.partitions.toList(),
            declaredSizeMb = layout.declaredSizeMb,
            totalMb = diskLayoutTotalMb(layout.partitions),
            remainingMb = diskLayoutRemainingMb(layout),
            installTargetPartitionId = diskLayoutInstallTargetPartitionId(layout.partitions),
            wipe = layout.wipe,
        )

    /**
     * Validate editor-committed rows before they merge into [AppUiState.pendingVentoyControls].
     * Returns the first typed issue, or null when the merge is safe; callers localize it.
     */
    internal fun mergeCommittedVentoyControls(
        state: AppUiState,
        removedKeys: Set<String>,
        settings: List<VentoyControlSetting>,
        discardedKeys: Set<String> = emptySet(),
    ): VentoyControlCatalog.Issue? {
        val merged = mergeVentoyControlPending(
            state.pendingVentoyControls,
            removedKeys,
            settings,
            discardedKeys,
        )
        return VentoyControlCatalog.issue(merged)
    }

    /**
     * Merge editor drafts into existing staged controls instead of replacing the whole list.
     * Known keys staged from the card (StageVentoyControl) stay unless the editor renames,
     * removes, or overrides them. Empty Apply therefore no longer wipes pending known keys.
     * [discardedKeys] erase pending-only rows (never written as stick removals).
     */
    internal fun mergeVentoyControlPending(
        existing: List<VentoyControlSetting>,
        removedKeys: Set<String>,
        settings: List<VentoyControlSetting>,
        discardedKeys: Set<String> = emptySet(),
    ): List<VentoyControlSetting> {
        val staged = LinkedHashMap<String, VentoyControlSetting>()
        existing.forEach { staged[it.key] = it }
        discardedKeys.forEach { staged.remove(it) }
        removedKeys.forEach { key ->
            staged[key] = VentoyControlSetting(key, null)
        }
        settings.forEach { setting ->
            staged[setting.key] = setting
        }
        return staged.values.toList()
    }
}

/** True while the shared operation slot is running this tab's archive download. */
internal fun AppUiState.ventoyDownloadActive(): Boolean =
    operation?.let {
        it.title is OperationTitle.DownloadVentoyRelease &&
            (it.state == OperationState.Running || it.state == OperationState.Queued)
    } == true

/** Localized status for a typed control-validation issue; never leaks an English reducer string. */
internal fun VentoyControlCatalog.Issue.toUiMessage(): UiMessage =
    when (this) {
        VentoyControlCatalog.Issue.EmptyKey ->
            UiMessage.Key(UiMessageKey.VentoyControlKeyEmpty)
        is VentoyControlCatalog.Issue.KeyTooLong ->
            UiMessage.Key(UiMessageKey.VentoyControlKeyTooLong, listOf(max))
        VentoyControlCatalog.Issue.KeyCharset ->
            UiMessage.Key(UiMessageKey.VentoyControlKeyCharset)
        is VentoyControlCatalog.Issue.ValueTooLong ->
            UiMessage.Key(UiMessageKey.VentoyControlValueTooLong, listOf(max))
        VentoyControlCatalog.Issue.ValueControlChars ->
            UiMessage.Key(UiMessageKey.VentoyControlValueControlChars)
        is VentoyControlCatalog.Issue.ValueNotAllowed ->
            UiMessage.Key(
                UiMessageKey.VentoyControlValueNotAllowed,
                listOf(key, expected, actual),
            )
        is VentoyControlCatalog.Issue.DuplicateKey ->
            UiMessage.Key(UiMessageKey.VentoyControlDuplicateKey, listOf(key))
    }
