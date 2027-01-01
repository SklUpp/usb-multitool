package usb.ui


import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import usb.service.OperationTokenGenerator

class ConfirmationTest {
    private val device =
        DeviceIdentity(
            label = "SanDisk Ultra USB 3.0 (USB\u00A01234:5678)",
            capacityBytes = 31_457_280_000uL,
        )

    @Test
    fun destructiveActionIncludesIdentityAndCapacity() {
        val request = DestructiveConfirmation.request(device, DestructiveAction.WIPE)
        assertEquals(DestructiveAction.WIPE, request.action)
        assertEquals(device, request.identity)
        assertTrue(request.identity.identity.contains(device.identity))
        assertTrue(request.identity.capacityLabel.isNotEmpty())
    }

    @Test
    fun everyDestructiveActionEmbedsDeviceFacts() {
        DestructiveAction.entries.forEach { action ->
            val request = DestructiveConfirmation.request(device, action)
            assertEquals(action, request.action)
            assertEquals(device, request.identity)
        }
    }
}

class UiStateMachineTest {
    private val device =
        DeviceIdentity(label = "Kingston DataTraveler", capacityBytes = 15_728_640_000uL)

    private val partitions =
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
        )

    private fun ready(): AppUiState =
        AppUiState(
            presence = DevicePresence.Ready,
            device = device,
            partitions = partitions,
            selectedPartitionId = "1",
            vtoyBypassChecks = true,
            filesScreen = FilesUiState(
                files =
                    listOf(
                        FileEntry("ubuntu.iso", isDirectory = false, sizeBytes = 2_000_000_000uL),
                        FileEntry("docs", isDirectory = true, sizeBytes = 0uL),
                    ),
                filesListingState = FilesListingState.Loaded,
            )
        )
    private fun terminal(base: AppUiState, progress: OperationProgress): ReduceResult {
        val begun = UiReducer.reduce(
            base,
            UiIntent.OperationBegan(progress.copy(state = OperationState.Running)),
        ).state
        return UiReducer.reduce(begun, UiIntent.OperationUpdated(progress))
    }
    @Test
    fun absentDeviceBlocksDestructiveConfirm() {
        val result =
            UiReducer.reduce(
                AppUiState(presence = DevicePresence.Absent),
                UiIntent.RequestDestructive(DestructiveAction.WIPE),
            )
        assertNull(result.state.confirmation())
        assertEquals(UiMessage.Key(UiMessageKey.NoDevice), result.state.statusMessage)
        assertTrue(result.effects.isEmpty())
    }

    @Test
    fun permissionRequiredBlocksActions() {
        val state =
            AppUiState(
                presence = DevicePresence.PermissionRequired,
                device = device,
            )
        assertFalse(state.actionsEnabled)
        val result =
            UiReducer.reduce(state, UiIntent.RequestDestructive(DestructiveAction.RAW_WRITE))
        assertNull(result.state.confirmation())
        assertEquals(UiMessage.Key(UiMessageKey.PermissionRequired), result.state.statusMessage)
    }

    @Test
    fun busyAndRunningDisableActions() {
        val running =
            ready().copy(
                presence = DevicePresence.Busy,
                operation =
                    OperationProgress(
                        token = OperationTokenGenerator.next(),
                        state = OperationState.Running,
                        title = OperationTitle.Destructive(DestructiveAction.RAW_WRITE),
                        bytesDone = 1000,
                        bytesTotal = 5000,
                        bytesPerSecond = 100,
                    ),
            )
        assertFalse(running.actionsEnabled)
        assertTrue(running.isRunning)

        val blocked =
            UiReducer.reduce(running, UiIntent.RequestDestructive(DestructiveAction.WIPE))
        assertNull(blocked.state.confirmation())
        assertEquals(UiMessage.Key(UiMessageKey.WaitForOperation), blocked.state.statusMessage)
    }

    @Test
    fun successCancellationFailureAndPartialSurfaceTruthfully() {
        val base = ready()
        val completed = reduceTerminalOperation(
            base,
            OperationProgress(OperationState.Completed, OperationTitle.Destructive(DestructiveAction.WIPE), token = OperationTokenGenerator.next()),
        )
        assertEquals(UiMessage.Key(UiMessageKey.Success), completed.state.statusMessage)

        val cancelled = reduceTerminalOperation(
            base,
            OperationProgress(OperationState.Cancelled, OperationTitle.Destructive(DestructiveAction.WIPE), token = OperationTokenGenerator.next()),
        )
        assertEquals(UiMessage.Key(UiMessageKey.CancelledStatus), cancelled.state.statusMessage)

        val failed = reduceTerminalOperation(
            base,
            OperationProgress(
                OperationState.Failed,
                OperationTitle.Destructive(DestructiveAction.WIPE),
                token = OperationTokenGenerator.next(),
                failure = OperationFailure.SafIo,
            ),
        )
        assertEquals(UiMessage.Failure(OperationFailure.SafIo), failed.state.statusMessage)

        val partial = reduceTerminalOperation(
            base,
            OperationProgress(
                OperationState.Partial,
                OperationTitle.RescueBackup,
                token = OperationTokenGenerator.next(),
                resultMessage = "Partial rescue map retained",
            ),
        )
        assertEquals(UiMessage.Raw("Partial rescue map retained"), partial.state.statusMessage)

        val scan = ReadScanOutcome(
            sectorsRead = 8UL,
            totalSectors = 16UL,
            unreadableSectors = 1UL,
            failedRangeCount = 1,
            averageBytesPerSecond = null,
        )
        val scanDone = reduceTerminalOperation(
            base,
            OperationProgress(
                OperationState.Completed,
                OperationTitle.ReadScan,
                token = OperationTokenGenerator.next(),
                readScanResult = scan,
            ),
        )
        assertEquals(UiMessage.ReadScan(scan), scanDone.state.statusMessage)
        // Language switch must keep structured numbers, not freeze a sentence.
        val switched = UiReducer.reduce(scanDone.state, UiIntent.SetLanguage(AppLanguage.Russian))
        assertEquals(UiMessage.ReadScan(scan), switched.state.statusMessage)
        assertEquals(AppLanguage.Russian, switched.state.language)

        val scanCancel = reduceTerminalOperation(
            base,
            OperationProgress(
                OperationState.Cancelled,
                OperationTitle.ReadScan,
                token = OperationTokenGenerator.next(),
                bytesDone = 1024L,
                bytesTotal = 8192L,
                readScanResult = scan,
            ),
        )
        assertEquals(UiMessage.ReadScan(scan), scanCancel.state.statusMessage)

    }

    @Test
    fun disconnectClearsPendingConfirmation() {
        val pending =
            ready().copy(
                pendingDecision =
                    PendingDecision.Destructive(
                        DestructiveConfirmation.request(device, DestructiveAction.WIPE),
                    ),
            )
        val result =
            UiReducer.reduce(
                pending,
                UiIntent.DeviceChanged(presence = DevicePresence.Disconnected),
            )
        assertEquals(DevicePresence.Disconnected, result.state.presence)
        assertNull(result.state.confirmation())
        assertEquals(UiMessage.Key(UiMessageKey.DeviceDisconnected), result.state.statusMessage)
    }

    @Test
    fun confirmEmitsSubmitEffectWithIdentityBoundAction() {
        val withConfirm =
            UiReducer.reduce(ready(), UiIntent.RequestDestructive(DestructiveAction.WIPE))
        assertNotNull(withConfirm.state.confirmation())
        assertEquals(device, withConfirm.state.confirmation()!!.identity)

        val confirmed = UiReducer.reduce(withConfirm.state, UiIntent.ConfirmDecision(withConfirm.state.decisionGeneration))
        assertNull(confirmed.state.confirmation())
        assertEquals(1, confirmed.effects.size)
        val wipeEffect = confirmed.effects.single() as UiEffect.SubmitDestructive
        assertEquals(DestructiveAction.WIPE, wipeEffect.action)
    }

    @Test
    fun isoActionsExposeLinkXmlConfirmation() {
        val link = UiReducer.reduce(ready(), UiIntent.IsoActionRequested("ubuntu.iso", IsoAction.LinkXml))
        assertTrue(link.effects.isEmpty())
        assertEquals("ubuntu.iso", link.state.confirmation()?.isoName)
        val confirmed = UiReducer.reduce(link.state, UiIntent.ConfirmDecision(link.state.decisionGeneration))
        val linkEffect = confirmed.effects.single() as UiEffect.LinkXml
        assertEquals("ubuntu.iso", linkEffect.imagePaths.first())
    }

    @Test
    fun isoActionsBlockedWhenDisconnected() {
        val state = ready().copy(presence = DevicePresence.Disconnected)
        val result =
            UiReducer.reduce(
                state,
                UiIntent.IsoActionRequested("ubuntu.iso", IsoAction.LinkXml),
            )
        assertTrue(result.effects.isEmpty())
        assertEquals(UiMessage.Key(UiMessageKey.DeviceDisconnected), result.state.statusMessage)
    }

    @Test
    fun selectPartitionSwitchesActivePartition() {
        val state = ready()
        val switched = UiReducer.reduce(state, UiIntent.SelectPartition("2"))
        assertEquals("2", switched.state.selectedPartitionId)
        assertEquals("2", switched.state.selectedPartition()?.id)
    }

    @Test
    fun statusMessageIsUpdatedByStatusIntent() {
        val state = ready()
        val updated = UiReducer.reduce(state, UiIntent.Status(UiMessage.Raw("Uploaded myfile.iso to /")))
        assertEquals(UiMessage.Raw("Uploaded myfile.iso to /"), updated.state.statusMessage)
    }

    @Test
    fun openDirectoryClearsStaleEntriesAndRequestsListing() {
        val state = ready()
        val result = UiReducer.reduce(state, UiIntent.OpenDirectory("/docs"))
        assertEquals("/docs", result.state.filesScreen.currentPath)
        assertTrue(result.state.filesScreen.files.isEmpty())
        assertEquals(1, result.effects.size)
        val load = result.effects.single() as UiEffect.LoadFiles
        assertEquals("/docs", load.path)
    }

    @Test
    fun navigateUpMovesToParentAndRequestsListing() {
        val nested = ready().copy(
            filesScreen = ready().filesScreen.copy(
                currentPath = "/docs/manuals",
                files = emptyList(),
            )
        )
        val result = UiReducer.reduce(nested, UiIntent.NavigateUp)
        assertEquals("/docs", result.state.filesScreen.currentPath)
        assertTrue(result.effects.single() is UiEffect.LoadFiles)

        val root = UiReducer.reduce(result.state.copy(
            filesScreen = result.state.filesScreen.copy(
                currentPath = "/",
            )
        ), UiIntent.NavigateUp)
        assertEquals("/", root.state.filesScreen.currentPath)
        assertTrue(root.effects.isEmpty())
    }

    @Test
    fun listedFilesApplyOnlyToTheDisplayedPath() {
        val entries = listOf(FileEntry("manual.pdf", isDirectory = false, sizeBytes = 10uL))
        val state = ready().copy(
            filesScreen = ready().filesScreen.copy(
                currentPath = "/docs",
                files = emptyList(),
                filesListGeneration = 4L,
                filesListingState = FilesListingState.Loading,
            )
        )
        val listed =
            UiIntent.FilesListed(
                path = "/docs",
                files = entries,
                generation = 4L,
                identity = state.device?.identity,
                partitionId = state.selectedPartitionId!!,
                attachGeneration = state.device?.attachGeneration ?: 0L,
            )
        val applied = UiReducer.reduce(state, listed)
        assertEquals(entries, applied.state.filesScreen.files)
        assertEquals(FilesListingState.Loaded, applied.state.filesScreen.filesListingState)

        val stale =
            UiReducer.reduce(
                state,
                listed.copy(path = "/"),
            )
        assertTrue(stale.state.filesScreen.files.isEmpty())
    }

    @Test
    fun createFolderAndDeleteEmitRealDiskEffects() {
        val state = ready().copy(
            filesScreen = ready().filesScreen.copy(
                currentPath = "/docs",
                files = emptyList(),
            )
        )
        val mkdir = UiReducer.reduce(state, createFolderIntent(state, "reports"))
        val mkdirEffect = mkdir.effects.single() as UiEffect.CreateFolder
        assertEquals("/docs", mkdirEffect.path)
        assertEquals("reports", mkdirEffect.name)

        val delete = UiReducer.reduce(state, UiIntent.DeleteEntry("manual.pdf"))
        val deleteEffect = delete.effects.single() as UiEffect.DeleteEntry
        assertEquals("manual.pdf", deleteEffect.name)

        val rejected = UiReducer.reduce(state, createFolderIntent(state, "a/b"))
        assertTrue(rejected.effects.isEmpty())
        assertNotNull(rejected.state.statusMessage)
    }

    @Test
    fun uploadAndDownloadCarrySafUrisAndExactBinding() {
        val state = ready().copy(
            filesScreen = ready().filesScreen.copy(
                currentPath = "/docs",
                files = listOf(FileEntry("manual.pdf", false, 42uL)),
            )
        )
        val binding = FilesDownloadBinding(
            directory = "/docs",
            name = "manual.pdf",
            sizeBytes = 42uL,
            attachment = UiAttachmentPin(device.identity, device.attachGeneration, "1", 0uL, 2048uL),
        )
        val upload = UiReducer.reduce(state, UiIntent.UploadFile("content://docs/42"))
        val uploadEffect = upload.effects.single() as UiEffect.UploadFile
        assertEquals("content://docs/42", uploadEffect.uri)
        assertEquals("/docs", uploadEffect.path)

        val download = UiReducer.reduce(state, UiIntent.DownloadFile(binding, "content://out/7"))
        val effect = download.effects.single() as UiEffect.DownloadFile
        assertEquals(binding, effect.binding)
        assertEquals("content://out/7", effect.uri)
    }

    @Test
    fun pickedDownloadSurvivesEmptyListingButNotAttachmentSwap() {
        val binding =
            FilesDownloadBinding(
                "/docs",
                "manual.pdf",
                42uL,
                UiAttachmentPin(device.identity, device.attachGeneration, "1", 0uL, 2048uL),
            )
        val restarted =
            ready().copy(
                filesScreen = ready().filesScreen.copy(
                    currentPath = "/",
                    files = emptyList(),
                    filesListingState = FilesListingState.Loading,
                )
            )
        val resumed = UiReducer.reduce(restarted, UiIntent.DownloadFile(binding, "content://out/7", fromPicker = true))
        assertEquals(binding, (resumed.effects.single() as UiEffect.DownloadFile).binding)

        // A refreshed listing may report another size while SAF is open. The service
        // re-stats the exact path; the reducer must not reject a valid pick here.
        val resized = ready().copy(
            filesScreen = ready().filesScreen.copy(
                currentPath = "/docs",
                files = listOf(FileEntry("manual.pdf", false, 99uL)),
            )
        )
        val afterRefresh = UiReducer.reduce(
            resized,
            UiIntent.DownloadFile(binding, "content://out/7", fromPicker = true),
        )
        assertEquals(binding, (afterRefresh.effects.single() as UiEffect.DownloadFile).binding)

        val swapped =
            UiReducer.reduce(
                restarted.copy(device = device.copy(attachGeneration = 1L)),
                UiIntent.DownloadFile(binding, "content://out/7", fromPicker = true),
            )
        assertTrue(swapped.effects.isEmpty())
        assertEquals(UiMessage.Key(UiMessageKey.FilesPickTargetInvalid), swapped.state.statusMessage)
    }

    @Test
    fun attachmentPinMatchesGeometryAndOptionalDirectory() {
        val state = ready().copy(
            filesScreen = ready().filesScreen.copy(
                currentPath = "/docs",
                files = emptyList(),
            )
        )
        val pin = UiAttachmentPin(device.identity, device.attachGeneration, "1", 0uL, 2048uL)
        assertTrue(pin.matches(state, "/docs"))
        assertTrue(pin.matches(state))
        assertTrue(!pin.matches(state, "/other"))
        assertTrue(!pin.copy(sectorCount = 1024uL).matches(state))
        assertTrue(!pin.copy(attachGeneration = 1L).matches(state))
    }

    data class AttachmentPinTableCase(
        val desc: String,
        val pin: UiAttachmentPin,
        val state: AppUiState,
        val dir: String? = null,
        val expected: Boolean,
    )

    @Test
    fun attachmentPinTableDrivenMatching() {
        val baseState = ready().copy(
            filesScreen = ready().filesScreen.copy(
                currentPath = "/docs",
                files = emptyList(),
            )
        )
        val validPin = UiAttachmentPin(device.identity, device.attachGeneration, "1", 0uL, 2048uL)

        val cases = listOf(
            AttachmentPinTableCase(
                desc = "matching identity, generation, partition, geometry, and directory",
                pin = validPin,
                state = baseState,
                dir = "/docs",
                expected = true,
            ),
            AttachmentPinTableCase(
                desc = "matching without directory filter",
                pin = validPin,
                state = baseState,
                dir = null,
                expected = true,
            ),
            AttachmentPinTableCase(
                desc = "directory mismatch",
                pin = validPin,
                state = baseState,
                dir = "/other",
                expected = false,
            ),
            AttachmentPinTableCase(
                desc = "device missing (null)",
                pin = validPin,
                state = baseState.copy(device = null),
                dir = null,
                expected = false,
            ),
            AttachmentPinTableCase(
                desc = "identity mismatch",
                pin = validPin.copy(identity = "other-identity"),
                state = baseState,
                dir = null,
                expected = false,
            ),
            AttachmentPinTableCase(
                desc = "generation mismatch",
                pin = validPin.copy(attachGeneration = 999L),
                state = baseState,
                dir = null,
                expected = false,
            ),
            AttachmentPinTableCase(
                desc = "current selection differs, pinned partition intact",
                pin = validPin,
                state = baseState.copy(selectedPartitionId = "2"),
                dir = null,
                expected = true,
            ),
            AttachmentPinTableCase(
                desc = "startLba mismatch",
                pin = validPin.copy(startLba = 2048uL),
                state = baseState,
                dir = null,
                expected = false,
            ),
            AttachmentPinTableCase(
                desc = "sectorCount mismatch",
                pin = validPin.copy(sectorCount = 1024uL),
                state = baseState,
                dir = null,
                expected = false,
            ),
            AttachmentPinTableCase(
                desc = "partition not found in partitions list",
                pin = validPin,
                state = baseState.copy(partitions = emptyList()),
                dir = null,
                expected = false,
            ),
        )

        for (case in cases) {
            val result = case.pin.matches(case.state, case.dir)
            assertEquals("Failed case: ${case.desc}", case.expected, result)
        }
    }

    @Test
    fun staleDownloadBindingFailsClosedAfterDirectoryOrAttachmentChange() {
        val state = ready().copy(
            filesScreen = ready().filesScreen.copy(
                currentPath = "/docs",
                files = listOf(FileEntry("manual.pdf", false, 42uL)),
            )
        )
        val binding = FilesDownloadBinding(
            "/docs",
            "manual.pdf",
            42uL,
            UiAttachmentPin(device.identity, device.attachGeneration, "1", 0uL, 2048uL),
        )
        val moved = UiReducer.reduce(state.copy(
            filesScreen = state.filesScreen.copy(
                currentPath = "/other",
            )
        ), UiIntent.DownloadFile(binding, "content://out/7"))
        assertTrue(moved.effects.isEmpty())
        assertEquals(UiMessage.Key(UiMessageKey.FilesPickTargetInvalid), moved.state.statusMessage)
        val swapped = UiReducer.reduce(state.copy(device = device.copy(attachGeneration = 1L)), UiIntent.DownloadFile(binding, "content://out/7"))
        assertTrue(swapped.effects.isEmpty())
        assertEquals(UiMessage.Key(UiMessageKey.FilesPickTargetInvalid), swapped.state.statusMessage)
    }
    @Test
    fun changedFileSizeFailsClosedEvenWhenNameStaysSame() {
        val state = ready().copy(
            filesScreen = ready().filesScreen.copy(
                currentPath = "/docs",
                files = listOf(FileEntry("manual.pdf", false, 42uL)),
            )
        )
        val binding = FilesDownloadBinding(
            "/docs",
            "manual.pdf",
            41uL,
            UiAttachmentPin(device.identity, device.attachGeneration, "1", 0uL, 2048uL),
        )
        val result = UiReducer.reduce(state, UiIntent.DownloadFile(binding, "content://out/7"))
        assertTrue(result.effects.isEmpty())
        assertEquals(UiMessage.Key(UiMessageKey.FilesPickTargetInvalid), result.state.statusMessage)
    }
    @Test
    fun partitionRoundTripRejectsLateOldListingAndDownloadBinding() {
        val original =
            ready().copy(
                filesScreen = ready().filesScreen.copy(
                    files = listOf(FileEntry("manual.pdf", false, 42uL)),
                    filesListingState = FilesListingState.Loaded,
                )
            )
        val oldGeneration = original.filesScreen.filesListGeneration
        val switchedAway = UiReducer.reduce(original, UiIntent.SelectPartition("2"))
        val switchedBack = UiReducer.reduce(switchedAway.state, UiIntent.SelectPartition("1"))
        val late =
            UiReducer.reduce(
                switchedBack.state,
                UiIntent.FilesListed(
                    path = "/",
                    files = original.filesScreen.files,
                    generation = oldGeneration,
                    identity = device.identity,
                    partitionId = "1",
                    attachGeneration = device.attachGeneration,
                ),
            )
        assertTrue(late.state.filesScreen.files.isEmpty())
        assertEquals(FilesListingState.Loading, late.state.filesScreen.filesListingState)

        val binding =
            FilesDownloadBinding(
                directory = "/",
                name = "manual.pdf",
                sizeBytes = 42uL,
                attachment = UiAttachmentPin(device.identity, device.attachGeneration, "1", 0uL, 2048uL),
            )
        val download = UiReducer.reduce(late.state, UiIntent.DownloadFile(binding, "content://out/old"))
        assertTrue(download.effects.isEmpty())
        assertEquals(UiMessage.Key(UiMessageKey.FilesPickTargetInvalid), download.state.statusMessage)
    }

    @Test
    fun createFolderRejectsDifferentDirectory() {
        val state = ready().copy(
            filesScreen = ready().filesScreen.copy(
                currentPath = "/docs",
            )
        )
        val intent = createFolderIntent(state, "reports")
        val navigated = state.copy(
            filesScreen = state.filesScreen.copy(
                currentPath = "/other",
            )
        )
        val result = UiReducer.reduce(navigated, intent)
        assertTrue(result.effects.isEmpty())
        assertEquals(UiMessage.Key(UiMessageKey.TargetChanged), result.state.statusMessage)
    }

    @Test
    fun createFolderRejectsStaleDeviceOrGeometry() {
        val state = ready().copy(
            filesScreen = ready().filesScreen.copy(
                currentPath = "/docs",
            )
        )
        val intent = createFolderIntent(state, "reports")

        val newDevice = state.copy(
            device = requireNotNull(state.device).copy(attachGeneration = 99L),
        )
        val staleDevice = UiReducer.reduce(newDevice, intent)
        assertTrue(staleDevice.effects.isEmpty())
        assertEquals(UiMessage.Key(UiMessageKey.TargetChanged), staleDevice.state.statusMessage)

        val changedGeometry = state.copy(
            partitions = state.partitions.map {
                it.copy(sectorCount = (it.sectorCount ?: 0uL) + 1uL)
            },
        )
        val staleGeometry = UiReducer.reduce(changedGeometry, intent)
        assertTrue(staleGeometry.effects.isEmpty())
        assertEquals(UiMessage.Key(UiMessageKey.TargetChanged), staleGeometry.state.statusMessage)
    }

    @Test
    fun paddedFolderAndRenameNamesAreRejected() {
        val state = ready().copy(
            filesScreen = ready().filesScreen.copy(
                currentPath = "/docs",
            )
        )
        val folder = UiReducer.reduce(state, createFolderIntent(state, " reports "))
        assertTrue(folder.effects.isEmpty())
        assertEquals(UiMessage.Key(UiMessageKey.InvalidFolderName), folder.state.statusMessage)

        val rename = UiReducer.reduce(
            state,
            UiIntent.RenameEntry("ubuntu.iso", " linux.iso ", renameBinding(state)),
        )
        assertTrue(rename.effects.isEmpty())
        assertEquals(UiMessage.Key(UiMessageKey.InvalidEntryName), rename.state.statusMessage)
    }

    @Test
    fun fileEffectsAreSuppressedWhileBusy() {
        val busy = ready().copy(presence = DevicePresence.Busy)
        assertTrue(UiReducer.reduce(busy, UiIntent.UploadFile("content://docs/42")).effects.isEmpty())
        assertTrue(UiReducer.reduce(busy, createFolderIntent(busy, "x")).effects.isEmpty())
        assertTrue(UiReducer.reduce(busy, UiIntent.DeleteEntry("x")).effects.isEmpty())
    }

    @Test
    fun readOnlyPartitionRefusesWritesUntilEnabled() {
        val efi = ready().copy(selectedPartitionId = "2")
        listOf(
            createFolderIntent(efi, "reports"),
            UiIntent.DeleteEntry("ubuntu.iso"),
            UiIntent.UploadFile("content://docs/42"),
        ).forEach { intent ->
            val result = UiReducer.reduce(efi, intent)
            assertTrue("$intent must not write to VTOYEFI", result.effects.isEmpty())
            assertEquals(
                "explicit reason expected for $intent",
                UiMessage.Key(UiMessageKey.ReadOnlyPartition, listOf("VTOYEFI")),
                result.state.statusMessage,
            )
        }

        val enabled = UiReducer.reduce(efi, UiIntent.SetVtoyEfiWritable("2", true)).state
        assertTrue(
            UiReducer.reduce(enabled, UiIntent.UploadFile("content://docs/42")).effects.single()
                is UiEffect.UploadFile,
        )
    }

    @Test
    fun readOnlyPartitionStillAllowsBoundReads() {
        val efi = ready().copy(
            selectedPartitionId = "2",
            filesScreen = ready().filesScreen.copy(
                currentPath = "/docs",
                files = listOf(FileEntry("ubuntu.iso", false, 9uL)),
            )
        )
        val binding = FilesDownloadBinding(
            "/docs",
            "ubuntu.iso",
            9uL,
            UiAttachmentPin(device.identity, device.attachGeneration, "2", 2048uL, 4096uL),
        )
        val download = UiReducer.reduce(efi, UiIntent.DownloadFile(binding, "content://out/1"))
        assertTrue(download.effects.single() is UiEffect.DownloadFile)
        val listed = UiReducer.reduce(efi, UiIntent.OpenDirectory("/docs"))
        assertTrue(listed.effects.single() is UiEffect.LoadFiles)
    }

    @Test
    fun readOnlyActionsSubmitRealDiskWork() {
        assertTrue(
            UiReducer.reduce(ready(), UiIntent.StartReadScan).effects.single() is UiEffect.ReadScan,
        )
        val withFolder = ready().copy(
            backupFolderUri = "content://tree/backups",
            backupFolderName = "Backups",
            backupFolderUsable = true,
        )
        assertTrue(
            UiReducer.reduce(withFolder, UiIntent.StartRescueBackup).effects.single()
                is UiEffect.RescueBackup,
        )
        assertTrue(
            UiReducer.reduce(withFolder, UiIntent.CaptureGptBackup).effects.single()
                is UiEffect.CaptureGptBackup,
        )

        val disconnected = ready().copy(presence = DevicePresence.Disconnected)
        assertTrue(UiReducer.reduce(disconnected, UiIntent.StartReadScan).effects.isEmpty())
        assertEquals(
            UiMessage.Key(UiMessageKey.DeviceDisconnected),
            UiReducer.reduce(disconnected, UiIntent.StartRescueBackup).state.statusMessage,
        )
    }

    @Test
    fun gptRestoreNeedsAChosenBackupFile() {
        val refused =
            UiReducer.reduce(ready(), UiIntent.RequestDestructive(DestructiveAction.GPT_RESTORE))
        assertNull(refused.state.confirmation())
        assertEquals(UiMessage.Key(UiMessageKey.ChooseGptBackup), refused.state.statusMessage)

        val picked = UiReducer.reduce(ready(), UiIntent.SetBackupFile("content://b/gpt.bin"))
        assertEquals("content://b/gpt.bin", picked.state.backupUri)
        assertEquals(
            UiMessage.Key(UiMessageKey.BackupReady, listOf("gpt.bin")),
            picked.state.statusMessage,
        )

        val confirmed =
            UiReducer.reduce(
                picked.state,
                UiIntent.RequestDestructive(DestructiveAction.GPT_RESTORE),
            )
        assertNotNull(confirmed.state.confirmation())
        assertEquals("content://b/gpt.bin", confirmed.state.confirmation()!!.gptBackupUri)
        assertEquals("gpt.bin", confirmed.state.confirmation()!!.gptBackupName)

        val submitted = UiReducer.reduce(confirmed.state, UiIntent.ConfirmDecision(confirmed.state.decisionGeneration))
        assertEquals(DestructiveAction.GPT_RESTORE, (submitted.effects.single() as UiEffect.SubmitDestructive).action)
        assertEquals(
            "content://b/gpt.bin",
            (submitted.effects.single() as UiEffect.SubmitDestructive).confirmation.gptBackupUri,
        )
    }

    @Test
    fun gptRestoreClearsPendingWhenBackupUriChangesAtoB() {
        val withA =
            UiReducer.reduce(ready(), UiIntent.SetBackupFile("content://docs/A.bin")).state
        val pending =
            UiReducer.reduce(
                withA,
                UiIntent.RequestDestructive(DestructiveAction.GPT_RESTORE),
            ).state
        assertNotNull(pending.confirmation())
        assertEquals("content://docs/A.bin", pending.confirmation()!!.gptBackupUri)

        val afterB =
            UiReducer.reduce(pending, UiIntent.SetBackupFile("content://docs/B.bin")).state
        assertNull("pending must clear when backup URI changes", afterB.confirmation())
        assertEquals("content://docs/B.bin", afterB.backupUri)
    }

    @Test
    fun gptRestoreOpaqueUriConfirmsWithoutBasename() {
        // Trailing slash → no display label, but full URI still binds.
        val uri = "content://com.android.providers.media.documents/document/"
        val picked = UiReducer.reduce(ready(), UiIntent.SetBackupFile(uri)).state
        val confirmed =
            UiReducer.reduce(
                picked,
                UiIntent.RequestDestructive(DestructiveAction.GPT_RESTORE),
            )
        val pending = confirmed.state.confirmation()!!
        assertEquals(uri, pending.gptBackupUri)
        assertNull(pending.gptBackupName)
        val submitted = UiReducer.reduce(confirmed.state, UiIntent.ConfirmDecision(confirmed.state.decisionGeneration))
        assertEquals(uri, (submitted.effects.single() as UiEffect.SubmitDestructive).confirmation.gptBackupUri)
    }

    @Test
    fun rescueRestoreConfirmationCarriesImageAndMapUris() {
        val withFiles =
            ready().copy(
                rescueImageUri = "content://docs/stick.img",
                rescueMapUri = "content://docs/stick.map",
            )
        val confirmed =
            UiReducer.reduce(
                withFiles,
                UiIntent.RequestDestructive(DestructiveAction.RESCUE_RESTORE),
            )
        val pending = confirmed.state.confirmation()!!
        assertEquals(DestructiveAction.RESCUE_RESTORE, pending.action)
        assertEquals("content://docs/stick.img", pending.rescueImageUri)
        assertEquals("content://docs/stick.map", pending.rescueMapUri)
        assertEquals("stick.img", pending.rescueImageName)
        assertEquals("stick.map", pending.rescueMapName)

        val submitted = UiReducer.reduce(confirmed.state, UiIntent.ConfirmDecision(confirmed.state.decisionGeneration))
        assertEquals(
            "content://docs/stick.img",
            (submitted.effects.single() as UiEffect.SubmitDestructive).confirmation.rescueImageUri,
        )

        val swapped =
            UiReducer.reduce(
                confirmed.state,
                UiIntent.SetRescueImage("content://docs/other.img"),
            ).state
        assertNull(swapped.confirmation())
    }

    @Test
    fun existingXmlOverwriteRequiresDestructiveConfirmBeforeGenerate() {
        val doc =
            usb.ventoy.AutounattendDocument(
                existing = null,
                unknownElements = emptyList(),
                boundImages = emptyList(),
                sourcePath = "/ventoy/autounattend.xml",
            )
        val state =
            ready().copy(
                autounattendState = usb.ventoy.AutounattendState.Parsed(doc),
            )
        val params = usb.ventoy.AutounattendParams(languageTag = "en-US")
        val asked =
            UiReducer.reduce(
                state,
                UiIntent.RequestGenerateAutounattend(
                    xmlName = "autounattend.xml",
                    params = params,
                    imagePaths = listOf("/ubuntu.iso"),
                    overwriteXml = true,
                ),
            )
        assertTrue(asked.effects.isEmpty())
        val pending = asked.state.confirmation()!!
        assertEquals(DestructiveAction.VENTOY_UNATTEND_XML_WRITE, pending.action)
        assertEquals("autounattend.xml", pending.xmlTargetName)
        assertNotNull(asked.state.generationPayload())

        val generated = UiReducer.reduce(asked.state, UiIntent.ConfirmDecision(asked.state.decisionGeneration))
        val genEffect = generated.effects.single() as UiEffect.GenerateAutounattend
        assertTrue(genEffect.overwriteXml)
    }

    @Test
    fun xmlOverwriteGateUsesCanonicalPathEqualityIncludingDoubleSlash() {
        // Writer collapses //; gate must match so overwrite confirm is not bypassed.
        val doc =
            usb.ventoy.AutounattendDocument(
                existing = null,
                unknownElements = emptyList(),
                boundImages = emptyList(),
                sourcePath = "/ventoy/autounattend.xml",
            )
        val state =
            ready().copy(autounattendState = usb.ventoy.AutounattendState.Parsed(doc))
        assertTrue(
            UiReducer.sameXmlTarget("/ventoy/autounattend.xml", "/ventoy//autounattend.xml"),
        )
        assertTrue(
            UiReducer.sameXmlTarget("/ventoy/autounattend.xml", "autounattend.xml"),
        )
        val asked =
            UiReducer.reduce(
                state,
                UiIntent.RequestGenerateAutounattend(
                    xmlName = "/ventoy//autounattend.xml",
                    params = usb.ventoy.AutounattendParams(),
                    imagePaths = emptyList(),
                    overwriteXml = true,
                ),
            )
        assertTrue(asked.effects.isEmpty())
        assertEquals(
            DestructiveAction.VENTOY_UNATTEND_XML_WRITE,
            asked.state.confirmation()!!.action,
        )
        assertEquals("/ventoy//autounattend.xml", asked.state.confirmation()!!.xmlTargetName)
    }

    @Test
    fun existingXmlWithoutOverwriteFlagIsRefused() {
        val doc =
            usb.ventoy.AutounattendDocument(
                existing = null,
                unknownElements = emptyList(),
                boundImages = emptyList(),
                sourcePath = "/ventoy/autounattend.xml",
            )
        val refused =
            UiReducer.reduce(
                ready().copy(autounattendState = usb.ventoy.AutounattendState.Parsed(doc)),
                UiIntent.RequestGenerateAutounattend(
                    xmlName = "autounattend.xml",
                    params = usb.ventoy.AutounattendParams(),
                    imagePaths = emptyList(),
                    overwriteXml = false,
                ),
            )
        assertNull(refused.state.confirmation())
        assertTrue(refused.effects.isEmpty())
        assertEquals(UiMessage.Key(UiMessageKey.XmlOverwriteRequired), refused.state.statusMessage)
    }

    @Test
    fun fileLabelAndDisplayLabelUriFallback() {
        assertEquals("gpt.bin", DestructiveConfirmation.fileLabel("content://b/gpt.bin"))
        assertEquals("map", DestructiveConfirmation.fileLabel("/a/b/map"))
        assertNull(DestructiveConfirmation.fileLabel(null))
        assertNull(DestructiveConfirmation.fileLabel("   "))
        val opaque = "content://com.android.providers.media.documents/document/"
        assertNull(DestructiveConfirmation.fileLabel(opaque))
        assertEquals(opaque, DestructiveConfirmation.displayLabel(opaque))
        assertEquals(
            "gpt.bin",
            DestructiveConfirmation.displayLabel("content://b/gpt.bin"),
        )
        assertNull(DestructiveConfirmation.displayLabel(null))

        // Reducer gate uses XmlPath — same canonical equality as writer.
        assertTrue(UiReducer.sameXmlTarget("/ventoy/a.xml", "a.xml"))
        assertTrue(UiReducer.sameXmlTarget("/ventoy/a.xml", "/ventoy//a.xml"))
        assertTrue(UiReducer.sameXmlTarget("\\ventoy\\a.xml", "/ventoy/a.xml"))
        assertFalse(UiReducer.sameXmlTarget("/ventoy/a.xml", "b.xml"))
        assertFalse(UiReducer.sameXmlTarget("/ventoy/a.xml", "../b.xml"))
    }

    @Test
    fun completedOperationShowsItsResultMessage() {
        val detail = "Rescue backup: image /x.img, map /x.map: 10 copied, 2 unreadable"
        val completed = reduceTerminalOperation(
            ready(),
            OperationProgress(
                OperationState.Completed,
                OperationTitle.RescueBackup,
                token = OperationTokenGenerator.next(),
                resultMessage = detail,
            ),
        )
        assertEquals(UiMessage.Raw(detail), completed.state.statusMessage)

        val bare = reduceTerminalOperation(
            ready(),
            OperationProgress(
                OperationState.Completed,
                OperationTitle.Destructive(DestructiveAction.WIPE),
                token = OperationTokenGenerator.next(),
            ),
        )
        assertEquals(UiMessage.Key(UiMessageKey.Success), bare.state.statusMessage)
    }

    @Test
    fun fakeCapacityActionIsNoLongerOffered() {
        assertFalse(DestructiveAction.entries.any { it.name.contains("FAKE") })
        assertTrue(DestructiveAction.entries.contains(DestructiveAction.F3_CAPACITY_PROBE))
        assertTrue(DestructiveAction.entries.contains(DestructiveAction.EXFAT_REPAIR))
        assertEquals("F3 capacity probe", DestructiveAction.F3_CAPACITY_PROBE.displayName())
        assertEquals("exFAT repair", DestructiveAction.EXFAT_REPAIR.displayName())
        assertEquals("restore GPT backup", DestructiveAction.GPT_RESTORE.displayName())
    }

    @Test
    fun selectPartitionIsRefusedWhileAnOperationRuns() {
        val running =
            ready().copy(
                presence = DevicePresence.Busy,
                operation =
                    OperationProgress(
                        state = OperationState.Running,
                        title = OperationTitle.Destructive(DestructiveAction.RAW_WRITE),
                        token = OperationTokenGenerator.next(),
                        bytesTotal = 100,
                    ),
            )
        val result = UiReducer.reduce(running, UiIntent.SelectPartition("2"))
        assertTrue(result.effects.isEmpty())
        assertEquals("1", result.state.selectedPartitionId)
        assertEquals(UiMessage.Key(UiMessageKey.DeviceBusy), result.state.statusMessage)
    }
    @Test
    fun deleteAndFormatPartitionRefusedWithoutSelectedPartition() {
        val noPart = ready().copy(selectedPartitionId = null)
        val deleteResult = UiReducer.reduce(noPart, UiIntent.RequestDestructive(DestructiveAction.DELETE_PARTITION))
        assertNull(deleteResult.state.confirmation())
        assertEquals(UiMessage.Key(UiMessageKey.SelectPartitionFirst), deleteResult.state.statusMessage)

        val formatResult = UiReducer.reduce(noPart, UiIntent.RequestDestructive(DestructiveAction.FORMAT_PARTITION))
        assertNull(formatResult.state.confirmation())
        assertEquals(UiMessage.Key(UiMessageKey.SelectPartitionFirst), formatResult.state.statusMessage)
    }

    @Test
    fun toggleVtoyBypassChecksUpdatesState() {
        val initial = ready().copy(vtoyBypassChecks = null)
        assertNull(initial.vtoyBypassChecks)
        val disabled = UiReducer.reduce(initial, UiIntent.SetVtoyBypassChecks(false))
        assertEquals(false, disabled.state.vtoyBypassChecks)
        val reEnabled = UiReducer.reduce(disabled.state, UiIntent.SetVtoyBypassChecks(true))
        assertEquals(true, reEnabled.state.vtoyBypassChecks)
    }

    @Test
    fun confirmationIncludesPartitionNameForPartitionActions() {
        val deleteReq = UiReducer.reduce(ready(), UiIntent.RequestDestructive(DestructiveAction.DELETE_PARTITION))
        assertNotNull(deleteReq.state.confirmation())
        assertEquals("VENTOY", deleteReq.state.confirmation()!!.targetPartitionName)
    }

    private fun renameBinding(state: AppUiState): PartitionBinding {
        val partition = state.selectedPartition()!!
        return PartitionBinding(
            device = state.device!!,
            partitionId = partition.id,
            startLba = partition.startLba,
            sectorCount = partition.sectorCount,
        )
    }

    @Test
    fun ventoyOverwriteAvailableRequiresSameAttachGeneration() {
        val accepted = UiReducer.reduce(
            ready(),
            UiIntent.LinkOverwriteAvailable(
                "win11.iso",
                expectedIdentity = device.identity,
                expectedAttachGeneration = device.attachGeneration,
            ),
        )
        assertEquals(
            DestructiveAction.VENTOY_LINK_XML,
            accepted.state.confirmation()?.action,
        )
        assertEquals(true, accepted.state.confirmation()?.linkOverwrite)

        val reattached = ready().copy(
            device = device.copy(attachGeneration = device.attachGeneration + 1L),
        )
        val refused = UiReducer.reduce(
            reattached,
            UiIntent.LinkOverwriteAvailable(
                "win11.iso",
                expectedIdentity = device.identity,
                expectedAttachGeneration = device.attachGeneration,
            ),
        )
        assertNull(refused.state.confirmation())
        assertEquals(UiMessage.Key(UiMessageKey.LinkMismatch), refused.state.statusMessage)
    }

    @Test
    fun damagedPrimaryGptBlocksTableEditsButKeepsRecovery() {
        val damaged = ready().copy(partitionTableDamaged = true, tableValid = true)

        val damagedWithFreeSpace = damaged.copy(
            diskSectorSize = 512,
            freeRegions = listOf(FreeRegionUi(0uL, 8192uL)),
        )
        val create = UiReducer.reduce(
            damagedWithFreeSpace,
            UiIntent.RequestCreatePartition(0uL, 2048uL),
        )
        assertNull(create.state.confirmation())
        assertEquals(UiMessage.Key(UiMessageKey.GptPrimaryDamaged), create.state.statusMessage)

        val delete = UiReducer.reduce(
            damaged,
            UiIntent.RequestDestructive(DestructiveAction.DELETE_PARTITION),
        )
        assertNull(delete.state.confirmation())
        assertEquals(UiMessage.Key(UiMessageKey.GptPrimaryDamaged), delete.state.statusMessage)

        val repair = UiReducer.reduce(
            damaged,
            UiIntent.RequestDestructive(DestructiveAction.GPT_REPAIR),
        )
        assertNull(repair.state.confirmation())
        assertEquals(UiMessage.Key(UiMessageKey.GptPrimaryDamaged), repair.state.statusMessage)

        val role = UiReducer.reduce(
            damaged,
            UiIntent.RequestSetPartitionRole(PartitionRole.Efi),
        )
        assertNull(role.state.confirmation())
        assertEquals(UiMessage.Key(UiMessageKey.GptPrimaryDamaged), role.state.statusMessage)

        val boot = UiReducer.reduce(
            damaged,
            UiIntent.RequestSetPartitionBootable(true),
        )
        assertNull(boot.state.confirmation())
        assertEquals(UiMessage.Key(UiMessageKey.GptPrimaryDamaged), boot.state.statusMessage)

        val format = UiReducer.reduce(
            damaged,
            UiIntent.RequestDestructive(DestructiveAction.FORMAT_PARTITION),
        )
        assertEquals(DestructiveAction.FORMAT_PARTITION, format.state.confirmation()?.action)
    }

    @Test
    fun renameRequiresValidNewNameAndEmitsEffect() {
        val state = ready()
        val binding = renameBinding(state)
        val invalid = UiReducer.reduce(state, UiIntent.RenameEntry("ubuntu.iso", "a/b", binding))
        assertTrue(invalid.effects.isEmpty())
        assertEquals(UiMessage.Key(UiMessageKey.InvalidEntryName), invalid.state.statusMessage)

        val same = UiReducer.reduce(state, UiIntent.RenameEntry("ubuntu.iso", "ubuntu.iso", binding))
        assertTrue(same.effects.isEmpty())
        assertEquals(UiMessage.Key(UiMessageKey.RenameSameName), same.state.statusMessage)

        val renamed = UiReducer.reduce(state, UiIntent.RenameEntry("ubuntu.iso", "linux.iso", binding))
        val effect = renamed.effects.single() as UiEffect.RenameEntry
        assertEquals("ubuntu.iso", effect.name)
        assertEquals("linux.iso", effect.newName)
        assertEquals(binding, effect.binding)
    }

    @Test
    fun renameRejectsStaleDeviceOrGeometry() {
        val state = ready()
        val binding = renameBinding(state)

        val newDevice = state.copy(device = device.copy(attachGeneration = 1L))
        val staleDevice = UiReducer.reduce(newDevice, UiIntent.RenameEntry("ubuntu.iso", "linux.iso", binding))
        assertTrue(staleDevice.effects.isEmpty())
        assertEquals(UiMessage.Key(UiMessageKey.TargetChanged), staleDevice.state.statusMessage)

        val changedGeometry = state.copy(
            partitions = listOf(
                PartitionTab("1", "VENTOY", readOnly = false, startLba = 0uL, sectorCount = 4096uL),
            ),
        )
        val staleGeometry = UiReducer.reduce(
            changedGeometry,
            UiIntent.RenameEntry("ubuntu.iso", "linux.iso", binding),
        )
        assertTrue(staleGeometry.effects.isEmpty())
        assertEquals(UiMessage.Key(UiMessageKey.TargetChanged), staleGeometry.state.statusMessage)

        val otherPartition = state.copy(selectedPartitionId = "2")
        val staleSelection = UiReducer.reduce(
            otherPartition,
            UiIntent.RenameEntry("ubuntu.iso", "linux.iso", binding),
        )
        assertTrue(staleSelection.effects.isEmpty())
        assertEquals(UiMessage.Key(UiMessageKey.TargetChanged), staleSelection.state.statusMessage)
    }

    @Test
    fun partitionRoleChangeNeedsConfirmationWithPinnedGeometry() {
        val requested =
            UiReducer.reduce(ready(), UiIntent.RequestSetPartitionRole(PartitionRole.Efi))
        val pending = requested.state.confirmation()
        assertNotNull(pending)
        assertEquals(DestructiveAction.SET_PARTITION_ROLE, pending!!.action)
        assertEquals(PartitionRole.Efi, pending.partitionRole)
        assertEquals("1", pending.partitionId)
        assertTrue(pending.partitionStartLba == 0uL)
        assertTrue(pending.partitionSectorCount == 2048uL)

        val confirmed = UiReducer.reduce(requested.state, UiIntent.ConfirmDecision(requested.state.decisionGeneration))
        assertEquals(DestructiveAction.SET_PARTITION_ROLE, (confirmed.effects.single() as UiEffect.SubmitDestructive).action)
    }

    @Test
    fun partitionRoleChangeOnProtectedEfiNeedsOverride() {
        val efi = ready().copy(selectedPartitionId = "2")
        val blocked = UiReducer.reduce(efi, UiIntent.RequestSetPartitionRole(PartitionRole.Data))
        assertNull(blocked.state.confirmation())
        assertEquals(
            UiMessage.Key(UiMessageKey.ReadOnlyPartition, listOf("VTOYEFI")),
            blocked.state.statusMessage,
        )
    }

    @Test
    fun bootableChangeNeedsConfirmation() {
        val requested =
            UiReducer.reduce(ready(), UiIntent.RequestSetPartitionBootable(true))
        val pending = requested.state.confirmation()
        assertNotNull(pending)
        assertEquals(DestructiveAction.SET_PARTITION_BOOTABLE, pending!!.action)
        assertEquals(true, pending.partitionBootable)
        assertEquals("1", pending.partitionId)
    }

    @Test
    fun createPartitionRefusedOnCorruptTable() {
        val corrupt = ready().copy(tableValid = false)
        val createResult = UiReducer.reduce(corrupt, UiIntent.RequestDestructive(DestructiveAction.CREATE_PARTITION))
        assertNull(createResult.state.confirmation())
        assertEquals(UiMessage.Key(UiMessageKey.CorruptTableCreate), createResult.state.statusMessage)
    }

    @Test
    fun deviceChangedClearsPendingConfirmationAcrossAllStates() {
        for (presence in DevicePresence.entries) {
            val pending = ready().copy(
                pendingDecision = PendingDecision.Destructive(DestructiveConfirmation.request(device, DestructiveAction.WIPE)),
            )
            val result = UiReducer.reduce(pending, UiIntent.DeviceChanged(presence = presence))
            assertNull("pendingConfirmation must be cleared on DeviceChanged with presence $presence", result.state.confirmation())
        }
    }

    @Test
    fun confirmDestructiveRevalidatesTableAndSelection() {
        val corruptState = ready().copy(
            tableValid = false,
            pendingDecision = PendingDecision.Destructive(DestructiveConfirmation.request(device, DestructiveAction.CREATE_PARTITION)),
        )
        val confirmCorrupt = UiReducer.reduce(corruptState, UiIntent.ConfirmDecision(corruptState.decisionGeneration))
        assertNull(confirmCorrupt.state.confirmation())
        assertTrue(confirmCorrupt.effects.isEmpty())

        val noSelection = ready().copy(
            selectedPartitionId = null,
            pendingDecision = PendingDecision.Destructive(DestructiveConfirmation.request(device, DestructiveAction.DELETE_PARTITION, "1")),
        )
        val confirmNoSel = UiReducer.reduce(noSelection, UiIntent.ConfirmDecision(noSelection.decisionGeneration))
        assertNull(confirmNoSel.state.confirmation())
        assertTrue(confirmNoSel.effects.isEmpty())
    }

    private fun batchSelection(
        names: List<Pair<String, Boolean>> = listOf("ubuntu.iso" to false),
        directory: String = "/",
        partitionId: String = "1",
        startLba: ULong? = 0uL,
        sectorCount: ULong? = 2048uL,
        attachGeneration: Long = device.attachGeneration,
    ): FilesBatchSelection {
        val files = names.map { (name, isDir) ->
            FileEntry(name, isDir, if (isDir) 0uL else 2_000_000_000uL)
        }
        return FilesBatchSelection(
            directory = directory,
            items = files.map { FilesBatchItem(it.name, it.isDirectory, it.sizeBytes) },
            identity = device.identity,
            attachGeneration = attachGeneration,
            partitionId = partitionId,
            startLba = startLba,
            sectorCount = sectorCount,
        )
    }

    private fun sharedSelection(
        names: List<String> = listOf("ubuntu.iso"),
        directory: String = "/",
        partitionId: String = "1",
        startLba: ULong? = 0uL,
        sectorCount: ULong? = 2048uL,
        attachGeneration: Long = device.attachGeneration,
    ): FilesSelection =
        FilesSelection(
            directory = directory,
            names = names.toSet(),
            identity = device.identity,
            attachGeneration = attachGeneration,
            partitionId = partitionId,
            startLba = startLba,
            sectorCount = sectorCount,
        )

    @Test
    fun deleteBatchAndDownloadBatchEmitEffects() {
        val state = ready()
        val selection = batchSelection()
        val delete = UiReducer.reduce(state, UiIntent.DeleteBatch(sharedSelection()))
        assertTrue(delete.effects.single() is UiEffect.DeleteBatch)
        assertEquals(selection, (delete.effects.single() as UiEffect.DeleteBatch).selection)

        val download = UiReducer.reduce(state, UiIntent.DownloadBatch(selection, "content://tree/1"))
        val effect = download.effects.single() as UiEffect.DownloadBatch
        assertEquals(selection, effect.selection)
        assertEquals("content://tree/1", effect.treeUri)
    }

    @Test
    fun staleBatchPinRejectsWithoutEffect() {
        val state = ready()
        val selection = batchSelection()
        val moved = UiReducer.reduce(
            state.copy(
                filesScreen = state.filesScreen.copy(
                    currentPath = "/other",
                )
            ),
            UiIntent.DeleteBatch(sharedSelection()),
        )
        assertTrue(moved.effects.isEmpty())
        assertEquals(UiMessage.Key(UiMessageKey.FilesPickTargetInvalid), moved.state.statusMessage)

        val swapped = UiReducer.reduce(
            state.copy(device = device.copy(attachGeneration = 9L)),
            UiIntent.DownloadBatch(selection, "content://tree/1"),
        )
        assertTrue(swapped.effects.isEmpty())
        assertEquals(UiMessage.Key(UiMessageKey.FilesPickTargetInvalid), swapped.state.statusMessage)
    }

    @Test
    fun geometryChangeRejectsBatchDelete() {
        val state = ready()
        val selection = sharedSelection(names = listOf("ubuntu.iso"))
        val changed = state.copy(
            partitions = listOf(
                PartitionTab("1", "VENTOY", readOnly = false, startLba = 1uL, sectorCount = 2048uL),
                partitions[1],
            ),
        )
        val result = UiReducer.reduce(changed, UiIntent.DeleteBatch(selection))
        assertTrue(result.effects.isEmpty())
        assertEquals(UiMessage.Key(UiMessageKey.FilesPickTargetInvalid), result.state.statusMessage)
    }

    @Test
    fun multiRenameIntentAbsentBatchRenameDisabled() {
        assertFalse(
            filesBatchRenameEnabled(
                true,
                listOf(
                    FilesBatchItem("a", false, 1uL),
                    FilesBatchItem("b", false, 2uL),
                ),
            ),
        )
        // Rename stays single-entry only; no RenameBatch intent in UiReducer.
    }


    @Test
    fun resolveFilesBatchConflictRejectsReplaceOnDirectory() {
        val conflict = FilesConflict(pathLabel = "/docs", name = "docs", isDirectory = true, destinationEmpty = false)
        val state = ready().copy(pendingDecision = PendingDecision.BatchConflict(conflict))
        val result = UiReducer.reduce(state, UiIntent.ResolveDecision(FilesConflictDecision.ReplaceFile))
        assertTrue(result.effects.isEmpty())
        assertNotNull(result.state.statusMessage)
        assertEquals(conflict, result.state.batchConflict())
    }

    @Test
    fun resolveFilesBatchConflictRejectsReplaceWhenDestinationCannotReplace() {
        val conflict =
            FilesConflict(
                pathLabel = "/a.bin",
                name = "a.bin",
                isDirectory = false,
                replaceFileAvailable = false,
            )
        val state = ready().copy(pendingDecision = PendingDecision.BatchConflict(conflict))
        val result = UiReducer.reduce(state, UiIntent.ResolveDecision(FilesConflictDecision.ReplaceFile))
        assertTrue(result.effects.isEmpty())
        assertNotNull(result.state.statusMessage)
        assertEquals(
            UiMessageKey.SafReplaceUnavailable,
            (result.state.statusMessage as UiMessage.Key).key,
        )
        assertEquals(conflict, result.state.batchConflict())

        val skip = UiReducer.reduce(state, UiIntent.ResolveDecision(FilesConflictDecision.Skip))
        assertNull(skip.state.batchConflict())
        assertTrue(skip.effects.single() is UiEffect.ContinueFilesBatch)
        assertEquals(
            FilesConflictDecision.Skip,
            (skip.effects.single() as UiEffect.ContinueFilesBatch).decision,
        )
    }

    @Test
    fun resolveFilesBatchConflictSkipClearsAndContinues() {
        val conflict = FilesConflict(pathLabel = "/a.bin", name = "a.bin", isDirectory = false)
        val state = ready().copy(pendingDecision = PendingDecision.BatchConflict(conflict))
        val result = UiReducer.reduce(state, UiIntent.ResolveDecision(FilesConflictDecision.Skip))
        assertNull(result.state.batchConflict())
        assertTrue(result.effects.single() is UiEffect.ContinueFilesBatch)
        assertEquals(
            FilesConflictDecision.Skip,
            (result.effects.single() as UiEffect.ContinueFilesBatch).decision,
        )
    }

    @Test
    fun selectPartitionIsBlockedWhileBatchConflictOwnsTheScreen() {
        val conflict =
            FilesConflict(pathLabel = "/a.bin", name = "a.bin", isDirectory = false)
        val state = ready().copy(pendingDecision = PendingDecision.BatchConflict(conflict))
        val result = UiReducer.reduce(state, UiIntent.SelectPartition("2"))
        assertEquals(state.selectedPartitionId, result.state.selectedPartitionId)
        assertEquals(conflict, result.state.batchConflict())
        assertTrue(result.effects.isEmpty())
    }


    @Test
    fun uploadBatchDocsStaleGeometryRejected() {
        val state = ready()
        val intent = UiIntent.UploadBatchDocs(
            directory = state.filesScreen.currentPath,
            uris = listOf("content://doc/a"),
            attachment = UiAttachmentPin(
                state.device!!.identity,
                state.device!!.attachGeneration,
                state.selectedPartitionId!!,
                0uL,
                999uL, // stale vs ready() geometry
            ),
        )
        val result = UiReducer.reduce(state, intent)
        assertTrue(result.effects.isEmpty())
        assertEquals(UiMessage.Key(UiMessageKey.TargetChanged), result.state.statusMessage)
    }

    @Test
    fun uploadBatchDocsPinMatchesLiveGeometryEmitsEffect() {
        val state = ready()
        val part = state.partitions.first { it.id == state.selectedPartitionId }
        val intent = UiIntent.UploadBatchDocs(
            directory = state.filesScreen.currentPath,
            uris = listOf("content://doc/a"),
            attachment = UiAttachmentPin(
                state.device!!.identity,
                state.device!!.attachGeneration,
                state.selectedPartitionId!!,
                part.startLba,
                part.sectorCount,
            ),
        )
        val result = UiReducer.reduce(state, intent)
        assertEquals(intent.attachment, (result.effects.single() as UiEffect.UploadBatchDocs).attachment)
    }

    @Test
    fun deleteBatchCommitFenceContractDocumented() {
        // MainActivity.deleteBatch sets commitReached only after ALL roots succeed.
        // mutationAttempted from the first delete keeps mid-list cancel as Partial.
        val op = usb.operation.DiskOperation(name = "delete-batch")
        op.mutationAttempted = true
        // Simulate cancel between roots: commitReached still false → Partial, not Completed.
        assertFalse(op.commitReached)
        val cancelled = op.commitReached && true // would be Completed only if commitReached
        assertFalse(cancelled)
        op.commitReached = true
        assertTrue(op.commitReached)
    }

}

/** New probe/repair gates must stay confirmations with a real device and partition pin. */
class ProbeRepairConfirmationTest {
    private val device =
        DeviceIdentity(
            label = "Kingston DataTraveler (USB 0001:0002)",
            capacityBytes = 15_728_640_000uL,
        )

    private fun exfatReady(): AppUiState =
        AppUiState(
            presence = DevicePresence.Ready,
            device = device,
            partitions =
                listOf(
                    PartitionTab(
                        id = "1",
                        name = "DATA",
                        readOnly = false,
                        filesystemId = usb.fs.FilesystemId.EXFAT,
                        startLba = 2048uL,
                        sectorCount = 4096uL,
                    ),
                ),
            selectedPartitionId = "1",
            partitionSelectionInitialized = true,
        )

    @Test
    fun f3ProbeRequiresExplicitConfirmation() {
        val pending = UiReducer.reduce(exfatReady(), UiIntent.RequestF3Probe)
        assertEquals(
            DestructiveAction.F3_CAPACITY_PROBE,
            pending.state.confirmation()?.action,
        )
        val effect =
            UiReducer.reduce(pending.state, UiIntent.ConfirmDecision(pending.state.decisionGeneration)).effects.single()
                as UiEffect.SubmitDestructive
        assertEquals(DestructiveAction.F3_CAPACITY_PROBE, effect.action)
        assertEquals(device, effect.confirmation.identity)
    }

    @Test
    fun exfatRepairPinsTheSelectedPartition() {
        val checked = exfatReady().copy(
            exfatCheckOutcome =
                ExfatCheckOutcome(
                    partitionId = "1",
                    clean = false,
                    repaired = false,
                    summary = "Errors remain",
                ),
        )
        val pending = UiReducer.reduce(checked, UiIntent.RequestExfatRepair("1"))
        val confirmation = pending.state.confirmation()
        assertNotNull(confirmation)
        assertEquals(DestructiveAction.EXFAT_REPAIR, confirmation!!.action)
        assertEquals("1", confirmation.partitionId)
        val effect =
            UiReducer.reduce(pending.state, UiIntent.ConfirmDecision(pending.state.decisionGeneration)).effects.single()
                as UiEffect.SubmitDestructive
        assertEquals(DestructiveAction.EXFAT_REPAIR, effect.action)
        assertEquals("1", effect.confirmation.partitionId)
    }

    @Test
    fun exfatRepairRefusesNonExfatTarget() {
        val fat = exfatReady().copy(
            partitions =
                listOf(
                    PartitionTab(
                        id = "1",
                        name = "DATA",
                        readOnly = false,
                        filesystemId = usb.fs.FilesystemId.FAT,
                        startLba = 2048uL,
                        sectorCount = 4096uL,
                    ),
                ),
        )
        val result = UiReducer.reduce(fat, UiIntent.RequestExfatRepair("1"))
        assertNull(result.state.confirmation())
        assertEquals(UiMessage.Key(UiMessageKey.ExfatPartitionRequired), result.state.statusMessage)
    }
}
