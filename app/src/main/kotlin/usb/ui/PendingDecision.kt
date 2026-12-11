package usb.ui

/**
 * The single modal decision that owns the screen. At most one may be live; every variant
 * is rendered by the shell-level decision host, so switching tabs can neither unmount a
 * live dialog nor leave its payload behind.
 *
 * Payloads that only the open dialog may act on (raw XML bytes, generation params, the
 * inspected import proposal, the frozen ventoy apply plan, the parked batch conflict)
 * live inside the variant. Clearing the decision therefore clears them atomically, and
 * no payload can outlive its dialog or its attachment.
 */
sealed interface PendingDecision {
    /**
     * Destructive or write confirmation. [payload] carries the unattended XML work the
     * confirmation authorises: raw editor bytes or a generation request.
     */
    data class Destructive(
        val confirmation: DestructiveConfirmation,
        val payload: DestructivePayload? = null,
    ) : PendingDecision

    /** One exact EFI override target awaiting explicit approval. */
    data class EfiWrite(val binding: PartitionBinding) : PendingDecision

    /** Existing image bindings selected for removal from ventoy.json. */
    data class WindowsUnlink(val imagePaths: List<String>) : PendingDecision

    /** Inspected SAF import whose target already exists; the dialog asks to replace it. */
    data class IsoOverwrite(val proposal: IsoImportProposal) : PendingDecision

    /**
     * Staged `ventoy.json` control list awaiting the write confirmation. [plan] is the
     * exact write frozen when the review opened; edits made to the staging area while
     * the dialog is live cannot change what confirm submits.
     */
    data class VentoyApply(val plan: UiEffect.ApplyVentoyControls) : PendingDecision

    /** Target-PC disk layout acknowledgement, with the generation it authorises. */
    data class DiskLayout(
        val confirmation: DiskLayoutConfirmation,
        val generation: PendingAutounattendGeneration,
    ) : PendingDecision

    /**
     * Parked files batch waiting for Skip/Replace/Cancel. Unlike the consent variants it
     * is not a write permission: answering it resumes work parked outside AppUiState.
     */
    data class BatchConflict(val conflict: FilesConflict) : PendingDecision
}

/** Unattended XML work bound to its destructive overwrite confirmation. */
sealed interface DestructivePayload {
    data class RawWrite(val write: PendingAutounattendRawWrite) : DestructivePayload
    data class Generation(val generation: PendingAutounattendGeneration) : DestructivePayload
}

/** Read view of the destructive confirmation, or null when another variant owns the slot. */
internal val AppUiState.pendingDestructive: PendingDecision.Destructive?
    get() = pendingDecision as? PendingDecision.Destructive

/** Replaces the decision and bumps the generation a confirm must echo. */
internal fun AppUiState.withDecision(decision: PendingDecision): AppUiState =
    copy(pendingDecision = decision, decisionGeneration = decisionGeneration + 1)

/** Clears the decision; the generation still moves so a late confirm stays inert. */
internal fun AppUiState.withoutDecision(): AppUiState =
    if (pendingDecision == null) {
        this
    } else {
        copy(pendingDecision = null, decisionGeneration = decisionGeneration + 1)
    }

/** Clears only a decision of [predicate]'s shape; another variant keeps the slot. */
internal fun AppUiState.withoutDecisionIf(
    predicate: (PendingDecision) -> Boolean,
): AppUiState = if (pendingDecision?.let(predicate) == true) withoutDecision() else this
