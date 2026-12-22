package usb.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import android.content.res.Resources
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.clickable
import androidx.compose.material3.BasicAlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.ui.window.Dialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.ui.window.DialogProperties
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.key
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import usb.multitool.R
import androidx.compose.ui.res.painterResource
import usb.ventoy.VentoySetup
import usb.ventoy.WindowsTemplate
import usb.ventoy.XmlText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import usb.ventoy.Autounattend
import usb.ventoy.AutounattendDocument
import usb.ventoy.AutounattendParams
import usb.ventoy.AutounattendProblem
import usb.ventoy.AutounattendState
import usb.ventoy.BindProblem
import usb.ventoy.DiskLayout
import usb.ventoy.DiskPartitionRole
import usb.ventoy.LayoutPartition
import usb.ventoy.diskLayoutInstallTargetPartitionId
import usb.ventoy.diskLayoutRemainingMb
import usb.ventoy.LocalAccount
import usb.ventoy.diskLayoutTotalMb
import usb.ventoy.AutounattendIntents
import usb.ventoy.XmlFieldIntent
import usb.ventoy.SettingStatus
import usb.ventoy.UnreadableProblem
import usb.ventoy.VentoyControlCatalog
import usb.ventoy.VentoyControlKeyDef
import usb.ventoy.VentoyControlKeyKind
import usb.ventoy.VentoyControlSetting
import usb.ventoy.VentoyGlobalSettings
import usb.ventoy.VentoyKnownControl
import usb.ventoy.VentoySetting
import usb.ventoy.VentoySettingsSource



/**
 * Autounattend subsection of the Ventoy tab: the answer file that already exists, the
 * parameters used to (re)generate it, which images are bound to it, and the global
 * `control` values of `ventoy.json`.
 *
 * Nothing here invents capability: the template is an existing file, generation is opt-in per
 * block, unknown elements are reported as preserved, and the target-PC layout is acknowledged
 * in its own dialog that never shows this stick's identity.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AutounattendSection(
    state: AppUiState,
    onIntent: (UiIntent) -> Unit,
    onPickVentoySettingsFile: () -> Unit = {},
    onPickWindowsFile: (WindowsImportKind, String?) -> Unit = { _, _ -> },
    leadingContent: (@Composable () -> Unit)? = null,
) {
    val template = state.windowsTemplatePath
    val document = (state.autounattendState as? AutounattendState.Parsed)?.document
    // Detached stick hides USB-gated rows below; help + live import status/cancel stay.
    val xmlGone = isUsbDetached(state.presence)
    // Shared by the path row and GenerateDialog so display cannot disagree with the write target.
    val prospectiveXmlPath =
        state.windowsSelectedImages.firstOrNull()?.let {
            runCatching { VentoySetup.suggestedXmlPath(it) }.getOrNull()
        } ?: VentoySetup.resolveXmlPath("autounattend.xml")
    val templateSourceIdentity = state.device?.identity
    val templateSourceGeneration = state.device?.attachGeneration
    var templateSourcePrompt by remember(
        state.device?.identity,
        state.device?.attachGeneration,
    ) { mutableStateOf(false) }
    var generateOpen by rememberSaveable { mutableStateOf(false) }
    var xmlEditorOpen by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(state.pendingImportFolderPick) {
        val kind = state.pendingImportFolderPick ?: return@LaunchedEffect
        if (kind == WindowsImportKind.Image) {
            onIntent(UiIntent.ImportFolderPickOpened)
            return@LaunchedEffect
        }
        onIntent(
            UiIntent.BeginFilesPick(
                purpose = FilesPickPurpose.WindowsTemplate,
                returnTab = ShellTab.Ventoy,
                target = FilesPickTarget.Folder,
                initialPath = "/",
                expectedIdentity = templateSourceIdentity,
                expectedAttachGeneration = templateSourceGeneration,
            ),
        )
        onIntent(UiIntent.ImportFolderPickOpened)
    }
    LaunchedEffect(state.operation?.state, state.operation?.title) {
        if (xmlEditorOpen &&
            state.operation?.title == OperationTitle.WriteUnattendXml &&
            state.operation?.state == OperationState.Completed
        ) {
            xmlEditorOpen = false
        }
    }
    // Document/template can vanish while the editor is open (detach, reload miss).
    // Close explicitly so a later reopen does not resurrect a discarded draft flag.
    LaunchedEffect(xmlEditorOpen, template, document?.sourceText) {
        if (xmlEditorOpen && (template == null || document?.sourceText == null)) {
            xmlEditorOpen = false
        }
    }
    LaunchedEffect(state.device?.identity, state.device?.attachGeneration) {
        generateOpen = false
        xmlEditorOpen = false
    }
    // Keys = external readiness only. Missing/inFlight stay in the body guard:
    // Loaded(Missing) clears inFlight and would re-fire forever if those were keys.
    // presence/actionsEnabled: Busy→Ready after open-during-scan must retry once.
    LaunchedEffect(
        state.device?.identity,
        state.device?.attachGeneration,
        state.ventoyCacheEpoch,
        state.presence,
        state.actionsEnabled,
    ) {
        val path = state.windowsTemplatePath
        if (path == null ||
            state.presence != DevicePresence.Ready ||
            !state.actionsEnabled ||
            state.autounattendState !is AutounattendState.Missing ||
            state.autounattendLoadInFlight
        ) {
            return@LaunchedEffect
        }
        onIntent(UiIntent.LoadAutounattend(path))
    }

    SectionCard(
        title = stringResource(R.string.unattend_title),
        trailing = {
            InfoHelpButton(
                infoTitle = stringResource(R.string.unattend_help_title),
                infoText = stringResource(R.string.wave4_unattend_help_body),
            )
        },
    ) {
        if (leadingContent != null) {
            leadingContent()
        }
        if (state.filesPickMode?.purpose != FilesPickPurpose.WindowsImage) {
            val isXmlInspecting = state.isoImportSafInFlight != null || state.isoImportUsbInFlight != null
            if (isXmlInspecting) {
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
                    TextButton(onClick = { onIntent(UiIntent.CancelIsoImportInspection) }) {
                        Text(stringResource(R.string.action_cancel))
                    }
                }
            }

            state.isoImportError?.let { problem ->
                Text(
                    text = stringResource(unreadableText(problem)),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
                TextButton(onClick = { onIntent(UiIntent.CancelIsoImportInspection) }) {
                    Text(stringResource(R.string.import_error_dismiss))
                }
            }
        }
        // Only a real resolved file is shown. The prospective generate target stays an
        // internal default and is never presented as if the user had selected it.
        val resolvedPath = runCatching {
            template?.let(VentoySetup::resolveXmlPath)
        }.getOrNull()
        ConfigFileStatusRow(
            pathLabel = resolvedPath,
            dimmedPath = resolvedPath == null,
            showChanged = false,
            onReset = if (template != null) {
                { onIntent(UiIntent.ClearWindowsTemplate) }
            } else {
                null
            },
            resetEnabled = state.actionsEnabled,
            // Keep the picker mounted when the stick is gone; only disable it. Phone/stick
            // sheets still refuse unsafe work through their own guards.
            onPick = { templateSourcePrompt = true },
            pickEnabled = !xmlGone && state.actionsEnabled,
            pickLabel = stringResource(R.string.ventoy_pick_windows_template_cd),
        )
        when (val file = state.autounattendState) {
            AutounattendState.Missing ->
                if (template != null) {
                    EmptyHint(stringResource(R.string.unattend_missing))
                }
            is AutounattendState.Unreadable -> {
                Text(
                    text = stringResource(unreadableText(file.problem)),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
                // Never auto-retried: a broken file would reload forever. One explicit
                // attempt per tap, and only while the read is idle.
                if (template != null) {
                    TextButton(
                        onClick = { onIntent(UiIntent.LoadAutounattend(template)) },
                        enabled = state.actionsEnabled && !state.autounattendLoadInFlight,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(stringResource(R.string.settings_retry))
                    }
                }
            }
            is AutounattendState.Parsed -> {
                val doc = file.document
                if (doc.destructiveMarkers.isNotEmpty()) {
                    Text(
                        text = stringResource(R.string.unattend_destructive_note),
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.error,
                    )
                    doc.destructiveMarkers.forEach { marker ->
                        Text(
                            text = marker,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
                if (doc.layoutProblems.isNotEmpty()) {
                    Text(
                        text = stringResource(R.string.unattend_layout_problems),
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.error,
                    )
                    doc.layoutProblems.forEach { problem ->
                        Text(
                            text = autounattendProblemText(problem),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
                if (doc.unknownElements.isNotEmpty()) {
                    val unknownElementFormat =
                        stringResource(R.string.unattend_unknown_element)
                    Text(
                        text = stringResource(
                            R.string.unattend_unknown_title,
                            doc.unknownElements.size,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    doc.unknownElements.forEach { element ->
                        Text(
                            text = element.path?.let { path ->
                                unknownElementFormat.format(element.name, path)
                            } ?: element.name,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = FontFamily.Monospace,
                            ),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            else -> Unit
        }
        if (!xmlGone) {
            // Choosing or replacing the template is the icon next to the path row.
            Button(
                onClick = { generateOpen = true },
                enabled = state.actionsEnabled &&
                    state.autounattendState !is AutounattendState.Unreadable &&
                    document?.layoutProblems.isNullOrEmpty(),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
            ) {
                Text(
                    stringResource(R.string.unattend_generate),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            // Raw XML editor stays reachable when source bytes exist; not part of two-button row.
            if (document?.sourceText != null) {
                FilledTonalButton(
                    onClick = { xmlEditorOpen = true },
                    enabled = state.actionsEnabled,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.unattend_open_editor))
                }
            }
        }
    }

    if (!xmlGone) {
        val candidates = state.autounattendCandidates
        var showAllImages by remember(state.device?.identity, state.device?.attachGeneration) { mutableStateOf(false) }
        var addImagesOpen by remember(state.device?.identity, state.device?.attachGeneration) { mutableStateOf(false) }
        // Survives the Files pick and tab switch: choosing the XML must not silently reset
        // an acknowledgement the user already gave for this exact template bytes.
        var destructiveBindAck by rememberSaveable(
            state.device?.identity,
            state.device?.attachGeneration,
            document?.templateSha256,
        ) { mutableStateOf(false) }
        // One picked XML waiting for inspection before it is bound to an image. The pick
        // is consumed by SelectWindowsTemplate, so the image is remembered here.
        var pendingBindImage by rememberSaveable(
            state.device?.identity,
            state.device?.attachGeneration,
        ) { mutableStateOf<String?>(null) }
        var pendingBindPath by rememberSaveable(
            state.device?.identity,
            state.device?.attachGeneration,
        ) { mutableStateOf<String?>(null) }
        val loadedTemplateHasMarkers = document?.destructiveMarkers?.isNotEmpty() == true
        val configSourceKey = state.ventoySettingsSource.cacheKey()
        var candidatesSourceKey by remember(state.device?.identity, state.device?.attachGeneration) {
            mutableStateOf<String?>(null)
        }
        LaunchedEffect(
            state.device?.identity,
            state.device?.attachGeneration,
            configSourceKey,
            state.autounattendCandidates,
            state.actionsEnabled,
        ) {
            if (state.actionsEnabled &&
                (candidatesSourceKey != configSourceKey || state.autounattendCandidates == null)
            ) {
                candidatesSourceKey = configSourceKey
                onIntent(UiIntent.LoadAutounattendCandidatesOnly)
            }
        }
        LaunchedEffect(
            state.device?.identity,
            state.device?.attachGeneration,
            state.windowsImageLinks,
            state.windowsImageLinksSource,
            configSourceKey,
            state.actionsEnabled,
        ) {
            if (state.actionsEnabled &&
                (state.windowsImageLinks == null ||
                    state.windowsImageLinksSource != configSourceKey)
            ) {
                onIntent(UiIntent.LoadWindowsImageLinks)
            }
        }
        val pickedTemplate = state.filesPickSelections[FilesPickPurpose.WindowsTemplate]
        val linkTarget = state.windowsLinkTargetImage
        LaunchedEffect(pickedTemplate, linkTarget) {
            val picked = pickedTemplate ?: return@LaunchedEffect
            if (picked.isDirectory) {
                // Folder target: the confirmed directory is the phone-import destination.
                onIntent(UiIntent.ClearFilesPickSelection(FilesPickPurpose.WindowsTemplate))
                onPickWindowsFile(WindowsImportKind.XmlTemplate, picked.path)
                return@LaunchedEffect
            }
            val target = linkTarget
            if (target != null) {
                val device = state.device
                val livePartition = state.partitions.firstOrNull {
                    it.id == picked.partitionId &&
                        it.startLba == picked.startLba &&
                        it.sectorCount == picked.sectorCount
                }
                val xmlPath = runCatching {
                    usb.ventoy.normalizeVentoyFilePath(picked.path)
                }.getOrNull()
                if (device == null ||
                    picked.identity != device.identity ||
                    picked.attachGeneration != device.attachGeneration ||
                    picked.partitionId != "1" ||
                    livePartition == null ||
                    xmlPath == null
                ) {
                    onIntent(UiIntent.ClearFilesPickSelection(FilesPickPurpose.WindowsTemplate))
                    onIntent(UiIntent.SetWindowsLinkTarget(null))
                    onIntent(UiIntent.Status(UiMessage.Key(UiMessageKey.FilesPickTargetInvalid)))
                } else {
                    val sameLoaded = document?.sourcePath?.equals(xmlPath, ignoreCase = true) == true
                    onIntent(UiIntent.SetWindowsLinkTarget(null))
                    if (sameLoaded) {
                        onIntent(UiIntent.ClearFilesPickSelection(FilesPickPurpose.WindowsTemplate))
                        onIntent(UiIntent.RequestBindAutounattend(
                            xmlPath,
                            listOf(target),
                            allowDestructiveTemplate =
                                loadedTemplateHasMarkers && destructiveBindAck,
                            expectedTemplateSha256 = document?.templateSha256,
                            overwrite = true,
                        ))
                    } else {
                        // Markers and SHA-256 exist only after inspection. Load the picked
                        // file first instead of binding blind and failing after the write.
                        pendingBindImage = target
                        pendingBindPath = xmlPath
                        onIntent(UiIntent.SelectWindowsTemplate)
                    }
                }
            } else {
                onIntent(UiIntent.SelectWindowsTemplate)
            }
        }
        LaunchedEffect(
            state.autounattendState,
            document?.sourcePath,
            document?.templateSha256,
            pendingBindImage,
            pendingBindPath,
        ) {
            val path = pendingBindPath ?: return@LaunchedEffect
            val image = pendingBindImage ?: return@LaunchedEffect
            if (state.autounattendState is AutounattendState.Unreadable) {
                // The card already shows the precise unreadable reason; drop the bind.
                pendingBindImage = null
                pendingBindPath = null
                return@LaunchedEffect
            }
            val loaded = document ?: return@LaunchedEffect
            if (loaded.sourcePath?.equals(path, ignoreCase = true) != true) {
                return@LaunchedEffect
            }
            val sha = loaded.templateSha256 ?: return@LaunchedEffect
            if (loaded.destructiveMarkers.isEmpty() && state.actionsEnabled) {
                // Safe templates keep the one-tap bind; destructive ones wait for the
                // banner below, which shows their markers and acknowledgement.
                pendingBindImage = null
                pendingBindPath = null
                onIntent(
                    UiIntent.RequestBindAutounattend(
                        path,
                        listOf(image),
                        allowDestructiveTemplate = false,
                        expectedTemplateSha256 = sha,
                        overwrite = true,
                    ),
                )
            }
        }
        LaunchedEffect(state.filesPickMode, pickedTemplate, linkTarget) {
            if (state.filesPickMode == null && pickedTemplate == null && linkTarget != null) {
                onIntent(UiIntent.SetWindowsLinkTarget(null))
            }
        }
        SectionCard(
            title = stringResource(R.string.unattend_bindings_title),
            subtitle = stringResource(R.string.unattend_bindings_subtitle),
        ) {
            val bindingImage = pendingBindImage
            val bindingPath = pendingBindPath
            if (bindingImage != null && bindingPath != null) {
                val loadedBinding = document?.takeIf {
                    it.sourcePath?.equals(bindingPath, ignoreCase = true) == true
                }
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (loadedBinding == null) {
                        Text(
                            text = stringResource(R.string.ui_ventoy_bind_waiting, bindingImage),
                            style = MaterialTheme.typography.bodySmall,
                        )
                        TextButton(
                            onClick = {
                                pendingBindImage = null
                                pendingBindPath = null
                            },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) { Text(stringResource(R.string.ui_ventoy_bind_cancel)) }
                    } else {
                        Text(
                            text = stringResource(
                                R.string.ui_ventoy_bind_pending,
                                bindingImage,
                                bindingPath,
                            ),
                            style = MaterialTheme.typography.bodySmall,
                        )
                        loadedBinding.destructiveMarkers.takeIf { it.isNotEmpty() }?.let { markers ->
                            Text(
                                text = stringResource(R.string.unattend_destructive_note),
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.error,
                            )
                            markers.forEach { marker ->
                                Text(
                                    text = marker,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.error,
                                )
                            }
                            Text(
                                text = stringResource(R.string.ui_ventoy_bind_ack_hint),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            TextButton(
                                onClick = {
                                    pendingBindImage = null
                                    pendingBindPath = null
                                },
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) { Text(stringResource(R.string.ui_ventoy_bind_cancel)) }
                            Button(
                                onClick = {
                                    val sha = loadedBinding.templateSha256 ?: return@Button
                                    pendingBindImage = null
                                    pendingBindPath = null
                                    onIntent(
                                        UiIntent.RequestBindAutounattend(
                                            bindingPath,
                                            listOf(bindingImage),
                                            allowDestructiveTemplate =
                                                loadedBinding.destructiveMarkers.isNotEmpty() &&
                                                    destructiveBindAck,
                                            expectedTemplateSha256 = sha,
                                            overwrite = true,
                                        ),
                                    )
                                },
                                enabled = state.actionsEnabled &&
                                    loadedBinding.templateSha256 != null &&
                                    (loadedBinding.destructiveMarkers.isEmpty() ||
                                        destructiveBindAck),
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) { Text(stringResource(R.string.ui_ventoy_bind_action)) }
                        }
                    }
                }
            }
            if (loadedTemplateHasMarkers) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clip(MaterialTheme.shapes.small)
                        .toggleable(
                            value = destructiveBindAck,
                            enabled = state.actionsEnabled,
                            role = Role.Checkbox,
                            onValueChange = { destructiveBindAck = it },
                        )
                        .padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Checkbox(
                        checked = destructiveBindAck,
                        onCheckedChange = null,
                        enabled = state.actionsEnabled,
                    )
                    Text(
                        text = stringResource(R.string.unattend_ack_destructive),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
            val links = state.windowsImageLinks.orEmpty()
            val removeImageDescription = stringResource(R.string.unattend_remove_image)
            val boundPaths = links.map { it.image }.toSet()
            val rows = (links.map { it.image to it.templates.firstOrNull() } +
                state.windowsSelectedImages.filter { it !in boundPaths }.map { it to null })
                .distinctBy { it.first }
            if (rows.isEmpty()) {
                if (candidates?.images.isNullOrEmpty()) {
                    Text(
                        text = stringResource(R.string.unattend_no_images_add_to_ventoy),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                TextButton(
                    onClick = { addImagesOpen = true },
                    enabled = state.actionsEnabled && candidates?.images?.isNotEmpty() == true,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text(stringResource(R.string.unattend_choose_image)) }
            } else {
                rows.take(if (showAllImages) rows.size else 3).forEach { (image, xml) ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = image,
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = xml ?: stringResource(R.string.unattend_xml_not_selected),
                                style = MaterialTheme.typography.labelSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        val chooseXmlDescription = stringResource(R.string.unattend_choose_template)
                        IconButton(
                            onClick = {
                                onIntent(UiIntent.SetWindowsLinkTarget(image))
                                onIntent(UiIntent.BeginFilesPick(FilesPickPurpose.WindowsTemplate, ShellTab.Ventoy, FilesPickTarget.File, initialPath = "/ventoy", expectedIdentity = state.device?.identity, expectedAttachGeneration = state.device?.attachGeneration))
                            },
                            enabled = state.actionsEnabled,
                            modifier = Modifier.semantics {
                                contentDescription = chooseXmlDescription
                            },
                        ) { GlyphIcon(Glyph.File, size = 20.dp) }
                        IconButton(
                            onClick = {
                                if (xml != null) {
                                    onIntent(UiIntent.RequestUnlinkWindowsImages(listOf(image)))
                                } else {
                                    onIntent(UiIntent.ToggleWindowsImage(image))
                                }
                            },
                            enabled = state.actionsEnabled,
                            modifier = Modifier.semantics {
                                contentDescription = removeImageDescription
                            },
                        ) { GlyphIcon(Glyph.Close, size = 20.dp) }
                    }
                }
                if (rows.size > 3) {
                    TextButton(
                        onClick = { showAllImages = !showAllImages },
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(
                            stringResource(
                                if (showAllImages) R.string.unattend_collapse
                                else R.string.unattend_show_all,
                            ),
                        )
                    }
                }
            }
            if (rows.isNotEmpty()) {
                val imagesAvailable = candidates?.images?.isNotEmpty() == true
                Button(
                    onClick = { addImagesOpen = true },
                    enabled = state.actionsEnabled && imagesAvailable,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text(stringResource(R.string.unattend_add_image)) }
                if (!state.actionsEnabled || !imagesAvailable) {
                    Text(
                        text = if (!state.actionsEnabled) {
                            stringResource(R.string.msg_wait_for_operation)
                        } else {
                            stringResource(R.string.unattend_no_images_add_to_ventoy)
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        if (addImagesOpen) {
            var selected by remember(state.windowsSelectedImages) { mutableStateOf(state.windowsSelectedImages.toSet()) }
            ModalBottomSheet(onDismissRequest = { addImagesOpen = false }) {
                Text(
                    text = stringResource(R.string.unattend_choose_image),
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp),
                )
                candidates?.scopeLimitedBy?.let { Text(stringResource(R.string.unattend_scope_limited, it), color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(horizontal = 24.dp)) }
                if (candidates?.truncated == true) Text(stringResource(R.string.unattend_truncated), modifier = Modifier.padding(horizontal = 24.dp))
                candidates?.error?.let { Text(stringResource(R.string.raw_stick_incomplete), color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(horizontal = 24.dp)) }
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 360.dp),
                    contentPadding = PaddingValues(vertical = 4.dp),
                ) {
                    items(
                        items = candidates?.images.orEmpty(),
                        key = { it.imagePath },
                        contentType = { "image" },
                    ) { image ->
                        val selectable = image.problem == null && !image.bound
                        val checked = image.imagePath in selected
                        PopupChoiceBlock(
                            selected = checked,
                            enabled = selectable,
                            role = Role.Checkbox,
                            onClick = {
                                if (selectable) {
                                    selected = if (checked) {
                                        selected - image.imagePath
                                    } else {
                                        selected + image.imagePath
                                    }
                                }
                            },
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Checkbox(checked = checked, onCheckedChange = null, enabled = selectable)
                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .padding(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Text(
                                        text = image.imagePath,
                                        style = MaterialTheme.typography.bodySmall,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    image.problem?.let {
                                        Text(
                                            text = stringResource(bindProblemText(it)),
                                            color = MaterialTheme.colorScheme.error,
                                            style = MaterialTheme.typography.labelSmall,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                Button(
                    onClick = {
                        val old = state.windowsSelectedImages.toSet()
                        (old - selected).forEach { onIntent(UiIntent.ToggleWindowsImage(it)) }
                        (selected - old).forEach { onIntent(UiIntent.ToggleWindowsImage(it)) }
                        addImagesOpen = false
                    },
                    enabled = state.actionsEnabled,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .padding(horizontal = 24.dp, vertical = 16.dp),
                ) { Text(stringResource(R.string.action_confirm)) }
                if (!state.actionsEnabled) {
                    Text(
                        text = stringResource(R.string.msg_wait_for_operation),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 24.dp),
                    )
                }
            }
        }
    }



    // Stick templates browse the shared Files picker: tap marks, explicit button confirms.
    // The reducer atomically consumes filesPickSelections[WindowsTemplate], so this intent
    // carries no path and cannot inject one. Phone flow uses SAF import below; nothing copies here.
    if (templateSourcePrompt) {
        ConfigSourceSheet(
            title = stringResource(R.string.windows_template_choose_source),
            onDismiss = { templateSourcePrompt = false },
            defaultPath = VentoySetup.resolveXmlPath("autounattend.xml"),
            onDefault = {
                templateSourcePrompt = false
                onIntent(UiIntent.SetWindowsLinkTarget(null))
                onIntent(
                    UiIntent.LoadAutounattend(
                        VentoySetup.resolveXmlPath("autounattend.xml"),
                    ),
                )
            },
            stickEnabled = !xmlGone,
            onStick = {
                templateSourcePrompt = false
                onIntent(UiIntent.SetWindowsLinkTarget(null))
                onIntent(UiIntent.BeginFilesPick(
                    purpose = FilesPickPurpose.WindowsTemplate,
                    returnTab = ShellTab.Ventoy,
                    target = FilesPickTarget.File,
                    initialPath = "/ventoy",
                    expectedIdentity = templateSourceIdentity,
                    expectedAttachGeneration = templateSourceGeneration,
                ))
            },
            onPhone = {
                templateSourcePrompt = false
                onIntent(UiIntent.SetWindowsLinkTarget(null))
                onIntent(
                    UiIntent.BeginFilesPick(
                        purpose = FilesPickPurpose.WindowsTemplate,
                        returnTab = ShellTab.Ventoy,
                        target = FilesPickTarget.Folder,
                        initialPath = "/",
                        expectedIdentity = templateSourceIdentity,
                        expectedAttachGeneration = templateSourceGeneration,
                    ),
                )
            },
        )
    }

    if (generateOpen) {
        val generateTarget =
            template
                ?: prospectiveXmlPath
        GenerateDialog(
            template = generateTarget,
            document = document,
            selectedImages = state.windowsSelectedImages,
            actionsEnabled = state.actionsEnabled,
            onGenerate = { params, allowDestructive, sha, chosenName ->
                val directory = template?.substringBeforeLast('/', "/") ?: "/ventoy"
                val chosenPath = "$directory/$chosenName"
                onIntent(UiIntent.RequestGenerateAutounattend(
                    xmlName = chosenPath,
                    params = params,
                    imagePaths = state.windowsSelectedImages,
                    overwriteXml = template != null && document != null,
                    allowDestructiveTemplate = allowDestructive,
                    expectedTemplateSha256 = sha,
                    renameFromXmlName = template?.takeUnless { it == chosenPath },
                ))
                generateOpen = false
            },
            onDismiss = { generateOpen = false },
        )
    }

    if (xmlEditorOpen && template != null && document?.sourceText != null) {
        AutounattendRawEditorDialog(
            template = template,
            document = document,
            device = state.device,
            actionsEnabled = state.actionsEnabled,
            onIntent = onIntent,
            onCancel = { xmlEditorOpen = false },
        )
    }
}

/**
 * Global `control` entries. The file can be Ventoy's own `/ventoy/ventoy.json`, another file
 * on the stick (chosen through the shared Files picker), or a phone document chosen with
 * OpenDocument. Missing, empty, and unreadable stay distinct; known keys are toggles, other
 * keys stay editable as key/value, and every edit is staged until Update or the confirmed
 * install/update writes the default file.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun GlobalSettingsCard(
    state: AppUiState,
    onIntent: (UiIntent) -> Unit,
    onPickVentoySettingsFile: () -> Unit,
) {
    // Detached stick hides USB-gated rows; help stays mounted.
    val settingsGone = isUsbDetached(state.presence)
    var sourceMenuOpen by rememberSaveable { mutableStateOf(false) }
    var editorOpen by rememberSaveable { mutableStateOf(false) }
    var editorBaseline by remember { mutableStateOf<List<VentoyControlSetting>?>(null) }
    LaunchedEffect(state.operation?.state, state.operation?.title) {
        if (editorOpen && state.operation?.title == OperationTitle.SetVentoyGlobalSetting && state.operation?.state == OperationState.Completed) {
            editorOpen = false
            editorBaseline = null
        }
    }
    LaunchedEffect(state.device?.identity, state.device?.attachGeneration) {
        sourceMenuOpen = false
        editorOpen = false
        editorBaseline = null
    }
    // unrelated selection cannot re-apply here.
    LaunchedEffect(state.filesPickSelections) {
        val picked = state.filesPickSelections[FilesPickPurpose.VentoyConfig] ?: return@LaunchedEffect
        if (picked.purpose != FilesPickPurpose.VentoyConfig || picked.isDirectory) {
            return@LaunchedEffect
        }
        onIntent(
            UiIntent.SelectVentoySettingsUsbFile(
                path = picked.path,
                identity = picked.identity,
                attachGeneration = picked.attachGeneration,
                partitionId = picked.partitionId,
                partitionStartLba = picked.startLba,
                partitionSectorCount = picked.sectorCount,
            ),
        )
        onIntent(UiIntent.ClearFilesPickSelection(FilesPickPurpose.VentoyConfig))
    }
    SectionCard(
        title = stringResource(R.string.settings_title),
        trailing = {
            InfoHelpButton(
                infoTitle = stringResource(R.string.settings_help_title),
                infoText = stringResource(R.string.wave4_settings_help_body),
            )
        },
    ) {
        val source = state.ventoySettingsSource
        val customPath = !source.isDefaultPath()
        val settings = state.ventoyGlobalSettings
        val pending = state.pendingVentoyControls
        val sourceLoading = state.ventoySettingsSourceLoading
        // Only staged rows are a change. A whole-file import is not staged: once Write
        // succeeds the badge must clear, so a present source file never counts.
        val importedFileReady =
            customPath &&
                (settings is VentoyGlobalSettings.Present || settings is VentoyGlobalSettings.Empty)
        ConfigFileStatusRow(
            pathLabel = source.label(),
            dimmedPath = !customPath,
            showChanged = pending.isNotEmpty(),
            onReset = if (customPath) {
                { onIntent(UiIntent.UseDefaultVentoySettingsFile) }
            } else {
                null
            },
            resetEnabled = state.actionsEnabled && !sourceLoading,
            // The picker also offers a phone document, which is read via SAF and needs no
            // stick; only USB writes need the attachment. A present but Busy stick keeps
            // the reducer guard and the icon disabled.
            onPick = { sourceMenuOpen = true },
            pickEnabled = (state.actionsEnabled && !sourceLoading) || settingsGone,
            pickLabel = stringResource(R.string.ventoy_pick_settings_file_cd),
        )
        if (sourceLoading) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    strokeWidth = 2.dp,
                )
                Text(
                    text = stringResource(R.string.settings_source_status_reading),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        // A chosen phone/USB file is a whole-document import. Make that action explicit
        // instead of hiding it behind the editor's Save.
        if (customPath && importedFileReady && !settingsGone) {
            FilledTonalButton(
                onClick = { onIntent(UiIntent.RequestApplyVentoyControls) },
                enabled = state.actionsEnabled && !sourceLoading,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
            ) {
                Text(
                    stringResource(R.string.ui_ventoy_import_copy_action),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (settings is VentoyGlobalSettings.Missing && source.isDefaultPath()) {
            Text(
                text = stringResource(R.string.redesign_ventoy_settings_missing),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (settings is VentoyGlobalSettings.ReadError) {
            Surface(
                shape = MaterialTheme.shapes.small,
                color = MaterialTheme.colorScheme.errorContainer,
                contentColor = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = stringResource(
                            when {
                                settings.damagedLayout -> R.string.settings_damaged_layout
                                customPath -> R.string.settings_source_status_error
                                else -> R.string.settings_read_error
                            },
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    if (!settings.damagedLayout) {
                        Text(
                            text = normalizeProviderText(settings.message),
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                    if (!settingsGone) {
                        TextButton(
                            onClick = { onIntent(UiIntent.LoadVentoyGlobalSettings) },
                            enabled = state.actionsEnabled && !sourceLoading,
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.settings_retry),
                                color = MaterialTheme.colorScheme.onErrorContainer,
                            )
                        }
                    }
                }
            }
        }
        StagedControlsHints(state = state)
        if (pending.isNotEmpty()) {
            CompactStagedControls(
                pending = pending,
                onDiscard = { controlKey -> onIntent(UiIntent.DiscardStagedVentoyControl(controlKey)) },
            )
        }
        if (!settingsGone) {
            val editorEnabled = state.actionsEnabled && settings != null && !sourceLoading
            Button(
                onClick = {
                    editorBaseline = state.pendingVentoyControls
                    editorOpen = true
                },
                enabled = editorEnabled,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
            ) {
                GlyphIcon(glyph = Glyph.Pencil, size = 18.dp)
                Text(
                    text = stringResource(R.string.redesign_ventoy_editor_open),
                    maxLines = 2,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(start = 8.dp),
                )
            }
            if (!editorEnabled) {
                Text(
                    text = when {
                        sourceLoading -> stringResource(R.string.settings_source_status_reading)
                        settings == null -> stringResource(R.string.settings_not_loaded)
                        else -> stringResource(R.string.msg_wait_for_operation)
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            val fileEntries = (settings as? VentoyGlobalSettings.Present)?.entries.orEmpty()
            if (fileEntries.isNotEmpty()) {
                VentoyFileSettingsPreview(fileEntries)
            }
        }
        if (editorOpen) {
            GlobalSettingsEditorDialog(
                state = state,
                baseline = editorBaseline.orEmpty(),
                onIntent = onIntent,
                onCancel = {
                    editorBaseline?.let { onIntent(UiIntent.RestoreVentoyControls(it)) }
                    editorOpen = false
                    editorBaseline = null
                },
                onApplied = {
                    // Staged successfully; keep pending and drop the cancel baseline.
                    editorOpen = false
                    editorBaseline = null
                    // The reducer freezes this exact plan; the host asks to write it.
                    onIntent(UiIntent.RequestApplyVentoyControls)
                },
            )
        }
    }
    if (sourceMenuOpen) {
        ConfigSourceSheet(
            title = stringResource(R.string.settings_source_choose),
            onDismiss = { sourceMenuOpen = false },
            defaultPath = usb.ventoy.DEFAULT_VENTOY_CONFIG_PATH,
            onDefault = {
                sourceMenuOpen = false
                onIntent(UiIntent.UseDefaultVentoySettingsFile)
            },
            stickEnabled = !settingsGone,
            onStick = {
                sourceMenuOpen = false
                onIntent(UiIntent.BeginFilesPick(FilesPickPurpose.VentoyConfig, ShellTab.Ventoy, FilesPickTarget.File, initialPath = "/ventoy"))
            },
            onPhone = {
                sourceMenuOpen = false
                onPickVentoySettingsFile()
            },
        )
    }
}

/** Immutable snapshot used for dirty checks and the final commit payload. */
private data class EditorPairDraft(
    val id: String,
    val originalKey: String?,
    val key: String,
    val originalValue: String,
    val value: String,
)

/**
 * One editable key/value row. The row owns its text as snapshot state so typing only
 * invalidates the row (and the small derived counters), never the whole editor dialog.
 */
@Stable
private class EditorDraftRow(
    val id: String,
    val originalKey: String?,
    initialKey: String,
    val originalValue: String,
    initialValue: String,
) {
    var key by mutableStateOf(initialKey)
    var value by mutableStateOf(initialValue)

    val changed: Boolean
        get() = originalKey == null || key != originalKey || value != originalValue

    fun snapshot(): EditorPairDraft =
        EditorPairDraft(id, originalKey, key, originalValue, value)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun GlobalSettingsEditorDialog(
    state: AppUiState,
    baseline: List<VentoyControlSetting>,
    onIntent: (UiIntent) -> Unit,
    onCancel: () -> Unit,
    onApplied: () -> Unit,
) {
    val entries = (state.ventoyGlobalSettings as? VentoyGlobalSettings.Present)?.entries.orEmpty()
    var applyProblem by remember { mutableStateOf<String?>(null) }
    var customAddOpen by rememberSaveable { mutableStateOf(false) }
    var customKey by rememberSaveable { mutableStateOf("") }
    var customValue by rememberSaveable { mutableStateOf("") }
    var customProblem by remember { mutableStateOf<String?>(null) }
    var officialPickerOpen by rememberSaveable { mutableStateOf(false) }
    var discardConfirm by rememberSaveable { mutableStateOf(false) }
    val applyProblemRequester = remember { BringIntoViewRequester() }
    val customProblemRequester = remember { BringIntoViewRequester() }
    LaunchedEffect(applyProblem) {
        if (applyProblem != null) applyProblemRequester.bringIntoView()
    }
    LaunchedEffect(customProblem) {
        if (customProblem != null) customProblemRequester.bringIntoView()
    }
    // Pending changes seed a new dialog session, but must not reset local rows while editing.
    val rows = remember(entries) {
        mutableStateListOf<EditorDraftRow>().apply {
            val firstIndexByKey = HashMap<String, Int>(entries.size)
            entries.forEachIndexed { index, entry ->
                if (entry.key !in firstIndexByKey) firstIndexByKey[entry.key] = index
            }
            entries.forEachIndexed { index, entry ->
                if (VentoyControlCatalog.known(entry.key) == null ||
                    firstIndexByKey[entry.key] != index
                ) add(EditorDraftRow("entry:$index", entry.key, entry.key, entry.rawValue, entry.rawValue))
            }
            state.pendingVentoyControls.forEach { pending ->
                if (VentoyControlCatalog.known(pending.key) != null) return@forEach
                val existing = firstOrNull { it.key == pending.key && it.originalKey != null }
                if (pending.value == null) {
                    removeAll { it.originalKey == pending.key }
                } else if (existing != null) {
                    existing.value = pending.value
                } else {
                    add(EditorDraftRow("pending:${pending.key}", null, pending.key, "", pending.value))
                }
            }
        }
    }
    // Snapshot of the rows this session opened with; edits past it need a discard warning.
    val initialDrafts = remember(rows) { rows.map { it.snapshot() } }
    fun normalizedControls(controls: List<VentoyControlSetting>): List<Pair<String, String?>> =
        controls.map { it.key to it.value }.sortedWith(compareBy({ it.first }, { it.second }))
    fun requestClose() {
        val controlsDirty =
            normalizedControls(state.pendingVentoyControls) != normalizedControls(baseline)
        val currentDrafts = rows.map { it.snapshot() }
        if (controlsDirty || currentDrafts != initialDrafts ||
            customKey.isNotBlank() || customValue.isNotBlank()
        ) {
            discardConfirm = true
        } else {
            onCancel()
        }
    }
    // MD3 full-screen dialog: single TopAppBar (X/title/Save), no bottom duplicate footer.
    // Backend/commit path untouched: save lambda identical to old Apply footer.
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val listState = rememberLazyListState()
    fun commitDrafts() {
        val drafts = rows.map { it.snapshot() }
        val rawOriginalCounts = entries.groupingBy { it.key }.eachCount()
        val duplicateOriginalCounts = rawOriginalCounts.filterValues { it > 1 }
        val draftOriginalCounts = drafts.mapNotNull { it.originalKey }.groupingBy { it }.eachCount()
        val rawOriginalKeys = rawOriginalCounts.keys.filter { key ->
            VentoyControlCatalog.known(key) == null || rawOriginalCounts[key]!! > 1
        }.toSet()
        val blankNewKey = drafts.any { it.originalKey == null && it.key.isBlank() && it.value.isNotEmpty() }
        val blankExistingKey = drafts.any { it.originalKey != null && it.key.isBlank() }
        val rawSettings = drafts
            .filter { it.originalKey == null || it.key != it.originalKey || it.value != it.originalValue }
            .filter { it.key.isNotBlank() }
            .map { VentoyControlSetting(it.key, it.value) }
        val renamedOrDeleted = (rawOriginalKeys - drafts.mapNotNull { it.originalKey }.toSet()) +
            drafts.mapNotNull { draft -> draft.originalKey?.takeIf { draft.key.isNotBlank() && it != draft.key } }
        val knownSettings = VentoyControlCatalog.known.mapNotNull { known ->
            state.pendingVentoyControls.firstOrNull { it.key == known.key && it.value != null }
        }
        val knownRemoved = state.pendingVentoyControls
            .filter { it.value == null && VentoyControlCatalog.known(it.key) != null }
            .map { it.key }
            .toSet()
        // Pending-only custom rows (originalKey=null when seeded) that the user deleted from
        // the editor must be erased from staging, not resurrected by merge and not written as
        // stick removals (they never existed on the source file).
        val draftKeys = drafts.map { it.key }.filter { it.isNotBlank() }.toSet()
        val discardedPendingUnknown = state.pendingVentoyControls
            .asSequence()
            .filter { pending ->
                pending.value != null &&
                    VentoyControlCatalog.known(pending.key) == null &&
                    pending.key !in draftKeys &&
                    entries.none { it.key == pending.key }
            }
            .map { it.key }
            .toSet()
        val settings = rawSettings + knownSettings
        val duplicateKeys = duplicateOriginalCounts.keys.filter { key ->
            val expectedDraftCount = duplicateOriginalCounts[key]!! -
                (if (VentoyControlCatalog.known(key) != null) 1 else 0)
            expectedDraftCount != (draftOriginalCounts[key] ?: 0) ||
                renamedOrDeleted.contains(key) ||
                knownRemoved.contains(key) ||
                settings.any { it.key == key }
        }.toSet()
        val merged = (renamedOrDeleted + knownRemoved).map { VentoyControlSetting(it, null) } + settings
        val validation = when {
            blankExistingKey || blankNewKey ->
                context.resources.controlIssueText(VentoyControlCatalog.Issue.EmptyKey)
            duplicateKeys.isNotEmpty() ->
                context.resources.getString(
                    R.string.settings_problem_duplicate_keys,
                    duplicateKeys.joinToString(),
                )
            else -> VentoyControlCatalog.issue(merged)?.let {
                context.resources.controlIssueText(it)
            }
        }
        if (validation != null) {
            applyProblem = validation
        } else if (state.ventoySettingsSource.isDefaultPath() &&
            settings.isEmpty() &&
            renamedOrDeleted.isEmpty() &&
            knownRemoved.isEmpty() &&
            discardedPendingUnknown.isEmpty()
        ) {
            applyProblem = context.resources.getString(R.string.settings_problem_no_changes)
        } else {
            applyProblem = null
            // Stage only: the parked write confirmation asks before anything reaches the stick.
            // Writing here would empty pending before the confirmation could render it.
            onIntent(
                UiIntent.CommitVentoyControls(
                    removedKeys = renamedOrDeleted + knownRemoved,
                    settings = settings,
                    duplicateKeys = duplicateKeys,
                    discardedKeys = discardedPendingUnknown,
                ),
            )
            onApplied()
        }
    }
    val closeLabel = stringResource(R.string.action_close)
    // Compact count of staged known switches plus local row edits/deletions.
    val pendingKnownCount = state.pendingVentoyControls.count {
        VentoyControlCatalog.known(it.key) != null
    }
    // Derived counters notify only when the number changes, not on every keystroke.
    val changedDraftCount by remember(rows) {
        derivedStateOf { rows.count { it.changed } }
    }
    val initialOriginalKeys = remember(initialDrafts) {
        initialDrafts.mapNotNull { it.originalKey }
    }
    val deletedDraftCount by remember(rows, initialOriginalKeys) {
        derivedStateOf {
            initialOriginalKeys.count { key -> rows.none { it.originalKey == key } }
        }
    }
    val changedCount = pendingKnownCount + changedDraftCount + deletedDraftCount
    // The editor only stages rows: this action opens the single write confirmation.
    val applyLabel = stringResource(
        R.string.redesign_ventoy_settings_apply_count,
        changedCount,
    )
    val officialKeySet = remember(state.ventoyControlKeyCatalog) {
        state.ventoyControlKeyCatalog?.keys?.map { it.key }?.toSet().orEmpty()
    }
    // Keyed on values, not on whole lists: editing a value does not rebuild either list.
    val officialRows by remember(rows, officialKeySet) {
        derivedStateOf { rows.filter { it.key in officialKeySet } }
    }
    val customRows by remember(rows, officialKeySet) {
        derivedStateOf { rows.filter { it.key !in officialKeySet } }
    }
    // First occurrence per key, matching the previous firstOrNull scan without rescanning
    // the full file/pending lists inside every known-control row.
    val entryByKey = remember(entries) {
        val map = HashMap<String, VentoySetting>(entries.size)
        entries.forEach { entry -> if (entry.key !in map) map[entry.key] = entry }
        map
    }
    val pendingByKey = remember(state.pendingVentoyControls) {
        val pendingList = state.pendingVentoyControls
        val map = HashMap<String, VentoyControlSetting>(pendingList.size)
        pendingList.forEach { setting -> if (setting.key !in map) map[setting.key] = setting }
        map
    }
    val deleteRow: (EditorDraftRow) -> Unit = remember(rows) {
        { row -> rows.remove(row) }
    }
    BasicAlertDialog(
        onDismissRequest = { requestClose() },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            shape = RectangleShape,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 6.dp,
        ) {
            Scaffold(
                topBar = {
                    Column {
                    TopAppBar(
                        expandedHeight = adaptiveTopAppBarHeight(),
                        title = {
                            Text(
                                text = stringResource(R.string.settings_editor_title),
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        },
                        navigationIcon = {
                            IconButton(
                                onClick = { requestClose() },
                                modifier = Modifier.semantics { contentDescription = closeLabel },
                            ) { GlyphIcon(Glyph.Close) }
                        },
                        actions = {
                            TextButton(
                                onClick = ::commitDrafts,
                                enabled = state.actionsEnabled,
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Text(applyLabel)
                            }
                        },
                        colors = TopAppBarDefaults.topAppBarColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        ),
                    )
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    }
                },
            ) { inner ->
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(inner)
                        .imePadding(),
                    contentAlignment = Alignment.TopCenter,
                ) {
                Column(
                    modifier = Modifier
                        .fillMaxHeight()
                        .widthIn(max = 840.dp)
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    applyProblem?.let {
                        Surface(
                            shape = MaterialTheme.shapes.small,
                            color = MaterialTheme.colorScheme.errorContainer,
                            contentColor = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier
                                .fillMaxWidth()
                                .bringIntoViewRequester(applyProblemRequester)
                                // A validation failure appears without a tap: announce it.
                                .semantics { liveRegion = LiveRegionMode.Polite },
                        ) {
                            Text(
                                text = it,
                                style = MaterialTheme.typography.labelSmall,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            )
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.polish3_editor_staged_note),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                        if (changedCount > 0) {
                            Badge(
                                text = stringResource(R.string.redesign_ventoy_editor_changes, changedCount),
                                container = MaterialTheme.colorScheme.primaryContainer,
                                content = MaterialTheme.colorScheme.onPrimaryContainer,
                            )
                        }
                    }
                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .weight(1f, fill = true)
                            .fillMaxWidth(),
                        contentPadding = PaddingValues(vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        item(key = "known-section") {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(
                                    text = stringResource(R.string.wave4_win11_section),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Surface(
                                    shape = MaterialTheme.shapes.medium,
                                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 12.dp, vertical = 4.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        VentoyControlCatalog.known.forEach { known ->
                                            key(known.key) {
                                                KnownControlRow(
                                                    known = known,
                                                    onDisk = entryByKey[known.key],
                                                    staged = pendingByKey[known.key],
                                                    actionsEnabled = state.actionsEnabled,
                                                    onIntent = onIntent,
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        item(key = "official-title") {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    text = stringResource(R.string.wave4_official_section),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    text = stringResource(R.string.wave4_official_section_hint),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                if (officialRows.isEmpty()) {
                                    Text(
                                        text = stringResource(R.string.redesign_ventoy_official_empty),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                        items(
                            items = officialRows,
                            key = { "official:${it.id}" },
                            contentType = { "official-control" },
                        ) { row ->
                            EditablePairRow(
                                row = row,
                                actionsEnabled = state.actionsEnabled,
                                onDelete = deleteRow,
                                keyReadOnly = true,
                                description = ventoyKeyShortDescription(row.key),
                            )
                        }
                        item(key = "official-add") {
                            FilledTonalButton(
                                onClick = { officialPickerOpen = true },
                                enabled = state.actionsEnabled,
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Text(stringResource(R.string.wave4_add_official))
                            }
                        }

                        item(key = "custom-title") {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    text = stringResource(R.string.wave4_custom_section),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    text = stringResource(R.string.wave4_custom_section_hint),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                if (customRows.isEmpty() && !customAddOpen) {
                                    Text(
                                        text = stringResource(R.string.redesign_ventoy_custom_empty),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                        items(
                            items = customRows,
                            key = { "custom:${it.id}" },
                            contentType = { "custom-control" },
                        ) { row ->
                            EditablePairRow(
                                row = row,
                                actionsEnabled = state.actionsEnabled,
                                onDelete = deleteRow,
                            )
                        }
                        item(key = "custom-add") {
                        if (customAddOpen) {
                            val existingKeys = rows.map { it.key }.filter { it.isNotBlank() }.toSet() +
                                VentoyControlCatalog.known.map { it.key }.toSet() +
                                state.ventoyControlKeyCatalog?.keys?.map { it.key }.orEmpty().toSet()
                            OutlinedTextField(
                                value = customKey,
                                onValueChange = {
                                    customKey = it
                                    customProblem = null
                                },
                                label = { Text(stringResource(R.string.settings_key_label)) },
                                supportingText = if (customKey.isBlank()) {
                                    { Text(stringResource(R.string.settings_problem_key_empty)) }
                                } else {
                                    null
                                },
                                singleLine = true,
                                enabled = state.actionsEnabled,
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                                modifier = Modifier.fillMaxWidth(),
                            )
                            OutlinedTextField(
                                value = customValue,
                                onValueChange = {
                                    customValue = it
                                    customProblem = null
                                },
                                label = { Text(stringResource(R.string.settings_value_label)) },
                                singleLine = true,
                                enabled = state.actionsEnabled,
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                                keyboardActions = KeyboardActions(
                                    onDone = { focusManager.clearFocus() },
                                ),
                                modifier = Modifier.fillMaxWidth(),
                            )
                            customProblem?.let {
                                Text(
                                    text = it,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.error,
                                    modifier = Modifier
                                        .bringIntoViewRequester(customProblemRequester)
                                        .semantics { liveRegion = LiveRegionMode.Polite },
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End,
                            ) {
                                TextButton(
                                    onClick = {
                                        customAddOpen = false
                                        customKey = ""
                                        customValue = ""
                                        customProblem = null
                                    },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) {
                                    Text(stringResource(R.string.action_cancel))
                                }
                                TextButton(
                                    onClick = {
                                        val trimmed = customKey.trim()
                                        val issue = VentoyControlCatalog.keyIssue(trimmed)
                                            ?: VentoyControlCatalog.valueIssue(trimmed, customValue)
                                        customProblem = when {
                                            issue != null -> context.resources.controlIssueText(issue)
                                            trimmed in existingKeys -> context.resources.getString(
                                                R.string.settings_problem_duplicate_key,
                                                trimmed,
                                            )
                                            else -> null
                                        }
                                        if (customProblem == null) {
                                            rows.add(
                                                EditorDraftRow(
                                                    "new:${rows.size}:$trimmed",
                                                    null,
                                                    trimmed,
                                                    "",
                                                    customValue,
                                                ),
                                            )
                                            customAddOpen = false
                                            customKey = ""
                                            customValue = ""
                                        }
                                    },
                                    enabled = state.actionsEnabled && customKey.isNotBlank(),
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) {
                                    Text(stringResource(R.string.wave4_add_param_confirm))
                                }
                            }
                        } else {
                            TextButton(
                                onClick = { customAddOpen = true },
                                enabled = state.actionsEnabled,
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Text(stringResource(R.string.polish3_add_custom))
                            }
                        }
                        }
                    }
                }
                }
            }
        }
    }
    if (discardConfirm) {
        AppAlertDialog(
            onDismissRequest = { discardConfirm = false },
            title = { Text(stringResource(R.string.editor_discard_title)) },
            text = { Text(stringResource(R.string.editor_discard_body)) },
            confirmButton = {
                AppDialogActionButton(
                    text = stringResource(R.string.editor_discard_confirm),
                    onClick = {
                        discardConfirm = false
                        onCancel()
                    },
                    destructive = true,
                )
            },
            dismissButton = {
                AppDialogActionButton(
                    text = stringResource(R.string.editor_discard_stay),
                    onClick = { discardConfirm = false },
                )
            },
        )
    }
    val existingKeySet = remember(rows) {
        rows.map { it.key }.filter { it.isNotBlank() }.toSet()
    }
    val standardKeySet = remember { VentoyControlCatalog.known.map { it.key }.toSet() }
    if (officialPickerOpen) {
        OfficialControlKeyPickerDialog(
            state = state,
            existingKeys = existingKeySet,
            standardKeys = standardKeySet,
            onIntent = onIntent,
            onAdd = { pairs ->
                rows.addAll(
                    pairs.map { (key, value) ->
                        EditorDraftRow("official:${rows.size}:$key", null, key, "", value)
                    },
                )
            },
            onDismiss = { officialPickerOpen = false },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AutounattendRawEditorDialog(
    template: String,
    document: AutounattendDocument,
    device: DeviceIdentity?,
    actionsEnabled: Boolean,
    onIntent: (UiIntent) -> Unit,
    onCancel: () -> Unit,
) {
    val sourceText = requireNotNull(document.sourceText)
    val focusManager = LocalFocusManager.current
    var xmlName by rememberSaveable(template) { mutableStateOf(template.substringAfterLast('/')) }
    // Drafts near the 2 MiB template cap must not enter the saved-state Bundle
    // (TransactionTooLargeException): oversized drafts restore from the source.
    val draftSaver = Saver<String, String>(
        save = { value -> value.takeIf { it.length <= 512 * 1024 } ?: "" },
        restore = { saved -> saved.ifEmpty { sourceText } },
    )
    var draft by rememberSaveable(sourceText, stateSaver = draftSaver) { mutableStateOf(sourceText) }
    var applyProblem by remember { mutableStateOf<String?>(null) }
    var destructiveAck by rememberSaveable(document.templateSha256) { mutableStateOf(false) }
    var discardConfirm by rememberSaveable { mutableStateOf(false) }
    val sourceCharset = remember(document.sourceCharsetName) {
        runCatching { document.sourceCharsetName?.let(Charset::forName) }.getOrNull()
            ?: StandardCharsets.UTF_8
    }
    val markers by produceState(emptyList<String>(), draft, sourceCharset, document.sourceBom) {
        delay(300)
        value = withContext(Dispatchers.Default) {
            runCatching {
                WindowsTemplate.inspect(
                    XmlText.encode(draft, sourceCharset, document.sourceBom),
                    requireUnattendRoot = true,
                ).destructiveMarkers
            }.getOrDefault(emptyList())
        }
    }
    val invalidMessage = stringResource(R.string.unattend_editor_invalid)
    val destructiveAckRequired = stringResource(R.string.unattend_editor_destructive_ack)
    val xmlFieldDescription = stringResource(R.string.unattend_editor_title)
    val closeLabel = stringResource(R.string.action_cancel)
    val saveLabel = stringResource(R.string.settings_save)
    val invalidNameMessage = stringResource(R.string.unattend_xml_name_invalid)
    fun commitDraft() {
        if (xmlName.isBlank() || !xmlName.endsWith(".xml", true) || '/' in xmlName || ".." in xmlName) {
            applyProblem = invalidNameMessage
            return
        }
        val charset = runCatching {
            document.sourceCharsetName?.let(Charset::forName)
        }.getOrNull() ?: StandardCharsets.UTF_8
        val encoded = runCatching {
            XmlText.encode(draft, charset, document.sourceBom)
        }.getOrElse {
            applyProblem = invalidMessage
            return
        }
        val inspection = runCatching {
            WindowsTemplate.inspect(encoded, requireUnattendRoot = true)
        }.getOrElse {
            applyProblem = invalidMessage
            return
        }
        val needsDestructive =
            inspection.destructiveMarkers.isNotEmpty() ||
                document.destructiveMarkers.isNotEmpty()
        if (needsDestructive && !destructiveAck) {
            applyProblem = destructiveAckRequired
            return
        }
        applyProblem = null
        onIntent(
            UiIntent.RequestWriteAutounattendRaw(
                xmlName = template.substringBeforeLast('/', "/") + "/" + xmlName,
                rawBytes = encoded,
                overwriteXml = true,
                allowDestructiveTemplate = needsDestructive && destructiveAck,
                expectedTemplateSha256 = document.templateSha256,
                identity = device?.identity,
                attachGeneration = device?.attachGeneration ?: 0L,
                renameFromXmlName = template,
            ),
        )
    }
    fun requestClose() {
        if (draft != sourceText || xmlName != template.substringAfterLast('/')) {
            discardConfirm = true
        } else {
            onCancel()
        }
    }
    BasicAlertDialog(
        onDismissRequest = { requestClose() },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            shape = RectangleShape,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 6.dp,
        ) {
            Scaffold(
                topBar = {
                    Column {
                    TopAppBar(
                        expandedHeight = adaptiveTopAppBarHeight(),
                        title = {
                            Text(
                                text = stringResource(R.string.unattend_editor_title),
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        },
                        navigationIcon = {
                            IconButton(
                                onClick = { requestClose() },
                                modifier = Modifier.semantics { contentDescription = closeLabel },
                            ) { GlyphIcon(Glyph.Close) }
                        },
                        actions = {
                            TextButton(
                                onClick = ::commitDraft,
                                enabled = actionsEnabled,
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Text(saveLabel)
                            }
                        },
                        colors = TopAppBarDefaults.topAppBarColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        ),
                    )
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    }
                },
            ) { inner ->
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(inner)
                        .imePadding(),
                    contentAlignment = Alignment.TopCenter,
                ) {
                Column(
                    modifier = Modifier
                        .fillMaxHeight()
                        .widthIn(max = 840.dp)
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        stringResource(R.string.unattend_editor_help),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (!actionsEnabled) {
                        Text(
                            text = stringResource(R.string.msg_wait_for_operation),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    OutlinedTextField(
                        value = xmlName,
                        onValueChange = { xmlName = it },
                        label = { Text(stringResource(R.string.unattend_xml_name)) },
                        singleLine = true,
                        enabled = actionsEnabled,
                        isError = xmlName.isBlank() || !xmlName.endsWith(".xml", true) ||
                            '/' in xmlName || ".." in xmlName,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus() }),
                        modifier = Modifier.fillMaxWidth(),
                    )
                applyProblem?.let {
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier
                            .fillMaxWidth()
                            .semantics { liveRegion = LiveRegionMode.Polite },
                    ) {
                        Text(
                            text = it,
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        )
                    }
                }
                OutlinedTextField(
                    value = draft,
                    onValueChange = {
                        draft = it
                        applyProblem = null
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .semantics { contentDescription = xmlFieldDescription },
                    enabled = actionsEnabled,
                    textStyle = MaterialTheme.typography.bodySmall.copy(
                        fontFamily = FontFamily.Monospace,
                    ),
                )
                if (markers.isNotEmpty() || document.destructiveMarkers.isNotEmpty()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clip(MaterialTheme.shapes.small)
                            .toggleable(
                                value = destructiveAck,
                                enabled = actionsEnabled,
                                role = Role.Checkbox,
                                onValueChange = { destructiveAck = it },
                            ),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Checkbox(
                            checked = destructiveAck,
                            onCheckedChange = null,
                            enabled = actionsEnabled,
                        )
                        Text(
                            text = stringResource(R.string.unattend_editor_destructive_ack),
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
                }
            }
        }
    }
}
    if (discardConfirm) {
        AppAlertDialog(
            onDismissRequest = { discardConfirm = false },
            title = { Text(stringResource(R.string.editor_discard_title)) },
            text = { Text(stringResource(R.string.editor_discard_body)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        discardConfirm = false
                        onCancel()
                    },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text(stringResource(R.string.editor_discard_confirm)) }
            },
            dismissButton = {
                TextButton(
                    onClick = { discardConfirm = false },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text(stringResource(R.string.editor_discard_stay)) }
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EditablePairRow(
    row: EditorDraftRow,
    actionsEnabled: Boolean,
    onDelete: (EditorDraftRow) -> Unit,
    keyReadOnly: Boolean = false,
    description: String? = null,
) {
    val deleteLabel = stringResource(R.string.settings_delete_row)
    val currentActionsEnabled by rememberUpdatedState(actionsEnabled)
    val currentOnDelete by rememberUpdatedState(onDelete)
    val changed = row.changed
    val dismissState = rememberSwipeToDismissBoxState(
        confirmValueChange = { value ->
            if (value == SwipeToDismissBoxValue.EndToStart && currentActionsEnabled) {
                currentOnDelete(row)
                true
            } else {
                false
            }
        },
    )
    SwipeToDismissBox(
        state = dismissState,
        enableDismissFromStartToEnd = false,
        enableDismissFromEndToStart = actionsEnabled,
        backgroundContent = {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .padding(horizontal = 8.dp),
                contentAlignment = Alignment.CenterEnd,
            ) {
                GlyphIcon(
                    Glyph.Trash,
                    size = 22.dp,
                    tint = MaterialTheme.colorScheme.error,
                )
            }
        },
    ) {
        Surface(
            shape = MaterialTheme.shapes.small,
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (description != null || changed) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = description.orEmpty(),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        if (changed) {
                            Badge(
                                text = stringResource(R.string.wave4_changed_badge),
                                container = MaterialTheme.colorScheme.primaryContainer,
                                content = MaterialTheme.colorScheme.onPrimaryContainer,
                            )
                        }
                    }
                }
                // Stack key and value so each keeps full width on phones and at large
                // font scales; the delete affordance stays anchored to its row.
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 2.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        val keyFieldLabel = stringResource(R.string.settings_key_label)
                        val keyFieldA11y = stringResource(
                            R.string.ui_polish7_key_field_a11y,
                            keyFieldLabel,
                            row.key,
                        )
                        if (keyReadOnly) {
                            Text(
                                text = row.key,
                                style = MaterialTheme.typography.bodySmall.copy(
                                    fontFamily = FontFamily.Monospace,
                                ),
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .weight(1f)
                                    .semantics {
                                        contentDescription = keyFieldA11y
                                    },
                            )
                        } else {
                            OutlinedTextField(
                                value = row.key,
                                onValueChange = { row.key = it },
                                label = { Text(keyFieldLabel) },
                                singleLine = true,
                                enabled = actionsEnabled,
                                textStyle = MaterialTheme.typography.bodySmall.copy(
                                    fontFamily = FontFamily.Monospace,
                                ),
                                modifier = Modifier
                                    .weight(1f)
                                    .semantics { contentDescription = keyFieldLabel },
                            )
                        }
                        // Explicit delete affordance — swipe alone is not enough for a11y.
                        IconButton(
                            onClick = { currentOnDelete(row) },
                            enabled = actionsEnabled,
                            modifier = Modifier
                                .size(48.dp)
                                .semantics { contentDescription = deleteLabel },
                        ) { GlyphIcon(Glyph.Trash, size = 18.dp) }
                    }
                    val valueFieldLabel = stringResource(R.string.settings_value_label)
                    OutlinedTextField(
                        value = row.value,
                        onValueChange = { row.value = it },
                        label = { Text(valueFieldLabel) },
                        singleLine = true,
                        enabled = actionsEnabled,
                        textStyle = MaterialTheme.typography.bodySmall.copy(
                            fontFamily = FontFamily.Monospace,
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .semantics { contentDescription = valueFieldLabel },
                    )
                }
            }
        }
    }
}

/** Short, localized semantics for every key bundled with the pinned Ventoy release. */
private fun ventoyKeyDescriptionRes(key: String): Int? =
    when (key) {
        "VTOY_MENU_LANGUAGE" -> R.string.ventoy_key_menu_language
        "VTOY_DEFAULT_SEARCH_ROOT" -> R.string.ventoy_key_default_search_root
        "VTOY_SECURE_BOOT_POLICY" -> R.string.ventoy_key_secure_boot_policy
        "VTOY_WIN_UEFI_RES_LOCK" -> R.string.ventoy_key_win_uefi_res_lock
        "VTOY_WIN11_BYPASS_CHECK" -> R.string.ventoy_key_win11_bypass_check
        "VTOY_WIN11_BYPASS_NRO" -> R.string.ventoy_key_win11_bypass_nro
        "VTOY_DEFAULT_MENU_MODE" -> R.string.ventoy_key_default_menu_mode
        "VTOY_MENU_TIMEOUT" -> R.string.ventoy_key_menu_timeout
        "VTOY_DEFAULT_IMAGE" -> R.string.ventoy_key_default_image
        "VTOY_MAX_SEARCH_LEVEL" -> R.string.ventoy_key_max_search_level
        "VTOY_SECONDARY_BOOT_MENU" -> R.string.ventoy_key_secondary_boot_menu
        "VTOY_SHOW_PASSWORD_ASTERISK" -> R.string.ventoy_key_show_password_asterisk
        "VTOY_SECONDARY_TIMEOUT" -> R.string.ventoy_key_secondary_timeout
        "VTOY_DEFAULT_KBD_LAYOUT" -> R.string.ventoy_key_default_kbd_layout
        "VTOY_TREE_VIEW_MENU_STYLE" -> R.string.ventoy_key_tree_view_menu_style
        "VTOY_FILT_DOT_UNDERSCORE_FILE" -> R.string.ventoy_key_filt_dot_underscore_file
        "VTOY_SORT_CASE_SENSITIVE" -> R.string.ventoy_key_sort_case_sensitive
        "VTOY_VHD_NO_WARNING" -> R.string.ventoy_key_vhd_no_warning
        "VTOY_FILE_FLT_ISO" -> R.string.ventoy_key_file_flt_iso
        "VTOY_FILE_FLT_WIM" -> R.string.ventoy_key_file_flt_wim
        "VTOY_FILE_FLT_EFI" -> R.string.ventoy_key_file_flt_efi
        "VTOY_FILE_FLT_IMG" -> R.string.ventoy_key_file_flt_img
        "VTOY_FILE_FLT_VHD" -> R.string.ventoy_key_file_flt_vhd
        "VTOY_FILE_FLT_VTOY" -> R.string.ventoy_key_file_flt_vtoy
        else -> null
    }

/** Localized form of [ventoyKeyDescriptionRes]; null when the release ships no label. */
@Composable
private fun ventoyKeyShortDescription(key: String): String? =
    ventoyKeyDescriptionRes(key)?.let { stringResource(it) }

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun KnownControlRow(
    known: VentoyKnownControl,
    onDisk: VentoySetting?,
    staged: VentoyControlSetting?,
    actionsEnabled: Boolean,
    onIntent: (UiIntent) -> Unit,
) {
    val booleanKey =
        known.allowed.size == 2 && known.allowed.containsAll(listOf("0", "1"))
    // Both official Windows 11 bypass controls default to 1 in Ventoy.
    val effectiveValue = (if (staged != null) staged.value else onDisk?.rawValue) ?: "1"
    // Current is the file on the stick; a staged edit gets its own badge and detail line
    // and is never presented as already written.
    val current =
        when {
            booleanKey && onDisk == null -> stringResource(R.string.settings_default_on)
            booleanKey && onDisk?.rawValue == "1" -> stringResource(R.string.settings_enabled)
            booleanKey -> stringResource(R.string.settings_disabled)
            onDisk != null -> onDisk.rawValue
            else -> stringResource(R.string.settings_not_set)
        }
    val stagedText =
        staged?.let { setting ->
            if (setting.value == null) {
                stringResource(R.string.settings_will_remove)
            } else {
                controlValueText(known.key, setting.value, stringResource(R.string.settings_will_remove))
            }
        }
    val humanTitle = knownControlTitle(known.key)
    val description = ventoyKeyShortDescription(known.key)
    val helpText = when (known.key) {
        "VTOY_WIN11_BYPASS_CHECK" -> stringResource(R.string.settings_win11_hint)
        "VTOY_WIN11_BYPASS_NRO" -> stringResource(R.string.settings_win11_nro_hint)
        else -> null
    }
    val expectedText = when (known.key) {
        "VTOY_WIN11_BYPASS_CHECK", "VTOY_WIN11_BYPASS_NRO" ->
            stringResource(R.string.ui_ventoy_known_expected_binary)
        else -> known.expected
    }
    var expanded by remember(known.key) { mutableStateOf(false) }
    val detailsLabel = stringResource(R.string.redesign_ventoy_details)
    val expandedState = stringResource(
        if (expanded) R.string.diagnostics_expanded else R.string.diagnostics_collapsed,
    )
    Column(modifier = Modifier.fillMaxWidth()) {
        // Human title, one-line description, compact on-stick status and switch. Raw key
        // and expected/allowed/help blocks live only under the expandable details row.
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = humanTitle,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (staged != null) {
                        Badge(
                            text = stringResource(R.string.wave4_changed_badge),
                            container = MaterialTheme.colorScheme.primaryContainer,
                            content = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                    }
                }
                description?.let {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    text = stringResource(R.string.ui_ventoy_known_on_stick, current),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (booleanKey) {
                Switch(
                    checked = effectiveValue == "1",
                    onCheckedChange = { enabled ->
                        onIntent(
                            UiIntent.StageVentoyControl(
                                known.key,
                                if (enabled) "1" else "0",
                            ),
                        )
                    },
                    enabled = actionsEnabled,
                )
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clickable(role = Role.Button, onClickLabel = detailsLabel) {
                    expanded = !expanded
                }
                .semantics { stateDescription = expandedState },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = detailsLabel,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
            )
            GlyphIcon(
                glyph = if (expanded) Glyph.ChevronUp else Glyph.ChevronDown,
                size = 18.dp,
                tint = MaterialTheme.colorScheme.primary,
            )
        }
        if (expanded) {
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 4.dp, end = 4.dp, bottom = 8.dp),
            ) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = known.key,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = FontFamily.Monospace,
                    ),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                helpText?.let {
                    Text(
                        text = stringResource(R.string.ui_ventoy_known_help, it),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    text = stringResource(R.string.ui_ventoy_known_expected, expectedText),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = stringResource(
                        R.string.ui_ventoy_known_allowed,
                        known.allowed.joinToString(", "),
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                stagedText?.let {
                    Text(
                        text = stringResource(R.string.ui_ventoy_staged_value, it),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                if (!booleanKey) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(0.dp),
                        modifier = Modifier.padding(top = 4.dp),
                    ) {
                        val selectedValue = staged?.value
                            ?: if (staged == null) onDisk?.rawValue else null
                        known.allowed.forEach { option ->
                            ValueChoiceChip(
                                label = knownOptionLabel(known.key, option),
                                selected = selectedValue == option,
                                enabled = actionsEnabled,
                                onClick = {
                                    onIntent(UiIntent.StageVentoyControl(known.key, option))
                                },
                            )
                        }
                    }
                }
            }
            }
        }
        val problem = (onDisk?.status as? SettingStatus.Known)?.takeIf { !it.valid }
        problem?.let {
            Text(
                text = stringResource(R.string.settings_invalid, it.expected),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
        if (staged != null || onDisk != null) {
            TextButton(
                onClick = { onIntent(UiIntent.StageVentoyControl(known.key, null)) },
                enabled = actionsEnabled,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(
                    stringResource(
                        if (booleanKey) R.string.settings_reset_default
                        else R.string.action_remove,
                    ),
                )
            }
        }
    }
}


/** Localized typed control problem; the key, limit and received value are preserved. */
private fun Resources.controlIssueText(issue: VentoyControlCatalog.Issue): String =
    when (issue) {
        VentoyControlCatalog.Issue.EmptyKey ->
            getString(R.string.settings_problem_key_empty)
        is VentoyControlCatalog.Issue.KeyTooLong ->
            getString(R.string.settings_problem_key_too_long, issue.max)
        VentoyControlCatalog.Issue.KeyCharset ->
            getString(R.string.settings_problem_key_charset)
        is VentoyControlCatalog.Issue.ValueTooLong ->
            getString(R.string.settings_problem_value_too_long, issue.max)
        VentoyControlCatalog.Issue.ValueControlChars ->
            getString(R.string.settings_problem_value_control_chars)
        is VentoyControlCatalog.Issue.ValueNotAllowed ->
            getString(
                R.string.settings_problem_value_not_allowed,
                issue.key,
                issue.expected,
                issue.actual,
            )
        is VentoyControlCatalog.Issue.DuplicateKey ->
            getString(R.string.settings_problem_duplicate_key, issue.key)
    }


/** Partial-write errors only; apply lives on the compact Write button. */
@Composable
private fun StagedControlsHints(state: AppUiState) {
    val operation = state.operation
    val installPartial =
        operation?.state == OperationState.Partial &&
            operation.title in
            setOf(
                OperationTitle.Destructive(DestructiveAction.VENTOY_INSTALL),
                OperationTitle.Destructive(DestructiveAction.VENTOY_UPDATE),
            )
    val writePartial =
        operation?.state == OperationState.Partial &&
            operation.title == OperationTitle.SetVentoyGlobalSetting
    if (!installPartial && !writePartial) return
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (installPartial) {
            Text(
                text = stringResource(R.string.ui_ventoy_settings_retry_install),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
        if (writePartial) {
            Text(
                text = stringResource(
                    if (state.ventoySettingsSource is VentoySettingsSource.Document) {
                        R.string.settings_source_partial
                    } else {
                        R.string.settings_write_partial
                    },
                ),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
}

private val BooleanControlKeys = setOf(
    "VTOY_WIN11_BYPASS_CHECK",
    "VTOY_WIN11_BYPASS_NRO",
)

@Composable
internal fun controlValueText(key: String, value: String?, removedLabel: String): String =
    if (key in BooleanControlKeys) {
        when (value) {
            null -> stringResource(R.string.settings_default_on)
            "1" -> stringResource(R.string.settings_enabled)
            "0" -> stringResource(R.string.settings_disabled)
            else -> value
        }
    } else {
        value ?: removedLabel
    }

/** Compact pending-control rows with 48 dp discard. */
@Composable
private fun CompactStagedControls(
    pending: List<VentoyControlSetting>,
    onDiscard: (String) -> Unit,
) {
    if (pending.isEmpty()) return
    val discardLabel = stringResource(R.string.settings_discard)
    val removeLabel = stringResource(R.string.action_remove)
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            text = stringResource(R.string.polish3_staged_count, pending.size),
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
        )
        // Bounded lazy list: a long staged batch stays scrollable inside the card.
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 240.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            items(
                items = pending,
                key = { it.key },
                contentType = { "staged-control" },
            ) { setting ->
                ListItem(
                    headlineContent = {
                        Text(
                            text = stringResource(
                                R.string.settings_staged_row,
                                setting.key,
                                controlValueText(setting.key, setting.value, removeLabel),
                            ),
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = FontFamily.Monospace,
                            ),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    trailingContent = {
                        IconButton(
                            onClick = { onDiscard(setting.key) },
                            modifier = Modifier
                                .size(48.dp)
                                .semantics { contentDescription = discardLabel },
                        ) {
                            GlyphIcon(Glyph.Close, size = 18.dp)
                        }
                    },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(MaterialTheme.shapes.small)
                        .heightIn(min = 48.dp),
                )
            }
        }
    }
}


/** Bounded, virtualized preview of the controls read from the selected ventoy.json. */
@Composable
private fun VentoyFileSettingsPreview(entries: List<VentoySetting>) {
    var expanded by remember(entries) { mutableStateOf(false) }
    val visible = if (expanded) entries else entries.subList(0, minOf(1, entries.size))
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(4.dp),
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
                Text(
                    text = stringResource(R.string.settings_file_preview_title),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                if (entries.size > 1) {
                    Text(
                        text = stringResource(
                            R.string.polish3_file_preview_count,
                            entries.size,
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (entries.size > 1) {
                TextButton(
                    onClick = { expanded = !expanded },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(
                        stringResource(
                            if (expanded) R.string.settings_file_preview_less
                            else R.string.settings_file_preview_more,
                        ),
                    )
                }
            }
        }
        Surface(
            shape = MaterialTheme.shapes.medium,
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            modifier = Modifier.fillMaxWidth(),
        ) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 280.dp),
                contentPadding = PaddingValues(vertical = 2.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                itemsIndexed(
                    items = visible,
                    key = { index, setting -> "$index:${setting.key}" },
                    contentType = { _, _ -> "file-setting" },
                ) { index, setting ->
                    ListItem(
                        headlineContent = {
                            Text(
                                text = stringResource(
                                    R.string.ui_polish7_numbered_item,
                                    index + 1,
                                    setting.key,
                                ),
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = FontFamily.Monospace,
                                ),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        supportingContent = {
                            Text(
                                text = controlValueText(setting.key, setting.rawValue, ""),
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = FontFamily.Monospace,
                                ),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(MaterialTheme.shapes.small)
                            .heightIn(min = 48.dp),
                    )
                }
            }
        }
    }
}

/**
 * Shared selected-file row for ventoy.json / unattend.xml / Windows image:
 * one truthful path (or an explicit "not selected") plus optional pick/reset actions.
 */
@Composable
private fun ConfigFileStatusRow(
    pathLabel: String?,
    dimmedPath: Boolean,
    showChanged: Boolean,
    onReset: (() -> Unit)?,
    resetEnabled: Boolean,
    onPick: (() -> Unit)? = null,
    pickEnabled: Boolean = true,
    pickLabel: String? = null,
) {
    val resetLabel = stringResource(R.string.wave4_reset_file)
    val chooseLabel = pickLabel ?: stringResource(R.string.wave4_choose_ellipsis)
    val statusText = if (pathLabel == null) {
        stringResource(R.string.windows_file_none)
    } else {
        stringResource(R.string.windows_file_status, pathLabel)
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = statusText,
                style = MaterialTheme.typography.bodySmall.copy(
                    fontFamily = if (pathLabel == null) FontFamily.Default else FontFamily.Monospace,
                ),
                color = if (dimmedPath || pathLabel == null) {
                    MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
                softWrap = true,
            )
            if (showChanged) {
                Badge(
                    text = stringResource(R.string.wave4_changed_badge),
                    container = MaterialTheme.colorScheme.primaryContainer,
                    content = MaterialTheme.colorScheme.onPrimaryContainer,
                )
            }
        }
        if (onPick != null) {
            FilledTonalIconButton(
                onClick = onPick,
                enabled = pickEnabled,
                modifier = Modifier
                    .size(48.dp)
                    .semantics { contentDescription = chooseLabel },
                colors = IconButtonDefaults.filledTonalIconButtonColors(),
            ) {
                GlyphIcon(Glyph.File, size = 20.dp)
            }
        }
        if (onReset != null) {
            FilledTonalIconButton(
                onClick = onReset,
                enabled = resetEnabled,
                modifier = Modifier
                    .size(48.dp)
                    .semantics { contentDescription = resetLabel },
                colors = IconButtonDefaults.filledTonalIconButtonColors(),
            ) {
                GlyphIcon(Glyph.Close, size = 20.dp)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun OfficialControlKeyPickerDialog(
    state: AppUiState,
    existingKeys: Set<String>,
    standardKeys: Set<String>,
    onIntent: (UiIntent) -> Unit,
    onAdd: (List<Pair<String, String>>) -> Unit,
    onDismiss: () -> Unit,
) {
    val catalog = state.ventoyControlKeyCatalog
    val defs = catalog?.keys.orEmpty()
    val picker = remember { OfficialPickerState() }
    val resources = LocalContext.current.resources
    val focusManager = LocalFocusManager.current
    val searchFocus = remember { FocusRequester() }
    // Search collapses to a header icon so the catalog keeps the dialog height.
    LaunchedEffect(picker.searchOpen) {
        if (picker.searchOpen) runCatching { searchFocus.requestFocus() }
    }
    val searchIndex = remember(defs, resources) {
        defs.map { def ->
            def.key.lowercase() to
                ventoyKeyDescriptionRes(def.key)?.let { resources.getString(it).lowercase() }
        }
    }
    val filteredDefs = remember(defs, picker.query, searchIndex) {
        val query = picker.query.trim().lowercase()
        if (query.isEmpty()) {
            defs
        } else {
            defs.filterIndexed { index, _ ->
                val (key, description) = searchIndex[index]
                key.contains(query) || description?.contains(query) == true
            }
        }
    }
    LaunchedEffect(defs) {
        picker.prune(defs.mapTo(mutableSetOf()) { it.key })
    }
    // Stable across recompositions so LazyColumn rows can skip when only
    // unrelated picker state (query, other keys) changed.
    val rowOnDone = remember(focusManager) { { focusManager.clearFocus() } }
    AppListDialog(
        onDismissRequest = onDismiss,
        title = {
            AppDialogTitle(stringResource(R.string.polish3_catalog_title))
        },
        header = {
            Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = stringResource(R.string.wave4_catalog_source),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f),
                    )
                    val searchLabel = stringResource(
                        if (picker.searchOpen) {
                            R.string.keys_polish4_search_close
                        } else {
                            R.string.keys_polish4_search_open
                        },
                    )
                    IconButton(
                        onClick = {
                            if (picker.searchOpen) {
                                picker.searchOpen = false
                                picker.clearQuery()
                                focusManager.clearFocus()
                            } else {
                                picker.searchOpen = true
                            }
                        },
                        enabled = defs.isNotEmpty(),
                        modifier = Modifier
                            .size(48.dp)
                            .semantics { contentDescription = searchLabel },
                    ) {
                        GlyphIcon(
                            glyph = Glyph.Search,
                            size = 20.dp,
                            tint = if (picker.searchOpen || picker.query.isNotEmpty()) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                    }
                    val refreshLabel = stringResource(
                        if (state.ventoyControlKeyCatalogLoading) {
                            R.string.wave4_catalog_refreshing
                        } else {
                            R.string.wave4_catalog_refresh
                        },
                    )
                    FilledTonalIconButton(
                        onClick = { onIntent(UiIntent.RefreshVentoyControlKeyCatalog) },
                        enabled = !state.ventoyControlKeyCatalogLoading,
                        modifier = Modifier
                            .size(48.dp)
                            .semantics { contentDescription = refreshLabel },
                    ) {
                        if (state.ventoyControlKeyCatalogLoading) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                            )
                        } else {
                            GlyphIcon(glyph = Glyph.Refresh, size = 20.dp)
                        }
                    }
                }
                when {
                    state.ventoyControlKeyCatalogError != null -> {
                        Text(
                            text = stringResource(
                                R.string.wave4_catalog_error,
                                state.ventoyControlKeyCatalogError!!,
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                        if (defs.isNotEmpty()) {
                            Text(
                                text = stringResource(
                                    R.string.wave4_catalog_kept_previous,
                                    defs.size,
                                ),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    catalog == null -> Text(
                        text = stringResource(R.string.wave4_catalog_idle),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    defs.isEmpty() -> Text(
                        text = stringResource(R.string.wave4_catalog_empty),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    else -> Text(
                        text = if (catalog.fetchedAtEpochMs == 0L) {
                            stringResource(
                                R.string.wave4_catalog_bundled,
                                defs.size,
                                catalog.ventoyRelease,
                            )
                        } else {
                            stringResource(
                                R.string.wave4_catalog_loaded,
                                defs.size,
                                catalog.ventoyRelease,
                            )
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (defs.isNotEmpty()) {
                    if (picker.searchOpen || picker.query.isNotEmpty()) {
                        OutlinedTextField(
                            value = picker.query,
                            onValueChange = { next -> picker.query = next },
                            placeholder = {
                                Text(
                                    text = stringResource(R.string.ui_ventoy_key_search),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                            singleLine = true,
                            enabled = state.actionsEnabled,
                            leadingIcon = { GlyphIcon(Glyph.Search, size = 18.dp) },
                            trailingIcon = {
                                val trailingLabel = stringResource(
                                    if (picker.query.isBlank()) {
                                        R.string.keys_polish4_search_close
                                    } else {
                                        R.string.keys_polish4_clear_search
                                    },
                                )
                                IconButton(
                                    onClick = {
                                        if (picker.query.isBlank()) {
                                            picker.searchOpen = false
                                            focusManager.clearFocus()
                                        } else {
                                            picker.query = ""
                                        }
                                    },
                                    modifier = Modifier.semantics {
                                        contentDescription = trailingLabel
                                    },
                                ) {
                                    GlyphIcon(Glyph.Close, size = 18.dp)
                                }
                            },
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                            keyboardActions = KeyboardActions(
                                onDone = { focusManager.clearFocus() },
                            ),
                            shape = MaterialTheme.shapes.small,
                            modifier = Modifier
                                .fillMaxWidth()
                                .focusRequester(searchFocus),
                        )
                        if (picker.query.isNotBlank()) {
                            Text(
                                text = if (filteredDefs.isEmpty()) {
                                    stringResource(
                                        R.string.ui_ventoy_key_search_empty,
                                        picker.query.trim(),
                                    )
                                } else {
                                    stringResource(
                                        R.string.ui_ventoy_key_search_count,
                                        filteredDefs.size,
                                        defs.size,
                                    )
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    Text(
                        text = if (picker.selectedCount > 0) {
                            stringResource(
                                R.string.keys_polish4_selected_count,
                                picker.selectedCount,
                            )
                        } else {
                            stringResource(R.string.keys_polish4_hint)
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = if (picker.selectedCount > 0) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                }
        },
        confirmButton = {
            val selectedCount = picker.selectedCount
            AppDialogActionButton(
                text = if (selectedCount > 0) {
                    stringResource(R.string.keys_polish4_add_count, selectedCount)
                } else {
                    stringResource(R.string.wave4_add_param_confirm)
                },
                enabled = state.actionsEnabled && selectedCount > 0,
                onClick = {
                    var problemFound = false
                    val pairs = mutableListOf<Pair<String, String>>()
                    for (def in defs.filter { picker.isSelected(it.key) }) {
                        val value = picker.valueFor(def.key)
                        val issue = when {
                            def.key in existingKeys -> resources.getString(
                                R.string.settings_problem_duplicate_key,
                                def.key,
                            )
                            def.key in standardKeys -> resources.getString(
                                R.string.keys_polish4_standard_reason,
                            )
                            value.isEmpty() ->
                                resources.getString(R.string.wave4_catalog_enter_value)
                            def.allowed.isNotEmpty() && value !in def.allowed ->
                                resources.getString(
                                    R.string.settings_problem_value_not_allowed,
                                    def.key,
                                    def.allowed.joinToString(),
                                    value,
                                )
                            else -> VentoyControlCatalog.valueIssue(def.key, value)
                                ?.let { resources.controlIssueText(it) }
                        }
                        if (issue != null) {
                            picker.setProblem(def.key, issue)
                            picker.expand(def.key)
                            problemFound = true
                        } else {
                            picker.setProblem(def.key, null)
                            pairs += def.key to value
                        }
                    }
                    if (!problemFound) {
                        onAdd(pairs)
                        onDismiss()
                    }
                },
            )
        },
        dismissButton = {
            AppDialogActionButton(
                text = stringResource(R.string.action_cancel),
                onClick = onDismiss,
            )
        },
    ) {
        items(
            items = filteredDefs,
            key = { it.key },
            contentType = { "control-key" },
        ) { def ->
            OfficialControlKeyRow(
                def = def,
                picker = picker,
                alreadySet = def.key in existingKeys,
                standard = def.key in standardKeys,
                actionsEnabled = state.actionsEnabled,
                onDone = rowOnDone,
            )
        }
    }
}

/**
 * One official key row: tapping the row toggles selection in place (selected styling,
 * no expansion); only the chevron button expands the inline value editor, so ticking
 * keys never reflows the list. Typing a value also marks the key as selected.
 */
@Composable
private fun OfficialControlKeyRow(
    def: VentoyControlKeyDef,
    picker: OfficialPickerState,
    alreadySet: Boolean,
    standard: Boolean,
    actionsEnabled: Boolean,
    onDone: () -> Unit,
) {
    val expanded = picker.isExpanded(def.key)
    val checked = picker.isSelected(def.key)
    val canSelect = actionsEnabled && !alreadySet && !standard
    val expandLabel = stringResource(
        if (expanded) R.string.keys_polish4_collapse else R.string.keys_polish4_expand,
    )
    val expandedState = stringResource(
        if (expanded) R.string.section_expanded else R.string.section_collapsed,
    )
    val selectLabel = stringResource(R.string.keys_polish4_select, def.key)
    val shape = MaterialTheme.shapes.medium
    Surface(
        shape = shape,
        color = if (checked) {
            MaterialTheme.colorScheme.surfaceContainerHigh
        } else {
            MaterialTheme.colorScheme.surfaceContainerLow
        },
        border = BorderStroke(
            1.dp,
            if (checked) {
                MaterialTheme.colorScheme.primary.copy(alpha = 0.65f)
            } else {
                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)
            },
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clickable(
                        role = Role.Checkbox,
                        onClick = {
                            if (canSelect) picker.setSelected(def.key, !checked)
                        },
                    )
                    .semantics {
                        selected = checked
                        contentDescription = selectLabel
                    }
                    .padding(start = 8.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // Fixed slot: the check appears/disappears without reflowing the row.
                Box(
                    modifier = Modifier.size(24.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    if (checked) {
                        GlyphIcon(
                            glyph = Glyph.Check,
                            size = 18.dp,
                            tint = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = 4.dp, end = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = def.key,
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.SemiBold,
                        ),
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    ventoyKeyShortDescription(def.key)?.let { description ->
                        Text(
                            text = description,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (alreadySet) {
                    Text(
                        text = stringResource(R.string.wave4_catalog_already_set),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                } else if (standard) {
                    Text(
                        text = stringResource(R.string.keys_polish4_standard_label),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
                IconButton(
                    onClick = { picker.toggleExpanded(def.key) },
                    modifier = Modifier
                        .size(48.dp)
                        .semantics {
                            contentDescription = expandLabel
                            stateDescription = expandedState
                        },
                ) {
                    GlyphIcon(
                        glyph = if (expanded) Glyph.ChevronUp else Glyph.ChevronDown,
                        size = 20.dp,
                        tint = if (expanded) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                }
            }
            if (expanded) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp)
                        .height(1.dp)
                        .background(
                            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                        ),
                )
                OfficialKeyValueEditor(
                    def = def,
                    picker = picker,
                    alreadySet = alreadySet,
                    standard = standard,
                    actionsEnabled = actionsEnabled,
                    onDone = onDone,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                )
            }
        }
    }
}

/** Inline value editor rendered only while its key row is expanded. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OfficialKeyValueEditor(
    def: VentoyControlKeyDef,
    picker: OfficialPickerState,
    alreadySet: Boolean,
    standard: Boolean,
    actionsEnabled: Boolean,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val editable = actionsEnabled && !alreadySet && !standard
    val value = picker.valueFor(def.key)
    val problem = picker.problemFor(def.key)
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (alreadySet) {
            Text(
                text = stringResource(R.string.polish3_picker_already_set_reason),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.error,
            )
        } else if (standard) {
            Text(
                text = stringResource(R.string.keys_polish4_standard_reason),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            if (def.allowed.isNotEmpty()) {
                Text(
                    text = stringResource(R.string.wave4_catalog_value_title),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    def.allowed.forEach { option ->
                        ValueChoiceChip(
                            label = option,
                            selected = value == option,
                            enabled = editable,
                            onClick = { picker.setValue(def.key, option) },
                        )
                    }
                }
            } else {
                OutlinedTextField(
                    value = value,
                    onValueChange = { next -> picker.setValue(def.key, next) },
                    label = { Text(stringResource(R.string.settings_value_label)) },
                    singleLine = true,
                    enabled = editable,
                    isError = problem != null,
                    keyboardOptions = if (def.kind == VentoyControlKeyKind.INTEGER) {
                        KeyboardOptions(
                            keyboardType = KeyboardType.Number,
                            imeAction = ImeAction.Done,
                        )
                    } else {
                        KeyboardOptions(imeAction = ImeAction.Done)
                    },
                    keyboardActions = KeyboardActions(onDone = { onDone() }),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
        if (problem != null) {
            Text(
                text = problem,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.semantics {
                    liveRegion = LiveRegionMode.Polite
                },
            )
        }
    }
}

@Composable
private fun knownControlTitle(key: String): String =
    when (key) {
        "VTOY_WIN11_BYPASS_CHECK" -> stringResource(R.string.settings_known_bypass_checks)
        "VTOY_WIN11_BYPASS_NRO" -> stringResource(R.string.settings_known_bypass_nro)
        else -> key
    }

@Composable
private fun knownOptionLabel(key: String, value: String): String =
    when (key to value) {
        "VTOY_WIN11_BYPASS_CHECK" to "1" -> stringResource(R.string.settings_bypass_checks_on)
        "VTOY_WIN11_BYPASS_CHECK" to "0" -> stringResource(R.string.settings_bypass_checks_off)
        "VTOY_WIN11_BYPASS_NRO" to "1" -> stringResource(R.string.settings_nro_on)
        "VTOY_WIN11_BYPASS_NRO" to "0" -> stringResource(R.string.settings_nro_off)
        else -> "$key=$value"
    }

/**
 * Target-PC layout confirmation: shows the exact snapshot and requires an explicit Apply.
 * The single destructive acknowledgement is collected in the generator dialog, so this
 * dialog cannot be reached without it and does not ask for a second tick.
 * Deliberately has no device identity: the disk belongs to the machine being installed,
 * not to the stick in the phone.
 */
@Composable
internal fun LayoutConfirmDialog(
    confirmation: DiskLayoutConfirmation,
    xmlName: String?,
    actionsEnabled: Boolean,
    onConfirm: (Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    var wipeAck by remember(confirmation) { mutableStateOf(false) }
    AppAlertDialog(
        onDismissRequest = onDismiss,
        title = { AppDialogTitle(stringResource(R.string.layout_confirm_title)) },
        text = {
            // Virtualized so a long partition plan cannot outgrow the dialog text slot;
            // the actions stay outside this list and remain reachable.
            LazyColumn(
                modifier = Modifier.heightIn(max = 440.dp),
                contentPadding = PaddingValues(vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item(key = "intro") {
                    Text(
                        text = stringResource(R.string.layout_confirm_body),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                xmlName?.let { name ->
                    item(key = "xml") {
                        Text(
                            text = stringResource(R.string.ui_ventoy_layout_xml, name),
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = FontFamily.Monospace,
                            ),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                confirmation.diskId?.let { id ->
                    item(key = "disk-id") {
                        Text(
                            text = stringResource(R.string.layout_disk_id, id),
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
                confirmation.declaredSizeMb?.let { size ->
                    item(key = "declared-size") {
                        Text(
                            text = stringResource(R.string.layout_disk_size_declared, size),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
                confirmation.totalMb?.let { total ->
                    item(key = "total") {
                        Text(
                            text = stringResource(R.string.layout_total, total),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
                confirmation.remainingMb?.let { remaining ->
                    item(key = "remaining") {
                        Text(
                            text = stringResource(R.string.layout_remaining, remaining),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
                item(key = "install-target") {
                    val partition = confirmation.installTargetPartitionId
                    if (partition != null) {
                        Text(
                            text = stringResource(R.string.layout_install_target, partition),
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                    } else {
                        Text(
                            text = stringResource(R.string.layout_no_install_target),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.semantics {
                                liveRegion = LiveRegionMode.Polite
                            },
                        )
                    }
                }
                item(key = "partitions") {
                    Text(
                        text = stringResource(
                            R.string.layout_partitions,
                            confirmation.partitionCount,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                itemsIndexed(
                    items = confirmation.partitions,
                    key = { index, _ -> "partition:$index" },
                    contentType = { _, _ -> "partition" },
                ) { index, partition ->
                    Text(
                        text = stringResource(
                            R.string.layout_partition_line,
                            index + 1,
                            stringResource(roleText(partition.role)),
                            partition.sizeMb,
                            partition.label ?: stringResource(R.string.ui_polish7_unknown),
                        ),
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
                item(key = "wipe") {
                    if (confirmation.wipe) {
                        Text(
                            text = stringResource(R.string.layout_wipe),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.semantics {
                                liveRegion = LiveRegionMode.Polite
                            },
                        )
                    } else {
                        // Not wiping is the safe branch: never paint it as an error.
                        Text(
                            text = stringResource(R.string.layout_no_wipe_rewrite),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                if (confirmation.wipe) {
                    item(key = "wipe-ack") {
                        AppDialogAckRow(
                            checked = wipeAck,
                            onCheckedChange = { wipeAck = it },
                            label = stringResource(R.string.layout_wipe_ack),
                            enabled = actionsEnabled,
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(true) },
                enabled = actionsEnabled && (!confirmation.wipe || wipeAck),
                modifier = Modifier.heightIn(min = 48.dp),
                colors = if (confirmation.wipe) {
                    ButtonDefaults.textButtonColors(
                        contentColor = MaterialTheme.colorScheme.error,
                    )
                } else {
                    ButtonDefaults.textButtonColors()
                },
            ) { Text(stringResource(R.string.layout_confirm_apply)) }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = 48.dp),
            ) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}

private val windowsLanguageChoices = listOf("en-US", "ru-RU", "de-DE", "fr-FR", "es-ES", "ja-JP")
private val windowsLocaleChoices = listOf("en-US", "ru-RU", "de-DE", "fr-FR", "es-ES", "ja-JP")

/** Bundled answer-file profiles; [Custom] exposes the individual fields. */
private enum class WindowsProfile {
    Default,
    Russian,
    English,
    Offline,
    Custom,
}

@Composable
private fun windowsProfileLabel(profile: WindowsProfile): String = stringResource(
    when (profile) {
        WindowsProfile.Default -> R.string.params_profile_default
        WindowsProfile.Russian -> R.string.params_profile_ru
        WindowsProfile.English -> R.string.params_profile_en
        WindowsProfile.Offline -> R.string.params_profile_offline
        WindowsProfile.Custom -> R.string.params_profile_custom
    },
)

/** Parameter editor: every block is opt-in and off by default; off means "not written". */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GenerateDialog(
    template: String,
    document: AutounattendDocument?,
    selectedImages: List<String>,
    actionsEnabled: Boolean,
    onGenerate: (AutounattendParams, Boolean, String?, String) -> Unit,
    onDismiss: () -> Unit,
) {
    val existing = document?.existing
    val existingAccount = existing?.localAccount
    val existingLayout = existing?.diskLayout
    val focusManager = LocalFocusManager.current
    var profile by remember(document) { mutableStateOf(WindowsProfile.Default) }
    var language by remember(document) { mutableStateOf(existing?.languageTag ?: "en-US") }
    var languageCustom by remember(document) { mutableStateOf(existing?.languageTag !in windowsLanguageChoices) }
    var localeOn by remember(document) { mutableStateOf(existing?.localeId != null) }
    var locale by remember(document) { mutableStateOf(existing?.localeId.orEmpty()) }
    var localeCustom by remember(document) { mutableStateOf(existing?.localeId !in windowsLocaleChoices) }
    var xmlName by remember(document, template) { mutableStateOf(template.substringAfterLast('/').ifBlank { "autounattend.xml" }) }
    var computerOn by remember(document) { mutableStateOf(existing?.computerName != null) }
    var computer by remember(document) { mutableStateOf(existing?.computerName.orEmpty()) }
    var accountOn by remember(document) { mutableStateOf(existingAccount != null) }
    var accountName by remember(document) { mutableStateOf(existingAccount?.name.orEmpty()) }
    var accountPassword by remember { mutableStateOf("") }
    var passwordVisible by remember { mutableStateOf(false) }
    var advancedOpen by remember(document) {
        mutableStateOf(existing?.computerName != null || existingAccount != null)
    }
    val showPasswordLabel = stringResource(
        if (passwordVisible) R.string.params_account_password_hide
        else R.string.params_account_password_show,
    )
    var accountAdmin by remember(document) { mutableStateOf(existingAccount?.inAdministrators == true) }
    var layoutOn by remember(document) { mutableStateOf(existingLayout != null) }
    var wipe by remember(document) { mutableStateOf(existingLayout?.wipe ?: false) }
    var diskId by remember(document) { mutableStateOf(existingLayout?.diskId?.toString() ?: "0") }
    var declaredDiskSize by remember(document) { mutableStateOf(existingLayout?.declaredSizeMb?.toString().orEmpty()) }
    val partitions = remember(document) {
        mutableStateListOf<LayoutPartitionDraft>().apply {
            existingLayout?.partitions?.forEach { partition ->
                add(LayoutPartitionDraft(partition.sizeMb.toString(), partition.role, partition.label.orEmpty()))
            }
        }
    }
    val markers = document?.destructiveMarkers.orEmpty()
    // One plan-level acknowledgement covers destructive template markers and a manually
    // entered layout. The layout dialog below stays read-only and still requires Apply.
    var destructiveAck by remember(document) { mutableStateOf(false) }
    val planNeedsAck = markers.isNotEmpty() || layoutOn
    fun selectProfile(next: WindowsProfile) {
        profile = next
        when (next) {
            WindowsProfile.Default -> {
                language = existing?.languageTag ?: "en-US"
                languageCustom = language !in windowsLanguageChoices
                localeOn = existing?.localeId != null
                locale = existing?.localeId.orEmpty()
                localeCustom = locale !in windowsLocaleChoices
                computerOn = existing?.computerName != null
                computer = existing?.computerName.orEmpty()
                accountOn = existingAccount != null
                accountName = existingAccount?.name.orEmpty()
                accountAdmin = existingAccount?.inAdministrators == true
            }
            WindowsProfile.Russian -> {
                language = "ru-RU"
                languageCustom = false
                localeOn = true
                locale = "ru-RU"
                localeCustom = false
            }
            WindowsProfile.English -> {
                language = "en-US"
                languageCustom = false
                localeOn = true
                locale = "en-US"
                localeCustom = false
            }
            WindowsProfile.Offline -> {
                language = "ru-RU"
                languageCustom = false
                localeOn = true
                locale = "ru-RU"
                localeCustom = false
                accountOn = true
                accountAdmin = true
                if (accountName.isBlank()) accountName = "User"
            }
            WindowsProfile.Custom -> Unit
        }
    }

    val draftLayout =
        DiskLayout(
            writeLayout = true,
            diskId = diskId.toLongOrNull(),
            wipe = wipe,
            partitions = partitions.map { it.toPartition() },
            declaredSizeMb = declaredDiskSize.toLongOrNull(),
        )
    val layoutChangedForValidation = existingLayout == null || draftLayout.copy(declaredSizeMb = null) != existingLayout.copy(declaredSizeMb = null)
    val layoutProblems =
        if (layoutOn) {
            Autounattend.validate(
                AutounattendParams(diskLayout = draftLayout),
                requireDeclaredDiskSize = layoutChangedForValidation,
            ).problems
        } else {
            emptyList()
        }
    val layoutValid = !layoutOn || !layoutChangedForValidation || layoutProblems.isEmpty()
    val accountValid = !accountOn || accountName.isNotBlank()
    // A null digest would be refused by the backend, so the button stays disabled instead.
    val digestReady = markers.isEmpty() || document?.templateSha256 != null
    val validXmlName = xmlName.isNotBlank() && xmlName.endsWith(".xml", true) && '/' !in xmlName && ".." !in xmlName
    val canGenerate = actionsEnabled && validXmlName && language.isNotBlank() && layoutValid && accountValid &&
        digestReady && (!planNeedsAck || destructiveAck)
    val firstLayoutProblem = layoutProblems.firstOrNull()
    val layoutProblemText = if (firstLayoutProblem != null) {
        autounattendProblemText(firstLayoutProblem)
    } else {
        null
    }
    val fixLayoutLabel = stringResource(R.string.polish3_generate_fix_layout)
    val generateDisabledReason: String? = when {
        !actionsEnabled -> stringResource(R.string.msg_wait_for_operation)
        !validXmlName -> stringResource(R.string.unattend_xml_name_invalid)
        language.isBlank() -> stringResource(R.string.unattend_problem_language)
        !accountValid -> stringResource(R.string.vd_account_name_required)
        !layoutValid -> layoutProblemText ?: fixLayoutLabel
        !digestReady -> stringResource(R.string.polish3_generate_no_digest)
        planNeedsAck && !destructiveAck -> stringResource(R.string.polish3_generate_ack_required)
        else -> null
    }

    val targetDirectory = template.substringBeforeLast('/', "/").trimEnd('/')
    val targetPath = if (targetDirectory.isEmpty()) "/$xmlName" else "$targetDirectory/$xmlName"
    AppFormDialog(
        onDismissRequest = onDismiss,
        title = {
            Column(
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                AppDialogTitle(stringResource(R.string.params_title))
                Text(
                    text = targetPath,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = FontFamily.Monospace,
                    ),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        },
        confirmButton = {
            AppDialogActionButton(
                text = stringResource(R.string.unattend_generate),
                enabled = canGenerate,
                destructive = markers.isNotEmpty(),
                onClick = {
                    if (xmlName.isBlank() || !xmlName.endsWith(".xml", true) || '/' in xmlName || ".." in xmlName) return@AppDialogActionButton
                    val accountValue = if (accountOn) {
                        val existingValue = existingAccount
                        val groupChanged = existingValue == null || accountAdmin != (existingValue.inAdministrators == true)
                        LocalAccount(
                            name = accountName.trim().ifBlank { null },
                            password = accountPassword.ifEmpty { null },
                            inAdministrators = accountAdmin,
                            preservedGroup = if (groupChanged) null else existingValue?.preservedGroup,
                            passwordIntent = if (accountPassword.isEmpty()) XmlFieldIntent.Preserve else XmlFieldIntent.Set,
                            groupIntent = if (groupChanged) XmlFieldIntent.Set else XmlFieldIntent.Preserve,
                        )
                    } else null
                    val accountIntent = when {
                        !accountOn && existingAccount != null -> XmlFieldIntent.Remove
                        !accountOn -> XmlFieldIntent.Preserve
                        existingAccount == null -> XmlFieldIntent.Set
                        accountName.trim().ifBlank { null } != existingAccount.name ||
                            accountPassword.isNotEmpty() ||
                            accountAdmin != (existingAccount.inAdministrators == true) -> XmlFieldIntent.Set
                        else -> XmlFieldIntent.Preserve
                    }
                    val localeValue = locale.trim().ifBlank { null }
                    val computerValue = computer.trim().ifBlank { null }
                    val layoutChanged = existingLayout == null || draftLayout != existingLayout
                    val layoutIntent = when {
                        !layoutOn && existingLayout != null -> XmlFieldIntent.Remove
                        !layoutOn -> XmlFieldIntent.Preserve
                        existingLayout == null || layoutChanged -> XmlFieldIntent.Set
                        else -> XmlFieldIntent.Preserve
                    }
                    val languageValue = language.trim().ifBlank { null }
                    val languageIntent = when {
                        document != null && existing?.languageTag == null && languageValue == "en-US" -> XmlFieldIntent.Preserve
                        existing?.languageTag == languageValue -> XmlFieldIntent.Preserve
                        else -> XmlFieldIntent.Set
                    }
                    val localeIntent = when {
                        localeOn && existing?.localeId == localeValue -> XmlFieldIntent.Preserve
                        localeOn -> XmlFieldIntent.Set
                        existing?.localeId != null -> XmlFieldIntent.Remove
                        else -> XmlFieldIntent.Preserve
                    }
                    val computerIntent = when {
                        computerOn && existing?.computerName == computerValue -> XmlFieldIntent.Preserve
                        computerOn -> XmlFieldIntent.Set
                        existing?.computerName != null -> XmlFieldIntent.Remove
                        else -> XmlFieldIntent.Preserve
                    }
                    onGenerate(
                        AutounattendParams(
                            languageTag = languageValue,
                            localeId = localeValue,
                            computerName = computerValue,
                            localAccount = accountValue,
                            diskLayout = if (layoutOn) draftLayout else null,
                            intents = AutounattendIntents(
                                language = languageIntent,
                                locale = localeIntent,
                                computerName = computerIntent,
                                localAccount = accountIntent,
                                diskLayout = layoutIntent,
                            ),
                            originalDiskLayout = existingLayout,
                        ),
                        markers.isNotEmpty() && destructiveAck,
                        document?.templateSha256,
                        xmlName,
                    )
                },
            )
        },
        dismissButton = {
            AppDialogActionButton(
                text = stringResource(R.string.action_cancel),
                onClick = onDismiss,
            )
        },
    ) {
            // Up to ten fields plus an unbounded layout list: the outer form shell scrolls
            // the body while title, action bar and IME insets remain fixed and reachable.
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (generateDisabledReason != null) {
                    Text(
                        text = generateDisabledReason,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.semantics {
                            liveRegion = LiveRegionMode.Polite
                        },
                    )
                }
                OutlinedTextField(
                    value = xmlName,
                    onValueChange = { xmlName = it },
                    label = { Text(stringResource(R.string.unattend_xml_name)) },
                    singleLine = true,
                    isError = xmlName.isBlank() || !xmlName.endsWith(".xml", true) || '/' in xmlName || ".." in xmlName,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus() }),
                    modifier = Modifier.fillMaxWidth(),
                )
                CompactChoice(
                    options = WindowsProfile.entries.map { it to windowsProfileLabel(it) },
                    selected = profile,
                    onSelect = ::selectProfile,
                    enabled = actionsEnabled,
                    label = stringResource(R.string.params_profile),
                )
                if (profile == WindowsProfile.Custom) {
                    val customLabel = stringResource(R.string.unattend_custom_value)
                    CompactChoice(
                        options = windowsLanguageChoices.map { it to it } + (customLabel to customLabel),
                        selected = if (languageCustom) customLabel else language,
                        onSelect = { choice ->
                            languageCustom = choice == customLabel
                            if (!languageCustom) language = choice
                        },
                        enabled = actionsEnabled,
                        label = stringResource(R.string.params_language),
                    )
                    if (languageCustom) {
                        OutlinedTextField(
                            value = language,
                            onValueChange = { language = it },
                            label = { Text(stringResource(R.string.params_language)) },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                            keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus() }),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    SwitchRow(
                        label = stringResource(R.string.params_locale),
                        checked = localeOn,
                        onCheckedChange = { localeOn = it },
                        enabled = actionsEnabled,
                    )
                    if (localeOn) {
                        CompactChoice(
                            options = windowsLocaleChoices.map { it to it } + (customLabel to customLabel),
                            selected = if (localeCustom) customLabel else locale,
                            onSelect = { choice ->
                                localeCustom = choice == customLabel
                                if (!localeCustom) locale = choice
                            },
                            enabled = actionsEnabled,
                            label = stringResource(R.string.params_locale_value),
                        )
                        if (localeCustom) {
                            OutlinedTextField(
                                value = locale,
                                onValueChange = { locale = it },
                                label = { Text(stringResource(R.string.params_locale_value)) },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                                keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus() }),
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                } else {
                    Text(
                        text = if (localeOn && locale.isNotBlank()) {
                            stringResource(R.string.ui_polish7_locale_pair, language, locale)
                        } else {
                            language
                        },
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                val advancedState = stringResource(
                    if (advancedOpen) R.string.section_expanded else R.string.section_collapsed,
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clickable(
                            enabled = actionsEnabled,
                            role = Role.Button,
                            onClickLabel = stringResource(R.string.vd_unattend_advanced),
                            onClick = { advancedOpen = !advancedOpen },
                        )
                        .semantics { stateDescription = advancedState },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.vd_unattend_advanced),
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = stringResource(R.string.vd_unattend_advanced_hint),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    GlyphIcon(
                        glyph = if (advancedOpen) Glyph.ChevronUp else Glyph.ChevronDown,
                        size = 22.dp,
                    )
                }
                if (!advancedOpen && !accountValid) {
                    // The offending field is collapsed; surface the reason so Generate is
                    // not silently disabled.
                    Text(
                        text = stringResource(R.string.vd_account_name_required),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                if (advancedOpen) {
                    SwitchRow(
                        label = stringResource(R.string.params_computer),
                        checked = computerOn,
                        onCheckedChange = { computerOn = it },
                        enabled = actionsEnabled,
                    )
                    if (computerOn) {
                        OutlinedTextField(
                            value = computer,
                            onValueChange = { computer = it },
                            label = { Text(stringResource(R.string.params_computer_value)) },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                            keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus() }),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    SwitchRow(
                        label = stringResource(R.string.params_account),
                        checked = accountOn,
                        onCheckedChange = { accountOn = it },
                        enabled = actionsEnabled,
                    )
                    if (accountOn) {
                        OutlinedTextField(
                            value = accountName,
                            onValueChange = { accountName = it },
                            label = { Text(stringResource(R.string.params_account_name)) },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = accountPassword,
                            onValueChange = { accountPassword = it },
                            label = { Text(stringResource(R.string.params_account_password)) },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Password,
                                imeAction = ImeAction.Done,
                            ),
                            keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus() }),
                            visualTransformation = if (passwordVisible) {
                                VisualTransformation.None
                            } else {
                                PasswordVisualTransformation()
                            },
                            trailingIcon = {
                                IconButton(
                                    onClick = { passwordVisible = !passwordVisible },
                                    modifier = Modifier.semantics {
                                        contentDescription = showPasswordLabel
                                    },
                                ) {
                                    GlyphIcon(
                                        glyph = if (passwordVisible) Glyph.EyeOff else Glyph.Eye,
                                        size = 20.dp,
                                    )
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        SwitchRow(
                            label = stringResource(R.string.params_account_admin),
                            checked = accountAdmin,
                            onCheckedChange = { accountAdmin = it },
                            enabled = actionsEnabled,
                        )
                    }
                }
                SwitchRow(
                    label = stringResource(R.string.params_layout),
                    checked = layoutOn,
                    onCheckedChange = { layoutOn = it },
                    enabled = actionsEnabled,
                    hint = stringResource(R.string.params_layout_hint),
                )
                if (layoutOn) {
                    OutlinedTextField(
                        value = diskId,
                        onValueChange = { diskId = it.filter { ch -> ch.isDigit() } },
                        label = { Text(stringResource(R.string.params_disk_id)) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Number,
                            imeAction = ImeAction.Next,
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = declaredDiskSize,
                        onValueChange = { declaredDiskSize = it.filter { ch -> ch.isDigit() } },
                        label = { Text(stringResource(R.string.params_layout_disk_size)) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Number,
                            imeAction = ImeAction.Done,
                        ),
                        keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus() }),
                        isError = draftLayout.declaredSizeMb?.let { it > 0 } != true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (draftLayout.declaredSizeMb?.let { it > 0 } != true) {
                        Text(
                            text = stringResource(R.string.params_layout_disk_size_missing),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    val totalMb = diskLayoutTotalMb(draftLayout.partitions)
                    val remainingMb = diskLayoutRemainingMb(draftLayout)
                    when {
                        totalMb == null ->
                            Text(
                                text = stringResource(R.string.params_layout_overflow),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        remainingMb != null && remainingMb < 0 ->
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = stringResource(R.string.layout_total, totalMb),
                                    style = MaterialTheme.typography.labelSmall,
                                )
                                Text(
                                    text = stringResource(R.string.params_layout_over_by, -remainingMb),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.error,
                                )
                            }
                        remainingMb != null ->
                            Text(
                                text = stringResource(
                                    R.string.params_layout_usage,
                                    totalMb,
                                    draftLayout.declaredSizeMb ?: 0L,
                                    remainingMb,
                                ),
                                style = MaterialTheme.typography.labelSmall,
                            )
                        else ->
                            Text(
                                text = stringResource(R.string.layout_total, totalMb),
                                style = MaterialTheme.typography.labelSmall,
                            )
                    }
                    SwitchRow(
                        label = stringResource(R.string.params_layout_wipe),
                        checked = wipe,
                        onCheckedChange = { wipe = it },
                        enabled = actionsEnabled,
                    )
                    // The row editor mutates state on every keystroke; virtualizing keeps
                    // a 16-partition plan from rebuilding the whole form. The bound also
                    // prevents an unbounded LazyColumn inside the scrolling dialog.
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 320.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        itemsIndexed(
                            items = partitions,
                            key = { index, _ -> "layout-row-$index" },
                            contentType = { _, _ -> "layout-row" },
                        ) { index, draft ->
                            LayoutPartitionRow(
                                index = index,
                                draft = draft,
                                installTarget =
                                    diskLayoutInstallTargetPartitionId(draftLayout.partitions) ==
                                    index + 1,
                                actionsEnabled = actionsEnabled,
                                canMoveUp = index > 0,
                                canMoveDown = index < partitions.lastIndex,
                                onChange = { changed -> partitions[index] = changed },
                                onMoveUp = {
                                    val previous = partitions[index - 1]
                                    partitions[index - 1] = draft
                                    partitions[index] = previous
                                },
                                onMoveDown = {
                                    val next = partitions[index + 1]
                                    partitions[index + 1] = draft
                                    partitions[index] = next
                                },
                                onRemove = { partitions.removeAt(index) },
                            )
                        }
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        DiskPartitionRole.entries.forEach { role ->
                            FilledTonalButton(
                                onClick = {
                                    partitions.add(
                                        LayoutPartitionDraft(
                                            sizeText = defaultSizeMb(role).toString(),
                                            role = role,
                                            label = "",
                                        ),
                                    )
                                },
                                enabled = actionsEnabled,
                                modifier = Modifier.heightIn(min = 48.dp),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                            ) { Text(stringResource(roleText(role))) }
                        }
                    }
                    layoutProblems
                        .filterNot { it == AutounattendProblem.LayoutDiskSizeMissing }
                        .forEach { problem ->
                            Text(
                                text = autounattendProblemText(problem),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                    Text(
                        text = stringResource(R.string.params_layout_note),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (markers.isNotEmpty()) {
                    Text(
                        text = stringResource(R.string.unattend_destructive_note),
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.error,
                    )
                    markers.forEach { marker ->
                        Text(
                            text = marker,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
                if (planNeedsAck) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .toggleable(
                                value = destructiveAck,
                                enabled = actionsEnabled,
                                role = Role.Checkbox,
                                onValueChange = { destructiveAck = it },
                            ),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Checkbox(
                            checked = destructiveAck,
                            onCheckedChange = null,
                            enabled = actionsEnabled,
                        )
                        Text(
                            text = stringResource(R.string.unattend_ack_destructive),
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
                if (selectedImages.isNotEmpty()) {
                    Text(
                        text = stringResource(R.string.params_images, selectedImages.size),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
    }
}

/** Locally editable partition text; conversion never hides an invalid size as a valid one. */
private data class LayoutPartitionDraft(
    val sizeText: String,
    val role: DiskPartitionRole,
    val label: String,
) {
    fun toPartition(): LayoutPartition =
        LayoutPartition(
            sizeMb = sizeText.toLongOrNull() ?: 0L,
            role = role,
            label = label.trim().ifBlank { null },
        )
}

@Composable
private fun LayoutPartitionRow(
    index: Int,
    draft: LayoutPartitionDraft,
    installTarget: Boolean,
    actionsEnabled: Boolean,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    onChange: (LayoutPartitionDraft) -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onRemove: () -> Unit,
) {
    val moveUpLabel = stringResource(R.string.params_layout_move_up)
    val moveDownLabel = stringResource(R.string.params_layout_move_down)
    val removeLabel = stringResource(R.string.params_remove_partition)
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = stringResource(R.string.params_layout_partition, index + 1),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            IconButton(
                onClick = onMoveUp,
                enabled = actionsEnabled && canMoveUp,
                modifier = Modifier.semantics { contentDescription = moveUpLabel },
            ) { GlyphIcon(Glyph.ChevronUp, size = 20.dp) }
            IconButton(
                onClick = onMoveDown,
                enabled = actionsEnabled && canMoveDown,
                modifier = Modifier.semantics { contentDescription = moveDownLabel },
            ) { GlyphIcon(Glyph.ChevronDown, size = 20.dp) }
            IconButton(
                onClick = onRemove,
                enabled = actionsEnabled,
                colors = IconButtonDefaults.iconButtonColors(
                    contentColor = MaterialTheme.colorScheme.error,
                ),
                modifier = Modifier.semantics {
                    contentDescription = removeLabel
                },
            ) { GlyphIcon(Glyph.Close, size = 20.dp) }
        }
        if (installTarget) {
            Text(
                text = stringResource(R.string.params_layout_install_target, index + 1),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            OutlinedTextField(
                value = draft.sizeText,
                onValueChange = { text ->
                    onChange(draft.copy(sizeText = text.filter { it.isDigit() }))
                },
                label = { Text(stringResource(R.string.params_layout_size)) },
                singleLine = true,
                enabled = actionsEnabled,
                isError = draft.sizeText.toLongOrNull()?.let { it > 0 } != true,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Number,
                    imeAction = ImeAction.Next,
                ),
                modifier = Modifier.weight(1f),
            )
            LayoutRolePicker(
                role = draft.role,
                actionsEnabled = actionsEnabled,
                onRoleChange = { role -> onChange(draft.copy(role = role)) },
                modifier = Modifier.weight(1f),
            )
        }
        OutlinedTextField(
            value = draft.label,
            onValueChange = { text -> onChange(draft.copy(label = text)) },
            label = { Text(stringResource(R.string.params_layout_label)) },
            singleLine = true,
            enabled = actionsEnabled,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun LayoutRolePicker(
    role: DiskPartitionRole,
    actionsEnabled: Boolean,
    onRoleChange: (DiskPartitionRole) -> Unit,
    modifier: Modifier = Modifier,
) {
    CompactChoice(
        options = DiskPartitionRole.entries.map { it to stringResource(roleText(it)) },
        selected = role,
        onSelect = onRoleChange,
        modifier = modifier,
        enabled = actionsEnabled,
    )
}

internal fun unreadableText(problem: UnreadableProblem): Int = when (problem) {
    UnreadableProblem.NotUnattendRoot -> R.string.unattend_not_unattend
    UnreadableProblem.MalformedXml -> R.string.unattend_malformed
    UnreadableProblem.TooLarge -> R.string.unattend_too_large
    UnreadableProblem.IoFailure -> R.string.unattend_io_failure
    UnreadableProblem.Empty -> R.string.unattend_empty_file
}

private fun bindProblemText(problem: BindProblem): Int = when (problem) {
    BindProblem.NotOnPartition -> R.string.unattend_bind_not_on_partition
    BindProblem.TemplateUnreadable -> R.string.unattend_bind_template_unreadable
    BindProblem.OutsideScope -> R.string.unattend_bind_outside_scope
    BindProblem.DuplicateBinding -> R.string.unattend_bind_duplicate
    BindProblem.Unknown -> R.string.unattend_bind_unknown
}

private fun roleText(role: DiskPartitionRole): Int = when (role) {
    DiskPartitionRole.Efi -> R.string.params_role_efi
    DiskPartitionRole.Msr -> R.string.params_role_msr
    DiskPartitionRole.Primary -> R.string.params_role_primary
    DiskPartitionRole.Recovery -> R.string.params_role_recovery
}

private fun defaultSizeMb(role: DiskPartitionRole): Long = when (role) {
    DiskPartitionRole.Efi -> 100
    DiskPartitionRole.Msr -> 16
    DiskPartitionRole.Primary -> 4096
    DiskPartitionRole.Recovery -> 512
}
