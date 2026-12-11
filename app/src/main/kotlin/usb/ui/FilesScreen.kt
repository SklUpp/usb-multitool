package usb.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.tween
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemColors
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import usb.fs.FilesystemId
import usb.fs.FilesystemUsage
import usb.fs.FilesystemUsagePhase
import usb.fs.FilesystemUsageReason
import usb.fs.FilesystemUsageSnapshot
import usb.multitool.R
import java.util.Locale

/** Crossfade through: no horizontal translation, so the list can never overflow its box. */
internal fun AnimatedContentTransitionScope<DirectoryContentTarget>.directoryContentTransform(
    reducedMotion: Boolean,
): ContentTransform =
    if (reducedMotion) {
        EnterTransition.None togetherWith ExitTransition.None
    } else {
        fadeIn(tween(120)) togetherWith fadeOut(tween(90))
    }

/** Stable AnimatedContent target: path drives motion, pins make stale content distinct. */
@Immutable
internal data class DirectoryContentTarget(
    val partitionId: String,
    val path: String,
    val identity: String,
    val attachGeneration: String,
    val listGeneration: String,
    val listingState: String,
    val error: String,
    val files: List<FileEntry> = emptyList(),
    val visibleFiles: List<FileEntry> = emptyList(),
)

internal fun directoryContentKey(
    state: AppUiState,
    visibleFiles: List<FileEntry> = state.filesScreen.files,
): DirectoryContentTarget =
    DirectoryContentTarget(
        partitionId = state.selectedPartitionId.orEmpty(),
        path = normalizeFatPath(state.filesScreen.currentPath),
        identity = state.device?.identity.orEmpty(),
        attachGeneration = state.device?.attachGeneration?.toString().orEmpty(),
        listGeneration = state.filesScreen.filesListGeneration.toString(),
        listingState = state.filesScreen.filesListingState.name,
        error = state.filesScreen.filesFailure?.toString().orEmpty(),
        files = state.filesScreen.files,
        visibleFiles = visibleFiles,
    )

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

/** One warning surface for an unconfirmed close/sync, with the explicit reconnect path. */
@Composable
private fun VolumeSyncUnconfirmedCard(
    message: UiMessage,
    onReconnect: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.tertiaryContainer,
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = message.localized(),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onTertiaryContainer,
            )
            Button(onClick = onReconnect) {
                Text(stringResource(R.string.files_reconnect_usb))
            }
        }
    }
}

/**
 * Files tab over real volume of selected partition.
 *
 * Compact partition choice row carries measured filesystem space; folder block owns path,
 * Refresh/CreateFolder and one shared lazy area for every file/folder. Selection
 * Download/Rename/Delete/Clear live in the selection row and the per-row bottom sheet.
 * Operation errors and progress stay in shell's shared status panel. Write badge shows
 * only measured states: EFI policy or driver mount facts; unknown renders no badge.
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
    val pickMode = state.filesPickMode
    if (pickMode != null) {
        FilesPickScreen(
            state = state,
            mode = pickMode,
            onIntent = onIntent,
            onRequestDeviceImage = onRequestDeviceImage,
            modifier = modifier,
        )
        return
    }
    // Attach generation/identity are keys too: the same partition id and path on another
    // stick must not keep a highlighted entry or a captured rename target.
    var showNewFolderDialog by remember(
        state.selectedPartitionId,
        state.filesScreen.currentPath,
        state.device?.identity,
        state.device?.attachGeneration,
    ) { mutableStateOf(false) }
    var newFolderName by remember(state.filesScreen.currentPath) { mutableStateOf("") }
    var newFolderPath by remember(state.filesScreen.currentPath) { mutableStateOf<String?>(null) }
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
        mutableStateOf<FilesBatchSelection?>(null)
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
    var renameName by remember(renameTarget, renameBinding) {
        mutableStateOf(renameTarget?.name.orEmpty())
    }
    var uploadChoiceOpen by remember { mutableStateOf(false) }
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
    val canAct = state.actionsEnabled && selected != null
    // partitionWriteAccess already folds EFI policy before driver mount facts.
    val writeAccess = selected?.let(state::partitionWriteAccess) ?: PartitionWriteAccess.Unknown
    val volumeWritable = writeAccess != PartitionWriteAccess.ReadOnly &&
        writeAccess != PartitionWriteAccess.DriverReadOnly
    // An unconfirmed close/sync stays read-only until the volume is reconnected.
    val syncWarning = volumeSyncUnconfirmedWarning(state)
    val canWrite = canAct && volumeWritable && syncWarning == null
    // Upload uses the same volume-level fact as rename/delete: the usage probe mounts
    // read-only by design, so a measured ReadWrite handle never exists in production.
    val canUpload = canWrite
    val uploading = state.operation?.takeIf {
        it.title is OperationTitle.UploadBatch && !it.state.isTerminal()
    }
    // The FAB owns the bottom 96 dp safe zone; without it the list keeps its gap.
    val showUploadFab = uploading == null && canUpload

    if (volumes.isEmpty()) {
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
                    onReconnect = { onIntent(UiIntent.ReconnectUsbVolume) },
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
            modifier = modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            EmptyHint(stringResource(R.string.files_no_partitions_hint))
            Button(
                onClick = { onIntent(UiIntent.SelectTab(ShellTab.Partitions)) },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(R.string.files_no_partitions_cta))
            }
        }
        return
    }

    Box(modifier = modifier.fillMaxSize()) {
        Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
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
                    OperationAction(state = state, onIntent = onIntent, ownerTab = ShellTab.Files)
                }
                // Partitions can be retained while the volume refuses to remount; show
                // the same warning and reconnect path as the empty-partitions branch.
                syncWarning?.let { warning ->
                    VolumeSyncUnconfirmedCard(
                        message = warning,
                        onReconnect = { onIntent(UiIntent.ReconnectUsbVolume) },
                    )
                }
            }
            val currentPath = state.filesScreen.currentPath
            FolderCard(
                state = state,
                canAct = canAct,
                canWrite = canWrite,
                journalOpen = journalOpen,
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
                    filesBatchSelectionOrNull(state, entries)?.let { pendingDeleteSelection = it }
                },
                onSort = { order -> onIntent(UiIntent.SetFilesSort(order)) },
                onSelectAllFiles = { onIntent(UiIntent.SelectAllFiles) },
                onClearSelection = { onIntent(UiIntent.ClearFilesSelection) },
                onToggleFileSelection = { name -> onIntent(UiIntent.ToggleFileSelection(name)) },
                bottomOverlay = showUploadFab,
                modifier = Modifier
                    .weight(1f)
                    .padding(bottom = 12.dp),
            )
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
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 16.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = stringResource(R.string.files_upload_choose_title),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(bottom = 8.dp),
                )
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
        FileActionSheet(
            entry = entry,
            canWrite = canWrite,
            canDownload = filesBatchDownloadEnabled(canAct, listOf(entry.toBatchItem())),
            isSelected = entry.name in state.filesScreen.selectedFileNames,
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
                val partition = state.selectedPartition()
                renameBinding = if (device != null && partition != null) {
                    PartitionBinding(device, partition.id, partition.startLba, partition.sectorCount)
                } else null
            },
            onDelete = {
                actionEntry = null
                filesBatchSelectionOrNull(state, listOf(entry))?.let { pendingDeleteSelection = it }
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

    if (showNewFolderDialog) {
        val dismissNewFolder = {
            showNewFolderDialog = false
            newFolderName = ""
            newFolderPath = null
            newFolderBinding = null
        }
        TextInputDialog(
            title = stringResource(R.string.files_create_folder),
            label = stringResource(R.string.files_folder_name),
            value = newFolderName,
            onValueChange = { newFolderName = it },
            confirmEnabled = newFolderName.isNotBlank(),
            confirmLabel = stringResource(R.string.action_create),
            onConfirm = {
                val name = newFolderName
                val targetPath = newFolderPath
                val binding = newFolderBinding
                if (name.isNotEmpty() && targetPath != null && binding != null) {
                    onIntent(UiIntent.CreateFolder(name, targetPath, binding))
                }
                dismissNewFolder()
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
        TextInputDialog(
            title = stringResource(R.string.files_rename_title),
            label = stringResource(R.string.files_new_name),
            value = renameName,
            onValueChange = { renameName = it },
            confirmEnabled = binding != null && renameName.isNotEmpty(),
            onConfirm = {
                if (binding != null) onIntent(UiIntent.RenameEntry(target.name, renameName, binding))
                renameTarget = null
                renameBinding = null
            },
            onDismiss = { renameTarget = null; renameBinding = null },
        )
    }

    pendingDeleteSelection?.let { pinned ->
        val hasDirectory = pinned.items.any { it.isDirectory }
        val count = pinned.items.size
        val singleName = pinned.items.singleOrNull()?.name.orEmpty()
        val confirmText = when {
            hasDirectory && count == 1 -> stringResource(R.string.files_delete_folder_confirm, singleName)
            hasDirectory -> stringResource(R.string.files_delete_recursive_confirm, count)
            count == 1 -> stringResource(R.string.files_delete_confirm, singleName)
            else -> pluralStringResource(R.plurals.files_delete_files_confirm, count, count)
        }
        AppAlertDialog(
            onDismissRequest = { pendingDeleteSelection = null },
            iconContentColor = MaterialTheme.colorScheme.error,
            tonalElevation = 6.dp,
            title = { Text(stringResource(R.string.action_delete)) },
            text = { Text(confirmText, modifier = Modifier.heightIn(max = 240.dp).verticalScroll(rememberScrollState())) },
            confirmButton = {
                TextButton(onClick = {
                    if (pinned.matches(state)) onIntent(UiIntent.DeleteBatch(pinned))
                    else onIntent(UiIntent.Status(UiMessage.Key(UiMessageKey.FilesPickTargetInvalid)))
                    pendingDeleteSelection = null
                }) { Text(stringResource(R.string.action_delete), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteSelection = null }) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }


    state.pendingFilesBatchConflict?.let { conflict ->
        val replaceEnabled = !conflict.isDirectory
        AppAlertDialog(
            onDismissRequest = {
                onIntent(UiIntent.ResolveFilesBatchConflict(FilesConflictDecision.Cancel))
            },
            iconContentColor = MaterialTheme.colorScheme.primary,
            tonalElevation = 6.dp,
            title = { Text(stringResource(R.string.import_overwrite_title)) },
            text = {
                Text(
                    buildString {
                        append(stringResource(R.string.import_overwrite_body))
                        append('\n')
                        append(filesBatchConflictPathDisplay(conflict))
                    },
                    modifier = Modifier.heightIn(max = 280.dp).verticalScroll(rememberScrollState()),
                )
            },
            confirmButton = {
                Column(horizontalAlignment = Alignment.End) {
                    TextButton(onClick = {
                        onIntent(UiIntent.ResolveFilesBatchConflict(FilesConflictDecision.Skip))
                    }) { Text(stringResource(R.string.action_skip)) }
                    if (replaceEnabled) {
                        TextButton(onClick = {
                            onIntent(UiIntent.ResolveFilesBatchConflict(FilesConflictDecision.ReplaceFile))
                        }) { Text(stringResource(R.string.import_overwrite_action)) }
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    onIntent(UiIntent.ResolveFilesBatchConflict(FilesConflictDecision.Cancel))
                }) { Text(stringResource(R.string.action_cancel)) }
            },
        )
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
    onOpen: (String) -> Unit,
    onCancel: () -> Unit,
) {
    val closeDescription = stringResource(R.string.files_pick_close)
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

/**
 * Simplified Files screen: only navigation, one explicit choice, and (for the install
 * image) the phone copy action. Every destructive or unrelated file action is absent;
 * the reducer refuses those intents too, so this is not only a visual restriction.
 *
 * Deliberately a separate branch from the ordinary browser: the Files visual redesign
 * (headers, contrast, path row, icons) can change the normal composable without having
 * to rebuild this session's pin/copy safety.
 */
@Composable
private fun FilesPickScreen(
    state: AppUiState,
    mode: FilesPickMode,
    onIntent: (UiIntent) -> Unit,
    onRequestDeviceImage: (String, String) -> Unit,
    modifier: Modifier,
) {
    val partition = state.filesVolumes.firstOrNull { it.id == mode.partitionId }
    val ventoyDataPartitionId = state.ventoyDataPartition()?.id
    val canAct = state.actionsEnabled && partition != null
    val reducedMotion = rememberReducedMotion(LocalContext.current)
    val copying = state.operation?.takeIf { it.title is OperationTitle.ImportTarget }
    val hint = stringResource(
        if (mode.target == FilesPickTarget.Folder) {
            R.string.files_pick_folder_hint
        } else {
            R.string.files_pick_hint
        },
    )

    // A vanished import folder resets the listing to root in the reducer; consume the
    // picker demand here instead of leaving an unanswered prompt.
    LaunchedEffect(state.pendingImportFolderPick) {
        if (state.pendingImportFolderPick == WindowsImportKind.Image) {
            onIntent(UiIntent.NavigateUp)
            onIntent(UiIntent.ImportFolderPickOpened)
        }
    }

    // One filtered snapshot per listing: directory mode would otherwise rescan state.filesScreen.files
    // on every progress tick, and the AnimatedContent target repeats the same scan.
    val entries = remember(state.filesScreen.files, mode.target) {
        if (mode.target == FilesPickTarget.Folder) {
            state.filesScreen.files.filter { it.isDirectory }
        } else {
            state.filesScreen.files
        }
    }
    // Two-step file choice: a tap only marks the row; the explicit button confirms it.
    // Path or attachment changes make the old row meaningless, so they reset the mark.
    val selectsFile = mode.target == FilesPickTarget.File
    val listingUsable = state.filesScreen.filesListingState == FilesListingState.Loaded
    // Folder mode never owns a selected file row; only file picks allocate this state.
    // Geometry is a key too: a pin that no longer names this partition cannot keep a row.
    val selectedPickState =
        if (selectsFile) {
            remember(
                mode.sessionId,
                mode.partitionId,
                mode.startLba,
                mode.sectorCount,
                state.filesScreen.currentPath,
                state.device?.identity,
                state.device?.attachGeneration,
            ) {
                mutableStateOf<FileEntry?>(null)
            }
        } else {
            null
        }
    // Equality, not name: a replacement entry with the same name but new size is stale.
    val selectedPickEntry = remember(selectedPickState?.value, entries) {
        selectedPickState?.value?.takeIf { it in entries }
    }
    LaunchedEffect(entries, selectedPickState?.value, listingUsable) {
        val pickerState = selectedPickState
        if (pickerState != null &&
            (pickerState.value != null && selectedPickEntry == null || !listingUsable)
        ) {
            pickerState.value = null
        }
    }

    // Same fade-through as the normal browser: no horizontal translation; reduced motion
    // is flat.
    val pathEnabled = canAct && !state.isRunning
    val showDeviceImage =
        mode.purpose == FilesPickPurpose.WindowsImage &&
            mode.target == FilesPickTarget.File &&
            mode.partitionId == ventoyDataPartitionId
    val deviceImageEnabled =
        canAct && !state.isRunning &&
            state.isoImportSafInFlight == null &&
            state.isoImportUsbInFlight == null &&
            state.pendingIsoImport == null
    val confirmEnabled = canAct && listingUsable && !state.isRunning
    val fileConfirmLabel =
        stringResource(
            if (mode.purpose == FilesPickPurpose.WindowsImage) {
                R.string.files_pick_confirm_windows_image
            } else {
                R.string.files_pick_confirm
            },
        )
    val deviceImageDescription = stringResource(R.string.files_pick_device)
    Column(modifier = modifier.fillMaxSize()) {
        FilesPickHeader(
            path = state.filesScreen.currentPath,
            enabled = pathEnabled,
            onOpen = { path -> onIntent(UiIntent.OpenDirectory(path)) },
            onCancel = { onIntent(UiIntent.CancelFilesPick) },
        )
        // Refusals (WaitForOperation, pick guards) and import errors otherwise only reach
        // the shell strip, which the modal picker hides, so surface them here too.
        state.statusMessage?.let { message ->
            Text(
                text = message.localized(),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
            )
        }
        // The selector is part of the fixed chrome, not the scrolling list: scrolling a deep
        // folder must not hide the partition the pick belongs to.
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 8.dp),
        ) {
            PartitionDropdown(
                partitions = state.filesVolumes,
                selectedId = mode.partitionId,
                writeAccessOf = state::partitionWriteAccess,
                usageOf = state::partitionUsageSnapshot,
                phaseOf = state::partitionUsagePhase,
                sectorSize = state.diskSectorSize,
                enabled = canAct && !state.isRunning,
                onSelect = { onIntent(UiIntent.SelectFilesPickPartition(it)) },
            )
        }
        AnimatedContent(
            // Keyed on the facts the slot carries: a progress tick must not rebuild the
            // target and rescan both lists in equality checks against the previous slot.
            targetState = remember(
                state.filesScreen.files,
                entries,
                state.selectedPartitionId,
                state.filesScreen.currentPath,
                state.device?.identity,
                state.device?.attachGeneration,
                state.filesScreen.filesListGeneration,
                state.filesScreen.filesListingState,
                state.filesScreen.filesFailure,
            ) { directoryContentKey(state, entries) },
            transitionSpec = {
                directoryContentTransform(reducedMotion = reducedMotion)
            },
            label = "pick-folder",
            // One slot per directory/partition/stick pin: refresh keeps scroll.
            contentKey = {
                listOf(it.partitionId, it.path, it.identity, it.attachGeneration)
            },
            modifier = Modifier.weight(1f).fillMaxWidth(),
        ) { target ->
        val listState = rememberLazyListState()
        val scrollKey = listOf(
            target.partitionId,
            target.path,
            target.identity,
            target.attachGeneration,
        ).joinToString("|")
        var lastScrollKey by rememberSaveable { mutableStateOf<String?>(null) }
        LaunchedEffect(scrollKey) {
            if (lastScrollKey != scrollKey) {
                lastScrollKey = scrollKey
                listState.scrollToItem(0)
            }
        }
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            // Rhythm only; system/nav-bar inset stays in AppShell (pickOpen must mirror journal).
            contentPadding = PaddingValues(bottom = 16.dp),
            userScrollEnabled = true
        ) {
            if (copying != null) {
                item(key = "pick-copy", contentType = "operation") {
                    SectionCard(
                        title = stringResource(R.string.import_title),
                        titleColor = MaterialTheme.colorScheme.onSurface,
                    ) {
                        OperationInfo(
                            operation = copying,
                            showDetails = true,
                            onCancel = { onIntent(UiIntent.CancelOperation(it)) },
                        )
                    }
                }
            }

            if (state.isoImportSafInFlight != null) {
                item(key = "pick-inspecting", contentType = "status") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.import_inspecting),
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(
                            onClick = { onIntent(UiIntent.CancelWindowsIsoImport) },
                            enabled = true
                        ) {
                            Text(stringResource(R.string.action_cancel))
                        }
                    }
                }
            }
            state.isoImportError?.let { problem ->
                item(key = "pick-import-error", contentType = "status") {
                    Text(
                        text = stringResource(unreadableText(problem)),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }

            // Snapshot render: leaving content keeps its own listing state and rows, so the
            // exit fade never swaps in the newly loaded directory. Header above stays on
            // live state so the path toolbar always names the current directory.
            val pickRows = target.visibleFiles
            val pickListingState = target.listingState
            val pickError = target.error.ifEmpty { null }
            when {
                pickListingState == FilesListingState.Failed.name -> item(key = "pick-error", contentType = "status") {
                    FilesListingFailure(
                        message = pickError?.let(::normalizeProviderText)
                            ?: stringResource(R.string.import_folder_read_failed),
                        canRetry = canAct && !state.deviceBusy,
                        onRetry = { onIntent(UiIntent.RefreshFiles) },
                    )
                }
                pickListingState == FilesListingState.Loading.name -> item(key = "pick-loading", contentType = "status") {
                    FilesListingSpinner()
                }
                pickListingState == FilesListingState.Stale.name -> item(key = "pick-not-loaded", contentType = "status") {
                    EmptyHint(
                        stringResource(R.string.import_folder_not_loaded),
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                }
                pickRows.isEmpty() -> item(key = "pick-empty", contentType = "empty") {
                    val emptyText =
                        if (mode.target == FilesPickTarget.Folder &&
                            target.files.any { !it.isDirectory }
                        ) {
                            R.string.files_empty_subfolders
                        } else {
                            R.string.files_empty_folder
                        }
                    EmptyHint(
                        stringResource(emptyText),
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                }
                    else -> items(
                        pickRows,
                        key = { "pick-file:${it.name}" },
                        contentType = { "pick-row" },
                    ) { entry ->
                    // Snapshot row: leaving content never sees live-list swaps mid-transition.
                    val picked = selectedPickState?.value?.takeIf { it.name == entry.name }
                        ?.takeIf { live -> live in pickRows }
                    Column(modifier = Modifier.animateItem()) {
                        FilesPickRow(
                            entry = entry,
                            isSelected = picked != null && selectedPickEntry != null,
                            actionsEnabled = canAct && !state.deviceBusy,
                            allowLongPress = mode.target != FilesPickTarget.Folder,
                            onToggleSelect = {
                                val live = entries.firstOrNull { it.name == entry.name } ?: return@FilesPickRow
                                selectedPickState?.value =
                                    if (selectedPickState?.value == live) null else live
                            },
                            onNavigate = {
                                selectedPickState?.value = null
                                onIntent(
                                    UiIntent.OpenDirectory(
                                        fatChildPath(target.path, entry.name),
                                    ),
                                )
                            },
                        )
                    }
                }
            }
        }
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
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = hint,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (selectsFile) {
                        val selected = selectedPickEntry
                        Text(
                            text = selected?.let {
                                folderPathLabel(state.filesScreen.currentPath) + it.name
                            } ?: stringResource(R.string.wave4_file_not_selected),
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = FontFamily.Monospace,
                            ),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (showDeviceImage) {
                    IconButton(
                        onClick = { onRequestDeviceImage(state.filesScreen.currentPath, mode.sessionId) },
                        enabled = deviceImageEnabled,
                        modifier = Modifier
                            .size(48.dp)
                            .semantics { contentDescription = deviceImageDescription },
                    ) {
                        GlyphIcon(Glyph.File, size = 22.dp)
                    }
                }
                if (selectsFile) {
                    Button(
                        onClick = {
                            val selected = selectedPickEntry ?: return@Button
                            // The reducer revalidates the name against live files.
                            onIntent(UiIntent.ConfirmFilesPickFile(selected.name))
                        },
                        enabled = confirmEnabled && selectedPickEntry != null,
                    ) {
                        Text(fileConfirmLabel)
                    }
                } else {
                    Button(
                        onClick = { onIntent(UiIntent.ConfirmFilesPickFolder) },
                        enabled = confirmEnabled,
                    ) {
                        Text(stringResource(R.string.import_folder_use))
                    }
                }
            }
        }
    }

    state.pendingIsoImport?.let { proposal ->
        ImportOverwriteDialog(
            proposal = proposal,
            actionsEnabled = state.actionsEnabled,
            onReplace = { onIntent(UiIntent.ConfirmWindowsIsoImport(true)) },
            onCancel = { onIntent(UiIntent.CancelWindowsIsoImport) },
        )
    }
}

/** One block around the whole mounted volume: path/actions sub-block plus the lazy list. */
@Composable
private fun FolderCard(
    state: AppUiState,
    canAct: Boolean,
    canWrite: Boolean,
    journalOpen: Boolean = false,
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
    val rows = remember(state.filesScreen.files, state.filesScreen.filesSortOrder) { state.sortedFiles() }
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
    // The filter is view-local, so Back must consume it here before AppShell navigates
    // up or lets the activity finish. One press clears the query, the next closes search.
    BackHandler(enabled = !journalOpen && (searchOpen || fileFilter.isNotEmpty())) {
        if (fileFilter.isNotEmpty()) fileFilter = "" else searchOpen = false
    }
    val filterQuery = fileFilter.trim()
    val visibleRows = remember(rows, filterQuery) {
        if (filterQuery.isEmpty()) {
            rows
        } else {
            rows.filter { it.name.contains(filterQuery, ignoreCase = true) }
        }
    }
    val rowsState = state.filesScreen.filesListingState.name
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
    )
    val selectedEntries = remember(state.filesScreen.files, state.filesScreen.selectedFileNames) {
        state.selectedFileEntries()
    }
    Column(modifier = modifier.fillMaxSize()) {
        if (selectedEntries.isNotEmpty()) {
            FilesSelectionBar(
                count = selectedEntries.size,
                canDownload = canAct,
                canDelete = canWrite && !locked,
                onSelectAll = onSelectAllFiles,
                onClear = onClearSelection,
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
                contentPadding = PaddingValues(bottom = if (bottomOverlay) 96.dp else 12.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
                userScrollEnabled = true
            ) {
                item(key = "folder-subblock", contentType = "folder-subblock") {
                    FolderSubblock(
                        path = state.filesScreen.currentPath,
                        pathLabel = folderPathLabel(state.filesScreen.currentPath),
                        canAct = canAct && !locked,
                        canWrite = canWrite && !locked,
                        onOpenPath = onOpenPath,
                        onRefresh = onRefresh,
                        onNewFolder = onNewFolder,
                        searchOpen = searchOpen,
                        filter = fileFilter,
                        onFilterChange = { fileFilter = it },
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
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp),
                    )
                }
                if (state.deviceBusy) {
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
                    rowsState == FilesListingState.Loading.name -> item(key = "loading", contentType = "loading") {
                        FilesListingSpinner()
                    }
                    rowsState == FilesListingState.Failed.name -> item(key = "error", contentType = "status") {
                        FilesListingFailure(
                            message = rowsFailure?.let { OperationPresentation.failureText(it) }
                                ?: stringResource(R.string.import_folder_read_failed),
                            canRetry = canAct && !locked,
                            onRetry = onRefresh,
                        )
                    }
                    rowsState == FilesListingState.Stale.name -> item(key = "not-loaded", contentType = "status") {
                        EmptyHint(
                            stringResource(R.string.import_folder_not_loaded),
                            modifier = Modifier.padding(16.dp),
                        )
                    }
                    visibleRows.isEmpty() && rows.isNotEmpty() -> item(key = "filter-empty", contentType = "empty") {
                        EmptyHint(
                            stringResource(R.string.files_filter_empty),
                            modifier = Modifier.padding(16.dp),
                        )
                    }
                    visibleRows.isEmpty() -> item(key = "empty", contentType = "empty") {
                        EmptyHint(
                            stringResource(R.string.files_empty_folder),
                            modifier = Modifier.padding(16.dp),
                        )
                    }
                    else -> {
                        val selectedNames = state.filesScreen.selectedFileNames
                        items(
                            visibleRows,
                            key = { it.name },
                            contentType = { "file-row" },
                        ) { entry ->
                            FileRow(
                                entry = entry,
                                actionsEnabled = rowEnabled,
                                onNavigate = { onNavigate(entry) },
                                onAction = { onAction(entry) },
                                isSelected = entry.name in selectedNames,
                                rowColors = if (entry.name in selectedNames) {
                                    selectedRowColors
                                } else {
                                    normalRowColors
                                },
                                onToggleSelection = { onToggleFileSelection(entry.name) },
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
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
        TextButton(onClick = onRetry, enabled = canRetry) {
            Text(stringResource(R.string.settings_retry))
        }
    }
}

/** Path row with an expanding search slot plus the fixed Refresh/CreateFolder icons. Selection
 * Download/Rename/Delete/Clear live in the selection row above and the per-row bottom sheet. */
@Composable
private fun FolderSubblock(
    path: String,
    pathLabel: String,
    canAct: Boolean,
    canWrite: Boolean,
    onOpenPath: (String) -> Unit,
    onRefresh: () -> Unit,
    onNewFolder: () -> Unit,
    searchOpen: Boolean,
    filter: String,
    onFilterChange: (String) -> Unit,
    onSearchToggle: () -> Unit,
    sortOrder: FilesSortOrder,
    onSort: (FilesSortOrder) -> Unit,
    modifier: Modifier = Modifier,
) {
    val refreshDescription = stringResource(R.string.unattend_refresh)
    val newFolderDescription = stringResource(R.string.files_create_folder)
    val searchDescription = stringResource(R.string.files_filter_hint)
    val sortDescription = stringResource(R.string.files_sort_label)
    var sortOpen by remember { mutableStateOf(false) }
    val sortOptions = listOf(
        FilesSortOrder.NameAsc to stringResource(R.string.files_sort_name_asc),
        FilesSortOrder.NameDesc to stringResource(R.string.files_sort_name_desc),
        FilesSortOrder.SizeDesc to stringResource(R.string.files_sort_size_desc),
        FilesSortOrder.Type to stringResource(R.string.files_sort_type),
    )
    val clearSearchDescription = stringResource(R.string.files_search_clear)
    val closeSearchDescription = stringResource(R.string.files_search_close)
    val pathA11y = stringResource(R.string.files_current_path, pathLabel)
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
        shape = MaterialTheme.shapes.small,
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
                    singleLine = true,
                    placeholder = {
                        Text(
                            text = searchDescription,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    trailingIcon = {
                        IconButton(
                            onClick = {
                                if (filter.isEmpty()) {
                                    onSearchToggle()
                                } else {
                                    onFilterChange("")
                                }
                            },
                            modifier = Modifier.semantics {
                                contentDescription = if (filter.isEmpty()) {
                                    closeSearchDescription
                                } else {
                                    clearSearchDescription
                                }
                            },
                        ) { GlyphIcon(Glyph.Close, size = 18.dp) }
                    },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(
                        onSearch = {
                            keyboard?.hide()
                            focusManager.clearFocus()
                        },
                    ),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .weight(1f)
                        // M3 outlined fields are 56 dp tall; a fixed 48 dp clipped the label.
                        .heightIn(min = 48.dp)
                        .focusRequester(focusRequester),
                )
            } else {
                Box(
                    modifier = Modifier.weight(1f),
                    contentAlignment = Alignment.CenterEnd,
                ) {
                    FolderBreadcrumbs(
                        path = path,
                        enabled = canAct,
                        onOpen = onOpenPath,
                        modifier = Modifier
                            .fillMaxWidth()
                            .semantics { contentDescription = pathA11y },
                    )
                }
            }
            if (!searchOpen) {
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
                FolderActionButton(
                    glyph = Glyph.Refresh,
                    description = refreshDescription,
                    enabled = canAct,
                    onClick = onRefresh,
                )
                FolderActionButton(
                    glyph = Glyph.FolderPlus,
                    description = newFolderDescription,
                    enabled = canWrite,
                    onClick = onNewFolder,
                )
            }
        }
    }
}

/** Clickable path segments in one horizontally scrollable row; replaces the old Up button. */
@Composable
private fun FolderBreadcrumbs(
    path: String,
    enabled: Boolean,
    onOpen: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val rootLabel = stringResource(R.string.files_breadcrumb_root)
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
            Text(rootLabel, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        var current = ""
        parts.forEach { part ->
            current = if (current.isEmpty()) "/$part" else "$current/$part"
            // Capture a fresh val per segment; lambdas over the mutable `current` would all
            // open the deepest path after the loop finishes.
            val target = current
            Text(
                text = "/",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            TextButton(
                onClick = { onOpen(target) },
                enabled = enabled,
                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp),
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(part, maxLines = 1, overflow = TextOverflow.Ellipsis)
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
) {
    IconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier
            .size(48.dp)
            .semantics { contentDescription = description },
    ) {
        // tint is captured outside IconButton's disabled color provider, so dim it here.
        GlyphIcon(
            glyph = glyph,
            size = 22.dp,
            tint = if (enabled) tint else tint.copy(alpha = 0.38f),
        )
    }
}

/**
 * One MD3 exposed dropdown for partition selection. The field shows only the current
 * partition; the menu repeats the main-list row format: name, filesystem/EFI badges,
 * free/size, LBA range and RO/RW. No ordinal.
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
    // One volume cannot be switched; a disabled dropdown would hide the access badge
    // behind a dead 56 dp control. Show the same facts as a compact read-only row.
    if (partitions.isEmpty()) return
    if (partitions.size == 1) {
        PartitionSummaryRow(
            partition = selected,
            access = selected?.let(writeAccessOf) ?: PartitionWriteAccess.Unknown,
            usage = selected?.let { partition ->
                filesystemUsageText(
                    snapshot = usageOf(partition),
                    phase = phaseOf(partition),
                    totalBytes = partitionSizeBytes(partition, sectorSize),
                )
            },
            modifier = modifier,
        )
        return
    }
    val rowEnabled = enabled
    LaunchedEffect(rowEnabled) {
        if (!rowEnabled) expanded = false
    }
    ExposedDropdownMenuBox(
        expanded = expanded && rowEnabled,
        onExpandedChange = { if (rowEnabled) expanded = !expanded },
        modifier = modifier.fillMaxWidth(),
    ) {
        TextField(
            value = selected?.let(::partitionDisplayName).orEmpty(),
            onValueChange = {},
            readOnly = true,
            enabled = rowEnabled,
            label = { Text(label) },
            placeholder = { Text(placeholder) },
            trailingIcon = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    selected?.let { partition ->
                        WriteAccessBadge(writeAccessOf(partition), partition.filesystemId)
                    }
                    ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded)
                }
            },
            modifier = Modifier
                .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable)
                .fillMaxWidth(),
        )
        ExposedDropdownMenu(
            expanded = expanded && rowEnabled,
            onDismissRequest = { expanded = false },
            modifier = Modifier.heightIn(max = 360.dp),
        ) {
            partitions.forEach { partition ->
                val isSelected = partition.id == selectedId
                DropdownMenuItem(
                    text = {
                        PartitionOptionRow(
                            partition = partition,
                            selected = isSelected,
                            access = writeAccessOf(partition),
                            usage = filesystemUsageText(
                                snapshot = usageOf(partition),
                                phase = phaseOf(partition),
                                totalBytes = partitionSizeBytes(
                                    partition,
                                    sectorSize,
                                ),
                            ),
                            showLba = showLba,
                        )
                    },
                    onClick = {
                        expanded = false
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
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = partition?.let(::partitionDisplayName).orEmpty(),
                    style = MaterialTheme.typography.bodyLarge,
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
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = FontFamily.Monospace,
                        fontFeatureSettings = "tnum",
                    ),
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
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = FontFamily.Monospace,
                        fontFeatureSettings = "tnum",
                    ),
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
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontFeatureSettings = "tnum",
                        ),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

/**
 * Compact write chip on one neutral tonal container.
 *
 * `ISO/UDF` marks a read-only image format; `RO` marks app/EFI policy or a driver-mounted
 * read-only handle; `?` means the driver could not verify the handle, so write actions are
 * allowed but flagged. Tone from [writeAccessTone] for measured states; Unknown stays neutral.
 * Error is reserved for failures and destructive actions; the long description is the a11y label.
 */
@Composable
internal fun WriteAccessBadge(
    access: PartitionWriteAccess,
    filesystemId: FilesystemId? = null,
) {
    val imageReadOnly = filesystemId == FilesystemId.ISO &&
        access != PartitionWriteAccess.ReadWrite
    val label = when {
        imageReadOnly -> stringResource(R.string.files_write_short_image)
        access == PartitionWriteAccess.Unknown ->
            stringResource(R.string.files_write_short_unknown)
        access == PartitionWriteAccess.ReadWrite -> stringResource(R.string.files_write_short_rw)
        else -> stringResource(R.string.files_write_short_ro)
    }
    val description = when {
        imageReadOnly -> stringResource(R.string.files_write_image_ro)
        access == PartitionWriteAccess.ReadOnly -> stringResource(R.string.files_write_policy_ro)
        access == PartitionWriteAccess.DriverReadOnly -> stringResource(R.string.files_write_driver_ro)
        access == PartitionWriteAccess.ReadWrite -> stringResource(R.string.files_write_driver_rw)
        else -> stringResource(R.string.files_write_unknown)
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

@Composable
private fun FileRow(
    entry: FileEntry,
    actionsEnabled: Boolean,
    onNavigate: () -> Unit,
    onAction: () -> Unit = {},
    showActions: Boolean = true,
    isSelected: Boolean = false,
    rowColors: ListItemColors? = null,
    onToggleSelection: () -> Unit = {},
) {
    val numberLocale = LocalAppNumberLocale.current
    val moreActionsDescription = stringResource(R.string.files_more_actions)
    val clickLabel = when {
        !entry.isDirectory -> stringResource(R.string.files_more_actions)
        else -> stringResource(R.string.files_open_folder)
    }
    val longClickLabel = if (entry.isDirectory) {
        stringResource(R.string.files_more_actions)
    } else if (isSelected) {
        stringResource(R.string.files_deselect)
    } else {
        stringResource(R.string.files_select_file)
    }
    val contentColor = when {
        !actionsEnabled -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
        else -> MaterialTheme.colorScheme.onSurface
    }
    val supportingColor = when {
        !actionsEnabled -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.38f)
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val sizeLabel = rememberFileSize(entry.sizeBytes, numberLocale)
    val bodySmall = MaterialTheme.typography.bodySmall
    val sizeTextStyle = remember(bodySmall) {
        bodySmall.copy(
            fontFamily = FontFamily.Monospace,
            fontFeatureSettings = "tnum",
        )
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
            )
        },
        supportingContent = if (!entry.isDirectory) {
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
        } else {
            null
        },
        leadingContent = {
            Icon(
                painter = painterResource(
                    if (entry.isDirectory) R.drawable.ic_file_folder else R.drawable.ic_file,
                ),
                contentDescription = null,
                tint = contentColor,
                modifier = Modifier.size(24.dp),
            )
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
                    GlyphIcon(Glyph.More, size = 24.dp)
                }
            }
        } else {
            null
        },
        colors = effectiveRowColors,
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.small)
            .semantics { selected = isSelected }
            .combinedClickable(
                enabled = actionsEnabled,
                onClickLabel = clickLabel,
                onLongClickLabel = longClickLabel,
                role = Role.Button,
                onClick = {
                    if (entry.isDirectory) onNavigate() else onAction()
                },
                onLongClick = if (entry.isDirectory) onAction else onToggleSelection,
            )
            .heightIn(min = 48.dp),
    )
}

/**
 * Picker row only: full name (extension included) wraps in the headline without truncation,
 * size stays in the supporting line with tabular monospace figures. Folders show the type
 * label instead of a size. Selection visuals, click/long-press behavior and [fatChildPath]
 * navigation match [FileRow]; the normal browser keeps [FileRow] untouched.
 */
@Composable
private fun FilesPickRow(
    entry: FileEntry,
    isSelected: Boolean,
    actionsEnabled: Boolean,
    onToggleSelect: () -> Unit,
    onNavigate: () -> Unit,
    modifier: Modifier = Modifier,
    allowLongPress: Boolean = true,
) {
    val numberLocale = LocalAppNumberLocale.current
    val clickLabel = if (entry.isDirectory) {
        stringResource(R.string.files_open_folder)
    } else {
        stringResource(R.string.files_select_file)
    }
    val longClickLabel = stringResource(R.string.files_select_file)
    val contentColor = when {
        !actionsEnabled -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
        isSelected -> MaterialTheme.colorScheme.onSecondaryContainer
        else -> MaterialTheme.colorScheme.onSurface
    }
    val supportingColor = when {
        !actionsEnabled -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.38f)
        isSelected -> MaterialTheme.colorScheme.onSecondaryContainer
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val sizeLabel = rememberFileSize(entry.sizeBytes, numberLocale)
    val containerColor = if (isSelected) {
        MaterialTheme.colorScheme.secondaryContainer
    } else {
        Color.Transparent
    }
    val baseColors = ListItemDefaults.colors()
    val rowColors = remember(baseColors, containerColor, contentColor, supportingColor) {
        baseColors.copy(
            containerColor = containerColor,
            headlineColor = contentColor,
            supportingTextColor = supportingColor,
        )
    }
    ListItem(
        headlineContent = {
            Text(
                text = entry.name,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (isSelected) FontWeight.Medium else FontWeight.Normal,
                color = contentColor,
                softWrap = true,
            )
        },
        supportingContent = {
            if (entry.isDirectory) {
                Text(
                    text = stringResource(R.string.type_folder),
                    style = MaterialTheme.typography.bodySmall,
                    color = supportingColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            } else {
                Text(
                    text = sizeLabel,
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontFamily = FontFamily.Monospace,
                        fontFeatureSettings = "tnum",
                    ),
                    color = supportingColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        },
        leadingContent = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (!entry.isDirectory) {
                    // The whole row is the click target; a live Checkbox here would add a
                    // second focus stop and an unlabeled toggle for TalkBack.
                    Checkbox(
                        checked = isSelected,
                        onCheckedChange = null,
                        enabled = actionsEnabled,
                    )
                }
                Icon(
                    painter = painterResource(
                        if (entry.isDirectory) R.drawable.ic_file_folder else R.drawable.ic_file,
                    ),
                    contentDescription = null,
                    tint = contentColor,
                    modifier = Modifier.size(24.dp),
                )
            }
        },
        colors = rowColors,
        modifier = modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.small)
            .semantics { selected = isSelected }
            .combinedClickable(
                enabled = actionsEnabled,
                onClickLabel = clickLabel,
                onLongClickLabel = longClickLabel.takeIf { allowLongPress },
                role = Role.Button,
                onClick = { if (entry.isDirectory) onNavigate() else onToggleSelect() },
                onLongClick = onToggleSelect.takeIf { allowLongPress },
            ),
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
                R.string.filesystem_usage_known,
                "—",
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

internal fun partitionDisplayName(partition: PartitionTab): String =
    partition.name.ifBlank { partition.id } +
        partition.volumeLabel.orEmpty().trim().takeIf { it.isNotEmpty() }?.let { " ($it)" }.orEmpty()

internal fun FileEntry.toBatchItem(): FilesBatchItem =
    FilesBatchItem(name = name, isDirectory = isDirectory, sizeBytes = sizeBytes)

/** Snapshot selected listing entries against the live attachment/partition geometry. */
internal fun filesBatchSelectionOrNull(
    state: AppUiState,
    entries: List<FileEntry>,
): FilesBatchSelection? {
    val device = state.device ?: return null
    val partition = state.selectedPartitionId?.let { id ->
        state.filesVolumes.firstOrNull { it.id == id }
    } ?: return null
    if (entries.isEmpty()) return null
    return FilesBatchSelection(
        directory = state.filesScreen.currentPath,
        items = entries.map { it.toBatchItem() },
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
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FilePreviewSheet(
    preview: FilePreviewTarget,
    onDismiss: () -> Unit,
) {
    val numberLocale = LocalAppNumberLocale.current
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        contentColor = MaterialTheme.colorScheme.onSurface,
        tonalElevation = 1.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 560.dp)
                .verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = preview.name,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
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
                value = folderPathLabel(preview.directory) + preview.name,
                monospaceValue = true,
            )
            InfoRow(
                label = stringResource(R.string.files_preview_size),
                value = DeviceIdentity.formatCapacity(preview.sizeBytes, numberLocale),
                monospaceValue = true,
            )
            val bytes = preview.bytes
            when {
                preview.isDirectory || preview.sizeBytes > FilePreviewTarget.PREVIEW_MAX_BYTES.toULong() ->
                    Text(
                        text = stringResource(R.string.files_preview_no_bytes),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                bytes == null ->
                    Text(
                        text = stringResource(R.string.files_preview_no_bytes),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                else -> {
                    val isText = bytes.all { byte ->
                        val value = byte.toInt() and 0xFF
                        value == 9 || value == 10 || value == 13 || value in 32..126
                    }
                    Text(
                        text = stringResource(
                            if (isText) R.string.files_preview_text else R.string.files_preview_hex,
                        ),
                        style = MaterialTheme.typography.labelMedium,
                    )
                    Text(
                        text = if (isText) {
                            bytes.toString(Charsets.UTF_8)
                        } else {
                            bytes.joinToString(" ") { byte ->
                                (byte.toInt() and 0xFF).toString(16).padStart(2, '0')
                            }
                        },
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontFamily = FontFamily.Monospace,
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 240.dp)
                            .verticalScroll(rememberScrollState()),
                    )
                    if (preview.truncated) {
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
}

/** Contextual compact bar shown while at least one regular file is ticked. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FilesSelectionBar(
    count: Int,
    canDownload: Boolean,
    canDelete: Boolean,
    onSelectAll: () -> Unit,
    onClear: () -> Unit,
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
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
            Text(
                text = stringResource(R.string.files_selection_count, count),
                style = MaterialTheme.typography.labelMedium,
            )
            // Four actions overflow one row at 320 dp or a large font scale; wrap them
            // instead of clipping the destructive Delete action off screen.
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                TextButton(onClick = onSelectAll) {
                    Text(stringResource(R.string.files_select_all))
                }
                TextButton(onClick = onClear) {
                    Text(stringResource(R.string.files_clear_selection))
                }
                TextButton(onClick = onDownload, enabled = canDownload) {
                    Text(stringResource(R.string.files_download_selected))
                }
                TextButton(onClick = onDelete, enabled = canDelete) {
                    Text(stringResource(R.string.files_delete_selected))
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
                .verticalScroll(rememberScrollState()),
        ) {
            ListItem(
                headlineContent = {
                    Text(entry.name, color = MaterialTheme.colorScheme.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis)
                },
                supportingContent = {
                    Text(
                        DeviceIdentity.formatCapacity(entry.sizeBytes, numberLocale),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontFeatureSettings = "tnum",
                        ),
                    )
                },
                colors = ListItemDefaults.colors(
                    containerColor = Color.Transparent,
                    headlineColor = MaterialTheme.colorScheme.onSurface,
                    supportingColor = MaterialTheme.colorScheme.onSurfaceVariant,
                ),
            )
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
                onClick = onDownload,
            )
            sheetActionRow(
                label = stringResource(R.string.files_rename),
                glyph = Glyph.Pencil,
                enabled = canWrite,
                onClick = onRename,
            )
            sheetActionRow(
                label = stringResource(R.string.action_delete),
                glyph = Glyph.Trash,
                enabled = canWrite,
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
) {
    // Disabled dims only this row's text and icon; each action is a rounded plate.
    val contentColor =
        if (enabled) {
            LocalContentColor.current
        } else {
            MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
        }
    PopupChoiceBlock(enabled = enabled, onClick = onClick) {
        ListItem(
            headlineContent = { Text(label, color = contentColor) },
            leadingContent = { GlyphIcon(glyph, size = 22.dp, tint = contentColor) },
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            modifier = Modifier.semantics { if (!enabled) disabled() },
        )
    }
}
