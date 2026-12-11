package usb.ui


/**
 * Pure transitions of the Raw tab: staging a source image, discovering whole-partition
 * images and arming a range write together with its probe. [UiReducer.reduce] stays the
 * only entry point; this object holds no state and performs no I/O.
 */
internal object RawTransitions {
    fun requestRawWrite(
        state: AppUiState,
        intent: UiIntent.RequestRawWrite,
    ): ReduceResult {
        val device = state.device
        val geometry = state.rawGeometry
        val hasSource = state.imageUri != null || state.stagedRawImagePath != null
        return when {
            device == null || !state.actionsEnabled ->
                ReduceResult(state.withStatus(UiReducer.presenceMessage(state.presence)))
            !hasSource ->
                ReduceResult(
                    state.withStatus(UiMessage.Key(UiMessageKey.SelectImageFirst)),
                )
            geometry == null ->
                ReduceResult(
                    state.withStatus(UiMessage.Key(UiMessageKey.CannotReadPartitionTable)),
                )
            else -> {
                val sourceBytes = state.rawWriteDecodedBytes()
                val measuredSha = state.rawDecodedSha256
                val expectedSha = state.rawExpectedSha256
                if (expectedSha != null &&
                    measuredSha == null &&
                    state.stagedRawImagePath != null
                ) {
                    // Snapshot sources are verified from the staged digest; the writer's own
                    // pass covers live sources, so only a staged source needs this wait.
                    return ReduceResult(
                        state.withStatus(UiMessage.Key(UiMessageKey.RawShaPending)),
                    )
                }
                if (expectedSha != null &&
                    measuredSha != null &&
                    !expectedSha.equals(measuredSha, ignoreCase = true)
                ) {
                    // Snapshots are verified against the digest measured at staging; the
                    // writer's own digest pass still guards streamed (SAF) sources.
                    return ReduceResult(
                        state.withStatus(UiMessage.Key(UiMessageKey.RawShaMismatch)),
                    )
                }
                val nonSnapshot = state.imageUri != null && state.stagedRawImagePath == null
                if (state.rawVerifyReadback && nonSnapshot && state.rawDecodedSha256 == null) {
                    return ReduceResult(
                        state.withStatus(UiMessage.Key(UiMessageKey.RawRangeInvalid)),
                    )
                }
                val plan =
                    usb.partition.RawRangePlan.planFromSourceSize(
                        startLba = intent.startLba,
                        sourceBytes = sourceBytes,
                        geometry = geometry,
                    )
                when (plan) {
                    is usb.partition.RawWritePlan.Rejected ->
                        ReduceResult(
                            state.withStatus(UiMessage.Key(UiMessageKey.RawRangeInvalid)),
                        )
                    is usb.partition.RawWritePlan.Ready -> {
                        val range = plan.range
                        ReduceResult(
                            state.copy(
                                rangeProbe =
                                    state.rangeProbe?.takeIf {
                                        it.range.startLba == range.startLba &&
                                            it.range.sectorCount == range.sectorCount
                                    },
                            ).withDecision(
                                PendingDecision.Destructive(
                                    DestructiveConfirmation.request(
                                        device,
                                        DestructiveAction.RAW_WRITE,
                                        rawStartLba = range.startLba,
                                        rawSectorCount = range.sectorCount,
                                        rawDecodedBytes = sourceBytes,
                                        rawSourceSha256 = state.rawDecodedSha256,
                                        rawVerifyReadback = state.rawVerifyReadback,
                                        rawVerifyMode = state.rawVerifyMode,
                                        rawExpectedSha256 = state.rawExpectedSha256,
                                        diskSectorCount = geometry.diskSectorCount,
                                        diskSectorSize = geometry.sectorSize,
                                        rawSourceName = state.rawWriteSourceName,
                                    ),
                                ),
                            ),
                        )
                    }
                }
            }
        }
    }

    fun requestRangeProbe(state: AppUiState, intent: UiIntent.RequestRangeProbe): ReduceResult {
        val geometry = state.rawGeometry
        return if (geometry == null ||
            state.presence != DevicePresence.Ready ||
            !state.actionsEnabled ||
            intent.sectorCount == 0UL
        ) {
            ReduceResult(
                state.copy(
                    rangeProbe = null,
                    rangeProbeRequestedRange = null,
                ),
            )
        } else {
            val requestId = (state.rangeProbeRequestId ?: 0L) + 1L
            val requested =
                usb.partition.RawWriteRange(intent.startLba, intent.sectorCount)
            ReduceResult(
                state.copy(
                    rangeProbe = null,
                    rangeProbeRequestId = requestId,
                    rangeProbeRequestedRange = requested,
                ),
                effects = listOf(
                    UiEffect.RangeProbe(
                        startLba = intent.startLba,
                        sectorCount = intent.sectorCount,
                        probeRequestId = requestId,
                    ),
                ),
            )
        }
    }

    fun rangeProbeResulted(state: AppUiState, intent: UiIntent.RangeProbeResulted): ReduceResult {
        val device = state.device
        val geometry = state.rawGeometry
        val requestedRange = state.rangeProbeRequestedRange
        val requestId = state.rangeProbeRequestId
        val attachment =
            device?.let {
                usb.image.RangeProbeAttachment(it.identity, it.attachGeneration)
            }
        val accepted =
            requestId != null &&
                requestedRange != null &&
                attachment != null &&
                geometry != null &&
                intent.result.requestId == requestId &&
                intent.result.matches(
                    requestedRange,
                    geometry.diskSectorCount,
                    geometry.sectorSize,
                    attachment,
                )
        // A late answer for another request, range, attachment or geometry describes
        // something the user no longer sees: it is ignored, never allowed to clear a
        // newer probe that is already on screen.
        return if (accepted) {
            ReduceResult(state.copy(rangeProbe = intent.result))
        } else {
            ReduceResult(state)
        }
    }

    fun setStagedRawImage(state: AppUiState, intent: UiIntent.SetStagedRawImage): ReduceResult =
        if (state.isRunning || state.operation?.state == OperationState.Queued || state.pendingDecision != null) {
            ReduceResult(state.withStatus(UiMessage.Key(UiMessageKey.CannotChangeStaged)))
        } else {
            val generation = state.rawSizeGeneration + 1L
            val cheap =
                if (intent.compressedMagic) {
                    null
                } else {
                    UiReducer.cheapRawDecodedBytes(intent.label, intent.sizeBytes)
                }
            val limit = if (cheap == null) UiReducer.rawMeasureLimit(state)?.takeIf { it > 0L } else null
            ReduceResult(
                state.copy(
                    stagedRawImagePath = intent.path,
                    stagedRawImageLabel = intent.label,
                    stagedRawImageSizeBytes = intent.sizeBytes,
                    imageUri = null,
                    rangeProbe = null,
                    rangeProbeRequestedRange = null,
                    imageName = null,
                    imageSizeBytes = null,
                    rawDecodedSizeBytes = cheap,
                    rawDecodedSizeSource = intent.path,
                    rawDecodedSizeError = null,
                    rawDecodedErrorKind = null,
                    rawDecodedSha256 = null,
                    rawSizeMeasuring = cheap == null && limit != null,
                    rawMeasurementPending = cheap == null && limit == null,
                    rawMeasurementWaitingForPrevious = false,
                    rawSizeGeneration = generation,
                ).withStatus(UiReducer.message(UiMessageKey.StagedImageReady, intent.label)),
                effects =
                    if (cheap == null && limit != null) {
                        listOf(
                            UiEffect.MeasureRawSource(
                                intent.path,
                                staged = true,
                                generation = generation,
                                limitBytes = limit,
                            ),
                        )
                    } else {
                        listOf(UiEffect.CancelRawSourceMeasure)
                    },
            )
        }

    fun clearStagedRawImage(state: AppUiState, intent: UiIntent.ClearStagedRawImage): ReduceResult =
        if (state.isRunning || state.operation?.state == OperationState.Queued || state.pendingDecision != null) {
            ReduceResult(state.withStatus(UiMessage.Key(UiMessageKey.CannotClearStaged)))
        } else {
            ReduceResult(
                state.copy(
                    stagedRawImagePath = null,
                    stagedRawImageLabel = null,
                    stagedRawImageSizeBytes = null,
                    rangeProbe = null,
                    rangeProbeRequestedRange = null,
                    rawDecodedSizeBytes = null,
                    rawDecodedSizeSource = state.imageUri,
                    rawDecodedSizeError = null,
                    rawDecodedErrorKind = null,
                    rawDecodedSha256 = null,
                    rawSizeMeasuring = false,
                    rawMeasurementPending = false,
                    rawMeasurementWaitingForPrevious = false,
                    rawSizeGeneration = state.rawSizeGeneration + 1L,
                ).withStatus(UiMessage.Key(UiMessageKey.StagedCleared)),
                effects = listOf(UiEffect.CancelRawSourceMeasure),
            )
        }

    fun rawSourceMeasurementWaiting(
        state: AppUiState,
        intent: UiIntent.RawSourceMeasurementWaiting,
    ): ReduceResult {
        val key = state.rawSourceKey
        return if (intent.generation != state.rawSizeGeneration ||
            key == null ||
            intent.source != key
        ) {
            ReduceResult(state)
        } else {
            ReduceResult(
                state.copy(
                    rawDecodedSizeBytes = null,
                    rawDecodedSizeError = null,
                    rawDecodedErrorKind = null,
                    rawDecodedSha256 = null,
                    rawSizeMeasuring = false,
                    rawMeasurementPending = false,
                    rawMeasurementWaitingForPrevious = true,
                ),
            )
        }
    }

    fun rawSourceMeasurementStarted(
        state: AppUiState,
        intent: UiIntent.RawSourceMeasurementStarted,
    ): ReduceResult {
        val key = state.rawSourceKey
        return if (intent.generation != state.rawSizeGeneration ||
            key == null ||
            intent.source != key
        ) {
            ReduceResult(state)
        } else {
            ReduceResult(
                state.copy(
                    rawDecodedSizeBytes = null,
                    rawDecodedSizeError = null,
                    rawDecodedErrorKind = null,
                    rawDecodedSha256 = null,
                    rawSizeMeasuring = true,
                    rawMeasurementPending = false,
                    rawMeasurementWaitingForPrevious = false,
                ),
            )
        }
    }

     fun rawSourceMeasured(state: AppUiState, intent: UiIntent.RawSourceMeasured): ReduceResult {
        val key = state.rawSourceKey
        return if (intent.generation != state.rawSizeGeneration ||
            key == null ||
            intent.source != key
        ) {
            // Late pass for a source that is no longer active: keep current state.
            ReduceResult(state)
        } else if (intent.bytes != null && intent.bytes >= 0L) {
            ReduceResult(
                state.copy(
                    rawDecodedSizeBytes = intent.bytes,
                    rawDecodedSizeSource = key,
                    rawDecodedSizeError = null,
                    rawDecodedErrorKind = null,
                    rawDecodedSha256 = intent.sha256,
                    rawSizeMeasuring = false,
                    rawMeasurementPending = false,
                    rawMeasurementWaitingForPrevious = false,
                ),
            )
        } else {
            ReduceResult(
                state.copy(
                    rawDecodedSizeBytes = null,
                    rawDecodedSizeSource = key,
                    rawDecodedSizeError =
                        intent.error ?: "decoded size could not be measured",
                    rawDecodedErrorKind = intent.errorKind ?: RawMeasureError.Failed,
                    rawDecodedSha256 = null,
                    rawSizeMeasuring = false,
                    rawMeasurementPending = false,
                    rawMeasurementWaitingForPrevious = false,
                ),
            )
        }
    }

    fun cancelRawSourceMeasurement(state: AppUiState): ReduceResult =
        ReduceResult(
            state.copy(
                rawDecodedSizeBytes = null,
                rawDecodedSizeError = null,
                rawDecodedErrorKind = null,
                rawDecodedSha256 = null,
                rawSizeMeasuring = false,
                rawMeasurementPending = false,
                rawMeasurementWaitingForPrevious = false,
                rawSizeGeneration = state.rawSizeGeneration + 1L,
            ),
            effects = listOf(UiEffect.CancelRawSourceMeasure),
        )
}
