package usb.ui


import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import usb.formatBinaryBytesPerSecond
import usb.formatBinarySize
import usb.fs.FormatCatalog
import usb.multitool.R
import usb.ventoy.AutounattendProblem

private val providerUriPattern = Regex("content://[^\\s,;)\\]]+")

/** Replace outgoing SAF URIs with the canonical display path. */
fun normalizeProviderText(text: String): String =
    providerUriPattern.replace(text) { normalizedRestorePath(it.value) }

/** Localized text for authored reducer/status messages. Raw errors never expose SAF URIs. */
@Composable
fun UiMessage.localized(): String =
    when (this) {
        is UiMessage.Raw -> normalizeProviderText(text)
        is UiMessage.Failure -> OperationPresentation.failureText(failure)
        is UiMessage.ReadScan -> readScanSummary(outcome)
        is UiMessage.Smart -> smartSummary(outcome)

        is UiMessage.InvalidTargetLayout -> {
            val detail = StringBuilder()
            for ((index, problem) in problems.distinct().withIndex()) {
                if (index > 0) detail.append("; ")
                detail.append(autounattendProblemText(problem))
            }
            stringResource(R.string.msg_target_layout_invalid, detail.toString())
        }
        is UiMessage.Key -> {
            val safeArgs = args.map { arg ->
                if (arg is String) normalizeProviderText(arg) else arg
            }
            when (key) {
            UiMessageKey.NoDevice -> stringResource(R.string.msg_no_device)
            UiMessageKey.PermissionRequired -> stringResource(R.string.msg_permission_required)
            UiMessageKey.DeviceBusy -> stringResource(R.string.msg_device_busy)
            UiMessageKey.DeviceDisconnected -> stringResource(R.string.msg_device_disconnected)
            UiMessageKey.Ready -> stringResource(R.string.msg_ready)
            UiMessageKey.WaitForOperation -> stringResource(R.string.msg_wait_for_operation)
            UiMessageKey.FormatUnsupported ->
                stringResource(R.string.msg_format_unsupported, *safeArgs.toTypedArray())
            UiMessageKey.InvalidFreeRegion -> stringResource(R.string.msg_invalid_free_region)
            UiMessageKey.RawRangeInvalid -> stringResource(R.string.msg_raw_range_invalid)
            UiMessageKey.RawShaMismatch -> stringResource(R.string.msg_raw_sha_mismatch)
            UiMessageKey.RawShaPending -> stringResource(R.string.msg_raw_sha_pending)
            UiMessageKey.NoIsoForLink -> stringResource(R.string.msg_no_iso_for_link)
            UiMessageKey.NoDeviceForLink -> stringResource(R.string.msg_no_device_for_link)
            UiMessageKey.LinkMismatch -> stringResource(R.string.msg_link_mismatch)
            UiMessageKey.EfiPartitionMissing ->
                stringResource(R.string.msg_efi_partition_missing, *safeArgs.toTypedArray())
            UiMessageKey.EfiGeometryUnknown -> stringResource(R.string.msg_efi_geometry_unknown)
            UiMessageKey.StagingFile ->
                stringResource(R.string.msg_staging_file, *safeArgs.toTypedArray())
            UiMessageKey.CannotChangeStaged -> stringResource(R.string.msg_cannot_change_staged)
            UiMessageKey.StagedImageReady ->
                stringResource(R.string.msg_staged_image_ready, *safeArgs.toTypedArray())
            UiMessageKey.CannotClearStaged -> stringResource(R.string.msg_cannot_clear_staged)
            UiMessageKey.StagedCleared -> stringResource(R.string.msg_staged_cleared)
            UiMessageKey.OperationInProgress -> stringResource(R.string.msg_operation_in_progress)
            UiMessageKey.SelfTestStarting -> stringResource(R.string.msg_self_test_starting)
            UiMessageKey.SmartReadStarting -> stringResource(R.string.msg_smart_read_starting)

            UiMessageKey.InvalidFolderName -> stringResource(R.string.msg_invalid_entry_name)
            UiMessageKey.SelectEntryToDelete -> stringResource(R.string.msg_select_entry_to_delete)
            UiMessageKey.SelectFileToDownload -> stringResource(R.string.msg_select_file_to_download)
            UiMessageKey.SelectPartitionFirst -> stringResource(R.string.msg_select_partition_first)
            UiMessageKey.ReadOnlyPartition ->
                stringResource(R.string.msg_read_only_partition, *safeArgs.toTypedArray())
            UiMessageKey.SelectedFileMissing -> stringResource(R.string.msg_selected_file_missing)
            UiMessageKey.FilesPickActive -> stringResource(R.string.msg_files_pick_active)
            UiMessageKey.FilesPickTargetInvalid ->
                stringResource(R.string.msg_files_pick_target_invalid)
            UiMessageKey.VentoyDataPartitionMissing ->
                stringResource(R.string.msg_ventoy_data_partition_missing)
            UiMessageKey.VentoyDataPartitionRequired ->
                stringResource(R.string.msg_ventoy_data_partition_required)
            UiMessageKey.ImportInspectionBusy ->
                stringResource(R.string.msg_import_inspection_busy)
            UiMessageKey.ImportPickerBusy ->
                stringResource(R.string.msg_import_picker_busy)
            UiMessageKey.ImportInspectionCancelling ->
                stringResource(R.string.msg_import_inspection_cancelling)
            UiMessageKey.ImportPickerTimedOut ->
                stringResource(R.string.msg_import_picker_timed_out)
            UiMessageKey.ImportPickerExhausted ->
                stringResource(R.string.msg_import_picker_exhausted)
            UiMessageKey.ImportPickerUnavailable ->
                stringResource(R.string.msg_import_picker_unavailable)
            UiMessageKey.AttachmentChangedReselectFile ->
                stringResource(R.string.msg_attachment_changed_reselect_file)
            UiMessageKey.AttachmentChangedReselectIso ->
                stringResource(R.string.msg_attachment_changed_reselect_iso)
            UiMessageKey.AttachmentChangedReselectTemplate ->
                stringResource(R.string.msg_attachment_changed_reselect_template)
            UiMessageKey.NoVentoyControlChange ->
                stringResource(R.string.msg_no_ventoy_control_change)
            UiMessageKey.NoVentoyPluginField ->
                stringResource(R.string.msg_no_ventoy_plugin_field)
            UiMessageKey.TemplateDestructiveSections ->
                stringResource(
                    R.string.msg_template_destructive_sections,
                    *safeArgs.toTypedArray(),
                )
            UiMessageKey.ImportFolderMissing ->
                stringResource(R.string.msg_import_folder_missing)
            UiMessageKey.OverwriteNotConfirmed ->
                stringResource(R.string.msg_overwrite_not_confirmed)
            UiMessageKey.ImageCleared -> stringResource(R.string.msg_image_cleared)
            UiMessageKey.ImageReady ->
                stringResource(R.string.msg_image_ready, *safeArgs.toTypedArray())
            UiMessageKey.WritingXml -> stringResource(R.string.msg_writing_xml, *safeArgs.toTypedArray())
            UiMessageKey.ConfirmTargetLayout ->
                stringResource(R.string.msg_confirm_target_layout)
            UiMessageKey.GeneratingUnattendXml ->
                stringResource(R.string.msg_generating_unattend_xml)
            UiMessageKey.GeneratingUnattendXmlLayout ->
                stringResource(R.string.msg_generating_unattend_xml_layout)
            UiMessageKey.WritingUnattendXml ->
                stringResource(R.string.msg_writing_unattend_xml)
            UiMessageKey.SelectIsoFile ->
                stringResource(R.string.msg_select_iso_file)
            UiMessageKey.SelectXmlTemplate ->
                stringResource(R.string.msg_select_xml_template)
            UiMessageKey.DirectoryConflictSkipOnly ->
                stringResource(R.string.msg_directory_conflict_skip_only, *safeArgs.toTypedArray())
            UiMessageKey.SafReplaceUnavailable ->
                stringResource(R.string.msg_saf_replace_unavailable, *safeArgs.toTypedArray())
            UiMessageKey.DuplicateVentoyKeys ->
                stringResource(R.string.settings_problem_duplicate_keys, *safeArgs.toTypedArray())
            UiMessageKey.ImportingInto ->
                stringResource(R.string.msg_importing_into, *safeArgs.toTypedArray())
            UiMessageKey.BackupCleared -> stringResource(R.string.msg_backup_cleared)
            UiMessageKey.BackupReady -> stringResource(R.string.msg_backup_ready, *safeArgs.toTypedArray())
            UiMessageKey.RescueImageCleared -> stringResource(R.string.msg_rescue_image_cleared)
            UiMessageKey.RescueImageReady ->
                stringResource(R.string.msg_rescue_image_ready, *safeArgs.toTypedArray())
            UiMessageKey.RescueMapCleared -> stringResource(R.string.msg_rescue_map_cleared)
            UiMessageKey.RescueMapRequired -> stringResource(R.string.msg_rescue_map_required)
            UiMessageKey.UploadSelectionEmpty -> stringResource(R.string.msg_upload_selection_empty)
            UiMessageKey.UploadQueued -> stringResource(R.string.msg_upload_queued)
            UiMessageKey.RescueMapReady ->
                stringResource(R.string.msg_rescue_map_ready, *safeArgs.toTypedArray())
            UiMessageKey.ChooseGptBackup -> stringResource(R.string.msg_choose_gpt_backup)
            UiMessageKey.ChooseRescueFiles -> stringResource(R.string.msg_choose_rescue_files)
            UiMessageKey.ChooseBackupFolder -> stringResource(R.string.msg_choose_backup_folder)
            UiMessageKey.BackupFolderReady ->
                stringResource(R.string.msg_backup_folder_ready, *safeArgs.toTypedArray())
            UiMessageKey.BackupFolderPermissionLost ->
                stringResource(R.string.msg_backup_folder_permission_lost)
            UiMessageKey.BackupFolderTargetChanged ->
                stringResource(R.string.msg_backup_folder_target_changed)
            UiMessageKey.BackupFolderActionLost ->
                stringResource(R.string.msg_backup_folder_action_lost)
            UiMessageKey.BackupFolderTargetUnverifiable ->
                stringResource(R.string.msg_backup_folder_target_unverifiable)
            UiMessageKey.CheckingArchive -> stringResource(R.string.msg_checking_archive)
            UiMessageKey.ArchiveEmpty -> stringResource(R.string.msg_archive_empty)
            UiMessageKey.ArchiveMissingImage -> stringResource(R.string.msg_archive_missing_image)
            UiMessageKey.ArchiveMissingMap -> stringResource(R.string.msg_archive_missing_map)
            UiMessageKey.ArchiveMultipleImages ->
                stringResource(R.string.msg_archive_multiple_images, *safeArgs.toTypedArray())
            UiMessageKey.ArchiveUnexpectedFiles ->
                stringResource(R.string.msg_archive_unexpected_files, *safeArgs.toTypedArray())
            UiMessageKey.ArchiveUnreadable ->
                stringResource(R.string.msg_archive_unreadable, *safeArgs.toTypedArray())
            UiMessageKey.SourceInspectionRejected ->
                stringResource(R.string.msg_source_inspection_rejected, *safeArgs.toTypedArray())
            UiMessageKey.RescueMapSectorSizeMismatch ->
                stringResource(R.string.msg_rescue_map_sector_size_mismatch, *safeArgs.toTypedArray())
            UiMessageKey.RescueMapSectorSizeUnknown ->
                stringResource(R.string.msg_rescue_map_sector_size_unknown)
            UiMessageKey.RescueMapDiskTooSmall ->
                stringResource(R.string.msg_rescue_map_disk_too_small, *safeArgs.toTypedArray())
            UiMessageKey.RescueMapImageTooShort ->
                stringResource(
                    R.string.msg_rescue_map_image_too_short,
                    *safeArgs.toTypedArray(),
                )
            UiMessageKey.RescueMapImageGeometryOverflow ->
                stringResource(R.string.msg_rescue_map_image_geometry_overflow)
            UiMessageKey.RescueMapPartialCopy ->
                stringResource(R.string.msg_rescue_map_partial_copy, *safeArgs.toTypedArray())
            UiMessageKey.GptBackupSectorSizeMismatch ->
                stringResource(R.string.msg_gpt_backup_sector_size_mismatch, *safeArgs.toTypedArray())
            UiMessageKey.GptBackupDiskMismatch ->
                stringResource(R.string.msg_gpt_backup_disk_mismatch, *safeArgs.toTypedArray())
            UiMessageKey.SelectImageFirst -> stringResource(R.string.msg_select_image_first)
            UiMessageKey.CorruptTableCreate -> stringResource(R.string.msg_corrupt_table_create)
            UiMessageKey.VentoyStoreUnavailable ->
                stringResource(R.string.msg_ventoy_store_unavailable)
            UiMessageKey.Probing -> stringResource(R.string.msg_probing)
            UiMessageKey.NoPartitionsFound -> stringResource(R.string.msg_no_partitions_found)
            UiMessageKey.ProbeCancelled -> stringResource(R.string.msg_probe_cancelled)
            UiMessageKey.ProbeFailed -> stringResource(R.string.msg_probe_failed, *safeArgs.toTypedArray())
            UiMessageKey.SavedFile -> stringResource(R.string.msg_saved_file, *safeArgs.toTypedArray())
            UiMessageKey.UploadCleanupFailed ->
                stringResource(R.string.msg_upload_cleanup_failed, *safeArgs.toTypedArray())
            UiMessageKey.StagingLeftovers ->
                stringResource(R.string.msg_staging_leftovers, *safeArgs.toTypedArray())
            UiMessageKey.StaleStagedImage -> stringResource(R.string.msg_stale_staged_image)
            UiMessageKey.CannotDeleteStaging ->
                stringResource(R.string.msg_cannot_delete_staging, *safeArgs.toTypedArray())
            UiMessageKey.CannotStage -> stringResource(R.string.msg_cannot_stage)
            UiMessageKey.CannotReadUsb ->
                if (safeArgs.isEmpty()) {
                    stringResource(R.string.msg_cannot_read_usb)
                } else {
                    stringResource(R.string.msg_cannot_read_usb_detail, *safeArgs.toTypedArray())
                }
            UiMessageKey.CannotReadPartitionTable ->
                if (safeArgs.isEmpty()) {
                    stringResource(R.string.msg_cannot_read_partition_table)
                } else {
                    stringResource(
                        R.string.msg_cannot_read_partition_table_detail,
                        *safeArgs.toTypedArray(),
                    )
                }
            UiMessageKey.FolderListChanged -> stringResource(R.string.msg_folder_list_changed)
            UiMessageKey.CreatedFolder ->
                stringResource(R.string.msg_created_folder, *safeArgs.toTypedArray())
            UiMessageKey.DeletedPath -> stringResource(R.string.msg_deleted_path, *safeArgs.toTypedArray())
            UiMessageKey.BatchDeleted ->
                stringResource(R.string.msg_batch_deleted, *safeArgs.toTypedArray())
            UiMessageKey.BatchSaved ->
                stringResource(R.string.msg_batch_saved, *safeArgs.toTypedArray())
            UiMessageKey.UploadedFile -> stringResource(R.string.msg_uploaded_file, *safeArgs.toTypedArray())
            UiMessageKey.CannotOpenUsb ->
                stringResource(R.string.msg_cannot_open_usb)
            UiMessageKey.VolumeSyncUnconfirmed ->
                if (safeArgs.isEmpty()) {
                    stringResource(R.string.msg_volume_sync_unconfirmed_no_cause)
                } else {
                    stringResource(
                        R.string.msg_volume_sync_unconfirmed,
                        *safeArgs.toTypedArray(),
                    )
                }
            UiMessageKey.EjectSucceeded ->
                stringResource(R.string.msg_eject_succeeded, *safeArgs.toTypedArray())
            UiMessageKey.EjectStarted -> stringResource(R.string.msg_eject_started)
            UiMessageKey.EjectBusy -> stringResource(R.string.msg_eject_busy)
            UiMessageKey.EjectStale -> stringResource(R.string.msg_eject_stale)
            UiMessageKey.EjectRescanRequired ->
                stringResource(R.string.msg_eject_rescan_required)
            UiMessageKey.DeleteStagingFailed ->
                stringResource(R.string.msg_delete_staging_failed, *safeArgs.toTypedArray())
            UiMessageKey.InvalidEntryName -> stringResource(R.string.msg_invalid_entry_name)
            UiMessageKey.RenameSameName -> stringResource(R.string.msg_rename_same_name)
            UiMessageKey.RenamedPath ->
                stringResource(R.string.msg_renamed_path, *safeArgs.toTypedArray())
            UiMessageKey.TargetChanged -> stringResource(R.string.msg_target_changed)
            UiMessageKey.TableDamaged -> stringResource(R.string.msg_table_damaged)
            UiMessageKey.PartitionGeometryUnknown ->
                stringResource(R.string.msg_partition_geometry_unknown)
            UiMessageKey.GptPrimaryDamaged -> stringResource(R.string.msg_gpt_primary_damaged)
            UiMessageKey.PartitionTableAmbiguous ->
                stringResource(R.string.msg_partition_table_ambiguous)
            UiMessageKey.PartitionNameUnsupported ->
                stringResource(R.string.msg_partition_name_unsupported)
            UiMessageKey.InvalidPartitionName ->
                stringResource(R.string.msg_invalid_partition_name, *safeArgs.toTypedArray())
            UiMessageKey.InvalidVolumeLabel ->
                stringResource(R.string.msg_invalid_volume_label, *safeArgs.toTypedArray())
            UiMessageKey.VolumeLabelUnsupported ->
                stringResource(R.string.msg_volume_label_unsupported, *safeArgs.toTypedArray())
            UiMessageKey.FilesystemUnknown -> stringResource(R.string.msg_filesystem_unknown)
            UiMessageKey.SchemeAlreadyCurrent ->
                stringResource(R.string.msg_scheme_already_current)
            UiMessageKey.SchemeUnknown -> stringResource(R.string.msg_scheme_unknown)
            UiMessageKey.GptRepairRequiresGpt ->
                stringResource(R.string.msg_gpt_repair_requires_gpt)
            UiMessageKey.SchemeBackupMetadataUnknown ->
                stringResource(R.string.msg_scheme_backup_metadata_unknown)
            UiMessageKey.SchemeBackupUnverified ->
                stringResource(R.string.msg_scheme_backup_unverified)
            UiMessageKey.SchemeMbrTooLarge ->
                stringResource(R.string.msg_scheme_mbr_too_large)
            UiMessageKey.SchemeMetadataUnverified -> stringResource(R.string.msg_scheme_metadata_unverified)
            UiMessageKey.Success -> stringResource(R.string.msg_success)
            UiMessageKey.CancelledStatus -> stringResource(R.string.msg_cancelled)
            UiMessageKey.FailedStatus -> stringResource(R.string.msg_failed)
            UiMessageKey.PartialStatus -> stringResource(R.string.msg_partial)
            UiMessageKey.RunningStatus -> stringResource(R.string.msg_running)
            UiMessageKey.QueuedStatus -> stringResource(R.string.msg_queued)
            UiMessageKey.XmlOverwriteRequired ->
                stringResource(R.string.msg_xml_overwrite_required)
            UiMessageKey.ConfirmXmlOverwrite ->
                stringResource(R.string.msg_confirm_xml_overwrite)
            UiMessageKey.LogCopied -> stringResource(R.string.msg_log_copied)
            UiMessageKey.TraceExported -> stringResource(R.string.msg_trace_exported)
            UiMessageKey.TraceExportFailed -> stringResource(R.string.msg_trace_export_failed)
            UiMessageKey.DiagnosticsExportDone ->
                stringResource(R.string.diagnostics_export_done)
            UiMessageKey.DiagnosticsExportFailed ->
                stringResource(R.string.diagnostics_export_failed)
            UiMessageKey.SettingsSourceInvalid ->
                stringResource(R.string.msg_settings_source_invalid)
            UiMessageKey.SettingsSourceStale ->
                stringResource(R.string.msg_settings_source_stale)
            UiMessageKey.SettingsSourceUnavailable ->
                stringResource(R.string.msg_settings_source_unavailable)
            UiMessageKey.ExfatPartitionRequired ->
                stringResource(R.string.msg_exfat_partition_required)
            UiMessageKey.ExfatCheckRequired ->
                stringResource(R.string.msg_exfat_check_required)
            UiMessageKey.PersistenceInvalid ->
                stringResource(R.string.msg_persistence_invalid)
            UiMessageKey.PersistenceNeedsConf ->
                stringResource(R.string.msg_persistence_needs_conf)
            UiMessageKey.PersistenceTooLarge ->
                stringResource(R.string.msg_persistence_too_large)
            UiMessageKey.IsoHashFailed ->
                stringResource(R.string.msg_iso_hash_failed)
            UiMessageKey.ReconnectUsbRequested ->
                stringResource(R.string.msg_reconnect_usb_requested)
            UiMessageKey.UasDeviceUnsupported ->
                stringResource(R.string.uas_device_unsupported)
            UiMessageKey.VentoyImageMissing ->
                stringResource(R.string.ui_ventoy_msg_image_missing)
            UiMessageKey.VentoyImageListChanged ->
                stringResource(R.string.ui_ventoy_msg_image_list_changed)
            UiMessageKey.VentoyBindingsChanged ->
                stringResource(R.string.ui_ventoy_msg_bindings_changed)
            UiMessageKey.VentoyUnlinkConfirm ->
                stringResource(
                    R.string.ui_ventoy_msg_unlink_confirm,
                    *safeArgs.toTypedArray(),
                )
            UiMessageKey.VentoyUnlinking ->
                stringResource(R.string.ui_ventoy_msg_unlinking, *safeArgs.toTypedArray())
            UiMessageKey.VentoyGenerationPlanChanged ->
                stringResource(R.string.ui_ventoy_msg_plan_changed)
            UiMessageKey.VentoyXmlCannotExtend ->
                stringResource(R.string.ui_ventoy_msg_xml_cannot_extend)
            UiMessageKey.VentoyAttachmentChanged ->
                stringResource(R.string.ui_ventoy_msg_attachment_changed)
            UiMessageKey.VentoyImportExists ->
                stringResource(R.string.ui_ventoy_msg_import_exists, *safeArgs.toTypedArray())
            UiMessageKey.VentoyIsoNotOnDataPartition ->
                stringResource(
                    R.string.ui_ventoy_msg_iso_not_on_data,
                    *safeArgs.toTypedArray(),
                )
            UiMessageKey.VentoyImportWaiting ->
                stringResource(R.string.ui_ventoy_msg_import_waiting, *safeArgs.toTypedArray())
            UiMessageKey.VentoyRecoveryNeedsPinnedRelease ->
                stringResource(R.string.ui_ventoy_msg_recovery_unpinned)
            UiMessageKey.VentoyIsoCandidatesLoadFailed ->
                stringResource(R.string.ui_ventoy_p1_iso_candidates_load_failed)
            UiMessageKey.VentoyImageLinksLoadFailed ->
                stringResource(R.string.ui_ventoy_p1_image_links_load_failed)
            UiMessageKey.VentoyBindingsLoadFailed ->
                stringResource(R.string.ui_ventoy_p1_bindings_load_failed)
            UiMessageKey.VentoyGlobalSettingsReadFailed ->
                stringResource(R.string.ui_ventoy_p1_global_settings_read_failed)
            UiMessageKey.VentoyControlKeyEmpty ->
                stringResource(R.string.settings_problem_key_empty)
            UiMessageKey.VentoyControlKeyTooLong ->
                stringResource(R.string.settings_problem_key_too_long, *safeArgs.toTypedArray())
            UiMessageKey.VentoyControlKeyCharset ->
                stringResource(R.string.settings_problem_key_charset)
            UiMessageKey.VentoyControlValueTooLong ->
                stringResource(R.string.settings_problem_value_too_long, *safeArgs.toTypedArray())
            UiMessageKey.VentoyControlValueControlChars ->
                stringResource(R.string.settings_problem_value_control_chars)
            UiMessageKey.VentoyControlValueNotAllowed ->
                stringResource(
                    R.string.settings_problem_value_not_allowed,
                    *safeArgs.toTypedArray(),
                )
            UiMessageKey.VentoyControlDuplicateKey ->
                stringResource(R.string.settings_problem_duplicate_key, *safeArgs.toTypedArray())
            }
        }
    }

/** Localized target-layout problem; the single mapping for dialogs and status messages. */
@Composable
internal fun autounattendProblemText(problem: AutounattendProblem): String =
    stringResource(
        when (problem) {
            AutounattendProblem.BadLanguageTag -> R.string.unattend_problem_language
            AutounattendProblem.BadComputerName -> R.string.unattend_problem_computer
            AutounattendProblem.BadAccountName -> R.string.unattend_problem_account
            AutounattendProblem.BadPartitionLabel -> R.string.unattend_problem_partition_label
            AutounattendProblem.LayoutOverlaps -> R.string.unattend_problem_layout_overlap
            AutounattendProblem.LayoutTooLarge -> R.string.unattend_problem_layout_size
            AutounattendProblem.LayoutSizeOverflow -> R.string.unattend_problem_layout_overflow
            AutounattendProblem.LayoutExceedsDiskSize -> R.string.unattend_problem_layout_exceeds
            AutounattendProblem.LayoutDiskSizeMissing ->
                R.string.unattend_problem_layout_disk_size_missing
            AutounattendProblem.LayoutIncomplete -> R.string.unattend_problem_layout_incomplete
            AutounattendProblem.LayoutImageInstallNotSupported ->
                R.string.unattend_problem_image_install
        },
    )

/** Formats structured scan numbers with current Compose locale resources. */
@Composable
fun readScanSummary(outcome: ReadScanOutcome): String {
    val speed = outcome.averageBytesPerSecond
        ?.let { formatBinaryBytesPerSecond(it, LocalAppNumberLocale.current) }
        ?: stringResource(R.string.diagnostics_read_speed_unavailable)
    return stringResource(
        R.string.msg_read_scan_result,
        outcome.sectorsRead.toString(),
        outcome.totalSectors.toString(),
        outcome.unreadableSectors.toString(),
        outcome.failedRangeCount,
        speed,
    )
}

/** Formats structured SMART probe facts with current Compose locale resources. */
@Composable
fun smartSummary(outcome: SmartOutcome): String {
    val availability = stringResource(
        when (outcome.availability) {
            usb.device.SmartAvailability.Available -> R.string.diagnostics_smart_available
            usb.device.SmartAvailability.Unsupported -> R.string.diagnostics_smart_unsupported
            usb.device.SmartAvailability.Unavailable -> R.string.diagnostics_smart_unavailable
        },
    )
    val model = outcome.model ?: stringResource(R.string.diagnostics_smart_value_absent)
    val realloc = outcome.reallocatedRaw?.toString()
        ?: stringResource(R.string.diagnostics_smart_value_absent)
    val checksum = when (outcome.checksumOk) {
        true -> stringResource(R.string.diagnostics_smart_checksum_ok)
        false -> stringResource(R.string.diagnostics_smart_checksum_mismatch)
        null -> stringResource(R.string.diagnostics_smart_value_absent)
    }
    val base = stringResource(
        R.string.msg_smart_result,
        availability,
        model,
        outcome.attributeCount,
        realloc,
        checksum,
    )
    val detail = outcome.detail?.takeIf { it.isNotBlank() } ?: return base
    return base + "\n" + detail
}



internal data class DestructivePresentation(
    @StringRes val action: Int,
    @StringRes val statusTitle: Int,
    @StringRes val confirmTitle: Int = R.string.confirm_title,
    val dataLosing: Boolean = false,
)

internal fun DestructiveAction.presentation(): DestructivePresentation =
    when (this) {
        DestructiveAction.WIPE -> DestructivePresentation(
            action = R.string.action_wipe,
            statusTitle = R.string.status_title_wipe,
            confirmTitle = R.string.confirm_title_wipe,
            dataLosing = true,
        )
        DestructiveAction.VENTOY_INSTALL -> DestructivePresentation(
            action = R.string.action_ventoy_install,
            statusTitle = R.string.status_title_ventoy_install,
            dataLosing = true,
        )
        DestructiveAction.VENTOY_UPDATE -> DestructivePresentation(
            action = R.string.action_ventoy_update,
            statusTitle = R.string.status_title_ventoy_update,
        )
        DestructiveAction.RAW_WRITE -> DestructivePresentation(
            action = R.string.action_raw_write,
            statusTitle = R.string.status_title_raw_write,
        )
        DestructiveAction.FORMAT_PARTITION -> DestructivePresentation(
            action = R.string.action_format_partition,
            statusTitle = R.string.status_title_format_partition,
            confirmTitle = R.string.confirm_title_format,
            dataLosing = true,
        )
        DestructiveAction.DELETE_PARTITION -> DestructivePresentation(
            action = R.string.action_delete_partition,
            statusTitle = R.string.status_title_delete_partition,
        )
        DestructiveAction.CREATE_PARTITION -> DestructivePresentation(
            action = R.string.action_create_partition,
            statusTitle = R.string.status_title_create_partition,
        )
        DestructiveAction.GPT_REPAIR -> DestructivePresentation(
            action = R.string.action_gpt_repair,
            statusTitle = R.string.status_title_gpt_repair,
            confirmTitle = R.string.confirm_title_gpt_repair,
        )
        DestructiveAction.GPT_RESTORE -> DestructivePresentation(
            action = R.string.action_gpt_restore,
            statusTitle = R.string.status_title_gpt_restore,
            confirmTitle = R.string.confirm_title_gpt_restore,
        )
        DestructiveAction.RESCUE_RESTORE -> DestructivePresentation(
            action = R.string.action_rescue_restore,
            statusTitle = R.string.status_title_rescue_restore,
        )
        DestructiveAction.VENTOY_LINK_XML -> DestructivePresentation(
            action = R.string.action_ventoy_link_xml,
            statusTitle = R.string.status_title_ventoy_link_xml,
        )
        DestructiveAction.SET_PARTITION_ROLE -> DestructivePresentation(
            action = R.string.action_set_partition_role,
            statusTitle = R.string.status_title_set_partition_role,
            confirmTitle = R.string.confirm_title_partition_role,
        )
        DestructiveAction.SET_PARTITION_BOOTABLE -> DestructivePresentation(
            action = R.string.action_set_partition_bootable,
            statusTitle = R.string.status_title_set_partition_bootable,
        )
        DestructiveAction.RENAME_PARTITION -> DestructivePresentation(
            action = R.string.action_rename_partition,
            statusTitle = R.string.status_title_rename_partition,
        )
        DestructiveAction.RENAME_VOLUME_LABEL -> DestructivePresentation(
            action = R.string.action_rename_volume_label,
            statusTitle = R.string.status_title_rename_volume_label,
        )
        DestructiveAction.INITIALIZE_PARTITION_TABLE -> DestructivePresentation(
            action = R.string.action_initialize_table,
            statusTitle = R.string.status_title_initialize_table,
            dataLosing = true,
        )
        DestructiveAction.VENTOY_UNATTEND_XML_WRITE -> DestructivePresentation(
            action = R.string.action_ventoy_unattend_write,
            statusTitle = R.string.status_title_ventoy_unattend_write,
        )
        DestructiveAction.VENTOY_UNATTEND_DISK_LAYOUT -> DestructivePresentation(
            action = R.string.action_ventoy_unattend_layout,
            statusTitle = R.string.status_title_ventoy_unattend_layout,
        )
        DestructiveAction.F3_CAPACITY_PROBE -> DestructivePresentation(
            action = R.string.action_f3_probe,
            statusTitle = R.string.status_title_f3_probe,
            confirmTitle = R.string.confirm_title_f3_probe,
        )
        DestructiveAction.EXFAT_REPAIR -> DestructivePresentation(
            action = R.string.action_exfat_repair,
            statusTitle = R.string.status_title_exfat_repair,
            confirmTitle = R.string.confirm_title_exfat_repair,
        )
    }

@Composable
fun DestructiveAction.label(): String = stringResource(presentation().action)

/**
 * Nominative noun phrase for the permanent status line and details dialog.
 * Confirmation dialogs keep [label] (accusative / gerund wording).
 */
@Composable
fun DestructiveAction.statusTitle(): String = stringResource(presentation().statusTitle)

@Composable
fun operationStateLabel(state: OperationState): String =
    when (state) {
        OperationState.Queued -> stringResource(R.string.op_queued)
        OperationState.Running -> stringResource(R.string.op_running)
        OperationState.Completed -> stringResource(R.string.op_completed)
        OperationState.Cancelled -> stringResource(R.string.op_cancelled)
        OperationState.Failed -> stringResource(R.string.op_failed)
        OperationState.Partial -> stringResource(R.string.op_partial)
    }

/**
 * One dialog line. [monospace] marks machine facts (a serial) that must not be reflowed
 * like prose; the renderer keeps them in a small monospace style.
 */
data class ConfirmationLine(val text: String, val monospace: Boolean = false)

/**
 * Action-specific dialog title. The generic [R.string.confirm_title] stays only for
 * actions that genuinely have no specific wording.
 */
@Composable
fun confirmationTitle(confirmation: DestructiveConfirmation): String =
    stringResource(confirmation.action.presentation().confirmTitle)

/** Data-losing confirmations: the enabled confirm button reads as an error, not primary. */
internal fun isDataLosingConfirmation(confirmation: DestructiveConfirmation): Boolean =
    requiresExplicitAcknowledgement(confirmation.action) ||
        (confirmation.action == DestructiveAction.SET_PARTITION_ROLE &&
            confirmation.partitionRole == PartitionRole.Efi)

/**
 * Actions whose confirmation must carry an explicit "I understand" tick. Only actions that
 * can erase user data on the drive qualify; a rename, a boot flag, a Ventoy update that
 * keeps files, or a metadata repair keeps its own warning without claiming data loss.
 */
internal fun requiresExplicitAcknowledgement(action: DestructiveAction): Boolean =
    when (action) {
        DestructiveAction.WIPE,
        DestructiveAction.VENTOY_INSTALL,
        DestructiveAction.RAW_WRITE,
        DestructiveAction.FORMAT_PARTITION,
        DestructiveAction.DELETE_PARTITION,
        DestructiveAction.INITIALIZE_PARTITION_TABLE,
        DestructiveAction.GPT_RESTORE,
        DestructiveAction.RESCUE_RESTORE,
        DestructiveAction.GPT_REPAIR,
        -> true

        else -> false
    }

/**
 * Help-sheet body blocks: blank lines separate blocks, `**term**` renders bold.
 * PROSE: `**Name** is the entry name.` → bold "Name", plain remainder.
 */
private val HELP_BLOCK_BREAK = Regex("\\n\\s*\\n")
private val HELP_BOLD = Regex("\\*\\*(.+?)\\*\\*")

internal fun helpBlocks(text: String): List<AnnotatedString> =
    text.split(HELP_BLOCK_BREAK).mapNotNull { block ->
        block.takeIf { it.isNotBlank() }?.let {
            buildAnnotatedString {
                var index = 0
                HELP_BOLD.findAll(it).forEach { match ->
                    append(it.substring(index, match.range.first))
                    withStyle(SpanStyle(fontWeight = FontWeight.Bold)) {
                        append(match.groupValues[1])
                    }
                    index = match.range.last + 1
                }
                append(it.substring(index))
            }
        }
    }

/**
 * Text lines for the destructive confirmation. All authored text comes from resources;
 * system/engine details are not part of this dialog. The device is shown by its display
 * form (label + capacity) with the serial on its own line — never the matching identity.
 */
@Composable
fun confirmationLines(confirmation: DestructiveConfirmation): List<ConfirmationLine> {
    val actionLabel =
        when {
            confirmation.action == DestructiveAction.INITIALIZE_PARTITION_TABLE ->
                stringResource(R.string.confirm_action_initialize_table)
            confirmation.action == DestructiveAction.FORMAT_PARTITION &&
                confirmation.formatId != null ->
                stringResource(
                    R.string.confirm_action_format_as,
                    confirmation.targetPartitionName ?: confirmation.action.label(),
                    FormatCatalog.label(confirmation.formatId),
                )
            else -> confirmation.action.label()
        }
    val serial = confirmation.identity.serialNumber?.trim()?.takeIf { it.isNotEmpty() }
    val lines = mutableListOf(
        stringResource(
            R.string.confirm_base,
            actionLabel,
            confirmation.identity.displayName(LocalAppNumberLocale.current),
        ),
    )
    // Backup-GPT repair preserves every partition, a Ventoy update keeps the data
    // partition, and the F3 probe restores every block it touched: saying "cannot be
    // undone" for any of these would misstate what is at risk.
    if (confirmation.action != DestructiveAction.GPT_REPAIR &&
        confirmation.action != DestructiveAction.VENTOY_UPDATE &&
        confirmation.action != DestructiveAction.F3_CAPACITY_PROBE &&
        confirmation.action != DestructiveAction.EXFAT_REPAIR
    ) {
        lines += stringResource(R.string.confirm_irreversible)
        if (confirmation.action == DestructiveAction.FORMAT_PARTITION) {
            lines += stringResource(R.string.confirm_format_not_cancelable)
        }
    } else when (confirmation.action) {
        DestructiveAction.GPT_REPAIR -> {
            lines += stringResource(R.string.confirm_repair_keeps)
            if (confirmation.initialPartitionNames.size == confirmation.initialPartitions.size &&
                confirmation.initialPartitionNames.isNotEmpty()
            ) {
                // One counted line; the details card and layout review already enumerate
                // each partition, so repeating every name here only inflates the warning.
                lines += stringResource(
                    R.string.confirm_repair_kept_count,
                    confirmation.initialPartitionNames.size,
                )
            }
        }
        DestructiveAction.F3_CAPACITY_PROBE ->
            lines += stringResource(R.string.confirm_f3_probe_note)
        DestructiveAction.EXFAT_REPAIR ->
            lines += stringResource(R.string.confirm_exfat_repair_note)
        else -> Unit
    }
    // One dialog serves both Ventoy actions, so each states its own data effect: only
    // install erases data, and update promises preservation without claiming atomicity.
    when (confirmation.action) {
        DestructiveAction.VENTOY_INSTALL ->
            lines += stringResource(R.string.confirm_ventoy_install_erases)
        DestructiveAction.VENTOY_UPDATE ->
            lines += stringResource(R.string.confirm_ventoy_update_preserves)
        else -> Unit
    }
    confirmation.ventoyRelease?.let { release ->
        lines += stringResource(R.string.confirm_ventoy_release, release.release)
        if (release is usb.ventoy.VentoyReleaseSource.Downloaded) {
            lines += if (release.provenance.independentlyPinned) {
                stringResource(
                    R.string.confirm_ventoy_provenance,
                    release.provenance.archiveSha256,
                    release.provenance.sourceUrl,
                )
            } else {
                stringResource(
                    R.string.confirm_ventoy_unpinned,
                    release.provenance.sourceUrl,
                )
            }
        }
    }
    confirmation.targetPartitionName?.let { name ->
        if (confirmation.action == DestructiveAction.DELETE_PARTITION) {
            val sizeLabel = deletePartitionSizeLabel(
                confirmation,
                LocalAppNumberLocale.current,
            )
            lines += if (sizeLabel != null) {
                stringResource(R.string.confirm_target_partition_with_size, name, sizeLabel)
            } else {
                stringResource(R.string.confirm_target_partition, name)
            }
        } else {
            lines += stringResource(R.string.confirm_target_partition, name)
        }
    }
    val createCount = confirmation.createSectorCount
    confirmation.createStartLba?.let { start ->
        if (createCount == null || createCount == 0UL) return@let
        val count = createCount
        lines += stringResource(
            R.string.confirm_create_range,
            start.toLong(),
            (start + count - 1UL).toLong(),
            count.toLong(),
        )
    }
    if (confirmation.action == DestructiveAction.CREATE_PARTITION) {
        confirmation.createName?.takeIf { it.isNotBlank() }?.let { name ->
            lines += stringResource(R.string.confirm_create_name, name)
        }
        confirmation.createFormatId?.let { id ->
            lines += stringResource(R.string.confirm_create_format, FormatCatalog.label(id))
        }
        confirmation.volumeLabel.takeIf { it.isNotBlank() }?.let { label ->
            lines += stringResource(R.string.confirm_create_volume_label, label)
        }
    }
    if (confirmation.action == DestructiveAction.RENAME_PARTITION) {
        confirmation.partitionName?.takeIf { it.isNotBlank() }?.let { name ->
            lines += stringResource(R.string.confirm_partition_name, name)
        }
    }
    if (confirmation.action == DestructiveAction.RENAME_VOLUME_LABEL) {
        confirmation.volumeLabel.takeIf { it.isNotBlank() }?.let { label ->
            lines += stringResource(R.string.confirm_volume_label, label)
        }
    }
    confirmation.partitionRole?.let { role ->
        lines += stringResource(
            R.string.confirm_partition_role,
            stringResource(
                if (role == PartitionRole.Efi) {
                    R.string.partition_role_efi
                } else {
                    R.string.partition_role_data
                },
            ),
        )
    }
    confirmation.partitionBootable?.let { bootable ->
        lines += stringResource(
            R.string.confirm_partition_bootable,
            stringResource(
                if (bootable) R.string.answer_yes else R.string.answer_no,
            ),
        )
    }
    if (confirmation.action == DestructiveAction.INITIALIZE_PARTITION_TABLE) {
        confirmation.targetScheme?.let { scheme ->
            lines += stringResource(R.string.confirm_initialize_scheme, scheme.toTableScheme().name)
        }
        if (!confirmation.initialTableRecognized) {
            lines += stringResource(R.string.confirm_initialize_unrecognized)
        }
        if (confirmation.initialPartitions.isNotEmpty()) {
            if (confirmation.initialPartitionNames.size == confirmation.initialPartitions.size) {
                if (confirmation.initialPartitionNames.size == 1) {
                    lines += stringResource(
                        R.string.confirm_erase_partition,
                        confirmation.initialPartitionNames.first(),
                    )
                } else {
                    val resources = LocalResources.current
                    val items = confirmation.initialPartitionNames.joinToString("\n") { name ->
                        resources.getString(R.string.confirm_erase_partition_item, name)
                    }
                    lines += stringResource(R.string.confirm_erase_partitions_list, items)
                }
            } else {
                lines += stringResource(R.string.confirm_initialize_partitions, confirmation.initialPartitions.size)
            }
        }
        lines += stringResource(R.string.confirm_initialize_outcome)
    }
    if (confirmation.action == DestructiveAction.RAW_WRITE) {
        val start = confirmation.rawStartLba
        val count = confirmation.rawSectorCount
        if (start != null && count != null && count > 0UL) {
            lines += stringResource(
                R.string.confirm_raw_range,
                start.toLong(),
                (start + count - 1UL).toLong(),
                count.toLong(),
            )
            // The sector range alone does not tell most people how much data is about
            // to be replaced; name the exact byte span too.
            val sectorBytes = confirmation.diskSectorSize?.takeIf { it > 0 }?.toULong()
            val writeBytes = if (sectorBytes != null &&
                sectorBytes > 0UL && count <= ULong.MAX_VALUE / sectorBytes
            ) {
                count * sectorBytes
            } else {
                confirmation.rawDecodedBytes?.takeIf { it >= 0L }?.toULong()
            }
            writeBytes?.let { bytes ->
                val locale = LocalAppNumberLocale.current
                val human = formatBinarySize(
                    bytes.coerceAtMost(Long.MAX_VALUE.toULong()).toLong(),
                    locale,
                )
                val exact = java.text.NumberFormat.getIntegerInstance(locale)
                    .format(java.math.BigInteger(bytes.toString()))
                lines += stringResource(R.string.confirm_raw_bytes, human, exact)
            }
            if (start == 0UL) {
                lines += stringResource(R.string.raw_write_whole_disk_warning)
            }
        }
        val rawLabel =
            confirmation.rawSourceName?.takeIf { it.isNotBlank() }
        rawLabel?.let { name ->
            lines += stringResource(R.string.confirm_raw_source, name)
        }
    }
    if (confirmation.action == DestructiveAction.GPT_RESTORE) {
        DestructiveConfirmation.displayLabel(
            confirmation.gptBackupName ?: confirmation.gptBackupUri,
        )?.let { name ->
            lines += stringResource(R.string.confirm_gpt_backup_source, name)
        }
        lines += gptBackupInspectionLines(confirmation.gptBackupInspection)
    }
    if (confirmation.action == DestructiveAction.RESCUE_RESTORE) {
        lines += stringResource(R.string.confirm_rescue_restore, confirmation.identity.displayName(LocalAppNumberLocale.current))
        DestructiveConfirmation.displayLabel(
            confirmation.rescueImageName ?: confirmation.rescueImageUri,
        )?.let { name ->
            lines += stringResource(R.string.confirm_rescue_image_source, name)
        }
        DestructiveConfirmation.displayLabel(
            confirmation.rescueMapName ?: confirmation.rescueMapUri,
        )?.let { name ->
            lines += stringResource(R.string.confirm_rescue_map_source, name)
        }
        confirmation.rescueMapInspection?.summary?.identity?.let { source ->
            // Compare the matching identity; render the human display form.
            if (source != confirmation.identity.identity) {
                lines += stringResource(
                    R.string.confirm_rescue_source_identity,
                    source,
                    confirmation.identity.displayName(LocalAppNumberLocale.current),
                )
            }
        }
        lines += rescueImageInspectionLines(confirmation.rescueImageInspection)
        lines += rescueMapInspectionLines(confirmation.rescueMapInspection)
    }
    if (confirmation.action == DestructiveAction.VENTOY_UNATTEND_XML_WRITE) {
        confirmation.xmlTargetName?.takeIf { it.isNotBlank() }?.let { name ->
            lines += stringResource(R.string.confirm_xml_overwrite, name)
        }
    }
    if (confirmation.action == DestructiveAction.VENTOY_LINK_XML) {
        val iso = confirmation.isoName?.substringAfterLast('/') ?: "ISO"
        lines += stringResource(
            if (confirmation.linkOverwrite) {
                R.string.confirm_link_overwrite
            } else {
                R.string.confirm_link_new
            },
            iso,
        )
    }
    if (confirmation.ventoyControls.isNotEmpty()) {
        val removal = stringResource(R.string.action_remove)
        lines += stringResource(
            R.string.confirm_ventoy_settings,
            confirmation.ventoyControls.joinToString(", ") {
                "${it.key}=${it.value ?: removal}"
            },
        )
    }
    return buildList {
        add(ConfirmationLine(lines.first()))
        serial?.let { add(ConfirmationLine(stringResource(R.string.confirm_device_serial, it), monospace = true)) }
        lines.drop(1).forEach { add(ConfirmationLine(it)) }
    }
}

/** Same capacity string the partitions delete button uses (sectors × pinned disk sector size). */
private fun deletePartitionSizeLabel(
    confirmation: DestructiveConfirmation,
    numberLocale: java.util.Locale,
): String? {
    val sectors = confirmation.partitionSectorCount ?: return null
    val sectorSize = confirmation.diskSectorSize ?: return null
    if (sectorSize <= 0 || sectors > ULong.MAX_VALUE / sectorSize.toULong()) return null
    return DeviceIdentity.formatCapacity(sectors * sectorSize.toULong(), numberLocale)
}

private const val INSPECTION_RANGE_PREVIEW = 3

@Composable
fun rescueImageInspectionLines(inspection: RescueImageInspection?): List<String> {
    if (inspection == null) {
        return listOf(stringResource(R.string.diagnostics_inspection_unavailable))
    }
    return listOf(inspectionSizeLine(inspection.sizeBytes))
}

@Composable
fun smartInspectionLines(outcome: SmartOutcome): List<String> {
    val absent = stringResource(R.string.diagnostics_smart_value_absent)
    val availability = stringResource(
        when (outcome.availability) {
            usb.device.SmartAvailability.Available -> R.string.diagnostics_smart_available
            usb.device.SmartAvailability.Unsupported -> R.string.diagnostics_smart_unsupported
            usb.device.SmartAvailability.Unavailable -> R.string.diagnostics_smart_unavailable
        },
    )
    val checksum = when (outcome.checksumOk) {
        true -> stringResource(R.string.diagnostics_smart_checksum_ok)
        false -> stringResource(R.string.diagnostics_smart_checksum_mismatch)
        null -> absent
    }
    val lines = mutableListOf(
        availability,
        stringResource(R.string.diagnostics_smart_model, outcome.model ?: absent),
        stringResource(R.string.diagnostics_smart_serial, outcome.serial ?: absent),
        stringResource(R.string.diagnostics_smart_firmware, outcome.firmware ?: absent),
        stringResource(R.string.diagnostics_smart_attrs, outcome.attributeCount),
        stringResource(
            R.string.diagnostics_smart_realloc,
            outcome.reallocatedRaw?.toString() ?: absent,
        ),
        stringResource(R.string.diagnostics_smart_checksum, checksum),
    )
    outcome.detail?.takeIf { it.isNotBlank() }?.let { lines += it }
    return lines
}


@Composable
fun rescueMapInspectionLines(inspection: RescueMapInspection?): List<String> {
    val unavailable = stringResource(R.string.diagnostics_inspection_unavailable)
    if (inspection == null) return listOf(unavailable)
    inspection.failure?.let {
        return listOf(OperationPresentation.failureText(it))
    }
    inspection.error?.let {
        return listOf(
            stringResource(R.string.diagnostics_inspection_failed, normalizeProviderText(it)),
        )
    }
    val summary = inspection.summary ?: return listOf(unavailable)
    val lines = mutableListOf(
        inspectionSizeLine(inspection.sizeBytes),
        stringResource(
            R.string.diagnostics_map_kind,
            stringResource(
                if (summary.kind == usb.diagnostics.MapKind.COPY) {
                    R.string.diagnostics_map_kind_copy
                } else {
                    R.string.diagnostics_map_kind_restore
                },
            ),
        ),
        stringResource(
            R.string.diagnostics_map_totals,
            summary.sectorCount.toString(),
            summary.sectorSize?.toString() ?: stringResource(R.string.diagnostics_map_sector_size_unknown),
        ),
        mapStateLine(R.string.diagnostics_map_copied, summary.copiedRanges),
        mapStateLine(R.string.diagnostics_map_failed, summary.failedRanges),
        mapStateLine(R.string.diagnostics_map_non_tried, summary.nonTriedRanges),
    )
    return lines
}

@Composable
fun gptBackupInspectionLines(inspection: GptBackupInspection?): List<String> {
    val unavailable = stringResource(R.string.diagnostics_inspection_unavailable)
    if (inspection == null) return listOf(unavailable)
    inspection.failure?.let {
        return listOf(OperationPresentation.failureText(it))
    }
    inspection.error?.let {
        return listOf(
            stringResource(R.string.diagnostics_inspection_failed, normalizeProviderText(it)),
        )
    }
    val summary = inspection.summary ?: return listOf(unavailable)
    val lines = mutableListOf(
        inspectionSizeLine(inspection.sizeBytes),
        stringResource(
            R.string.diagnostics_gpt_blob,
            summary.blobBytes.toString(),
            summary.primarySectors.toString(),
            summary.backupSectors.toString(),
            summary.sectorSize.toString(),
        ),
        stringResource(
            R.string.diagnostics_gpt_geometry,
            summary.originalSectorCount.toString(),
            summary.firstUsable.toString(),
            summary.lastUsable.toString(),
        ),
        stringResource(R.string.diagnostics_gpt_partitions, summary.partitions.toString()),
        stringResource(R.string.diagnostics_gpt_valid),
    )
    return lines
}

@Composable
private fun inspectionSizeLine(sizeBytes: Long?): String =
    if (sizeBytes == null || sizeBytes <= 0L) {
        stringResource(R.string.diagnostics_file_size_unknown)
    } else {
        stringResource(
            R.string.diagnostics_file_size,
            DeviceIdentity.formatCapacity(sizeBytes.toULong(), LocalAppNumberLocale.current),
        )
    }

@Composable
private fun mapStateLine(label: Int, ranges: List<ULongRange>): String {
    val sectors = ranges.sumOf { it.last - it.first + 1UL }
    val shown = ranges.take(INSPECTION_RANGE_PREVIEW).map {
        stringResource(
            R.string.diagnostics_map_range,
            it.first.toString(),
            it.last.toString(),
        )
    }.joinToString(", ")
    val rangesText = when {
        ranges.isEmpty() -> stringResource(R.string.diagnostics_map_no_ranges)
        ranges.size > INSPECTION_RANGE_PREVIEW ->
            shown + " " + stringResource(
                R.string.diagnostics_map_ranges_more,
                (ranges.size - INSPECTION_RANGE_PREVIEW).toString(),
            )
        else -> shown
    }
    return stringResource(
        R.string.diagnostics_map_state,
        stringResource(label),
        sectors.toString(),
        ranges.size.toString(),
        rangesText,
    )
}
