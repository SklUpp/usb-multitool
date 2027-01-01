package usb.ui

import android.content.ClipData
import android.content.ClipboardManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemColors
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import usb.fs.FilesystemId
import usb.fs.FilesystemUsage
import usb.fs.FilesystemUsagePhase
import usb.fs.FilesystemUsageReason
import usb.fs.FilesystemUsageSnapshot
import usb.multitool.R
import usb.service.OperationToken
import java.util.Locale

/**
 * Warning that the volume close/sync is unconfirmed and writes must wait for reconnect.
 *
 * The durable [AppUiState.volumeSyncUnconfirmed] latch (failed eject) outlives unrelated
 * status messages; the transient keyed status (failed probe) is also honored. Nothing is
 * inferred from eject pins — those survive until rescan and would block writes on a
 * healthy volume after a tab round-trip.
 */
internal fun volumeSyncUnconfirmedWarning(state: AppUiState): UiMessage? {
    // The durable eject latch survives unrelated status messages; the keyed probe latch
    // is transient and still surfaces until the next status.
    state.volumeSyncUnconfirmed?.let { text ->
        return UiMessage.Key(
            UiMessageKey.VolumeSyncUnconfirmed,
            listOfNotNull(text.takeIf(String::isNotBlank)),
        )
    }
    return (state.statusMessage as? UiMessage.Key)
        ?.takeIf { it.key == UiMessageKey.VolumeSyncUnconfirmed }
}

/** One warning surface for an unconfirmed close/sync; recovery requires an app restart. */
@Composable
private fun VolumeSyncUnconfirmedCard(
    message: UiMessage,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.tertiaryContainer,
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = message.localized(),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onTertiaryContainer,
            )
        }
    }
}

/**
 * Files tab over real volume of selected partition.
 *
 * Compact partition choice row carries measured filesystem space; folder block owns path,
 * Search/Sort/Refresh/NewFolder/Select and one shared lazy area for every file/folder.
 * Multi-select mode exposes row checkboxes and the compact action bar; the per-row sheet
 * keeps file actions and preview. Operation errors/progress stay in the shell status host.
 * Write badge shows only measured states: EFI policy or driver mount facts; unknown renders
 * no badge.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FilesScreen(
    state: AppUiState,
    onIntent: (UiIntent) -> Unit,
    journalOpen: Boolean = false,
    modifier: Modifier = Modifier,
    onRequestDownload: (FilesDownloadBinding) -> Unit = {},
    onRequestBatchDownload: (FilesBatchSelection) -> Unit = {},
    onRequestBatchUpload: () -> Unit = {},
    onRequestBatchUploadFolder: () -> Unit = {},
    onRequestDeviceImage: (String, String) -> Unit = { _, _ -> },
) {
    // One surface for both jobs: an open pick session only changes the header, the
    // row action and the bottom bar; the listing, pin fences and revalidation stay shared.
    val pickMode = state.filesPickMode
    // Attach generation/identity are keys too: the same partition id and path on another
    // stick must not keep a highlighted entry or a captured rename target.
    var showNewFolderDialog by rememberSaveable(
        state.selectedPartitionId,
        state.filesScreen.currentPath,
        state.device?.identity,
        state.device?.attachGeneration,
    ) { mutableStateOf(false) }
    var newFolderName by rememberSaveable(state.filesScreen.currentPath) { mutableStateOf("") }
    var newFolderPath by rememberSaveable(state.filesScreen.currentPath) { mutableStateOf("") }
    var newFolderBinding by remember(
        state.selectedPartitionId,
        state.filesScreen.currentPath,
        state.device?.identity,
        state.device?.attachGeneration,
    ) { mutableStateOf<PartitionBinding?>(null) }
    // Capture the exact batch pin at confirm-open time so refresh/navigation cannot retarget.
    var pendingDeleteSelection by remember(
        state.selectedPartitionId,
        state.filesScreen.currentPath,
        state.device?.identity,
        state.device?.attachGeneration,
    ) {
        mutableStateOf<FilesSelection?>(null)
    }
    // Types and sizes approved by the confirm dialog; a same-name refresh must not
    // silently turn a file into the directory that gets deleted recursively.
    var pendingDeleteItems by remember(
        state.selectedPartitionId,
        state.filesScreen.currentPath,
        state.device?.identity,
        state.device?.attachGeneration,
    ) {
        mutableStateOf<List<FilesBatchItem>?>(null)
    }
    var renameTarget by remember(
        state.selectedPartitionId,
        state.filesScreen.currentPath,
        state.device?.identity,
        state.device?.attachGeneration,
    ) {
        mutableStateOf<FileEntry?>(null)
    }
    var renameBinding by remember(
        state.selectedPartitionId,
        state.filesScreen.currentPath,
        state.device?.identity,
        state.device?.attachGeneration,
    ) {
        mutableStateOf<PartitionBinding?>(null)
    }
    var renameName by rememberSaveable(renameTarget, renameBinding) {
        mutableStateOf(renameTarget?.name.orEmpty())
    }
    var renameEdited by rememberSaveable(renameTarget, renameBinding) {
        mutableStateOf(false)
    }
    var uploadChoiceOpen by rememberSaveable { mutableStateOf(false) }
    var actionEntry by remember(
        state.selectedPartitionId,
        state.filesScreen.currentPath,
        state.device?.identity,
        state.device?.attachGeneration,
    ) { mutableStateOf<FileEntry?>(null) }


    val volumes = remember(state.partitions, state.wholeDiskVolume) {
        state.partitions + listOfNotNull(state.wholeDiskVolume)
    }
    val selected = remember(volumes, state.selectedPartitionId) {
        state.selectedPartitionId?.let { id -> volumes.firstOrNull { it.id == id } }
            ?: volumes.firstOrNull()
    }
    // A pick session is bound to exactly its pinned partition, never the fallback volume.
    val pickPartition = pickMode?.let { mode -> volumes.firstOrNull { it.id == mode.partitionId } }
    val canAct =
        state.actionsEnabled &&
            if (pickMode != null) pickPartition != null else selected != null
    // partitionWriteAccess already folds EFI policy before driver mount facts.
    val writeAccess = selected?.let(state::partitionWriteAccess) ?: PartitionWriteAccess.Unknown
    // A synthetic whole-disk image is never a mutation target, even if its filesystem
    // engine would otherwise report unknown or read-write access.
    val volumeWritable = selected != null && !selected.wholeDisk &&
        writeAccess != PartitionWriteAccess.ReadOnly &&
        writeAccess != PartitionWriteAccess.DriverReadOnly
    // An unconfirmed close/sync stays read-only until a fresh app session reopens the volume.
    val syncWarning = volumeSyncUnconfirmedWarning(state)
    val canWrite = canAct && volumeWritable && syncWarning == null
    // Upload uses the same volume-level fact as rename/delete: the usage probe mounts
    // read-only by design, so a measured ReadWrite handle never exists in production.
    val canUpload = canWrite
    val uploading = state.operation?.takeIf {
        it.title is OperationTitle.UploadBatch && !it.state.isTerminal()
    }
    // The FAB owns the bottom 96 dp safe zone; without it the list keeps its gap.
    val showUploadFab = pickMode == null && uploading == null && canUpload

    // A pick keeps its own header/status even when the stick vanishes, so cancel and
    // the reducer's exit guard stay reachable; only the browser loses its chrome.
    if (pickMode == null && volumes.isEmpty()) {
        val probing = state.operation?.takeIf {
            it.state == OperationState.Running || it.state == OperationState.Queued
        }?.title == OperationTitle.ProbeDevice
        val probeStatus = (state.statusMessage as? UiMessage.Key)?.takeIf {
            it.key == UiMessageKey.Probing ||
                it.key == UiMessageKey.ProbeFailed ||
                it.key == UiMessageKey.ProbeCancelled
        }
        // Never replace a concrete reason (not ready, busy, probe, eject) with the
        // generic "no partitions" hint: the list is empty because of that reason.
        val emptyReason: UiMessage? = when {
            syncWarning != null -> null
            probing -> UiMessage.Key(UiMessageKey.Probing)
            probeStatus != null -> probeStatus
            state.ejectInFlight -> UiMessage.Key(UiMessageKey.WaitForOperation)
            state.ejected -> UiMessage.Key(UiMessageKey.EjectRescanRequired)
            state.presence != DevicePresence.Ready ->
                if (state.deviceBusy) {
                    UiMessage.Key(UiMessageKey.WaitForOperation)
                } else {
                    UiReducer.presenceMessage(state.presence)
                }
            state.deviceBusy -> UiMessage.Key(UiMessageKey.WaitForOperation)
            else -> null
        }
        when {
            syncWarning != null -> {
                VolumeSyncUnconfirmedCard(
                    message = syncWarning,
                    modifier = modifier,
                )
                return
            }
            emptyReason != null -> {
                EmptyHint(emptyReason.localized(), modifier = modifier)
                return
            }
        }
        Column(
            modifier = modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surfaceContainer,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    EmptyHint(stringResource(R.string.files_no_partitions_hint))
                    Button(
                        onClick = { onIntent(UiIntent.SelectTab(ShellTab.Partitions)) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
                    ) {
                        Text(stringResource(R.string.files_no_partitions_cta))
                    }
                }
            }
        }
        return
    }

    // A vanished import folder resets the listing to root in the reducer; consume the
    // picker demand here instead of leaving an unanswered prompt.
    LaunchedEffect(state.pendingImportFolderPick, pickMode != null) {
        if (pickMode != null && state.pendingImportFolderPick == WindowsImportKind.Image) {
            onIntent(UiIntent.NavigateUp)
            onIntent(UiIntent.ImportFolderPickOpened)
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (pickMode != null) {
                FilesPickHeader(
                    path = state.filesScreen.currentPath,
                    enabled = canAct && !state.isRunning,
                    wholeDisk = pickPartition?.wholeDisk == true,
                    onOpen = { path -> onIntent(UiIntent.OpenDirectory(path)) },
                    onCancel = { onIntent(UiIntent.CancelFilesPick) },
                )
                // Refusals (WaitForOperation, pick guards) and import errors otherwise only
                // reach the shell strip, which the pick chrome hides, so surface them here.
                state.statusMessage?.let { message ->
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 4.dp),
                    ) {
                        Text(
                            text = message.localized(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier
                                .padding(horizontal = 12.dp, vertical = 8.dp)
                                .semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    }
                }
            }
            Column(modifier = Modifier.fillMaxWidth()) {
                if (pickMode != null) {
                    PartitionDropdown(
                        partitions = volumes,
                        selectedId = pickMode.partitionId,
                        writeAccessOf = state::partitionWriteAccess,
                        usageOf = state::partitionUsageSnapshot,
                        phaseOf = state::partitionUsagePhase,
                        sectorSize = state.diskSectorSize,
                        enabled = canAct && !state.isRunning,
                        onSelect = { id -> onIntent(UiIntent.SelectFilesPickPartition(id)) },
                    )
                } else {
                    PartitionDropdown(
                        partitions = volumes,
                        selectedId = selected?.id,
                        writeAccessOf = state::partitionWriteAccess,
                        usageOf = state::partitionUsageSnapshot,
                        phaseOf = state::partitionUsagePhase,
                        sectorSize = state.diskSectorSize,
                        enabled = state.actionsEnabled,
                        onSelect = { id -> onIntent(UiIntent.SelectPartition(id)) },
                    )
                    if (uploading == null) {
                        OperationAction(state = state, onIntent = onIntent)
                    }
                    // Partitions can be retained while the volume refuses to remount; show
                    // the same restart warning as the empty-partitions branch.
                    syncWarning?.let { warning ->
                        VolumeSyncUnconfirmedCard(message = warning)
                    }
                }
            }
            val shownVolume = if (pickMode != null) pickPartition else selected
            shownVolume?.takeIf { it.wholeDisk }?.let { image ->
                WholeDiskImageCard(
                    partition = image,
                    noPartitions = state.partitions.isEmpty(),
                )
            }
            val currentPath = state.filesScreen.currentPath
            FolderCard(
                state = state,
                canAct = canAct,
                canWrite = canWrite,
                journalOpen = journalOpen,
                pickMode = pickMode,
                onAction = { actionEntry = it },
                onNavigate = { entry ->
                    onIntent(UiIntent.OpenDirectory(fatChildPath(currentPath, entry.name)))
                },
                onRefresh = { onIntent(UiIntent.RefreshFiles) },
                onOpenPath = { path -> onIntent(UiIntent.OpenDirectory(path)) },
                onNewFolder = {
                    val device = state.device
                    val partition = state.selectedFilesVolume()
                    if (device != null && partition != null) {
                        newFolderPath = state.filesScreen.currentPath
                        newFolderBinding = PartitionBinding(
                            device = device,
                            partitionId = partition.id,
                            startLba = partition.startLba,
                            sectorCount = partition.sectorCount,
                        )
                        newFolderName = ""
                        showNewFolderDialog = true
                    }
                },
                onDownloadSelection = { entries ->
                    val device = state.device
                    val partition = state.selectedFilesVolume()
                    if (device != null && partition != null && entries.isNotEmpty()) {
                        onRequestBatchDownload(
                            FilesBatchSelection(
                                directory = state.filesScreen.currentPath,
                                items = entries.map { it.toBatchItem() },
                                identity = device.identity,
                                attachGeneration = device.attachGeneration,
                                partitionId = partition.id,
                                startLba = partition.startLba,
                                sectorCount = partition.sectorCount,
                            ),
                        )
                    }
                },
                onDeleteSelection = { entries ->
                    filesSelectionOrNull(state, entries)?.let {
                        pendingDeleteSelection = it
                        pendingDeleteItems = entries.map(FileEntry::toBatchItem)
                    }
                },
                onSort = { order -> onIntent(UiIntent.SetFilesSort(order)) },
                onSelectAllFiles = { onIntent(UiIntent.SelectAllFiles) },
                onClearSelection = { onIntent(UiIntent.ClearFilesSelection) },
                onCancelSafImport = { onIntent(UiIntent.CancelIsoImportInspection) },
                onCancelOperation = { onIntent(UiIntent.CancelOperation(it)) },
                onSearchFiles = { query, root -> onIntent(UiIntent.SetFilesSearch(query, root)) },
                onToggleFileSelection = { name -> onIntent(UiIntent.ToggleFileSelection(name)) },
                bottomOverlay = showUploadFab,
                modifier = Modifier
                    .weight(1f)
                    .padding(bottom = 12.dp),
            )
            if (pickMode != null) {
                FilesPickActionBar(
                    mode = pickMode,
                    state = state,
                    canAct = canAct,
                    onIntent = onIntent,
                    onRequestDeviceImage = onRequestDeviceImage,
                )
            }
        }
        if (showUploadFab) {
            ExtendedFloatingActionButton(
                onClick = { uploadChoiceOpen = true },
                icon = { GlyphIcon(Glyph.Upload, size = 20.dp) },
                text = { Text(stringResource(R.string.files_copy_from_phone)) },
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(16.dp),
            )
        }
    }
    if (uploadChoiceOpen) {
        ModalBottomSheet(
            onDismissRequest = { uploadChoiceOpen = false },
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            contentColor = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.imePadding(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 480.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(start = 16.dp, end = 16.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                sheetActionRow(
                    label = stringResource(R.string.files_copy_from_phone),
                    glyph = Glyph.File,
                    enabled = true,
                    onClick = {
                        uploadChoiceOpen = false
                        onRequestBatchUpload()
                    },
                )
                sheetActionRow(
                    label = stringResource(R.string.files_copy_folder_from_phone),
                    glyph = Glyph.Folder,
                    enabled = true,
                    onClick = {
                        uploadChoiceOpen = false
                        onRequestBatchUploadFolder()
                    },
                )
            }
        }
    }
    actionEntry?.let { entry ->
        val sheetSyncReason = stringResource(R.string.msg_volume_sync_unconfirmed_no_cause)
        val sheetWaitReason = stringResource(R.string.msg_wait_for_operation)
        val sheetReadOnlyReason = stringResource(R.string.files_read_only_actions_hint)
        val sheetWriteBlockedReason = when {
            canWrite -> null
            syncWarning != null -> sheetSyncReason
            state.deviceBusy -> sheetWaitReason
            else -> sheetReadOnlyReason
        }
        FileActionSheet(
            entry = entry,
            canWrite = canWrite,
            writeBlockedReason = sheetWriteBlockedReason,
            canDownload = filesBatchDownloadEnabled(canAct, listOf(entry.toBatchItem())),
            isSelected = state.filesScreen.selection.selects(
                state.filesScreen.currentPath,
                entry.name,
            ),
            onDismiss = { actionEntry = null },
            onDownload = {
                actionEntry = null
                val device = state.device
                val partition = state.selectedFilesVolume()
                if (device != null && partition != null) {
                    if (entry.isDirectory) {
                        onRequestBatchDownload(
                            FilesBatchSelection(
                                directory = state.filesScreen.currentPath,
                                items = listOf(entry.toBatchItem()),
                                identity = device.identity,
                                attachGeneration = device.attachGeneration,
                                partitionId = partition.id,
                                startLba = partition.startLba,
                                sectorCount = partition.sectorCount,
                            ),
                        )
                    } else {
                        onRequestDownload(
                            FilesDownloadBinding(
                                directory = state.filesScreen.currentPath,
                                name = entry.name,
                                sizeBytes = entry.sizeBytes,
                                attachment = UiAttachmentPin(device, partition),
                            ),
                        )
                    }
                }
            },
            onRename = {
                actionEntry = null
                renameTarget = entry
                val device = state.device
                val partition = state.selectedFilesVolume()
                renameBinding = if (device != null && partition != null) {
                    PartitionBinding(device, partition.id, partition.startLba, partition.sectorCount)
                } else null
            },
            onDelete = {
                actionEntry = null
                filesSelectionOrNull(state, listOf(entry))?.let {
                    pendingDeleteSelection = it
                    pendingDeleteItems = listOf(entry.toBatchItem())
                }
            },
            onPreview = {
                actionEntry = null
                onIntent(UiIntent.PreviewFile(entry.name))
            },
            onToggleSelection = {
                actionEntry = null
                onIntent(UiIntent.ToggleFileSelection(entry.name))
            },
        )
    }

    state.filesScreen.filePreview?.let { preview ->
        FilePreviewSheet(
            preview = preview,
            onDismiss = { onIntent(UiIntent.PreviewFile(null)) },
        )
    }

    // A restored flag without its geometry binding (configuration change) must not show a
    // dialog whose confirm would silently do nothing.
    if (showNewFolderDialog && newFolderBinding != null) {
        val dismissNewFolder = {
            showNewFolderDialog = false
            newFolderName = ""
            newFolderPath = ""
            newFolderBinding = null
        }
        val newFolderValid = FilesReducer.validEntryName(newFolderName)
        val newFolderError = newFolderName.isNotEmpty() && !newFolderValid
        TextInputDialog(
            title = stringResource(R.string.files_create_folder),
            label = stringResource(R.string.files_folder_name),
            value = newFolderName,
            onValueChange = { newFolderName = it },
            confirmEnabled = newFolderValid,
            confirmLabel = stringResource(R.string.action_create),
            error = newFolderError,
            supportingText = if (newFolderError) {
                stringResource(R.string.msg_invalid_entry_name)
            } else {
                null
            },
            onConfirm = {
                if (FilesReducer.validEntryName(newFolderName)) {
                    val name = newFolderName
                    val targetPath = newFolderPath.takeIf { it.isNotEmpty() }
                    val binding = newFolderBinding
                    if (targetPath != null && binding != null) {
                        onIntent(UiIntent.CreateFolder(name, targetPath, binding))
                    }
                    dismissNewFolder()
                }
            },
            onDismiss = dismissNewFolder,
        )
    }

    val liveRenameTarget = renameTarget?.let { target ->
        state.filesScreen.files.firstOrNull { it.name == target.name && it.isDirectory == target.isDirectory }
    }
    LaunchedEffect(renameTarget, liveRenameTarget) {
        if (renameTarget != null && liveRenameTarget == null) {
            renameTarget = null
            renameBinding = null
        }
    }
    liveRenameTarget?.let { target ->
        val binding = renameBinding
        val renameValid = FilesReducer.validEntryName(renameName)
        val renameSame = renameName == target.name
        val renameSameError = renameEdited && renameSame
        val renameError = renameName.isNotEmpty() && (!renameValid || renameSameError)
        val renameMessage = when {
            renameName.isEmpty() -> null
            !renameValid -> stringResource(R.string.msg_invalid_entry_name)
            renameSameError -> stringResource(R.string.msg_rename_same_name)
            else -> null
        }
        TextInputDialog(
            title = stringResource(R.string.files_rename_title),
            label = stringResource(R.string.files_new_name),
            value = renameName,
            onValueChange = {
                renameName = it
                renameEdited = true
            },
            confirmEnabled = binding != null && renameValid && !renameSame,
            confirmLabel = stringResource(R.string.action_rename),
            error = renameError,
            supportingText = renameMessage,
            onConfirm = {
                if (binding != null && FilesReducer.validEntryName(renameName) && renameName != target.name) {
                    onIntent(UiIntent.RenameEntry(target.name, renameName, binding))
                    renameTarget = null
                    renameBinding = null
                }
            },
            onDismiss = { renameTarget = null; renameBinding = null },
        )
    }

    pendingDeleteSelection?.let { pinned ->
        val pinnedEntries = pinned.entries(state)
        val hasDirectory = pinnedEntries.any { it.isDirectory }
        val count = pinned.names.size
        val singleName = pinned.names.singleOrNull().orEmpty()
        val confirmText = when {
            hasDirectory && count == 1 -> stringResource(R.string.files_delete_folder_confirm, singleName)
            hasDirectory -> stringResource(R.string.files_delete_recursive_confirm, count)
            count == 1 -> stringResource(R.string.files_delete_confirm, singleName)
            else -> pluralStringResource(R.plurals.files_delete_files_confirm, count, count)
        }
        AppAlertDialog(
            onDismissRequest = {
                pendingDeleteSelection = null
                pendingDeleteItems = null
            },
            iconContentColor = MaterialTheme.colorScheme.error,
            tonalElevation = 6.dp,
            title = { AppDialogTitle(stringResource(R.string.action_delete)) },
            text = {
                val summary = remember(pinnedEntries) {
                    pinnedEntries.joinToString("\n") { entry ->
                        entry.name + if (entry.isDirectory) "/" else ""
                    }
                }
                AppDialogScrollBody {
                    Text(confirmText)
                    if (summary.isNotEmpty()) {
                        Text(
                            text = summary,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            },
            confirmButton = {
                AppDialogActionButton(
                    text = stringResource(R.string.action_delete),
                    destructive = true,
                    onClick = {
                        val live = pinned.entries(state)
                        if (pinned.matches(state) &&
                            pendingDeleteItems != null &&
                            live.map(FileEntry::toBatchItem) == pendingDeleteItems
                        ) {
                            onIntent(UiIntent.DeleteBatch(pinned))
                        } else {
                            onIntent(UiIntent.Status(UiMessage.Key(UiMessageKey.FilesPickTargetInvalid)))
                        }
                        pendingDeleteSelection = null
                        pendingDeleteItems = null
                    },
                )
            },
            dismissButton = {
                AppDialogActionButton(
                    text = stringResource(R.string.action_cancel),
                    onClick = {
                        pendingDeleteSelection = null
                        pendingDeleteItems = null
                    },
                )
            },
        )
    }


}

/**
 * Explains a read-only synthetic volume spanning the whole medium: raw DD/Rufus images
 * have no partition table slot, so Files reads the filesystem at LBA 0 directly.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WholeDiskImageCard(
    partition: PartitionTab,
    noPartitions: Boolean,
    modifier: Modifier = Modifier,
) {
    val badge = stringResource(R.string.files_whole_disk_badge)
    val typeLabel = partition.filesystemLabel
    val label = partition.volumeLabel.orEmpty().trim()
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                GlyphIcon(Glyph.Info, size = 20.dp)
                Text(
                    text = stringResource(R.string.files_whole_disk_title),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .weight(1f)
                        .semantics { heading() },
                )
            }
            Text(
                text = stringResource(R.string.files_whole_disk_body),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
            )
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (typeLabel.isNotEmpty()) {
                    Badge(
                        text = typeLabel,
                        container = MaterialTheme.colorScheme.surfaceContainerLowest,
                        content = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                }
                if (label.isNotEmpty()) {
                    Badge(
                        text = label,
                        container = MaterialTheme.colorScheme.surfaceContainerLowest,
                        content = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                }
            }
        }
    }
}

/**
 * Bottom bar of an open pick session: one explicit confirmation plus the install-image
 * phone copy. Batch and unrelated file actions are absent; the reducer refuses them too.
 */
@Composable
private fun FilesPickActionBar(
    mode: FilesPickMode,
    state: AppUiState,
    canAct: Boolean,
    onIntent: (UiIntent) -> Unit,
    onRequestDeviceImage: (String, String) -> Unit,
) {
    val selectsFile = mode.target == FilesPickTarget.File
    val listingUsable = state.filesScreen.filesListingState == FilesListingState.Loaded
    val confirmEnabled = canAct && listingUsable && !state.isRunning
    val selectedName =
        state.filesScreen.selection
            .takeIf {
                it.directory == state.filesScreen.currentPath && it.names.size == 1
            }
            ?.names
            ?.firstOrNull()
            ?.takeIf { name ->
                state.filesScreen.files.any { it.name == name && !it.isDirectory }
            }
    val fileConfirmLabel = stringResource(
        if (mode.purpose == FilesPickPurpose.WindowsImage) {
            R.string.files_pick_confirm_windows_image
        } else {
            R.string.files_pick_confirm
        },
    )
    val deviceImageDescription = stringResource(R.string.files_pick_device)
    val ventoyDataPartitionId = state.ventoyDataPartition()?.id
    val showDeviceImage =
        mode.purpose == FilesPickPurpose.WindowsImage &&
            selectsFile &&
            mode.partitionId == ventoyDataPartitionId
    val deviceImageEnabled =
        canAct && !state.isRunning &&
            state.isoImportSafInFlight == null &&
            state.isoImportUsbInFlight == null &&
            state.pendingDecision !is PendingDecision.IsoOverwrite
    val unavailableReason = stringResource(R.string.files_p3_blocked_unavailable)
    val listingBlockedReason = stringResource(R.string.files_p3_blocked_listing_not_ready)
    val selectBlockedReason = stringResource(R.string.files_p3_blocked_select_file)
    val confirmBlockedReason = when {
        !canAct || state.isRunning -> unavailableReason
        !listingUsable -> listingBlockedReason
        selectsFile && selectedName == null -> selectBlockedReason
        else -> unavailableReason
    }
    Surface(
        tonalElevation = 3.dp,
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                if (selectsFile) {
                    Text(
                        text = selectedName?.let {
                            folderPathLabel(state.filesScreen.currentPath) + it
                        } ?: stringResource(R.string.wave4_file_not_selected),
                        style = MaterialTheme.typography.bodySmall.monoTnum(),
                        color = if (selectedName != null) {
                            MaterialTheme.colorScheme.onSurface
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (showDeviceImage) {
                IconButton(
                    onClick = {
                        onRequestDeviceImage(state.filesScreen.currentPath, mode.sessionId)
                    },
                    enabled = deviceImageEnabled,
                    modifier = Modifier
                        .size(48.dp)
                        .semantics {
                            contentDescription = deviceImageDescription
                            if (!deviceImageEnabled) stateDescription = unavailableReason
                        },
                ) {
                    GlyphIcon(Glyph.File, size = 22.dp)
                }
            }
            if (selectsFile) {
                Button(
                    onClick = {
                        val name = selectedName ?: return@Button
                        // The reducer revalidates the name against the live listing.
                        onIntent(UiIntent.ConfirmFilesPickFile(name))
                    },
                    enabled = confirmEnabled && selectedName != null,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .semantics {
                            if (!(confirmEnabled && selectedName != null)) {
                                stateDescription = confirmBlockedReason
                            }
                        },
                ) {
                    Text(fileConfirmLabel)
                }
            } else {
                Button(
                    onClick = { onIntent(UiIntent.ConfirmFilesPickFolder) },
                    enabled = confirmEnabled,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .semantics {
                            if (!confirmEnabled) stateDescription = confirmBlockedReason
                        },
                ) {
                    Text(stringResource(R.string.import_folder_use))
                }
            }
        }
    }
}

/**
 * Fixed picker header: clickable path + close. Cancellation still goes through the
 * reducer, so a running operation and an open confirmation keep their guards: the
 * header only submits the same intent as Back. Height is locked so path/font cannot
 * bounce the chrome.
 */
@Composable
private fun FilesPickHeader(
    path: String,
    enabled: Boolean,
    wholeDisk: Boolean = false,
    onOpen: (String) -> Unit,
    onCancel: () -> Unit,
) {
    val closeDescription = stringResource(R.string.files_pick_close)
    val rootLabel = stringResource(
        if (wholeDisk) R.string.files_whole_disk_badge else R.string.files_breadcrumb_root,
    )
    Surface(color = MaterialTheme.colorScheme.surface, tonalElevation = 0.dp) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .padding(start = 8.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            FolderBreadcrumbs(
                path = path,
                enabled = enabled,
                rootLabel = rootLabel,
                onOpen = onOpen,
                modifier = Modifier.weight(1f),
            )
            IconButton(
                onClick = onCancel,
                modifier = Modifier
                    .size(48.dp)
                    .semantics { contentDescription = closeDescription },
            ) {
                GlyphIcon(Glyph.Close, size = 22.dp)
            }
        }
    }
}

/** One block around the whole mounted volume: path/actions sub-block plus the lazy list. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FolderCard(
    state: AppUiState,
    canAct: Boolean,
    canWrite: Boolean,
    journalOpen: Boolean = false,
    /** Non-null while a pinned pick owns the surface: one choice, no batch or file actions. */
    pickMode: FilesPickMode? = null,
    onNavigate: (FileEntry) -> Unit,
    onRefresh: () -> Unit,
    onOpenPath: (String) -> Unit,
    onNewFolder: () -> Unit,
    onAction: (FileEntry) -> Unit,
    onDownloadSelection: (List<FileEntry>) -> Unit = {},
    onDeleteSelection: (List<FileEntry>) -> Unit = {},
    onSort: (FilesSortOrder) -> Unit = {},
    onSelectAllFiles: () -> Unit = {},
    onClearSelection: () -> Unit = {},
    onToggleFileSelection: (String) -> Unit = {},
    onCancelSafImport: () -> Unit = {},
    onCancelOperation: (OperationToken) -> Unit = {},
    onSearchFiles: (String, String) -> Unit = { _, _ -> },
    /** True while the upload FAB owns the bottom safe zone; otherwise the list keeps its gap. */
    bottomOverlay: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val listState = rememberLazyListState()
    val scrollKey = remember(
        state.selectedPartitionId,
        state.filesScreen.currentPath,
        state.device?.identity,
        state.device?.attachGeneration,
    ) {
        listOf(
            state.selectedPartitionId,
            state.filesScreen.currentPath,
            state.device?.identity,
            state.device?.attachGeneration,
        ).joinToString("|")
    }
    var lastScrollKey by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(scrollKey) {
        if (lastScrollKey != scrollKey) {
            lastScrollKey = scrollKey
            listState.scrollToItem(0)
        }
    }
    val rows = remember(
        state.filesScreen.files,
        state.filesScreen.filesSortOrder,
        state.numberLocale,
    ) {
        sortFileEntries(
            state.filesScreen.files,
            state.filesScreen.filesSortOrder,
            state.numberLocale,
        )
    }
    var fileFilter by remember(
        state.selectedPartitionId,
        state.filesScreen.currentPath,
        state.device?.identity,
        state.device?.attachGeneration,
    ) { mutableStateOf("") }
    var searchOpen by remember(
        state.selectedPartitionId,
        state.filesScreen.currentPath,
        state.device?.identity,
        state.device?.attachGeneration,
    ) { mutableStateOf(false) }
    // Local multi-select mode: the reducer has no start-selection intent, so checkboxes
    // and row taps are enabled here while ticks stay in the shared FilesSelection.
    var selectionMode by remember(
        state.selectedPartitionId,
        state.filesScreen.currentPath,
        state.device?.identity,
        state.device?.attachGeneration,
        pickMode != null,
    ) { mutableStateOf(false) }
    val selection = state.filesScreen.selection
    val hasSelection = selection.directory == state.filesScreen.currentPath &&
        selection.names.isNotEmpty()
    // The filter is view-local, so Back must consume it here before AppShell navigates
    // up or lets the activity finish. Selection mode is consumed before search/filter.
    BackHandler(
        enabled = !journalOpen && pickMode == null &&
            (selectionMode || hasSelection || searchOpen || fileFilter.isNotEmpty()),
    ) {
        when {
            selectionMode || hasSelection -> {
                if (hasSelection) onClearSelection()
                selectionMode = false
            }
            fileFilter.isNotEmpty() -> fileFilter = ""
            searchOpen -> searchOpen = false
        }
    }
    val filterQuery = fileFilter.trim()
    val searchHits = state.filesScreen.filesSearchHits
    val searchTruncated = state.filesScreen.filesSearchTruncated
    // Debounced recursive search under the current folder; answers land in state
    // and replace the flat rows below once they arrive (null hits = local filter).
    LaunchedEffect(filterQuery, state.filesScreen.currentPath, pickMode) {
        if (pickMode == null) {
            delay(300)
            onSearchFiles(filterQuery, state.filesScreen.currentPath)
        }
    }
    // A folder pick offers only directories; a file pick keeps files and folders so the
    // user can still navigate deeper before choosing.
    val modeRows = remember(rows, pickMode?.target) {
        if (pickMode?.target == FilesPickTarget.Folder) rows.filter { it.isDirectory } else rows
    }
    val visibleRows = remember(modeRows, filterQuery) {
        if (filterQuery.isEmpty()) {
            modeRows
        } else {
            modeRows.filter { it.name.contains(filterQuery, ignoreCase = true) }
        }
    }
    val rowsState = state.filesScreen.filesListingState
    val rowsFailure = state.filesScreen.filesFailure
    val locked = state.deviceBusy
    val rowEnabled = canAct && !locked
    val baseRowColors = ListItemDefaults.colors()
    val normalRowColors = baseRowColors.copy(
        containerColor = Color.Transparent,
        headlineColor = if (rowEnabled) {
            MaterialTheme.colorScheme.onSurface
        } else {
            MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
        },
        supportingTextColor = if (rowEnabled) {
            MaterialTheme.colorScheme.onSurfaceVariant
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.38f)
        },
    )
    val selectedRowColors = normalRowColors.copy(
        containerColor = MaterialTheme.colorScheme.secondaryContainer,
        headlineColor = if (rowEnabled) {
            MaterialTheme.colorScheme.onSecondaryContainer
        } else {
            MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.38f)
        },
        supportingTextColor = if (rowEnabled) {
            MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.8f)
        } else {
            MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.38f)
        },
    )
    val selectedEntries = remember(state.filesScreen.files, selection) {
        state.selectedFileEntries()
    }
    val exitSelectionMode = {
        if (hasSelection) onClearSelection()
        selectionMode = false
    }
    // Blocked-reason strings are read unconditionally so TalkBack can state why a
    // disabled action is unavailable instead of leaving a silent grey control.
    val unavailableReason = stringResource(R.string.files_p3_blocked_unavailable)
    val selectFileReason = stringResource(R.string.files_p3_blocked_select_file)
    val syncBlockedReason = stringResource(R.string.msg_volume_sync_unconfirmed_no_cause)
    val waitBlockedReason = stringResource(R.string.msg_wait_for_operation)
    val readOnlyBlockedReason = stringResource(R.string.files_read_only_actions_hint)
    val writeBlockedReason = when {
        canWrite && !locked -> null
        volumeSyncUnconfirmedWarning(state) != null -> syncBlockedReason
        locked -> waitBlockedReason
        else -> readOnlyBlockedReason
    }
    val downloadBlockedReason =
        if (selectedEntries.isEmpty()) selectFileReason else unavailableReason
    val deleteBlockedReason =
        if (selectedEntries.isEmpty()) selectFileReason
        else writeBlockedReason ?: unavailableReason
    val wholeDiskVolume = state.selectedFilesVolume()?.wholeDisk == true
    Column(modifier = modifier.fillMaxSize()) {
        if (pickMode == null && (selectionMode || selectedEntries.isNotEmpty())) {
            FilesSelectionBar(
                count = selectedEntries.size,
                canDownload = canAct && selectedEntries.isNotEmpty(),
                canDelete = canWrite && !locked && selectedEntries.isNotEmpty(),
                downloadBlockedReason = downloadBlockedReason,
                deleteBlockedReason = deleteBlockedReason,
                selectFileReason = selectFileReason,
                onSelectAll = onSelectAllFiles,
                onClear = onClearSelection,
                onDone = exitSelectionMode,
                onDownload = { onDownloadSelection(selectedEntries) },
                onDelete = { onDeleteSelection(selectedEntries) },
            )
        }
        Surface(
            shape = MaterialTheme.shapes.medium,
            color = MaterialTheme.colorScheme.surfaceContainer,
            modifier = Modifier.weight(1f).fillMaxWidth(),
        ) {
            // The reducer clears files before a new path is loaded. Rendering the live
            // state directly (rather than an exiting AnimatedContent slot) prevents old
            // rows and the new path header from flashing together.
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = 8.dp,
                    end = 8.dp,
                    top = 4.dp,
                    bottom = if (bottomOverlay) 96.dp else 12.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(2.dp),
                userScrollEnabled = true
            ) {
                // Sticky like the fixed pick header: path/search/sort stay reachable
                // while rows scroll under the opaque sub-block surface.
                if (pickMode == null) stickyHeader(
                    key = "folder-subblock",
                    contentType = "folder-subblock",
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(MaterialTheme.colorScheme.surfaceContainer),
                    ) {
                    FolderSubblock(
                        path = state.filesScreen.currentPath,
                        pathLabel = folderPathLabel(state.filesScreen.currentPath),
                        canAct = canAct && !locked,
                        canWrite = canWrite && !locked,
                        wholeDisk = wholeDiskVolume,
                        writeBlockedReason = writeBlockedReason,
                        onOpenPath = onOpenPath,
                        onRefresh = onRefresh,
                        onNewFolder = onNewFolder,
                        searchOpen = searchOpen,
                        filter = fileFilter,
                        onFilterChange = { fileFilter = it },
                        onClearFilter = { fileFilter = "" },
                        onSearchToggle = {
                            if (searchOpen) {
                                fileFilter = ""
                                searchOpen = false
                            } else {
                                searchOpen = true
                            }
                        },
                        sortOrder = state.filesScreen.filesSortOrder,
                        onSort = onSort,
                        selectionMode = selectionMode,
                        hasSelectableFiles = rows.isNotEmpty() &&
                            selectedEntries.isEmpty(),
                        onStartSelection = { selectionMode = true },
                        modifier = Modifier.padding(vertical = 6.dp),
                    )
                    }
                }
                if (pickMode != null) {
                    val copying = state.operation?.takeIf { it.title is OperationTitle.ImportTarget }
                    if (copying != null) {
                        item(key = "pick-copy", contentType = "operation") {
                            SectionCard(
                                title = stringResource(R.string.import_title),
                                titleColor = MaterialTheme.colorScheme.onSurface,
                            ) {
                                OperationInfo(
                                    operation = copying,
                                    showDetails = true,
                                    onCancel = onCancelOperation,
                                )
                            }
                        }
                    }
                    if (state.isoImportSafInFlight != null) {
                        item(key = "pick-inspecting", contentType = "status") {
                            Surface(
                                shape = MaterialTheme.shapes.small,
                                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    modifier = Modifier.padding(
                                        start = 16.dp,
                                        end = 4.dp,
                                        top = 2.dp,
                                        bottom = 2.dp,
                                    ),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text(
                                        text = stringResource(R.string.import_inspecting),
                                        style = MaterialTheme.typography.bodySmall,
                                        modifier = Modifier.weight(1f),
                                    )
                                    TextButton(
                                        onClick = onCancelSafImport,
                                        enabled = true,
                                    ) {
                                        Text(stringResource(R.string.action_cancel))
                                    }
                                }
                            }
                        }
                    }
                    state.isoImportError?.let { problem ->
                        item(key = "pick-import-error", contentType = "status") {
                            Surface(
                                shape = MaterialTheme.shapes.small,
                                color = MaterialTheme.colorScheme.errorContainer,
                                contentColor = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    text = stringResource(unreadableText(problem)),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                    modifier = Modifier
                                        .padding(horizontal = 16.dp, vertical = 12.dp)
                                        .semantics { liveRegion = LiveRegionMode.Polite },
                                )
                            }
                        }
                    }
                }
                // The listing spinner below already states the wait while loading;
                // showing both would duplicate the same status.
                if (state.deviceBusy && rowsState != FilesListingState.Loading) {
                    item(key = "busy", contentType = "status") {
                        EmptyHint(
                            UiMessage.Key(UiMessageKey.WaitForOperation).localized(),
                            modifier = Modifier.padding(16.dp),
                        )
                    }
                }
                when {
                    !state.deviceReady -> item(key = "presence", contentType = "status") {
                        PresenceHint(
                            state.presence,
                            modifier = Modifier.padding(16.dp),
                            busyIsWait = false,
                        )
                    }
                    rowsState == FilesListingState.Loading -> item(key = "loading", contentType = "loading") {
                        FilesListingSpinner()
                    }
                    rowsState == FilesListingState.Failed -> item(key = "error", contentType = "status") {
                        FilesListingFailure(
                            message = rowsFailure?.let { OperationPresentation.failureText(it) }
                                ?: stringResource(R.string.import_folder_read_failed),
                            canRetry = canAct && !locked,
                            onRetry = onRefresh,
                        )
                    }
                    rowsState == FilesListingState.Stale -> item(key = "not-loaded", contentType = "status") {
                        EmptyHint(
                            stringResource(R.string.import_folder_not_loaded),
                            modifier = Modifier.padding(16.dp),
                        )
                    }
                    filterQuery.isNotEmpty() && searchHits != null -> {
                        item(key = "search-header", contentType = "search-header") {
                            Text(
                                text = stringResource(R.string.files_search_subfolders),
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier
                                    .padding(horizontal = 8.dp, vertical = 4.dp)
                                    .semantics { heading() },
                            )
                        }
                        if (searchTruncated) {
                            item(key = "search-truncated", contentType = "search-truncated") {
                                Text(
                                    text = stringResource(R.string.files_p2_search_truncated),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                )
                            }
                        }
                        if (searchHits.isEmpty()) {
                            item(key = "search-empty", contentType = "empty") {
                                CenteredEmptyState(
                                    glyph = Glyph.Search,
                                    text = stringResource(R.string.files_filter_empty),
                                ) {
                                    TextButton(onClick = { fileFilter = "" }) {
                                        GlyphIcon(Glyph.Close, size = 18.dp)
                                        Spacer(Modifier.width(8.dp))
                                        Text(stringResource(R.string.files_search_clear))
                                    }
                                }
                            }
                        } else {
                            items(
                                searchHits,
                                key = { "hit:" + it.directory + "/" + it.entry.name },
                                contentType = { "search-hit" },
                            ) { hit ->
                                ListItem(
                                    headlineContent = {
                                        Text(
                                            text = hit.entry.name,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    },
                                    supportingContent = {
                                        Text(
                                            text = folderPathLabel(hit.directory),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    },
                                    leadingContent = {
                                        GlyphIcon(
                                            glyph = if (hit.entry.isDirectory) {
                                                Glyph.Folder
                                            } else {
                                                Glyph.File
                                            },
                                            size = 22.dp,
                                        )
                                    },
                                    modifier = Modifier.clickable {
                                        fileFilter = ""
                                        onOpenPath(
                                            if (hit.entry.isDirectory) {
                                                fatChildPath(hit.directory, hit.entry.name)
                                            } else {
                                                hit.directory
                                            },
                                        )
                                    },
                                )
                            }
                        }
                    }
                    // Only a typed query can hide rows here; a folder pick with no
                    // subfolders falls through to its own empty hint below.
                    visibleRows.isEmpty() && rows.isNotEmpty() && filterQuery.isNotEmpty() ->
                        item(key = "filter-empty", contentType = "empty") {
                        CenteredEmptyState(
                            glyph = Glyph.Search,
                            text = stringResource(R.string.files_filter_empty),
                        ) {
                            TextButton(onClick = { fileFilter = "" }) {
                                GlyphIcon(Glyph.Close, size = 18.dp)
                                Spacer(Modifier.width(8.dp))
                                Text(stringResource(R.string.files_search_clear))
                            }
                        }
                    }
                    visibleRows.isEmpty() -> item(key = "empty", contentType = "empty") {
                        val emptyText =
                            if (pickMode?.target == FilesPickTarget.Folder &&
                                rows.any { !it.isDirectory }
                            ) {
                                R.string.files_empty_subfolders
                            } else {
                                R.string.files_empty_folder
                            }
                        CenteredEmptyState(
                            glyph = Glyph.Folder,
                            text = stringResource(emptyText),
                        ) {
                            if (pickMode == null && canWrite && !locked) {
                                TextButton(onClick = onNewFolder) {
                                    GlyphIcon(Glyph.FolderPlus, size = 18.dp)
                                    Spacer(Modifier.width(8.dp))
                                    Text(stringResource(R.string.files_create_folder))
                                }
                            }
                        }
                    }
                    else -> {
                        items(
                            visibleRows,
                            // Status/folder items use bare fixed keys; a FAT name equal
                            // to one of them must not collide inside this LazyColumn.
                            key = { "file:" + it.name },
                            contentType = { "file-row" },
                        ) { entry ->
                            val rowSelected = selection.selects(
                                state.filesScreen.currentPath,
                                entry.name,
                            )
                            FileRow(
                                entry = entry,
                                actionsEnabled = rowEnabled,
                                showActions = pickMode == null,
                                isSelected = rowSelected,
                                selectionMode = selectionMode && pickMode == null,
                                checkboxVisible =
                                    pickMode?.target == FilesPickTarget.File ||
                                        selectionMode ||
                                        rowSelected,
                                allowLongPress =
                                    pickMode?.target != FilesPickTarget.Folder,
                                onNavigate = { onNavigate(entry) },
                                // In a pick, a file tap is the choice itself; folders still
                                // navigate, so no other row action exists.
                                onAction =
                                    if (pickMode != null) {
                                        { onToggleFileSelection(entry.name) }
                                    } else {
                                        { onAction(entry) }
                                    },
                                rowColors = if (rowSelected) {
                                    selectedRowColors
                                } else {
                                    normalRowColors
                                },
                                onToggleSelection = {
                                    if (pickMode == null) selectionMode = true
                                    onToggleFileSelection(entry.name)
                                },
                            )
                        }
                    }
                    }
                }
            }
        }
    }

/** One spinner row: the only listing spinner in both the browser and the picker. */
@Composable
private fun FilesListingSpinner(modifier: Modifier = Modifier) {
    val label = stringResource(R.string.files_listing)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .semantics { contentDescription = label },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
        Text(text = label, style = MaterialTheme.typography.bodyMedium)
    }
}

/** One failure row with a single Retry action; shared by the browser and the picker. */
@Composable
private fun FilesListingFailure(
    message: String,
    canRetry: Boolean,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val unavailableReason = stringResource(R.string.files_p3_blocked_unavailable)
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
            TextButton(
                onClick = onRetry,
                enabled = canRetry,
                colors = ButtonDefaults.textButtonColors(
                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                ),
                modifier = Modifier.semantics {
                    if (!canRetry) {
                        stateDescription = unavailableReason
                    }
                },
            ) {
                GlyphIcon(Glyph.Refresh, size = 18.dp)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.settings_retry))
            }
        }
    }
}


/** Path row with an expanding search slot plus the fixed search/sort/refresh/select/create
 * icons; selection actions live in the compact bar above and the per-row bottom sheet. */
@Composable
private fun FolderSubblock(
    path: String,
    pathLabel: String,
    canAct: Boolean,
    canWrite: Boolean,
    wholeDisk: Boolean = false,
    writeBlockedReason: String? = null,
    onOpenPath: (String) -> Unit,
    onRefresh: () -> Unit,
    onNewFolder: () -> Unit,
    searchOpen: Boolean,
    filter: String,
    onFilterChange: (String) -> Unit,
    onClearFilter: () -> Unit,
    onSearchToggle: () -> Unit,
    sortOrder: FilesSortOrder,
    onSort: (FilesSortOrder) -> Unit,
    selectionMode: Boolean,
    hasSelectableFiles: Boolean,
    onStartSelection: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val refreshDescription = stringResource(R.string.unattend_refresh)
    val newFolderDescription = stringResource(R.string.files_create_folder)
    val searchDescription = stringResource(R.string.files_filter_hint)
    val sortDescription = stringResource(R.string.files_sort_label)
    val selectDescription = stringResource(R.string.files_redesign_select_toolbar)
    val folderMoreDescription = stringResource(R.string.files_folder_more)
    var sortOpen by remember { mutableStateOf(false) }
    var folderMoreOpen by remember { mutableStateOf(false) }
    val sortOptions = listOf(
        FilesSortOrder.NameAsc to stringResource(R.string.files_sort_name_asc),
        FilesSortOrder.NameDesc to stringResource(R.string.files_sort_name_desc),
        FilesSortOrder.SizeDesc to stringResource(R.string.files_sort_size_desc),
        FilesSortOrder.Type to stringResource(R.string.files_sort_type),
    )
    val clearSearchDescription = stringResource(R.string.files_search_clear)
    val closeSearchDescription = stringResource(R.string.files_search_close)
    val pathA11y = stringResource(R.string.files_current_path, pathLabel)
    val rootLabel = stringResource(
        if (wholeDisk) R.string.files_whole_disk_badge else R.string.files_breadcrumb_root,
    )
    val unavailableReason = stringResource(R.string.files_p3_blocked_unavailable)
    val focusRequester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    var wasSearchOpen by remember { mutableStateOf(searchOpen) }
    LaunchedEffect(searchOpen) {
        if (searchOpen && !wasSearchOpen) {
            focusRequester.requestFocus()
            keyboard?.show()
        } else if (!searchOpen) {
            keyboard?.hide()
        }
        wasSearchOpen = searchOpen
    }

    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Direct swap: no overlapping branches, no animation frames, and no
            // outgoing content left clickable or exposed to accessibility.
            if (searchOpen) {
                OutlinedTextField(
                    value = filter,
                    onValueChange = onFilterChange,
                    label = {
                        Text(
                            text = searchDescription,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    singleLine = true,
                    leadingIcon = {
                        GlyphIcon(Glyph.Search, size = 20.dp)
                    },
                    trailingIcon = {
                        IconButton(
                            onClick = {
                                if (filter.isEmpty()) {
                                    onSearchToggle()
                                } else {
                                    onClearFilter()
                                }
                            },
                            modifier = Modifier.semantics {
                                contentDescription = if (filter.isEmpty()) {
                                    closeSearchDescription
                                } else {
                                    clearSearchDescription
                                }
                            },
                        ) { GlyphIcon(Glyph.Close, size = 20.dp) }
                    },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(
                        onSearch = {
                            keyboard?.hide()
                            focusManager.clearFocus()
                        },
                    ),
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                        // M3 outlined fields are 56 dp tall; a fixed 48 dp clipped the label.
                        .heightIn(min = 48.dp)
                        .focusRequester(focusRequester)
                        .semantics { contentDescription = searchDescription },
                )
            } else {
                Box(
                    modifier = Modifier.weight(1f),
                    contentAlignment = Alignment.CenterEnd,
                ) {
                    FolderBreadcrumbs(
                        path = path,
                        enabled = canAct && !selectionMode,
                        rootLabel = rootLabel,
                        onOpen = onOpenPath,
                        modifier = Modifier
                            .fillMaxWidth()
                            .semantics { contentDescription = pathA11y },
                    )
                }
            }
            if (!searchOpen && !selectionMode) {
                FolderActionButton(
                    glyph = Glyph.Search,
                    description = searchDescription,
                    // Local filter over the current snapshot: no stick work involved.
                    enabled = true,
                    onClick = onSearchToggle,
                )
                Box {
                    FolderActionButton(
                        glyph = Glyph.Sort,
                        description = sortDescription,
                        enabled = canAct,
                        blockedReason = unavailableReason,
                        onClick = { sortOpen = true },
                    )
                    DropdownMenu(
                        expanded = sortOpen,
                        onDismissRequest = { sortOpen = false },
                        containerColor = MaterialTheme.colorScheme.surfaceContainer,
                    ) {
                        sortOptions.forEach { (order, label) ->
                            DropdownMenuItem(
                                text = { Text(label) },
                                onClick = {
                                    sortOpen = false
                                    onSort(order)
                                },
                                trailingIcon = if (order == sortOrder) {
                                    {
                                        GlyphIcon(
                                            glyph = Glyph.Check,
                                            size = 20.dp,
                                            tint = MaterialTheme.colorScheme.primary,
                                        )
                                    }
                                } else {
                                    null
                                },
                                modifier = Modifier.semantics {
                                    selected = order == sortOrder
                                },
                            )
                        }
                    }
                }
                if (hasSelectableFiles) {
                    TextButton(
                        onClick = onStartSelection,
                        enabled = canAct,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .semantics {
                                if (!canAct) stateDescription = unavailableReason
                            },
                    ) {
                        Text(stringResource(R.string.files_select_action))
                    }
                }
                Box {
                    FolderActionButton(
                        glyph = Glyph.More,
                        description = folderMoreDescription,
                        enabled = canAct,
                        blockedReason = unavailableReason,
                        onClick = { folderMoreOpen = true },
                    )
                    DropdownMenu(
                        expanded = folderMoreOpen,
                        onDismissRequest = { folderMoreOpen = false },
                        containerColor = MaterialTheme.colorScheme.surfaceContainer,
                    ) {
                        DropdownMenuItem(
                            text = { Text(refreshDescription) },
                            leadingIcon = { GlyphIcon(Glyph.Refresh, size = 20.dp) },
                            onClick = {
                                folderMoreOpen = false
                                onRefresh()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(newFolderDescription) },
                            leadingIcon = { GlyphIcon(Glyph.FolderPlus, size = 20.dp) },
                            enabled = canWrite,
                            modifier = Modifier.semantics {
                                if (!canWrite) {
                                    stateDescription =
                                        writeBlockedReason ?: unavailableReason
                                }
                            },
                            onClick = {
                                folderMoreOpen = false
                                onNewFolder()
                            },
                        )
                    }
                }
            }
        }
    }
}

/** Clickable path segments in one horizontally scrollable row; replaces the old Up button. */
@Composable
private fun FolderBreadcrumbs(
    path: String,
    enabled: Boolean,
    rootLabel: String,
    onOpen: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val parts = remember(path) { path.trim('/').split('/').filter { it.isNotBlank() } }
    val breadcrumbScroll = rememberScrollState()
    // A deep path must open on the current folder, not on the root end.
    LaunchedEffect(path, breadcrumbScroll.maxValue) {
        breadcrumbScroll.scrollTo(breadcrumbScroll.maxValue)
    }
    Row(
        modifier = modifier.horizontalScroll(breadcrumbScroll),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TextButton(
            onClick = { onOpen("/") },
            enabled = enabled,
            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp),
            modifier = Modifier.heightIn(min = 48.dp),
        ) {
            Text(
                text = rootLabel,
                fontWeight = if (parts.isEmpty()) FontWeight.Bold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        var current = ""
        parts.forEachIndexed { index, part ->
            current = if (current.isEmpty()) "/$part" else "$current/$part"
            // Capture a fresh val per segment; lambdas over the mutable `current` would all
            // open the deepest path after the loop finishes.
            val target = current
            val isCurrent = index == parts.lastIndex
            TextButton(
                onClick = { onOpen(target) },
                enabled = enabled,
                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp),
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(
                    text = part,
                    fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}


/** Icon-only control; the description is the only visible-to-a11y label. */
@Composable
private fun FolderActionButton(
    glyph: Glyph,
    description: String,
    enabled: Boolean,
    onClick: () -> Unit,
    tint: Color = LocalContentColor.current,
    blockedReason: String? = null,
) {
    IconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier
            .size(48.dp)
            .semantics {
                contentDescription = description
                if (!enabled) blockedReason?.let { stateDescription = it }
            },
    ) {
        // tint is captured outside IconButton's disabled color provider, so dim it here.
        GlyphIcon(
            glyph = glyph,
            tint = if (enabled) tint else tint.copy(alpha = 0.38f),
        )
    }
}

/**
 * Menus longer than this get a filter field; smaller ones stay one-glance lists.
 */
private const val PARTITION_SEARCH_THRESHOLD = 8

/**
 * One MD3 exposed dropdown for partition selection. The field shows only the current
 * partition; the menu repeats the main-list row format: name, filesystem/EFI badges,
 * free/size, LBA range and RO/RW. No ordinal.
 * Long layouts get a filter row and a keyed, bounded list instead of one unbounded
 * composition of every partition.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PartitionDropdown(
    partitions: List<PartitionTab>,
    selectedId: String?,
    writeAccessOf: (PartitionTab) -> PartitionWriteAccess,
    usageOf: (PartitionTab) -> FilesystemUsageSnapshot?,
    phaseOf: (PartitionTab) -> FilesystemUsagePhase?,
    sectorSize: Int?,
    enabled: Boolean,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
    showLba: Boolean = false,
) {
    var expanded by remember { mutableStateOf(false) }
    val selected = selectedId?.let { id -> partitions.firstOrNull { it.id == id } }
        ?: partitions.firstOrNull()
    val placeholder = stringResource(R.string.files_select_partition)
    val label = stringResource(R.string.files_partition_radio_group)
    val wholeDiskBadge = stringResource(R.string.files_whole_disk_badge)
    val clearFilterDescription = stringResource(R.string.partitions_filter_clear)
    val filterHintDescription = stringResource(R.string.partitions_filter_hint)
    val unavailableReason = stringResource(R.string.files_p3_blocked_unavailable)
    // One volume cannot be switched; a disabled dropdown would hide the access badge
    // behind a dead 56 dp control. Show the same facts as a compact read-only row.
    if (partitions.isEmpty()) return
    if (partitions.size == 1) {
        PartitionSummaryRow(
            partition = selected,
            access = selected?.let(writeAccessOf) ?: PartitionWriteAccess.Unknown,
            usage = selected?.let {
                partitionUsageSummaryText(it, usageOf, phaseOf, sectorSize)
            },
            modifier = modifier,
        )
        return
    }
    val rowEnabled = enabled
    var query by remember { mutableStateOf("") }
    // Search only earns its row when the menu is long enough to be hard to scan.
    val searchable = partitions.size > PARTITION_SEARCH_THRESHOLD
    LaunchedEffect(rowEnabled, expanded, searchable) {
        if (!rowEnabled) expanded = false
        if (!expanded || !searchable) query = ""
    }
    // Filter once per query change, never inside the item lambdas.
    val visiblePartitions = remember(partitions, query, searchable) {
        val needle = query.trim()
        if (!searchable || needle.isEmpty()) {
            partitions
        } else {
            partitions.filter { partition ->
                partition.name.contains(needle, ignoreCase = true) ||
                    partition.id.contains(needle, ignoreCase = true) ||
                    partition.filesystemLabel.contains(needle, ignoreCase = true) ||
                    partition.volumeLabel?.contains(needle, ignoreCase = true) == true ||
                    partitionDisplayName(partition).contains(needle, ignoreCase = true)
            }
        }
    }
    var anchorWidthPx by remember { mutableIntStateOf(0) }
    val triggerUsageText = selected?.let {
        partitionUsageSummaryText(it, usageOf, phaseOf, sectorSize)
    }
    val access = selected?.let(writeAccessOf) ?: PartitionWriteAccess.Unknown
    val textColor = if (rowEnabled) {
        MaterialTheme.colorScheme.onSurface
    } else {
        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
    }
    val supportingColor = if (rowEnabled) {
        MaterialTheme.colorScheme.onSurfaceVariant
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.38f)
    }
    val triggerDescription = buildString {
        append(label)
        selected?.let { partition ->
            append(", ")
            append(partitionDisplayName(partition))
            if (partition.wholeDisk) {
                append(", ")
                append(wholeDiskBadge)
            }
            if (partition.filesystemLabel.isNotEmpty()) {
                append(", ")
                append(partition.filesystemLabel)
            }
        }
        triggerUsageText?.let {
            append(", ")
            append(it)
        }
    }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .onSizeChanged { anchorWidthPx = it.width },
    ) {
        Surface(
            shape = MaterialTheme.shapes.medium,
            color = MaterialTheme.colorScheme.surfaceContainer,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clickable(enabled = rowEnabled, role = Role.Button) {
                        expanded = !expanded
                        if (!expanded) query = ""
                    }
                    .semantics(mergeDescendants = true) {
                        contentDescription = triggerDescription
                        if (!rowEnabled) stateDescription = unavailableReason
                    }
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = selected?.let(::partitionDisplayName) ?: placeholder,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = textColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        selected?.takeIf { it.filesystemLabel.isNotEmpty() }?.let {
                            Badge(text = it.filesystemLabel)
                        }
                    }
                    triggerUsageText?.let {
                        Text(
                            text = it,
                            style = MaterialTheme.typography.labelSmall.monoTnum(),
                            color = supportingColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                selected?.let { partition ->
                    WriteAccessBadge(access, partition.filesystemId)
                }
                GlyphIcon(
                    glyph = if (expanded) Glyph.ChevronUp else Glyph.ChevronDown,
                    size = 20.dp,
                    tint = supportingColor,
                )
            }
        }
        // DropdownMenu queries intrinsic widths; LazyColumn is a SubcomposeLayout and
        // crashes on intrinsic measurement. Keep the menu non-lazy and bound its height
        // with a regular scroll container instead.
        DropdownMenu(
            expanded = expanded && rowEnabled,
            onDismissRequest = {
                expanded = false
                query = ""
            },
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
            modifier = Modifier
                .width(with(LocalDensity.current) { anchorWidthPx.toDp() })
                .heightIn(max = 440.dp),
        ) {
            if (searchable) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    singleLine = true,
                    label = { Text(stringResource(R.string.partitions_filter_hint)) },
                    leadingIcon = {
                        GlyphIcon(Glyph.Search, size = 20.dp)
                    },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    trailingIcon = if (query.isNotEmpty()) {
                        {
                            IconButton(
                                onClick = { query = "" },
                                modifier = Modifier.semantics {
                                    contentDescription = clearFilterDescription
                                },
                            ) {
                                GlyphIcon(glyph = Glyph.Close, size = 20.dp)
                            }
                        }
                    } else {
                        null
                    },
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp)
                        .semantics { contentDescription = filterHintDescription },
                )
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 360.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                if (visiblePartitions.isEmpty()) {
                    Text(
                        text = stringResource(R.string.partitions_filter_empty),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    )
                }
                visiblePartitions.forEach { partition ->
                    val isSelected = partition.id == selectedId
                    val usageSnapshot = usageOf(partition)
                    val usagePhase = phaseOf(partition)
                    val usageText = filesystemUsageText(
                        snapshot = usageSnapshot,
                        phase = usagePhase,
                        totalBytes = partitionSizeBytes(partition, sectorSize),
                    )
                    DropdownMenuItem(
                        text = {
                            PartitionOptionRow(
                                partition = partition,
                                selected = isSelected,
                                access = writeAccessOf(partition),
                                usage = usageText,
                                showLba = showLba,
                            )
                        },
                        onClick = {
                            expanded = false
                            query = ""
                            onSelect(partition.id)
                        },
                        trailingIcon = if (isSelected) {
                            {
                                GlyphIcon(
                                    glyph = Glyph.Check,
                                    tint = MaterialTheme.colorScheme.primary,
                                )
                            }
                        } else {
                            null
                        },
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .semantics { this.selected = isSelected },
                    )
                }
            }
        }
    }
}

/**
 * Compact supporting text for the partition trigger/summary: measured free space or an
 * in-flight phase only; unknown geometry renders no synthetic placeholder line.
 */
@Composable
private fun partitionUsageSummaryText(
    partition: PartitionTab,
    usageOf: (PartitionTab) -> FilesystemUsageSnapshot?,
    phaseOf: (PartitionTab) -> FilesystemUsagePhase?,
    sectorSize: Int?,
): String? {
    val snapshot = usageOf(partition)
    val phase = phaseOf(partition)
    return when {
        snapshot != null -> filesystemUsageText(
            snapshot = snapshot,
            phase = phase,
            totalBytes = partitionSizeBytes(partition, sectorSize),
        )
        phase != null -> filesystemUsagePhaseText(phase)
        else -> null
    }
}

/**
 * Read-only replacement for a single-volume dropdown: the partition cannot change, so the
 * row states its real facts once and keeps the write/image badge visible.
 */
@Composable
private fun PartitionSummaryRow(
    partition: PartitionTab?,
    access: PartitionWriteAccess,
    usage: String?,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = partition?.let(::partitionDisplayName).orEmpty(),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                partition?.let { current ->
                    if (current.filesystemLabel.isNotEmpty()) {
                        Badge(text = current.filesystemLabel)
                    }
                    if (current.displayEfi) {
                        Badge(text = stringResource(R.string.partitions_badge_efi))
                    }
                    if (current.displayBootable) {
                        Badge(text = stringResource(R.string.partitions_badge_boot))
                    }
                    WriteAccessBadge(access, current.filesystemId)
                }
            }
            usage?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.labelSmall.monoTnum(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun PartitionOptionRow(
    partition: PartitionTab,
    selected: Boolean,
    access: PartitionWriteAccess,
    usage: String?,
    showLba: Boolean,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = partitionDisplayName(partition),
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Row(
                    modifier = Modifier.padding(start = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (partition.filesystemLabel.isNotEmpty()) {
                        Badge(text = partition.filesystemLabel)
                    }
                    if (partition.displayEfi) {
                        Badge(text = stringResource(R.string.partitions_badge_efi))
                    }
                    if (partition.displayBootable) {
                        Badge(text = stringResource(R.string.partitions_badge_boot))
                    }
                    WriteAccessBadge(access, partition.filesystemId)
                }
            }
            usage?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.labelSmall.monoTnum(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    softWrap = true,
                )
            }
            if (showLba) {
                lbaRangeLabel(
                    start = partition.startLba,
                    count = partition.sectorCount,
                    templateId = R.string.partitions_info_lba_range_value,
                )?.let {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.labelSmall.monoTnum(),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

/** Visible write-access class of [WriteAccessBadge]; labels are localized words, not codes. */
internal enum class WriteAccessBadgeKind {
    ImageReadOnly,
    ReadOnly,
    ReadWrite,
    NotVerified,
}

/** Map measured access plus filesystem kind to the badge class; a read-write image wins. */
internal fun writeAccessBadgeKind(
    access: PartitionWriteAccess,
    filesystemId: FilesystemId?,
): WriteAccessBadgeKind {
    val imageReadOnly = filesystemId == FilesystemId.ISO &&
        access != PartitionWriteAccess.ReadWrite
    return when {
        imageReadOnly -> WriteAccessBadgeKind.ImageReadOnly
        access == PartitionWriteAccess.ReadWrite -> WriteAccessBadgeKind.ReadWrite
        access == PartitionWriteAccess.Unknown -> WriteAccessBadgeKind.NotVerified
        else -> WriteAccessBadgeKind.ReadOnly
    }
}

/**
 * Compact write chip on one neutral tonal container.
 *
 * The visible label is a localized word (read-only, read/write, read-only image, not
 * verified); the long description distinguishes app/EFI policy from a driver-mounted
 * read-only handle. Tone from [writeAccessTone] for measured states; NotVerified stays
 * neutral. Error is reserved for failures and destructive actions.
 */
@Composable
internal fun WriteAccessBadge(
    access: PartitionWriteAccess,
    filesystemId: FilesystemId? = null,
) {
    val kind = writeAccessBadgeKind(access, filesystemId)
    val label = when (kind) {
        WriteAccessBadgeKind.ImageReadOnly ->
            stringResource(R.string.files_p3_write_image_read_only)
        WriteAccessBadgeKind.NotVerified ->
            stringResource(R.string.files_p3_write_not_verified)
        WriteAccessBadgeKind.ReadWrite ->
            stringResource(R.string.files_p3_write_read_write)
        WriteAccessBadgeKind.ReadOnly ->
            stringResource(R.string.files_p3_write_read_only)
    }
    val description = when (kind) {
        WriteAccessBadgeKind.ImageReadOnly ->
            stringResource(R.string.files_p3_write_image_ro_desc)
        WriteAccessBadgeKind.ReadWrite ->
            stringResource(R.string.files_write_driver_rw)
        WriteAccessBadgeKind.NotVerified ->
            stringResource(R.string.files_write_unknown)
        WriteAccessBadgeKind.ReadOnly ->
            if (access == PartitionWriteAccess.DriverReadOnly) {
                stringResource(R.string.files_write_driver_ro)
            } else {
                stringResource(R.string.files_write_policy_ro)
            }
    }
    val content = when (access) {
        PartitionWriteAccess.ReadWrite -> writeAccessTone(readWrite = true)
        PartitionWriteAccess.Unknown -> MaterialTheme.colorScheme.onSurfaceVariant
        else -> writeAccessTone(readWrite = false)
    }
    Box(modifier = Modifier.clearAndSetSemantics { contentDescription = description }) {
        Badge(
            text = label,
            container = MaterialTheme.colorScheme.surfaceContainerHighest,
            content = content,
        )
    }
}

@Composable
private fun rememberFileSize(bytes: ULong, locale: Locale): String =
    remember(bytes, locale) { DeviceIdentity.formatCapacity(bytes, locale) }

private val FILE_ICON_ISO_EXTENSIONS = setOf("iso", "img", "dmg", "vhd", "vhdx")
private val FILE_ICON_ARCHIVE_EXTENSIONS = setOf(
    "zip", "rar", "7z", "tar", "gz", "bz2", "xz", "tgz", "tbz2", "txz", "zst", "lz4", "cab", "arj",
)
private val FILE_ICON_TEXT_EXTENSIONS = setOf(
    "txt", "md", "markdown", "log", "json", "xml", "csv", "tsv", "ini", "cfg", "conf",
    "yaml", "yml", "toml", "rtf", "doc", "docx", "odt", "pdf", "sh", "bat", "cmd", "ps1",
)

/** Extension/type leading icon using only the packaged glyph vocabulary. */
private fun fileTypeGlyph(entry: FileEntry): Glyph {
    if (entry.isDirectory) return Glyph.Folder
    val dot = entry.name.lastIndexOf('.')
    if (dot <= 0 || dot == entry.name.lastIndex) return Glyph.File
    val extension = entry.name.substring(dot + 1).lowercase(Locale.ROOT)
    return when {
        extension in FILE_ICON_ISO_EXTENSIONS -> Glyph.Iso
        extension in FILE_ICON_ARCHIVE_EXTENSIONS -> Glyph.Package
        extension in FILE_ICON_TEXT_EXTENSIONS -> Glyph.Log
        else -> Glyph.File
    }
}

@Composable
private fun FileRow(
    entry: FileEntry,
    actionsEnabled: Boolean,
    onNavigate: () -> Unit,
    onAction: () -> Unit = {},
    showActions: Boolean = true,
    isSelected: Boolean = false,
    /** Browser multi-select mode: file row taps toggle the tick instead of the sheet. */
    selectionMode: Boolean = false,
    /** Pick-file draws the visible tick; the whole row still owns the toggle. */
    checkboxVisible: Boolean = false,
    /** Folder picks never mark a row, so the long-press affordance is disabled. */
    allowLongPress: Boolean = true,
    rowColors: ListItemColors? = null,
    onToggleSelection: () -> Unit = {},
) {
    val numberLocale = LocalAppNumberLocale.current
    val moreActionsDescription = stringResource(R.string.files_more_actions)
    val unavailableReason = stringResource(R.string.files_p3_blocked_unavailable)
    val clickLabel = when {
        selectionMode ->
            stringResource(if (isSelected) R.string.files_deselect else R.string.files_select_file)
        entry.isDirectory -> stringResource(R.string.files_open_folder)
        showActions -> stringResource(R.string.files_more_actions)
        isSelected -> stringResource(R.string.files_deselect)
        else -> stringResource(R.string.files_select_file)
    }
    val longClickLabel = when {
        entry.isDirectory && showActions -> stringResource(R.string.files_more_actions)
        entry.isDirectory -> stringResource(R.string.files_select_file)
        isSelected -> stringResource(R.string.files_deselect)
        else -> stringResource(R.string.files_select_file)
    }
    val contentColor = when {
        !actionsEnabled -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
        isSelected -> MaterialTheme.colorScheme.onSecondaryContainer
        else -> MaterialTheme.colorScheme.onSurface
    }
    val supportingColor = when {
        !actionsEnabled -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.38f)
        isSelected -> MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.8f)
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val sizeLabel = rememberFileSize(entry.sizeBytes, numberLocale)
    val bodySmall = MaterialTheme.typography.bodySmall
    val sizeTextStyle = remember(bodySmall) {
        bodySmall.monoTnum()
    }
    val effectiveRowColors = rowColors ?: ListItemDefaults.colors().copy(
        containerColor = if (isSelected) {
            MaterialTheme.colorScheme.secondaryContainer
        } else {
            Color.Transparent
        },
        headlineColor = contentColor,
        supportingTextColor = supportingColor,
    )
    ListItem(
        headlineContent = {
            Text(
                text = entry.name,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (entry.isDirectory) {
                    FontWeight.Medium
                } else {
                    FontWeight.Normal
                },
                color = contentColor,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        },
        supportingContent = if (entry.isDirectory) {
            null
        } else {
            {
                Text(
                    text = sizeLabel,
                    style = sizeTextStyle,
                    color = supportingColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    softWrap = false,
                )
            }
        },
        leadingContent = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (checkboxVisible) {
                    // The row is the click target; the box is visual and adds no second
                    // focus stop or unlabeled TalkBack toggle.
                    Checkbox(
                        checked = isSelected,
                        onCheckedChange = null,
                        enabled = actionsEnabled,
                    )
                }
                GlyphIcon(
                    glyph = fileTypeGlyph(entry),
                    size = 24.dp,
                    tint = contentColor,
                )
            }
        },
        trailingContent = if (showActions) {
            {
                IconButton(
                    onClick = onAction,
                    enabled = actionsEnabled,
                    modifier = Modifier
                        .size(48.dp)
                        .semantics { contentDescription = moreActionsDescription },
                ) {
                    GlyphIcon(Glyph.More, size = 24.dp, tint = contentColor)
                }
            }
        } else {
            null
        },
        colors = effectiveRowColors,
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.small)
            .semantics {
                selected = isSelected
                if (!actionsEnabled) {
                    disabled()
                    stateDescription = unavailableReason
                }
            }
            .combinedClickable(
                enabled = actionsEnabled,
                onClickLabel = clickLabel,
                onLongClickLabel = longClickLabel.takeIf { allowLongPress },
                role = Role.Button,
                onClick = {
                    when {
                        selectionMode -> onToggleSelection()
                        entry.isDirectory -> onNavigate()
                        else -> onAction()
                    }
                },
                // Browser folders keep their action sheet; a folder pick has no row
                // value, so only file rows toggle there.
                onLongClick =
                    when {
                        !allowLongPress -> null
                        selectionMode -> onToggleSelection
                        entry.isDirectory && showActions -> onAction
                        !entry.isDirectory -> onToggleSelection
                        else -> null
                    },
            )
            .heightIn(min = 48.dp),
    )
}

/**
 * Explicit localized batch phase. Never a percent: one blocking `space()` call gives no
 * progress, so the UI may state only which phase holds the partition. Null stays null so
 * callers render nothing.
 */
@Composable
internal fun filesystemUsagePhaseText(phase: FilesystemUsagePhase?): String? =
    when (phase) {
        FilesystemUsagePhase.Queued -> stringResource(R.string.usage_queued)
        FilesystemUsagePhase.Waiting -> stringResource(R.string.usage_waiting)
        FilesystemUsagePhase.Calculating -> stringResource(R.string.usage_calculating)
        null -> null
    }

/**
 * One usage line for a partition: measured free/total from a snapshot whose key still
 * matches, otherwise the in-flight phase. A measured [FilesystemUsage.Unavailable] is a
 * real answer and stays visible; a missing snapshot with no phase renders nothing.
 */
@Composable
internal fun filesystemUsageText(
    snapshot: FilesystemUsageSnapshot?,
    phase: FilesystemUsagePhase?,
    totalBytes: ULong? = null,
): String? =
    when (val usage = snapshot?.usage) {
        is FilesystemUsage.Known -> stringResource(
            R.string.filesystem_usage_known,
            DeviceIdentity.formatCapacity(usage.space.freeBytes, LocalAppNumberLocale.current),
            DeviceIdentity.formatCapacity(usage.space.totalBytes, LocalAppNumberLocale.current),
        )
        is FilesystemUsage.Unavailable -> stringResource(
            when (usage.reason) {
                FilesystemUsageReason.UnsupportedFilesystem ->
                    R.string.filesystem_usage_unavailable_unsupported
                FilesystemUsageReason.EngineMissing ->
                    R.string.filesystem_usage_unavailable_engine
                FilesystemUsageReason.Closed ->
                    R.string.filesystem_usage_unavailable_closed
                FilesystemUsageReason.IoFailure ->
                    R.string.filesystem_usage_unavailable_io
            },
        )
        null -> filesystemUsagePhaseText(phase) ?: totalBytes?.let {
            stringResource(
                R.string.filesystem_usage_size_only,
                DeviceIdentity.formatCapacity(it, LocalAppNumberLocale.current),
            )
        }
    }

internal fun partitionSizeBytes(partition: PartitionTab, sectorSize: Int?): ULong? {
    val count = partition.sectorCount ?: return null
    if (sectorSize == null || sectorSize <= 0) return null
    if (count > ULong.MAX_VALUE / sectorSize.toULong()) return null
    return count * sectorSize.toULong()
}

internal fun partitionDisplayName(partition: PartitionTab): String {
    val base = partition.name.ifBlank { partition.id }
    val label = partition.volumeLabel.orEmpty().trim()
    // A whole-disk volume takes its name from the filesystem label, so appending the
    // same label again would only repeat it and push real text off the end.
    if (label.isEmpty() || label.equals(base, ignoreCase = true)) return base
    return "$base ($label)"
}

internal fun FileEntry.toBatchItem(): FilesBatchItem =
    FilesBatchItem(name = name, isDirectory = isDirectory, sizeBytes = sizeBytes)

/** Pin selected listing entries to the live attachment/partition geometry. */
internal fun filesSelectionOrNull(
    state: AppUiState,
    entries: List<FileEntry>,
): FilesSelection? {
    if (entries.isEmpty()) return null
    val device = state.device ?: return null
    val partition = state.selectedPartitionId?.let { id ->
        state.filesVolumes.firstOrNull { it.id == id }
    } ?: return null
    return FilesSelection(
        directory = state.filesScreen.currentPath,
        names = entries.map { it.name }.toSet(),
        identity = device.identity,
        attachGeneration = device.attachGeneration,
        partitionId = partition.id,
        startLba = partition.startLba,
        sectorCount = partition.sectorCount,
    )
}

/** Prefer full [FilesConflict.pathLabel]; avoid appending name again when already included. */
internal fun filesBatchConflictPathDisplay(conflict: FilesConflict): String {
    val path = conflict.pathLabel
    if (path.isNotEmpty()) return path
    return conflict.name
}

/**
 * Read-only file info sheet. Text/hex sections render only when the host supplies preview
 * bytes (<= 64 KiB); otherwise the sheet stays a properties view instead of guessing content.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun FilePreviewSheet(
    preview: FilePreviewTarget,
    onDismiss: () -> Unit,
) {
    val numberLocale = LocalAppNumberLocale.current
    val sheetSnackbarHost = remember { SnackbarHostState() }
    val sheetScope = rememberCoroutineScope()
    val copiedLabel = stringResource(R.string.msg_copied)
    val context = LocalContext.current
    val bytes = preview.bytes
    // Decode + line splitting off the main thread, once per content; null while preparing.
    // One item per visual line: a 64 KiB dump stays virtualized instead of becoming a
    // single Text that the layout engine measures in full on the main thread.
    // Keying on the whole target caches per content: its equals() compares preview
    // bytes by content, so an equal-content replacement array reuses this split
    // instead of re-decoding and re-splitting on every recomposition.
    val prepared by produceState<Pair<String?, List<String>?>?>(null, preview) {
        value = withContext(Dispatchers.Default) {
            if (bytes == null || preview.isDirectory ||
                preview.sizeBytes > FilePreviewTarget.PREVIEW_MAX_BYTES.toULong()
            ) {
                null to null
            } else {
                val decoded = FilePreviewDecoder.decodeText(bytes)
                decoded to if (decoded != null) {
                    FilePreviewDecoder.splitTextLines(decoded)
                } else {
                    FilePreviewDecoder.hexLines(bytes)
                }
            }
        }
    }
    val decodedText = prepared?.first
    val isText = decodedText != null
    val previewLines = prepared?.second
    val previewPath = remember(preview.directory, preview.name) {
        folderPathLabel(preview.directory) + preview.name
    }
    val copyableText = decodedText.takeIf { previewLines != null }
    val copyToClipboard = { label: String, text: String ->
        val clipboard = context.getSystemService(ClipboardManager::class.java)
        clipboard?.setPrimaryClip(ClipData.newPlainText(label, text))
        sheetScope.launch { sheetSnackbarHost.showSnackbar(copiedLabel) }
    }
    val previewLineStyle = MaterialTheme.typography.bodySmall.monoTnum()
    // Short/landscape windows cap at a fraction of window height instead of a fixed
    // 560 dp that can exceed the screen; portrait keeps the established 560 dp cap.
    // The single LazyColumn is the sheet's only scrollable (no nested verticalScroll),
    // so the sheet's nested-scroll handling cannot fight an inner scroller.
    val previewMaxHeight = minOf(560.dp, (LocalConfiguration.current.screenHeightDp * 0.88f).dp)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        contentColor = MaterialTheme.colorScheme.onSurface,
        tonalElevation = 1.dp,
        modifier = Modifier.imePadding(),
    ) {
        Box(modifier = Modifier.fillMaxWidth()) {
        // One shared selection manager: long-press selects/copies across the visible
        // lines (and meta). Off-screen Lazy items dispose, so a selection cannot span
        // items that are not composed; Copy text still copies the whole text preview.
        SelectionContainer {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = previewMaxHeight),
                contentPadding = PaddingValues(
                    start = 16.dp,
                    end = 16.dp,
                    top = 4.dp,
                    bottom = 24.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item(key = "preview-name") {
                    Text(
                        text = preview.name,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.semantics { heading() },
                    )
                }
                item(key = "preview-actions") {
                    // Inline actions: copying is one tap + snackbar, no popup over the sheet.
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(
                            onClick = { copyToClipboard(preview.name, previewPath) },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            GlyphIcon(glyph = Glyph.Copy, size = 18.dp)
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.files_preview_copy_path))
                        }
                        if (copyableText != null) {
                            TextButton(
                                onClick = { copyToClipboard(preview.name, copyableText) },
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                GlyphIcon(glyph = Glyph.File, size = 18.dp)
                                Spacer(Modifier.width(8.dp))
                                Text(stringResource(R.string.files_preview_copy_text))
                            }
                        }
                    }
                }
                item(key = "preview-meta") {
                    Surface(
                        shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            InfoRow(
                                label = stringResource(R.string.files_preview_type),
                                value = stringResource(
                                    if (preview.isDirectory) {
                                        R.string.files_preview_type_folder
                                    } else {
                                        R.string.files_preview_type_file
                                    },
                                ),
                            )
                            InfoRow(
                                label = stringResource(R.string.files_preview_path),
                                value = previewPath,
                                monospaceValue = true,
                            )
                            // A folder has no meaningful byte size; never show "0 B".
                            if (!preview.isDirectory) {
                                InfoRow(
                                    label = stringResource(R.string.files_preview_size),
                                    value = DeviceIdentity.formatCapacity(preview.sizeBytes, numberLocale),
                                    monospaceValue = true,
                                )
                            }
                        }
                    }
                }
                if (prepared != null && previewLines == null) {
                    item(key = "preview-no-bytes") {
                        Text(
                            text = stringResource(R.string.files_preview_no_bytes),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else if (previewLines != null) {
                    item(key = "preview-content-label") {
                        Text(
                            text = stringResource(
                                if (isText) R.string.files_preview_text else R.string.files_preview_hex,
                            ),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.semantics { heading() },
                        )
                    }
                    itemsIndexed(
                        items = previewLines,
                        key = { index, _ -> index },
                        contentType = { _, _ -> "preview-line" },
                    ) { _, line ->
                        Text(
                            text = line,
                            style = previewLineStyle,
                        )
                    }
                    if (preview.truncated) {
                        item(key = "preview-truncated") {
                            Text(
                                text = stringResource(R.string.files_preview_truncated),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
        SnackbarHost(
            hostState = sheetSnackbarHost,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(horizontal = 8.dp, vertical = 4.dp),
        )
        }
    }
}

/** Contextual compact bar shown in multi-select mode or while files are ticked. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FilesSelectionBar(
    count: Int,
    canDownload: Boolean,
    canDelete: Boolean,
    downloadBlockedReason: String? = null,
    deleteBlockedReason: String? = null,
    selectFileReason: String? = null,
    onSelectAll: () -> Unit,
    onClear: () -> Unit,
    onDone: () -> Unit,
    onDownload: () -> Unit,
    onDelete: () -> Unit,
) {
    Surface(
        tonalElevation = 3.dp,
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 8.dp),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = if (count == 0) {
                    stringResource(R.string.files_redesign_select_hint)
                } else {
                    stringResource(R.string.files_selection_count, count)
                },
                style = if (count == 0) {
                    MaterialTheme.typography.labelMedium
                } else {
                    MaterialTheme.typography.titleSmall
                },
            )
            // Five actions overflow one row at 320 dp or a large font scale; wrap them
            // instead of clipping the destructive Delete action off screen. Done is a
            // check icon: the count/title line already states the selection outcome.
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalArrangement = Arrangement.Center,
            ) {
                TextButton(onClick = onSelectAll, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.files_select_all))
                }
                TextButton(
                    onClick = onClear,
                    enabled = count > 0,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .semantics {
                            if (count == 0) selectFileReason?.let { stateDescription = it }
                        },
                ) {
                    Text(stringResource(R.string.files_clear_selection))
                }
                TextButton(
                    onClick = onDownload,
                    enabled = canDownload,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .semantics {
                            if (!canDownload) downloadBlockedReason?.let { stateDescription = it }
                        },
                ) {
                    Text(stringResource(R.string.files_download_selected))
                }
                TextButton(
                    onClick = onDelete,
                    enabled = canDelete,
                    colors = ButtonDefaults.textButtonColors(
                        contentColor = MaterialTheme.colorScheme.error,
                    ),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .semantics {
                            if (!canDelete) deleteBlockedReason?.let { stateDescription = it }
                        },
                ) {
                    Text(stringResource(R.string.files_delete_selected))
                }
                val doneLabel = stringResource(R.string.files_redesign_done)
                IconButton(
                    onClick = onDone,
                    modifier = Modifier.semantics { contentDescription = doneLabel },
                ) {
                    GlyphIcon(glyph = Glyph.Check, size = 20.dp)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FileActionSheet(
    entry: FileEntry,
    canWrite: Boolean,
    writeBlockedReason: String? = null,
    canDownload: Boolean,
    isSelected: Boolean,
    onDismiss: () -> Unit,
    onDownload: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
    onPreview: () -> Unit = {},
    onToggleSelection: () -> Unit = {},
) {
    val numberLocale = LocalAppNumberLocale.current
    val unavailableReason = stringResource(R.string.files_p3_blocked_unavailable)
    val readOnlyHint = stringResource(R.string.files_read_only_actions_hint)
    val effectiveWriteBlockedReason = writeBlockedReason ?: readOnlyHint
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        contentColor = MaterialTheme.colorScheme.onSurface,
        tonalElevation = 1.dp,
        modifier = Modifier.imePadding(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 560.dp)
                .verticalScroll(rememberScrollState())
                .padding(bottom = 8.dp),
        ) {
            ListItem(
                headlineContent = {
                    Text(
                        text = entry.name,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.semantics { heading() },
                    )
                },
                colors = ListItemDefaults.colors(
                    containerColor = Color.Transparent,
                    headlineColor = MaterialTheme.colorScheme.onSurface,
                    supportingColor = MaterialTheme.colorScheme.onSurfaceVariant,
                ),
            )
            if (!canWrite) {
                Text(
                    text = effectiveWriteBlockedReason,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }
            sheetActionRow(
                label = stringResource(R.string.files_preview_title),
                glyph = Glyph.Info,
                enabled = true,
                onClick = onPreview,
            )
            if (!entry.isDirectory) {
                sheetActionRow(
                    label = stringResource(
                        if (isSelected) R.string.files_deselect else R.string.files_select,
                    ),
                    glyph = Glyph.Check,
                    enabled = true,
                    onClick = onToggleSelection,
                )
            }
            sheetActionRow(
                label = stringResource(R.string.files_save_to_phone),
                glyph = Glyph.Download,
                enabled = canDownload,
                blockedReason = unavailableReason,
                onClick = onDownload,
            )
            sheetActionRow(
                label = stringResource(R.string.files_rename),
                glyph = Glyph.Pencil,
                enabled = canWrite,
                blockedReason = effectiveWriteBlockedReason,
                onClick = onRename,
            )
            sheetActionRow(
                label = stringResource(R.string.action_delete),
                glyph = Glyph.Trash,
                enabled = canWrite,
                // Destructive accent already on the entry point, not only in confirm.
                destructive = true,
                blockedReason = effectiveWriteBlockedReason,
                onClick = onDelete,
            )
        }
    }
}

@Composable
private fun sheetActionRow(
    label: String,
    glyph: Glyph,
    enabled: Boolean,
    onClick: () -> Unit,
    destructive: Boolean = false,
    blockedReason: String? = null,
) {
    // Disabled dims only this row's text and icon; each action is a rounded plate.
    // A destructive row keeps the error accent outside its confirm dialog, but a
    // disabled destructive row stays dimmed so it reads as unavailable, not actionable.
    val contentColor = when {
        !enabled -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
        destructive -> MaterialTheme.colorScheme.error
        else -> LocalContentColor.current
    }
    PopupChoiceBlock(enabled = enabled, onClick = onClick) {
        ListItem(
            headlineContent = { Text(label, color = contentColor) },
            leadingContent = { GlyphIcon(glyph, size = 22.dp, tint = contentColor) },
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            modifier = Modifier
                .heightIn(min = 48.dp)
                .semantics {
                    if (!enabled) {
                        disabled()
                        blockedReason?.let { stateDescription = it }
                    }
                },
        )
    }
}

