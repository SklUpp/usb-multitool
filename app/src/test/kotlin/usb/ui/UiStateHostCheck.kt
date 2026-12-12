package usb.ui

import usb.service.OperationTokenGenerator
import usb.fs.FilesystemId
import usb.fs.FormatCatalog
import usb.partition.TableScheme

/**
 * Host-runnable assert self-check (no Android/Compose).
 * Compile with kotlinc against UiModels + feature reducers + UiReducer.
 */
object UiStateHostCheck {

    /** Test-side read of the destructive variant. */
    private fun AppUiState.confirmation(): DestructiveConfirmation? =
        pendingDestructive?.confirmation

    @JvmStatic
    fun main(args: Array<String>) {
        val device =
            DeviceIdentity(
                label = "SanDisk Ultra USB 3.0 (USB 1234:5678)",
                capacityBytes = 31_457_280_000uL,
                // Privileged retention (EFI override, destructive confirmation) requires a
                // stable serial on both sides; serial-less sticks are fail-closed.
                serialNumber = "SN-HOSTCHECK-0001",
            )

        val wipe = DestructiveConfirmation.request(device, DestructiveAction.WIPE)
        require(wipe.identity == device) { "identity missing: ${wipe.identity}" }
        require(wipe.identity.capacityLabel.isNotEmpty()) { "capacity missing" }

        DestructiveAction.entries.forEach { action ->
            val req = DestructiveConfirmation.request(device, action)
            require(req.action == action) { "$action missing action" }
            require(req.identity == device) { "$action missing identity" }
        }

        val absent =
            UiReducer.reduce(
                AppUiState(presence = DevicePresence.Absent),
                UiIntent.RequestDestructive(DestructiveAction.WIPE),
            )
        require(absent.state.confirmation() == null)
        require(absent.state.statusMessage == UiMessage.Key(UiMessageKey.NoDevice))

        val token = OperationTokenGenerator.next()
        val ready =
            AppUiState(
                presence = DevicePresence.Ready,
                device = device,
                partitions =
                    listOf(
                        PartitionTab("1", "VENTOY", readOnly = false, startLba = 0uL, sectorCount = 2048uL),
                        PartitionTab(
                            "2",
                            "VTOYEFI",
                            readOnly = true,
                            isEfiType = true,
                            startLba = 2048uL,
                            sectorCount = 4096uL,
                        ),
                    ),
                selectedPartitionId = "1",
                metadataFingerprint = "base",
                initializationMetadataFingerprintGpt = "gpt-target",
                initializationMetadataFingerprintMbr = "mbr-target",
                imageUri = "content://test/win11.iso",
                imageName = "win11.iso",
                imageSizeBytes = 1024L,
                rawDecodedSizeBytes = 1024L,
                rawDecodedSizeSource = "content://test/win11.iso",
                rawDecodedSha256 = "confirmed-digest",
                rawGeometry =
                    usb.partition.RawRangeGeometry(
                        diskSectorCount = 61_440_000UL,
                        sectorSize = 512,
                        trust = usb.partition.SchemeTrust.Confirmed(TableScheme.MBR),
                    ),
                filesScreen = FilesUiState(
                    files =
                        listOf(
                            FileEntry("win11.iso", isDirectory = false, sizeBytes = 5_000_000_000uL),
                        ),
                    filesListingState = FilesListingState.Loaded,
                )
            )
        require(ready.actionsEnabled)

        // A result only lands while its listing is in flight; Loaded states ignore it.
        val listing = ready.copy(
            filesScreen = ready.filesScreen.copy(
                filesListingState = FilesListingState.Loading,
            )
        )
        val listFailed =
            UiReducer.reduce(
                listing,
                UiIntent.FilesListFailed(
                    path = "/",
                    failure = OperationFailure.SafIo,
                    diagnostic = "Read failed",
                    generation = ready.filesScreen.filesListGeneration,
                    identity = device.identity,
                    partitionId = "1",
                    attachGeneration = device.attachGeneration,
                ),
            )
        require(listFailed.state.filesScreen.filesFailure == OperationFailure.SafIo)
        val retry = UiReducer.reduce(listFailed.state, UiIntent.RefreshFiles)
        val listRecovered =
            UiReducer.reduce(
                retry.state,
                UiIntent.FilesListed(
                    path = "/",
                    files = emptyList(),
                    generation = retry.state.filesScreen.filesListGeneration,
                    identity = device.identity,
                    partitionId = "1",
                    attachGeneration = device.attachGeneration,
                ),
            )
        require(listRecovered.state.filesScreen.filesFailure == null) { "successful listing must clear filesFailure" }
        require(
            UiReducer.reduce(
                listFailed.state,
                UiIntent.DeviceChanged(DevicePresence.Ready, device, partitions = ready.partitions),
            ).state.filesScreen.filesFailure == null,
        ) { "device change must clear filesFailure" }

        val maxMib = PartitionRangeMath.availableMib(16_777_219UL * 2048UL, 2048UL)
        require(maxMib == 16_777_219UL)
        require(PartitionRangeMath.snapToMib(16_777_220f, maxMib) == maxMib) {
            "Float rounding must not cross the exact MiB bound"
        }
        require(PartitionRangeMath.snapToMib(-5f, maxMib) == 0UL)
        require(PartitionRangeMath.snapToMib(Float.NaN, maxMib) == 0UL)
        require(
            PartitionRangeMath.sectorsFor(
                firstAligned = 0UL,
                regionEnd = maxMib * 2048UL,
                startMib = 0UL,
                endMib = maxMib,
                sectorsPerMib = 2048UL,
            )?.second == maxMib * 2048UL,
        )
        require(
            PartitionRangeMath.sectorsFor(
                firstAligned = 0UL,
                regionEnd = 2048UL,
                startMib = 0UL,
                endMib = 2UL,
                sectorsPerMib = 2048UL,
            ) == null,
        )

        val presets = createSizePresets(availableMib = 10_000UL, maxSizeMib = 10_000UL)
        require(presets.first().kind == CreateSizePresetKind.Max) { "Max must lead the presets" }
        require(presets.map { it.sizeMib } == listOf(10_000UL, 5_000UL, 2_500UL, 1_024UL, 4_096UL)) {
            "unexpected preset sizes: ${presets.map { it.sizeMib }}"
        }
        require(
            createSizePresets(availableMib = 10_000UL, maxSizeMib = 4_000UL)
                .map { it.sizeMib } == listOf(4_000UL, 2_000UL, 1_000UL, 1_024UL),
        ) { "presets must respect the room left after the start" }
        require(createSizePresets(availableMib = 0UL, maxSizeMib = 0UL).isEmpty()) {
            "a sub-MiB region must not offer presets"
        }
        require(createSizePresets(availableMib = 1UL, maxSizeMib = 1UL).single().sizeMib == 1UL) {
            "the 1 MiB minimum must still be offered"
        }
        require(
            applyCreateSizePreset(10_000UL, currentStartMib = 9_000UL, requestedSizeMib = 10_000UL) ==
                CreateRangeMib(9_000UL, 10_000UL),
        ) { "an oversized preset must clamp to the remaining room" }
        require(
            applyCreateSizePreset(10_000UL, currentStartMib = 20_000UL, requestedSizeMib = 512UL) ==
                CreateRangeMib(0UL, 512UL),
        ) { "a stale start must fall back to the region base" }
        require(
            applyCreateSizePreset(10_000UL, currentStartMib = 0UL, requestedSizeMib = 0UL) ==
                CreateRangeMib(0UL, 1UL),
        ) { "a preset must never fall below one MiB" }
        require(applyCreateSizePreset(0UL, currentStartMib = 0UL, requestedSizeMib = 1UL) == null)

        val withFree = ready.copy(freeRegions = listOf(FreeRegionUi(2048UL, 4096UL), FreeRegionUi(16384UL, 4096UL)))
        val create = UiReducer.reduce(withFree, UiIntent.RequestCreatePartition(16384UL, 1024UL)).state.confirmation()
        require(create?.createStartLba == 16384UL && create.createSectorCount == 1024UL)
        require(UiReducer.reduce(withFree, UiIntent.RequestCreatePartition(16385UL, 1024UL)).state.confirmation() == null)
        require(UiReducer.reduce(withFree, UiIntent.RequestCreatePartition(16384UL, 4097UL)).state.confirmation() == null)
        val unrecognizedCreate = UiReducer.reduce(
            withFree.copy(partitionTableRecognized = false),
            UiIntent.RequestCreatePartition(16384UL, 1024UL),
        )
        require(unrecognizedCreate.state.confirmation() == null) {
            "an unrecognized table must not open a create confirmation"
        }
        require(unrecognizedCreate.state.statusMessage == UiMessage.Key(UiMessageKey.SchemeUnknown))
        require(create != null) { "create confirmation missing" }
        require(create.createName == null && create.createFormatId == null && create.volumeLabel == "")

        val gptFree = withFree.copy(partitionScheme = TableScheme.GPT)
        val named =
            requireNotNull(
                UiReducer.reduce(
                    gptFree,
                    UiIntent.RequestCreatePartition(
                        16384UL,
                        1024UL,
                        name = "  Data  ",
                        formatId = FilesystemId.EXT,
                        volumeLabel = "MEDIA",
                    ),
                ).state.confirmation(),
            ) { "trimmed GPT name must be pinned in the confirmation" }
        require(named.createName == "Data")
        require(named.createFormatId == FilesystemId.EXT)
        require(named.volumeLabel == "MEDIA")
        require(
            UiReducer.reduce(
                withFree,
                UiIntent.RequestCreatePartition(16384UL, 1024UL, name = "Data"),
            ).state.confirmation() == null,
        ) { "a name without a GPT scheme must be refused, not dropped" }
        require(
            UiReducer.reduce(
                gptFree,
                UiIntent.RequestCreatePartition(16384UL, 1024UL, name = "x".repeat(37)),
            ).state.confirmation() == null,
        )
        require(
            UiReducer.reduce(
                gptFree,
                UiIntent.RequestCreatePartition(16384UL, 1024UL, formatId = FilesystemId.EXT, volumeLabel = "x".repeat(16)),
            ).state.confirmation() == null,
        ) { "EXT labels are limited to 15 UTF-8 bytes" }

        val gptFormatted =
            ready.copy(
                partitionScheme = TableScheme.GPT,
                rawGeometry = usb.partition.RawRangeGeometry(
                    diskSectorCount = device.capacityBytes / 512UL,
                    sectorSize = 512,
                    trust = usb.partition.SchemeTrust.Confirmed(TableScheme.GPT),
                ),
                partitions = ready.partitions.map {
                    if (it.id == "1") it.copy(filesystemId = FilesystemId.NTFS) else it
                },
            )
        val rename = requireNotNull(
            UiReducer.reduce(gptFormatted, UiIntent.RequestRenamePartition(" Media "))
                .state.confirmation(),
        )
        require(rename.action == DestructiveAction.RENAME_PARTITION && rename.partitionName == "Media")
        require(rename.partitionStartLba == 0UL && rename.partitionSectorCount == 2048UL)
        require(UiReducer.reduce(gptFormatted, UiIntent.RequestRenamePartition("VENTOY")).state.confirmation() == null)
        require(
            UiReducer.reduce(
                gptFormatted.copy(selectedPartitionId = "2"),
                UiIntent.RequestRenamePartition("NEW"),
            ).state.confirmation() == null,
        ) { "protected VTOYEFI name must not be renamed" }
        require(UiReducer.reduce(ready, UiIntent.RequestRenamePartition("Media")).state.confirmation() == null) {
            "unknown scheme must not accept a GPT name"
        }
        val label =
            requireNotNull(
                UiReducer.reduce(gptFormatted, UiIntent.RequestRenameVolumeLabel(" MEDIA "))
                    .state.confirmation(),
            )
        require(label.action == DestructiveAction.RENAME_VOLUME_LABEL && label.volumeLabel == "MEDIA")
        require(
            UiReducer.reduce(
                gptFormatted.copy(
                    partitions = gptFormatted.partitions.map {
                        if (it.id == "1") it.copy(filesystemId = FilesystemId.EXT) else it
                    },
                ),
                UiIntent.RequestRenameVolumeLabel("MEDIA"),
            ).state.confirmation() == null,
        ) { "EXT label rename has no native setter" }
        require(
            UiReducer.reduce(
                gptFormatted.copy(
                    partitions = gptFormatted.partitions.map {
                        if (it.id == "1") it.copy(filesystemId = FilesystemId.FAT) else it
                    },
                ),
                UiIntent.RequestRenameVolumeLabel("bad/name"),
            ).state.confirmation() == null,
        ) { "FAT-invalid characters must be refused before writing" }

        val initGpt = requireNotNull(
            UiReducer.reduce(
                gptFormatted,
                UiIntent.RequestInitializePartitionTable(PartitionScheme.Mbr),
            ).state.confirmation(),
        )
        require(initGpt.initialScheme == PartitionScheme.Gpt && initGpt.targetScheme == PartitionScheme.Mbr)
        require(initGpt.initialPartitions.size == gptFormatted.partitions.size)
        require(
            UiReducer.reduce(
                gptFormatted,
                UiIntent.RequestInitializePartitionTable(PartitionScheme.Gpt),
            ).state.confirmation() == null,
        ) { "same scheme must be refused" }
        require(
            UiReducer.reduce(
                gptFormatted.copy(partitionTableAmbiguous = true),
                UiIntent.RequestInitializePartitionTable(PartitionScheme.Mbr),
            ).state.confirmation() == null,
        ) { "ambiguous layout must be refused fail-closed" }

        val permission =
            ready.copy(presence = DevicePresence.PermissionRequired)
        require(!permission.actionsEnabled)

        val busy =
            ready.copy(
                presence = DevicePresence.Busy,
                operation =
                    OperationProgress(
                        state = OperationState.Running,
                        title = OperationTitle.Destructive(DestructiveAction.RAW_WRITE),
                        token = token,
                        bytesDone = 10,
                        bytesTotal = 100,
                    ),
            )
        require(busy.isRunning)
        require(!busy.actionsEnabled)

        val runningBlocked =
            UiReducer.reduce(busy, UiIntent.RequestDestructive(DestructiveAction.WIPE))
        require(runningBlocked.state.confirmation() == null)

        fun statusOf(state: OperationState, failure: OperationFailure? = null): UiMessage? =
            UiReducer.reduce(
                ready,
                UiIntent.OperationBegan(OperationProgress(state, OperationTitle.Upload, token, failure = failure))
            ).state.statusMessage

        require(statusOf(OperationState.Completed) == UiMessage.Key(UiMessageKey.Success))
        require(statusOf(OperationState.Cancelled) == UiMessage.Key(UiMessageKey.CancelledStatus))
        require(statusOf(OperationState.Failed, OperationFailure.SafIo) == UiMessage.Failure(OperationFailure.SafIo))
        require(statusOf(OperationState.Partial, OperationFailure.SafIo) == UiMessage.Failure(OperationFailure.SafIo))
        val resultToken = OperationTokenGenerator.next()
        val resultBegan = UiReducer.reduce(
            ready,
            UiIntent.OperationBegan(OperationProgress(OperationState.Running, OperationTitle.RescueBackup, resultToken)),
        ).state
        require(
            UiReducer.reduce(
                resultBegan,
                UiIntent.OperationUpdated(
                    OperationProgress(
                        OperationState.Completed,
                        OperationTitle.RescueBackup,
                        token = resultToken,
                        resultMessage = "saved /a.bin",
                    ),
                ),
            ).state.statusMessage == UiMessage.Raw("saved /a.bin"),
        ) { "resultMessage must replace the bare Success label" }

        require(
            UiReducer.reduce(ready, UiIntent.StartReadScan).effects.single() is UiEffect.ReadScan,
        ) { "read scan must submit real disk work" }
        val readyWithFolder = ready.copy(
            backupFolderUri = "content://tree/backups",
            backupFolderName = "Backups",
            backupFolderUsable = true,
        )
        require(
            UiReducer.reduce(readyWithFolder, UiIntent.StartRescueBackup).effects.single()
                is UiEffect.RescueBackup,
        ) { "rescue backup must submit real disk work" }
        require(
            UiReducer.reduce(readyWithFolder, UiIntent.CaptureGptBackup).effects.single()
                is UiEffect.CaptureGptBackup,
        ) { "GPT capture must submit real disk work" }

        // exFAT repair keeps its enabling check while the confirmation is open; Cancel
        // therefore returns to the same Repair decision, while confirming drops it.
        val exfatPartition = PartitionTab(
            id = "1",
            name = "DATA",
            readOnly = false,
            filesystemId = FilesystemId.EXFAT,
            startLba = 0uL,
            sectorCount = 2048uL,
        )
        val dirtyCheck = ExfatCheckOutcome(
            partitionId = "1",
            clean = false,
            repaired = false,
            summary = "Errors remain",
        )
        val exfatReady = ready.copy(
            partitions = listOf(exfatPartition),
            selectedPartitionId = "1",
            partitionScheme = TableScheme.GPT,
            exfatCheckOutcome = dirtyCheck,
        )
        val repairAsk = UiReducer.reduce(exfatReady, UiIntent.RequestExfatRepair("1"))
        require(repairAsk.state.confirmation() != null) { "repair must ask for confirmation" }
        require(repairAsk.state.exfatCheckOutcome == dirtyCheck) {
            "opening repair must keep the check outcome"
        }
        val repairCancelled = UiReducer.reduce(repairAsk.state, UiIntent.DismissDecision)
        require(repairCancelled.state.exfatCheckOutcome == dirtyCheck) {
            "cancelling repair must restore the previous check outcome"
        }
        val repairGo =
            UiReducer.reduce(repairAsk.state, UiIntent.ConfirmDecision(repairAsk.state.decisionGeneration))
        require(
            (repairGo.effects.single() as UiEffect.SubmitDestructive).action ==
                DestructiveAction.EXFAT_REPAIR,
        )
        require(repairGo.state.exfatCheckOutcome == null) {
            "starting repair must drop the stale check outcome"
        }
        val cleanCheck = UiReducer.reduce(
            exfatReady.copy(exfatCheckOutcome = dirtyCheck.copy(clean = true)),
            UiIntent.RequestExfatRepair("1"),
        )
        require(cleanCheck.state.confirmation() == null)
        require(cleanCheck.state.statusMessage == UiMessage.Key(UiMessageKey.ExfatCheckRequired))
        val repairedCheck = UiReducer.reduce(
            exfatReady.copy(exfatCheckOutcome = dirtyCheck.copy(repaired = true)),
            UiIntent.RequestExfatRepair("1"),
        )
        require(repairedCheck.state.confirmation() == null) {
            "a completed repair must not enable another repair"
        }

        // Replacing one half of a rescue pair drops the other half; picking the missing
        // map after an image keeps that image.
        val rescuePair = ready.copy(
            rescueImageUri = "content://docs/a.img",
            rescueMapUri = "content://docs/a.map",
        )
        val newImage = UiReducer.reduce(
            rescuePair,
            UiIntent.SetRescueImage("content://docs/b.img"),
        ).state
        require(newImage.rescueImageUri == "content://docs/b.img")
        require(newImage.rescueMapUri == null) { "a new image must drop the old map" }
        val mapAfterImage = UiReducer.reduce(
            ready.copy(rescueImageUri = "content://docs/a.img"),
            UiIntent.SetRescueMap("content://docs/a.map"),
        ).state
        require(mapAfterImage.rescueImageUri == "content://docs/a.img") {
            "picking the missing map must keep the image"
        }
        // The merged backup/restore card only switches panes; picking in one pane must
        // never clear the other pane's selection, so a pane switch shows both untouched.
        val bothPicked = UiReducer.reduce(
            rescuePair.copy(backupUri = "content://backup/gpt.bin"),
            UiIntent.SetBackupFile("content://backup/other.bin"),
        ).state
        require(bothPicked.rescueImageUri == "content://docs/a.img") {
            "picking a GPT dump must keep the rescue image"
        }
        require(bothPicked.rescueMapUri == "content://docs/a.map") {
            "picking a GPT dump must keep the rescue map"
        }
        val rescueAfterGpt = UiReducer.reduce(
            bothPicked,
            UiIntent.SetRescueImage("content://docs/c.img"),
        ).state
        require(rescueAfterGpt.backupUri == "content://backup/other.bin") {
            "replacing the rescue image must keep the GPT dump"
        }

        val noBackup =
            UiReducer.reduce(ready, UiIntent.RequestDestructive(DestructiveAction.GPT_RESTORE))
        require(noBackup.state.confirmation() == null)
        require(noBackup.state.statusMessage == UiMessage.Key(UiMessageKey.ChooseGptBackup))

        val picked = UiReducer.reduce(ready, UiIntent.SetBackupFile("content://backup/gpt.bin"))
        require(picked.state.backupUri == "content://backup/gpt.bin")
        require(picked.state.statusMessage == UiMessage.Key(UiMessageKey.BackupReady, listOf("gpt.bin")))
        val restorePending =
            UiReducer.reduce(
                picked.state,
                UiIntent.RequestDestructive(DestructiveAction.GPT_RESTORE),
            )
        require(restorePending.state.confirmation() != null)
        require(
            (UiReducer.reduce(restorePending.state, UiIntent.ConfirmDecision(restorePending.state.decisionGeneration))
                .effects.single() as UiEffect.SubmitDestructive).action == DestructiveAction.GPT_RESTORE,
        )
        require(DestructiveAction.entries.none { it.name.contains("FAKE") }) {
            "fake-capacity action must stay removed"
        }

        val pending =
            UiReducer.reduce(ready, UiIntent.RequestRawWrite(0UL))
        require(pending.state.confirmation() != null)
        require(pending.state.confirmation()!!.rawSectorCount == 2UL)
        val disconnected =
            UiReducer.reduce(
                pending.state,
                UiIntent.DeviceChanged(presence = DevicePresence.Disconnected),
            )
        require(disconnected.state.confirmation() == null)
        require(disconnected.state.statusMessage == UiMessage.Key(UiMessageKey.DeviceDisconnected))

        val confirmed = UiReducer.reduce(pending.state, UiIntent.ConfirmDecision(pending.state.decisionGeneration))
        require(
            (confirmed.effects.single() as UiEffect.SubmitDestructive).action == DestructiveAction.RAW_WRITE,
        )

        val linkReq =
            UiReducer.reduce(
                ready,
                UiIntent.IsoActionRequested("win11.iso", IsoAction.LinkXml),
            )
        require(linkReq.effects.isEmpty()) { "LinkXml must confirm before write" }
        require(linkReq.state.confirmation() != null)
        require(linkReq.state.confirmation()!!.action == DestructiveAction.VENTOY_LINK_XML)
        require(!linkReq.state.confirmation()!!.linkOverwrite)
        val link =
            UiReducer.reduce(linkReq.state, UiIntent.ConfirmDecision(linkReq.state.decisionGeneration))
        require(link.effects.single() is UiEffect.LinkXml)
        require((link.effects.single() as UiEffect.LinkXml).imagePaths.first() == "win11.iso")
        require(!(link.effects.single() as UiEffect.LinkXml).linkOverwrite)

        val efi = ready.copy(selectedPartitionId = "2")
        listOf(
            createFolderIntent(efi, "reports"),
            UiIntent.DeleteEntry("win11.iso"),
            UiIntent.UploadFile("content://test/new.iso"),
        ).forEach { intent ->
            val blocked = UiReducer.reduce(efi, intent)
            require(blocked.effects.isEmpty()) { "$intent wrote to a read-only partition" }
            require(
                blocked.state.statusMessage ==
                    UiMessage.Key(UiMessageKey.ReadOnlyPartition, listOf("VTOYEFI")),
            ) {
                "no explicit read-only status for $intent: ${blocked.state.statusMessage}"
            }
        }
        val efiEnabled = UiReducer.reduce(efi, UiIntent.SetVtoyEfiWritable("2", true)).state
        require(efiEnabled.vtoyEfiWriteEnabled)
        val sameAttach = UiReducer.reduce(
            efiEnabled,
            UiIntent.DeviceChanged(
                DevicePresence.Ready,
                efiEnabled.device,
                partitions = efiEnabled.partitions,
            ),
        ).state
        require(sameAttach.vtoyEfiWriteEnabled) {
            "partition refresh on the same attach must keep the EFI override"
        }
        val reattached = UiReducer.reduce(
            efiEnabled,
            UiIntent.DeviceChanged(
                DevicePresence.Ready,
                efiEnabled.device?.copy(
                    attachGeneration = (efiEnabled.device?.attachGeneration ?: 0L) + 1L,
                ),
            ),
        ).state
        require(!reattached.vtoyEfiWriteEnabled) {
            "EFI write override must reset when the device is re-attached"
        }
        require(
            UiReducer.reduce(efiEnabled, UiIntent.UploadFile("content://test/new.iso"))
                .effects.single() is UiEffect.UploadFile,
        ) { "enabled VTOYEFI writes must be allowed" }
        val downloadBinding =
            FilesDownloadBinding(
                "/",
                "win11.iso",
                0uL,
                UiAttachmentPin(efi.device!!, efi.partitions.first { it.id == "2" }),
            )
        require(
            UiReducer.reduce(
                efi.copy(
                    filesScreen = efi.filesScreen.copy(
                        currentPath = "/",
                        files = listOf(FileEntry("win11.iso", false, 0uL)),
                    )
                ),
                UiIntent.DownloadFile(downloadBinding, "content://test/out"),
            ).effects.single() is UiEffect.DownloadFile,
        ) { "download is a read path and must stay allowed" }

        val running = ready.copy(
            presence = DevicePresence.Busy,
            operation = OperationProgress(OperationState.Running, OperationTitle.Destructive(DestructiveAction.RAW_WRITE), token, bytesTotal = 100),
        )
        val switched = UiReducer.reduce(running, UiIntent.SelectPartition("2"))
        require(switched.effects.isEmpty()) { "partition switch during a write must not list" }
        require(switched.state.selectedPartitionId == "1") { "partition switched mid-write" }
        require(switched.state.statusMessage == UiMessage.Key(UiMessageKey.DeviceBusy)) {
            "unexpected status: ${switched.state.statusMessage}"
        }

        // Theme has exactly two states; dark is the default.
        val defaultTheme = AppUiState()
        require(defaultTheme.darkTheme) { "expected dark theme by default" }

        // Tab ownership: work tabs are stored in AppUiState.tab; Settings is a route.
        require(!ShellTab.Settings.isWorkTab) { "Settings must stay route-only" }
        require(ShellTab.entries.count { it.isWorkTab } == 4) {
            "expected four work tabs, got ${ShellTab.entries.count { it.isWorkTab }}"
        }
        val settingsSelection = UiReducer.reduce(defaultTheme, UiIntent.SelectTab(ShellTab.Settings))
        require(settingsSelection.state == defaultTheme) {
            "SelectTab(Settings) must not write the work tab"
        }
        require(settingsSelection.effects.isEmpty()) {
            "SelectTab(Settings) must not emit effects"
        }
        for (tab in ShellTab.entries.filter { it.isWorkTab }) {
            val selected = UiReducer.reduce(defaultTheme, UiIntent.SelectTab(tab)).state
            require(selected.tab == tab) { "work tab $tab was not selected" }
        }
        // Consent lives in a tab: switching would unmount its only host while the payload
        // stayed live, so every pending consent blocks the switch.
        val unlinkPending = AppUiState(
            presence = DevicePresence.Ready,
            device = device,
            tab = ShellTab.Ventoy,
            partitions = listOf(
                PartitionTab(
                    id = "1",
                    name = "USB",
                    readOnly = false,
                    startLba = 2048uL,
                    sectorCount = 4096uL,
                    filesystemId = FilesystemId.FAT,
                ),
            ),
            selectedPartitionId = "1",
            pendingDecision = PendingDecision.WindowsUnlink(listOf("/ISO/win.iso")),
        )
        val blockedSwitch = UiReducer.reduce(unlinkPending, UiIntent.SelectTab(ShellTab.Files))
            .state
        require(blockedSwitch.tab == ShellTab.Ventoy) {
            "consent must hold the tab, got ${blockedSwitch.tab}"
        }
        require(blockedSwitch.statusMessage == UiMessage.Key(UiMessageKey.WaitForOperation)) {
            "blocked consent switch must explain itself"
        }
        val lightTheme = UiReducer.reduce(
            defaultTheme,
            UiIntent.SetThemeMode(AppThemeMode.Light),
        ).state
        require(lightTheme.darkTheme == false) { "expected light theme false" }
        val backToDark = UiReducer.reduce(
            lightTheme,
            UiIntent.SetThemeMode(AppThemeMode.Dark),
        ).state
        require(backToDark.darkTheme == true) { "expected dark theme true again" }

        // Log: clearing is immediate even while an operation runs, keeps the operation and
        // the selected tab, and new entries are accepted right after. The single bounded
        // journal is out of state; log intents leave the root state untouched.
        val logged = running.copy(tab = ShellTab.Partitions)
        val loggedToken = logged.operation!!.token
        var journal: List<JournalEntry> = listOf(
            JournalEntry("first", loggedToken),
            JournalEntry("second", loggedToken),
        )
        journal = JournalReducer.reduce(journal, UiIntent.ClearLog).orEmpty()
        require(journal.isEmpty()) { "clear must drop journal lines" }
        val clearedLog = UiReducer.reduce(logged, UiIntent.ClearLog).state
        require(clearedLog == logged) { "clear must not touch the root state" }
        require(clearedLog.operation == logged.operation) { "clear must not stop the operation" }
        require(clearedLog.tab == ShellTab.Partitions) { "clear must not switch tabs" }
        journal = JournalReducer.reduce(
            journal,
            UiIntent.AppendLog("after clear"),
            loggedToken,
        ).orEmpty()
        require(journal.map { it.line } == listOf("after clear")) {
            "log must accept new entries after clear"
        }
        require(operationJournalLines(journal, loggedToken) == listOf("after clear")) {
            "status dialog must show the current operation's journal tail"
        }
        require(operationJournalLines(journal, null).isEmpty()) {
            "idle lines must not be attributed to an operation"
        }
        require(
            UiReducer.reduce(logged, UiIntent.AppendLog("after clear")).state == logged,
        ) { "log append must leave the root state untouched" }
        require(
            JournalReducer.reduce(
                journal,
                UiIntent.OperationCleared(loggedToken),
                loggedToken,
            ) == null,
        ) { "OperationCleared must retire the strip, not touch the journal" }
        require(operationJournalLines(journal, loggedToken) == listOf("after clear")) {
            "journal history must survive the operation clear"
        }
        require(logClipboardText(listOf("a", "b")) == "a\nb") {
            "copy-all text must keep lines in order"
        }

        // RunSelfTest produces effect and updates status
        val selfTest = UiReducer.reduce(ready, UiIntent.RunSelfTest)
        require(selfTest.effects.single() is UiEffect.RunSelfTest)
        require(selfTest.state.statusMessage == UiMessage.Key(UiMessageKey.SelfTestStarting))
        val blockedSelfTest = UiReducer.reduce(running, UiIntent.RunSelfTest)
        require(blockedSelfTest.effects.isEmpty()) { "self-test while running must be blocked" }
        require(blockedSelfTest.state.statusMessage == UiMessage.Key(UiMessageKey.OperationInProgress))

        val noPart = ready.copy(selectedPartitionId = null)
        val renameBinding = PartitionBinding(
            device = ready.device!!,
            partitionId = "1",
            startLba = 0uL,
            sectorCount = 2048uL,
        )
        require(
            UiReducer.reduce(
                ready,
                UiIntent.RenameEntry("win11.iso", "a/b", renameBinding),
            ).effects.isEmpty(),
        )
        val renameEffect =
            UiReducer.reduce(
                ready,
                UiIntent.RenameEntry("win11.iso", "win.iso", renameBinding),
            ).effects.single()
        val renameEntry = renameEffect as UiEffect.RenameEntry
        require(renameEntry.newName == "win.iso")
        require(renameEntry.binding == renameBinding)
        val staleDevice = ready.copy(device = ready.device!!.copy(attachGeneration = 1L))
        val staleRename =
            UiReducer.reduce(
                staleDevice,
                UiIntent.RenameEntry("win11.iso", "win.iso", renameBinding),
            )
        require(staleRename.effects.isEmpty())
        require(staleRename.state.statusMessage == UiMessage.Key(UiMessageKey.TargetChanged))
        val roleRequest =
            UiReducer.reduce(ready, UiIntent.RequestSetPartitionRole(PartitionRole.Efi))
        require(roleRequest.state.confirmation()?.partitionRole == PartitionRole.Efi)
        require(roleRequest.state.confirmation()?.action == DestructiveAction.SET_PARTITION_ROLE)
        require(roleRequest.state.confirmation()?.partitionStartLba == 0uL)
        val bootRequest =
            UiReducer.reduce(ready, UiIntent.RequestSetPartitionBootable(true))
        require(bootRequest.state.confirmation()?.partitionBootable == true)

        val damaged = ready.copy(partitionTableDamaged = true)
        val damagedDelete =
            UiReducer.reduce(damaged, UiIntent.RequestDestructive(DestructiveAction.DELETE_PARTITION))
        require(damagedDelete.state.confirmation() == null)
        require(damagedDelete.state.statusMessage == UiMessage.Key(UiMessageKey.GptPrimaryDamaged))
        val damagedFormat =
            UiReducer.reduce(damaged, UiIntent.RequestDestructive(DestructiveAction.FORMAT_PARTITION))
        require(damagedFormat.state.confirmation()?.action == DestructiveAction.FORMAT_PARTITION)

        val deleteBlocked = UiReducer.reduce(noPart, UiIntent.RequestDestructive(DestructiveAction.DELETE_PARTITION))
        require(deleteBlocked.state.confirmation() == null)
        require(deleteBlocked.state.statusMessage == UiMessage.Key(UiMessageKey.SelectPartitionFirst))
        val formatBlocked = UiReducer.reduce(noPart, UiIntent.RequestDestructive(DestructiveAction.FORMAT_PARTITION))
        require(formatBlocked.state.confirmation() == null)
        require(formatBlocked.state.statusMessage == UiMessage.Key(UiMessageKey.SelectPartitionFirst))

        require(ready.vtoyBypassChecks == null) { "default must preserve existing ventoy.json" }
        val bypassToggle = UiReducer.reduce(ready, UiIntent.SetVtoyBypassChecks(true)).state
        require(bypassToggle.vtoyBypassChecks == true)
        val bypassOff = UiReducer.reduce(bypassToggle, UiIntent.SetVtoyBypassChecks(false)).state
        require(bypassOff.vtoyBypassChecks == false)
        val bypassKeep = UiReducer.reduce(bypassOff, UiIntent.SetVtoyBypassChecks(null)).state
        require(bypassKeep.vtoyBypassChecks == null)
        val localToggle = UiReducer.reduce(bypassKeep, UiIntent.SetVtoyLocalAccount(true)).state
        require(localToggle.vtoyLocalAccount == true)
        val overwriteIntent = UiIntent.LinkOverwriteAvailable(
            fileName = "win.iso",
            imagePaths = listOf("/ISO/win.iso"),
            templatePath = "/ventoy/unattend.xml",
            templateSha256 = "0f00",
            allowDestructiveTemplate = true,
            expectedIdentity = device.identity,
            expectedAttachGeneration = device.attachGeneration,
        )
        val overwrite = UiReducer.reduce(ready, overwriteIntent).state
        val overwriteConfirm = overwrite.confirmation()
        require(overwriteConfirm?.action == DestructiveAction.VENTOY_LINK_XML)
        require(overwriteConfirm.linkOverwrite) { "overwrite flag missing" }
        require(overwriteConfirm.isoName == "win.iso")
        require(overwriteConfirm.imagePaths == listOf("/ISO/win.iso"))
        require(overwriteConfirm.templatePath == "/ventoy/unattend.xml")
        require(overwriteConfirm.templateSha256 == "0f00")
        require(overwriteConfirm.allowDestructiveTemplate) { "destructive opt-in dropped" }
        require(overwriteConfirm.identity == device)
        val overwriteConfirmed = UiReducer.reduce(overwrite, UiIntent.ConfirmDecision(overwrite.decisionGeneration))
        val overwriteEffect = overwriteConfirmed.effects.single() as UiEffect.LinkXml
        require(overwriteEffect.linkOverwrite)
        require(overwriteEffect.allowDestructiveTemplate) { "destructive opt-in lost on confirm" }
        require(overwriteEffect.imagePaths == listOf("/ISO/win.iso"))
        require(overwriteEffect.templatePath == "/ventoy/unattend.xml")
        require(overwriteEffect.confirmation.templateSha256 == "0f00")
        val plainOverwrite = UiReducer.reduce(
            ready,
            overwriteIntent.copy(allowDestructiveTemplate = false),
        ).state
        require(plainOverwrite.confirmation()?.allowDestructiveTemplate == false)
        val plainLink = UiReducer.reduce(plainOverwrite, UiIntent.ConfirmDecision(plainOverwrite.decisionGeneration))
            .effects.single() as UiEffect.LinkXml
        require(!plainLink.allowDestructiveTemplate) { "plain overwrite must stay non-destructive" }
        val overwriteCancelled = UiReducer.reduce(overwrite, UiIntent.DismissDecision)
        require(overwriteCancelled.state.confirmation() == null)
        require(overwriteCancelled.effects.isEmpty()) { "cancel must not write" }
        val staleOverwrite = UiReducer.reduce(
            ready.copy(device = device.copy(attachGeneration = device.attachGeneration + 1L)),
            overwriteIntent,
        ).state
        require(staleOverwrite.confirmation() == null)
        require(staleOverwrite.statusMessage == UiMessage.Key(UiMessageKey.LinkMismatch))

        val cancelEffect = UiReducer.reduce(ready, UiIntent.CancelOperation(token))
        require(cancelEffect.effects.isEmpty()) { "inactive token must not cancel" }
        val staged = ready.copy(stagedRawImagePath = "/staging/old.img", stagedRawImageLabel = "old")
        val stagedBusy = staged.copy(operation = OperationProgress(OperationState.Running, OperationTitle.Destructive(DestructiveAction.RAW_WRITE), token, bytesTotal = 1))
        require(UiReducer.reduce(stagedBusy, UiIntent.ClearStagedRawImage()).state.stagedRawImagePath == "/staging/old.img")
        require(UiReducer.reduce(stagedBusy, UiIntent.SetStagedRawImage("/staging/new.img", "new")).state.stagedRawImagePath == "/staging/old.img")
        val stagedConfirmed = staged.copy(pendingDecision = PendingDecision.Destructive(DestructiveConfirmation.request(device, DestructiveAction.RAW_WRITE)))
        require(UiReducer.reduce(stagedConfirmed, UiIntent.ClearStagedRawImage()).state.stagedRawImagePath == "/staging/old.img")
        val activeCancel = UiReducer.reduce(stagedBusy, UiIntent.CancelOperation(token))
        require(activeCancel.effects.single() is UiEffect.CancelOperation)

        val tokenA = OperationTokenGenerator.next()
        val tokenB = OperationTokenGenerator.next()
        val begunA = UiReducer.reduce(
            ready,
            UiIntent.OperationBegan(OperationProgress(OperationState.Running, OperationTitle.Upload, tokenA)),
        ).state
        val begunB = UiReducer.reduce(
            begunA,
            UiIntent.OperationBegan(OperationProgress(OperationState.Running, OperationTitle.Upload, tokenB)),
        ).state
        require(begunB.operation?.token == tokenB)
        require(
            UiReducer.reduce(
                begunB,
                UiIntent.OperationUpdated(OperationProgress(OperationState.Completed, OperationTitle.Upload, tokenA)),
            ).state == begunB,
        )
        val terminalB = UiReducer.reduce(
            begunB,
            UiIntent.OperationUpdated(OperationProgress(OperationState.Completed, OperationTitle.Upload, tokenB)),
        ).state
        require(
            UiReducer.reduce(
                terminalB,
                UiIntent.OperationUpdated(OperationProgress(OperationState.Running, OperationTitle.Upload, tokenB)),
            ).state == terminalB,
        )
        val corrupt = ready.copy(tableValid = false)
        val createBlocked = UiReducer.reduce(corrupt, UiIntent.RequestDestructive(DestructiveAction.CREATE_PARTITION))
        require(createBlocked.state.confirmation() == null)
        require(createBlocked.state.statusMessage == UiMessage.Key(UiMessageKey.CorruptTableCreate))

        val busyReset = UiReducer.reduce(
            ready.copy(pendingDecision = PendingDecision.Destructive(DestructiveConfirmation.request(device, DestructiveAction.WIPE))),
            UiIntent.DeviceChanged(presence = DevicePresence.Busy),
        )
        require(busyReset.state.confirmation() == null) { "DeviceChanged(Busy) must clear pendingConfirmation" }

        val confirmCorrupt = UiReducer.reduce(
            ready.copy(
                tableValid = false,
                pendingDecision = PendingDecision.Destructive(DestructiveConfirmation.request(device, DestructiveAction.CREATE_PARTITION)),
            ),
            UiIntent.ConfirmDecision(0L),
        )
        require(confirmCorrupt.state.confirmation() == null)
        require(confirmCorrupt.effects.isEmpty()) { "ConfirmDestructive on corrupt table must not emit SubmitDestructive" }

        val confirmNoSelection = UiReducer.reduce(
            ready.copy(
                selectedPartitionId = null,
                pendingDecision = PendingDecision.Destructive(DestructiveConfirmation.request(device, DestructiveAction.DELETE_PARTITION, "1")),
            ),
            UiIntent.ConfirmDecision(0L),
        )
        require(confirmNoSelection.state.confirmation() == null)
        require(confirmNoSelection.effects.isEmpty()) { "ConfirmDestructive without selection must not emit SubmitDestructive" }

        println("UiStateHostCheck PASS")

        // Format picker host invariants (FormatCatalog — no Formatter/JNI).
        require(
            FormatCatalog.supportedFormatIds() ==
                listOf(FilesystemId.FAT, FilesystemId.EXFAT, FilesystemId.EXT, FilesystemId.NTFS),
        )
        val fmtReady =
            AppUiState(
                presence = DevicePresence.Ready,
                device = device,
                partitions = listOf(PartitionTab("1", "DATA", readOnly = false)),
                selectedPartitionId = "1",
                selectedFormatId = FilesystemId.EXFAT,
            )
        val fmtReq =
            UiReducer.reduce(fmtReady, UiIntent.RequestDestructive(DestructiveAction.FORMAT_PARTITION))
        require(fmtReq.state.confirmation() != null)
        require(fmtReq.state.confirmation()!!.formatId == FilesystemId.EXFAT)
        require(fmtReq.state.confirmation()!!.formatId == FilesystemId.EXFAT)
        val fmtGo = UiReducer.reduce(fmtReq.state, UiIntent.ConfirmDecision(fmtReq.state.decisionGeneration))
        require((fmtGo.effects.single() as UiEffect.SubmitDestructive).confirmation.formatId == FilesystemId.EXFAT)
        require((fmtGo.effects.single() as UiEffect.SubmitDestructive).confirmation.partitionId == "1")
        require((fmtGo.effects.single() as UiEffect.SubmitDestructive).confirmation.partitionStartLba == null) { "missing geometry must remain explicit" }
        val blockedSel =
            UiReducer.reduce(fmtReq.state, UiIntent.SelectFormatFilesystem(FilesystemId.EXT))
        require(blockedSel.state.selectedFormatId == FilesystemId.EXFAT)
        require(blockedSel.state.confirmation() != null)
        // Choose Image / SetImage must not clear staged source while busy.
        run {
            val device = DeviceIdentity(
                label = "SanDisk Ultra USB 3.0 (USB 1234:5678)",
                capacityBytes = 31_457_280uL,
                serialNumber = "SN-TEST",
            )
            val busy = AppUiState(
                presence = DevicePresence.Ready,
                device = device,
                stagedRawImagePath = "/data/staging/raw-1-img.bin",
                stagedRawImageLabel = "img.bin",
                operation = OperationProgress(state = OperationState.Running, title = OperationTitle.Destructive(DestructiveAction.RAW_WRITE), token = OperationTokenGenerator.next()),
            )
            require(!busy.actionsEnabled)
            val blocked = UiReducer.reduce(busy, UiIntent.SetImage("content://new.iso"))
            require(blocked.state.stagedRawImagePath == "/data/staging/raw-1-img.bin")
            require(blocked.state.imageUri == null)
            require(blocked.effects.isEmpty())

            val idle = busy.copy(operation = null)
            require(idle.actionsEnabled)
            val ok = UiReducer.reduce(idle, UiIntent.SetImage("content://new.iso"))
            require(ok.state.imageUri == "content://new.iso")
            require(
                ok.state.statusMessage ==
                    UiMessage.Key(UiMessageKey.ImageReady, listOf("content://new.iso")),
            )
            require(ok.state.stagedRawImagePath == null)

            val absent = AppUiState(
                presence = DevicePresence.Absent,
                stagedRawImagePath = "/data/staging/raw-1-img.bin",
                stagedRawImageLabel = "img.bin",
            )
            val absentSet = UiReducer.reduce(absent, UiIntent.SetImage("content://new.iso"))
            // A pick outside a live operation replaces the source; the staged copy is dropped.
            require(absentSet.state.stagedRawImagePath == null)
            require(absentSet.state.imageUri == "content://new.iso")
            val cleared = UiReducer.reduce(absent, UiIntent.ClearStagedRawImage(deleteFile = true))
            require(cleared.state.stagedRawImagePath == null)
            require(cleared.state.stagedRawImageLabel == null)

            // A requested digest on a cheap-sized staged image arms its own measurement,
            // otherwise the write could never be checked against the entered hash.
            val digest = "ab".repeat(32)
            val staged = AppUiState(
                presence = DevicePresence.Ready,
                device = device,
                stagedRawImagePath = "/data/staging/img.bin",
                stagedRawImageLabel = "img.bin",
                rawDecodedSizeBytes = 1024L,
                rawSizeGeneration = 3L,
            )
            val armed = UiReducer.reduce(staged, UiIntent.SetRawExpectedSha256(digest))
            require(armed.state.rawSizeMeasuring)
            val measure = armed.effects.single() as UiEffect.MeasureRawSource
            require(measure.staged && measure.source == "/data/staging/img.bin")
            val measured = UiReducer.reduce(
                armed.state,
                UiIntent.RawSourceMeasured(measure.generation, measure.source, 1024L, digest),
            )
            require(measured.state.rawDecodedSha256 == digest)

            // A running pass already publishes the digest; typing it must not restart it.
            val measuring = staged.copy(rawSizeMeasuring = true)
            val alreadyMeasuring = UiReducer.reduce(measuring, UiIntent.SetRawExpectedSha256(digest))
            require(alreadyMeasuring.effects.isEmpty())
            require(alreadyMeasuring.state.rawSizeGeneration == 3L)
            require(alreadyMeasuring.state.rawExpectedSha256 == digest)
        }

        // Official-key search: blank matches all, key and localized description are
        // case-insensitive, and catalogue order survives filtering for stable list keys.
        val catalogue = listOf("VTOY_MENU_TIMEOUT", "VTOY_SECURE_BOOT_POLICY", "VTOY_DEFAULT_IMAGE")
        val descriptions = mapOf(
            "VTOY_MENU_TIMEOUT" to "Menu timeout",
            "VTOY_SECURE_BOOT_POLICY" to "Secure Boot policy",
            "VTOY_DEFAULT_IMAGE" to "Меню по умолчанию",
        )
        val describe: (String) -> String? = { descriptions[it] }
        require(filterControlKeys(catalogue, "", describe) == catalogue)
        require(filterControlKeys(catalogue, "timeout", describe) == listOf("VTOY_MENU_TIMEOUT"))
        require(filterControlKeys(catalogue, "BOOT", describe) == listOf("VTOY_SECURE_BOOT_POLICY"))
        require(filterControlKeys(catalogue, "меню", describe) == listOf("VTOY_DEFAULT_IMAGE"))
        require(filterControlKeys(catalogue, "no-such-key", describe).isEmpty())
        require(controlKeyMatchesQuery("VTOY_MENU_TIMEOUT", null, "  "))

        // Ventoy update flow: the Update label names the release it will actually
        // install; the post-download continuation is strictly newer/installed-only; and
        // a completed layout rewrite re-reads VENTOY_VERSION only for its own attachment.
        run {
            val ventoyDevice = DeviceIdentity(
                label = "Ventoy Stick",
                capacityBytes = 8_000_000_000uL,
                attachGeneration = 1L,
            )
            fun provenance(release: String) =
                usb.ventoy.VentoyReleaseProvenance(
                    release = release,
                    archiveSha256 = "a".repeat(64),
                    sourceUrl = "https://example.invalid/ventoy-$release.tar.gz",
                )

            // The verified archive restored from filesDir must populate the same field a
            // live download event does; otherwise the Downloaded row stays empty forever.
            val restoredStore = UiReducer.reduce(
                AppUiState(),
                UiIntent.SetVentoyStoreState(
                    0L,
                    usb.ventoy.VentoyReleaseStoreState.Verified(provenance("1.2.3")),
                ),
            ).state
            require(restoredStore.downloadedVentoyRelease?.release == "1.2.3")
            val clearedStore = UiReducer.reduce(
                restoredStore.copy(ventoyStoreRevision = 1L),
                UiIntent.SetVentoyStoreState(
                    1L,
                    usb.ventoy.VentoyReleaseStoreState.Unknown,
                ),
            ).state
            require(clearedStore.downloadedVentoyRelease == null)
            val ventoyReady = AppUiState(
                presence = DevicePresence.Ready,
                device = ventoyDevice,
                partitions = listOf(
                    PartitionTab(
                        id = "1",
                        name = "Ventoy",
                        readOnly = false,
                        startLba = 2048uL,
                        sectorCount = 4096uL,
                        filesystemId = FilesystemId.FAT,
                    ),
                ),
                selectedPartitionId = "1",
                diskSectorSize = 512,
                installedVentoyRelease = "1.1.18",
                bundledVentoyRelease = "1.1.18",
                ventoyStoreState =
                    usb.ventoy.VentoyReleaseStoreState.Verified(provenance("1.1.20")),
            )
            require(
                ventoyUpdateTargetRelease("1.1.18", null, "1.1.21", true) == "1.1.21",
            ) { "Update must name the checked newer upstream it downloads" }
            require(
                ventoyUpdateTargetRelease("1.1.18", null, "1.1.21", null) == "1.1.18",
            ) { "an unchecked upstream must not retarget Update" }
            require(
                ventoyUpdateTargetRelease("1.1.18", "1.1.20", "1.1.19", true) == "1.1.20",
            ) { "an older upstream must not beat the local download" }
            require(ventoyUpdateAfterDownloadAllowed(ventoyReady)) {
                "a newer verified download on an installed Ventoy must continue"
            }
            require(!ventoyUpdateAfterDownloadAllowed(ventoyReady.copy(installedVentoyRelease = null))) {
                "a first install must not auto-continue"
            }
            require(!ventoyUpdateAfterDownloadAllowed(ventoyReady.copy(diskSectorSize = 4096))) {
                "4K-native media must not auto-continue"
            }
            require(
                !ventoyUpdateAfterDownloadAllowed(
                    ventoyReady.copy(
                        ventoyStoreState =
                            usb.ventoy.VentoyReleaseStoreState.Verified(provenance("1.1.18")),
                    ),
                ),
            ) { "an already-installed download must not re-fire" }

            val reread = UiReducer.reduce(
                ventoyReady,
                UiIntent.OperationCompletionEffects(
                    token = OperationTokenGenerator.next(),
                    attachmentGeneration = 1L,
                    title = OperationTitle.Destructive(DestructiveAction.VENTOY_UPDATE),
                    state = OperationState.Completed,
                ),
            )
            val rereadEffect = reread.effects
                .filterIsInstance<UiEffect.RecheckVentoyInstalledRelease>()
                .single()
            require(rereadEffect.attachGeneration == 1L) { "re-read lost the generation" }
            require(rereadEffect.identity == ventoyDevice.identity) { "re-read lost identity" }

            val stale = UiReducer.reduce(
                ventoyReady.copy(device = ventoyDevice.copy(attachGeneration = 2L)),
                UiIntent.OperationCompletionEffects(
                    token = OperationTokenGenerator.next(),
                    attachmentGeneration = 1L,
                    title = OperationTitle.Destructive(DestructiveAction.VENTOY_UPDATE),
                    state = OperationState.Completed,
                ),
            )
            require(stale.effects.none { it is UiEffect.RecheckVentoyInstalledRelease }) {
                "an old operation must not re-read a newer attachment"
            }
        }
        // Files screen truthfulness: only guaranteed EFI protection is RO; no state claims a
        // verified RW yet, the folder path is rooted, and formats come from the name only.
        val efiProbe = PartitionTab(
            id = "efi",
            name = "VTOYEFI",
            readOnly = true,
            isEfiType = true,
            filesystemId = FilesystemId.FAT,
            startLba = 1uL,
            sectorCount = 2uL,
        )
        require(
            AppUiState(partitions = listOf(efiProbe), selectedPartitionId = "efi")
                .partitionWriteAccess(efiProbe) == PartitionWriteAccess.ReadOnly,
        )
        val dataProbe = PartitionTab(
            id = "data",
            name = "Ventoy",
            readOnly = false,
            filesystemId = FilesystemId.FAT,
            startLba = 1uL,
            sectorCount = 2uL,
        )
        require(
            AppUiState(partitions = listOf(dataProbe), selectedPartitionId = "data")
                .partitionWriteAccess(dataProbe) == PartitionWriteAccess.Unknown,
        )
        require(folderPathLabel("/") == "/")
        require(folderPathLabel("/masterdvd") == "/masterdvd/")
        require(fileFormatLabel("win11.iso", isDirectory = false) == "ISO")
        require(fileFormatLabel("README", isDirectory = false) == null)
        require(fileFormatLabel("folder.iso", isDirectory = true) == null)
        require(fileNameParts("backup.2024", isDirectory = true) == FileNameParts("backup.2024", ""))
        require(fileNameParts("win11.iso", isDirectory = false) == FileNameParts("win11", ".iso"))
    }
}
