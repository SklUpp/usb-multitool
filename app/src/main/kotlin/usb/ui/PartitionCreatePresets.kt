package usb.ui

/** Smallest partition the create dialog offers; one whole MiB is the UI granularity. */
internal const val CREATE_MIN_PARTITION_MIB: ULong = 1UL

/** Which shortcut produced a [CreateSizePreset]; the label is localized in the UI. */
internal enum class CreateSizePresetKind { Max, Half, Quarter, Gib }

/** One whole-MiB size shortcut offered by the create dialog. */
internal data class CreateSizePreset(
    val kind: CreateSizePresetKind,
    val sizeMib: ULong,
)

/** Coherent whole-MiB range applied by a preset tap. */
internal data class CreateRangeMib(
    val startMib: ULong,
    val endMib: ULong,
) {
    val sizeMib: ULong get() = endMib - startMib
}

/**
 * Size presets for a whole-MiB create dialog.
 *
 * Every preset is bounded by [maxSizeMib] — the room left after the current start — and
 * by [availableMib], and never drops below [CREATE_MIN_PARTITION_MIB]. Duplicate sizes
 * collapse so two chips can never drive the same range, and GiB shortcuts appear only
 * when the region can actually hold them.
 */
internal fun createSizePresets(
    availableMib: ULong,
    maxSizeMib: ULong,
    gibStepsMib: List<ULong> = listOf(1024UL, 4096UL, 16384UL, 65536UL),
): List<CreateSizePreset> {
    if (availableMib < CREATE_MIN_PARTITION_MIB) return emptyList()
    val room = maxSizeMib.coerceAtMost(availableMib)
    if (room < CREATE_MIN_PARTITION_MIB) return emptyList()
    val presets = mutableListOf<CreateSizePreset>()
    fun add(kind: CreateSizePresetKind, sizeMib: ULong) {
        if (sizeMib < CREATE_MIN_PARTITION_MIB || sizeMib > room) return
        if (presets.any { it.sizeMib == sizeMib }) return
        presets += CreateSizePreset(kind, sizeMib)
    }
    add(CreateSizePresetKind.Max, room)
    add(CreateSizePresetKind.Half, room / 2UL)
    add(CreateSizePresetKind.Quarter, room / 4UL)
    for (sizeMib in gibStepsMib) {
        if (sizeMib < availableMib) add(CreateSizePresetKind.Gib, sizeMib)
    }
    return presets
}

/**
 * Applies a preset without trusting the currently typed fields.
 *
 * An absent or out-of-region start falls back to the region base, and an oversized
 * request is clamped to the remaining room: one tap always leaves a coherent range with
 * no stale invalid values in the start/end/size fields.
 */
internal fun applyCreateSizePreset(
    availableMib: ULong,
    currentStartMib: ULong?,
    requestedSizeMib: ULong,
): CreateRangeMib? {
    if (availableMib < CREATE_MIN_PARTITION_MIB) return null
    val startMib = currentStartMib?.takeIf { it < availableMib } ?: 0UL
    val room = availableMib - startMib
    val sizeMib = requestedSizeMib.coerceIn(CREATE_MIN_PARTITION_MIB, room)
    return CreateRangeMib(startMib, startMib + sizeMib)
}
