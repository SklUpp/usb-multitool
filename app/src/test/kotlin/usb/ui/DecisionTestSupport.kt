package usb.ui

/** The destructive confirmation currently owning the single decision slot. */
internal fun AppUiState.confirmation(): DestructiveConfirmation? =
    pendingDestructive?.confirmation

/** One destructive decision built for a test fixture. */
internal fun AppUiState.withConfirmation(confirmation: DestructiveConfirmation): AppUiState =
    withDecision(PendingDecision.Destructive(confirmation))

/** Raw unattended XML payload of the destructive decision. */
internal fun AppUiState.rawWritePayload(): PendingAutounattendRawWrite? =
    ((pendingDecision as? PendingDecision.Destructive)?.payload as? DestructivePayload.RawWrite)
        ?.write

/** Generation payload of the destructive decision. */
internal fun AppUiState.generationPayload(): PendingAutounattendGeneration? =
    when (val decision = pendingDecision) {
        is PendingDecision.Destructive ->
            (decision.payload as? DestructivePayload.Generation)?.generation
        is PendingDecision.DiskLayout -> decision.generation
        else -> null
    }

internal fun AppUiState.ventoyApplyPlan(): UiEffect.ApplyVentoyControls? =
    (pendingDecision as? PendingDecision.VentoyApply)?.plan

internal fun AppUiState.isoProposal(): IsoImportProposal? =
    (pendingDecision as? PendingDecision.IsoOverwrite)?.proposal

internal fun AppUiState.diskLayoutDecision(): DiskLayoutConfirmation? =
    (pendingDecision as? PendingDecision.DiskLayout)?.confirmation

internal fun AppUiState.batchConflict(): FilesConflict? =
    (pendingDecision as? PendingDecision.BatchConflict)?.conflict

internal fun AppUiState.efiBinding(): PartitionBinding? =
    (pendingDecision as? PendingDecision.EfiWrite)?.binding

internal fun AppUiState.unlinkPaths(): List<String>? =
    (pendingDecision as? PendingDecision.WindowsUnlink)?.imagePaths
