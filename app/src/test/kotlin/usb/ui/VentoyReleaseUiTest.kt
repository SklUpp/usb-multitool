package usb.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import usb.fs.FilesystemId
import usb.service.OperationToken
import usb.service.OperationTokenGenerator
import usb.ventoy.VentoyReleaseProvenance

/** Version facts, download/check fences and attachment-scoped stale results. */
class VentoyReleaseUiTest {
    private fun partition() = PartitionTab(
        id = "1",
        name = "Ventoy",
        readOnly = false,
        startLba = 2048uL,
        sectorCount = 4096uL,
        filesystemId = FilesystemId.FAT,
    )

    private fun device(gen: Long = 1L) = DeviceIdentity(
        label = "Stick",
        capacityBytes = 8_000_000_000uL,
        attachGeneration = gen,
    )

    private fun ready(gen: Long = 1L) = AppUiState(
        presence = DevicePresence.Ready,
        device = device(gen),
        partitions = listOf(partition()),
        selectedPartitionId = "1",
        diskSectorSize = 512,
    )

    private fun verified(release: String) =
        usb.ventoy.VentoyReleaseStoreState.Verified(provenance(release))

    private fun verified(provenance: VentoyReleaseProvenance) =
        usb.ventoy.VentoyReleaseStoreState.Verified(provenance)

    private fun provenance(release: String) = VentoyReleaseProvenance(
        release = release,
        archiveSha256 = "a".repeat(64),
        sourceUrl = "https://github.com/ventoy/Ventoy/releases/download/v$release/ventoy-$release-linux.tar.gz",
    )

    @Test
    fun downloadedReleaseShadowsBundledForInstallAndUpdate() {
        assertEquals("1.1.18", ventoyTargetRelease("1.1.18", null))
        assertEquals("1.1.21", ventoyTargetRelease("1.1.18", "1.1.21"))
        assertEquals("1.1.18", ventoyTargetRelease("1.1.18", "  "))
        assertNull(ventoyTargetRelease(null, null))
    }

    @Test
    fun comparisonIsNumericAndReportsEquality() {
        val same = ventoyReleaseComparison("1.1.18", "1.1.18")
        assertEquals(0, same.order)

        val newer = ventoyReleaseComparison("1.1.18", "1.2.0")
        assertTrue(newer.order!! > 0)

        val older = ventoyReleaseComparison("1.10.0", "1.9.9")
        assertTrue(older.order!! < 0)

        assertNull(ventoyReleaseComparison(null, "1.1.18").order)
        assertNull(ventoyReleaseComparison("1.1.18", "nightly").order)
    }

    @Test
    fun upstreamCheckAndAnswerAreTokenFenced() {
        val request = UiReducer.reduce(ready(), UiIntent.CheckVentoyUpstream())
        assertEquals(1L, request.state.ventoyUpstreamRequest)
        assertTrue(request.state.ventoyUpstreamChecking)
        val effect = request.effects.single() as UiEffect.CheckVentoyUpstream
        assertEquals(1L, effect.requestToken)
        assertTrue(!effect.force)

        val forced = UiReducer.reduce(ready(), UiIntent.CheckVentoyUpstream(force = true))
        assertTrue((forced.effects.single() as UiEffect.CheckVentoyUpstream).force)

        val stale = UiReducer.reduce(
            request.state,
            UiIntent.SetVentoyUpstreamRelease(requestToken = 0L, tag = "9.9.9"),
        ).state
        assertNull(stale.upstreamVentoyRelease)
        assertTrue(stale.ventoyUpstreamChecking)

        val landed = UiReducer.reduce(
            request.state,
            UiIntent.SetVentoyUpstreamRelease(
                requestToken = 1L,
                tag = "1.1.21",
                pinned = false,
            ),
        ).state
        assertEquals("1.1.21", landed.upstreamVentoyRelease)
        assertEquals(false, landed.upstreamVentoyPinned)
        assertFalse(landed.ventoyUpstreamChecking)
    }

    @Test
    fun newAttachmentDropsInstalledButKeepsUpstreamAndDownloadedRelease() {
        val loaded = ready(gen = 1L).copy(
            bundledVentoyRelease = "1.1.18",
            installedVentoyRelease = "1.1.18",
            upstreamVentoyRelease = "1.1.21",
            upstreamVentoyPinned = false,
            ventoyStoreState = verified("1.1.20"),
            ventoyUpstreamRequest = 4L,
        )
        val next = UiReducer.reduce(
            loaded,
            UiIntent.DeviceChanged(
                presence = DevicePresence.Ready,
                device = device(gen = 2L),
                partitions = listOf(partition()),
                sectorSize = 512,
            ),
        ).state
        assertNull(next.installedVentoyRelease)
        assertEquals("1.1.21", next.upstreamVentoyRelease)
        assertEquals(false, next.upstreamVentoyPinned)
        assertFalse(next.ventoyUpstreamChecking)
        assertEquals(4L, next.ventoyUpstreamRequest)
        assertEquals("1.1.20", next.downloadedVentoyRelease?.release)
        assertEquals("1.1.18", next.bundledVentoyRelease)
    }

    @Test
    fun sameAttachmentRetainsFactsAndRequestFence() {
        val loaded = ready(gen = 1L).copy(
            installedVentoyRelease = "1.1.18",
            upstreamVentoyRelease = "1.1.21",
            ventoyUpstreamRequest = 4L,
        )
        val next = UiReducer.reduce(
            loaded,
            UiIntent.DeviceChanged(
                presence = DevicePresence.Busy,
                device = device(gen = 1L),
                partitions = emptyList(),
            ),
        ).state
        assertEquals("1.1.18", next.installedVentoyRelease)
        assertEquals("1.1.21", next.upstreamVentoyRelease)
        assertEquals(4L, next.ventoyUpstreamRequest)
    }
    @Test
    fun detachKeepsGlobalUpstreamFenceAndClearsInstalled() {
        val request = UiReducer.reduce(ready(), UiIntent.CheckVentoyUpstream())
        val token = request.state.ventoyUpstreamRequest
        val detached = UiReducer.reduce(
            request.state.copy(installedVentoyRelease = "1.1.18"),
            UiIntent.DeviceChanged(presence = DevicePresence.Absent),
        ).state
        assertNull(detached.installedVentoyRelease)
        assertTrue(detached.ventoyUpstreamChecking)
        assertEquals(token, detached.ventoyUpstreamRequest)
        val landed = UiReducer.reduce(
            detached,
            UiIntent.SetVentoyUpstreamRelease(requestToken = token, tag = "1.1.21"),
        ).state
        assertEquals("1.1.21", landed.upstreamVentoyRelease)
        assertFalse(landed.ventoyUpstreamChecking)
    }


    @Test
    fun installedVersionOnlyLandsForTheCurrentAttachment() {
        val state = ready(gen = 1L)
        val wrongGeneration = UiReducer.reduce(
            state,
            UiIntent.SetVentoyInstalledRelease("1.1.18", 2L, device(1L).identity),
        ).state
        assertNull(wrongGeneration.installedVentoyRelease)

        val wrongIdentity = UiReducer.reduce(
            state,
            UiIntent.SetVentoyInstalledRelease("1.1.18", 1L, "OtherStick"),
        ).state
        assertNull(wrongIdentity.installedVentoyRelease)

        val accepted = UiReducer.reduce(
            state,
            UiIntent.SetVentoyInstalledRelease("1.1.18", 1L, device(1L).identity),
        ).state
        assertEquals("1.1.18", accepted.installedVentoyRelease)

        val cleared = UiReducer.reduce(
            accepted,
            UiIntent.SetVentoyInstalledRelease(null, 1L, device(1L).identity),
        ).state
        assertNull(cleared.installedVentoyRelease)
    }

    @Test
    fun installedReadErrorIsDistinctFromAbsentMarker() {
        val state = ready(gen = 1L)
        val failed = UiReducer.reduce(
            state,
            UiIntent.SetVentoyInstalledRelease(
                release = null,
                attachGeneration = 1L,
                identity = device(1L).identity,
                error = "FAT read failed",
            ),
        ).state
        assertNull(failed.installedVentoyRelease)
        assertEquals("FAT read failed", failed.installedVentoyReadError)

        val recovered = UiReducer.reduce(
            failed,
            UiIntent.SetVentoyInstalledRelease(
                release = "1.1.18",
                attachGeneration = 1L,
                identity = device(1L).identity,
            ),
        ).state
        assertEquals("1.1.18", recovered.installedVentoyRelease)
        assertNull(recovered.installedVentoyReadError)
    }

    @Test
    fun destructiveConfirmationSnapshotsTheExactDownloadedRelease() {
        val downloaded = provenance("1.1.20")
        val state = ready().copy(
            bundledVentoyRelease = "1.1.18",
            ventoyStoreState = verified(downloaded),
        )
        val pending = UiReducer.reduce(
            state,
            UiIntent.RequestDestructive(DestructiveAction.VENTOY_UPDATE),
        ).state.confirmation()
        val source = pending?.ventoyRelease as? usb.ventoy.VentoyReleaseSource.Downloaded
        assertEquals(downloaded, source?.provenance)

        // A later download cannot rewrite what the user confirmed.
        val changed = state.copy(ventoyStoreState = verified("1.1.21"))
        assertEquals(downloaded, pending?.ventoyRelease?.let {
            (it as? usb.ventoy.VentoyReleaseSource.Downloaded)?.provenance
        })
        assertFalse(changed.downloadedVentoyRelease == downloaded)
    }

    @Test
    fun destructiveConfirmationWithoutDownloadNamesBundledRelease() {
        val pending = UiReducer.reduce(
            ready().copy(bundledVentoyRelease = "1.1.18"),
            UiIntent.RequestDestructive(DestructiveAction.VENTOY_INSTALL),
        ).state.confirmation()
        val source = pending?.ventoyRelease as? usb.ventoy.VentoyReleaseSource.Bundled
        assertEquals("1.1.18", source?.release)
    }

    private fun begunDownload(
        state: AppUiState,
        release: String?,
        token: OperationToken,
    ): AppUiState =
        UiReducer.reduce(
            state,
            UiIntent.OperationBegan(
                OperationProgress(
                    state = OperationState.Queued,
                    title = OperationTitle.DownloadVentoyRelease(release),
                    token = token,
                ),
            ),
        ).state

    @Test
    fun downloadFailureKeepsThePreviousVerifiedRelease() {
        val initial = ready().copy(
            ventoyStoreState = verified("1.1.18"),
            upstreamVentoyRelease = "1.1.21",
        )
        val requested = UiReducer.reduce(initial, UiIntent.RequestDownloadVentoyRelease)
        val effect = requested.effects.single() as UiEffect.DownloadVentoyRelease
        assertEquals("1.1.21", effect.upstreamVersion)

        val token = OperationTokenGenerator.next()
        val running = begunDownload(requested.state, "1.1.21", token)
        val failed = UiReducer.reduce(
            running,
            UiIntent.OperationUpdated(
                OperationProgress(
                    state = OperationState.Failed,
                    title = OperationTitle.DownloadVentoyRelease("1.1.21"),
                    token = token,
                    resultMessage = "SHA-256 mismatch",
                ),
            ),
        ).state
        assertEquals(OperationState.Failed, failed.operation?.state)
        assertEquals("1.1.18", failed.downloadedVentoyRelease?.release)

        // A late outcome from an older operation token cannot touch the store.
        val stale = UiReducer.reduce(
            failed,
            UiIntent.VentoyReleaseDownloaded(
                OperationToken(token.value - 1L),
                provenance("1.1.21"),
            ),
        ).state
        assertEquals("1.1.18", stale.downloadedVentoyRelease?.release)

        val retryToken = OperationTokenGenerator.next()
        val retried = begunDownload(failed, "1.1.21", retryToken)
        val landed = UiReducer.reduce(
            retried,
            UiIntent.VentoyReleaseDownloaded(retryToken, provenance("1.1.21")),
        ).state
        assertEquals("1.1.21", landed.downloadedVentoyRelease?.release)
    }

    @Test
    fun publishedButUnconfirmedKeepsNewProvenanceAndTheWarning() {
        val requested = UiReducer.reduce(ready(), UiIntent.RequestDownloadVentoyRelease)
        val token = OperationTokenGenerator.next()
        val running = begunDownload(requested.state, "1.1.21", token)

        val stale = UiReducer.reduce(
            running,
            UiIntent.VentoyReleaseStoreChanged(
                OperationToken(token.value - 1L),
                provenance("1.1.21"),
                "old warning",
            ),
        ).state
        assertNull(stale.downloadedVentoyRelease)

        val landed = UiReducer.reduce(
            running,
            UiIntent.VentoyReleaseStoreChanged(
                token,
                provenance("1.1.21"),
                "published but durability is unconfirmed",
            ),
        ).state
        assertEquals("1.1.21", landed.downloadedVentoyRelease?.release)
        assertEquals(1L, landed.ventoyStoreRevision)
    }

    @Test
    fun lateStartupLoadCannotOverwriteACompletedDownload() {
        val requested = UiReducer.reduce(ready(), UiIntent.RequestDownloadVentoyRelease)
        val token = OperationTokenGenerator.next()
        val running = begunDownload(requested.state, "1.1.21", token)
        val downloaded = UiReducer.reduce(
            running,
            UiIntent.VentoyReleaseDownloaded(token, provenance("1.1.21")),
        ).state
        assertEquals(1L, downloaded.ventoyStoreRevision)

        val late = UiReducer.reduce(
            downloaded,
            UiIntent.SetVentoyStoreState(0L, usb.ventoy.VentoyReleaseStoreState.Absent),
        ).state
        assertEquals("1.1.21", late.downloadedVentoyRelease?.release)
    }

    @Test
    fun startupLoadStillAppliesAfterAFailedDownload() {
        val requested = UiReducer.reduce(ready(), UiIntent.RequestDownloadVentoyRelease)
        val token = OperationTokenGenerator.next()
        val running = begunDownload(requested.state, "1.1.21", token)
        val failed = UiReducer.reduce(
            running,
            UiIntent.OperationUpdated(
                OperationProgress(
                    state = OperationState.Failed,
                    title = OperationTitle.DownloadVentoyRelease("1.1.21"),
                    token = token,
                    resultMessage = "network",
                ),
            ),
        ).state
        assertEquals(0L, failed.ventoyStoreRevision)

        val loaded = UiReducer.reduce(
            failed,
            UiIntent.SetVentoyStoreState(0L, verified("1.1.18")),
        ).state
        assertEquals("1.1.18", loaded.downloadedVentoyRelease?.release)
    }

    @Test
    fun unknownStoreClearsProvenanceAndKeepsTheWarning() {
        val requested = UiReducer.reduce(ready(), UiIntent.RequestDownloadVentoyRelease)
        val token = OperationTokenGenerator.next()
        val running = begunDownload(requested.state, "1.1.21", token)
        val warned = UiReducer.reduce(
            running,
            UiIntent.OperationUpdated(
                OperationProgress(
                    state = OperationState.Failed,
                    title = OperationTitle.DownloadVentoyRelease("1.1.21"),
                    token = token,
                    resultMessage = "store unknown",
                ),
            ),
        ).state
        val landed = UiReducer.reduce(
            warned,
            UiIntent.VentoyReleaseStoreUnknown(token, "store unknown"),
        ).state
        assertEquals(
            usb.ventoy.VentoyReleaseStoreState.Unknown,
            landed.ventoyStoreState,
        )
        assertNull(landed.downloadedVentoyRelease)
        assertEquals("store unknown", landed.operation?.resultMessage)
    }

    @Test
    fun activeDownloadRefusesASecondRequest() {
        val requested = UiReducer.reduce(ready(), UiIntent.RequestDownloadVentoyRelease)
        assertTrue(requested.effects.single() is UiEffect.DownloadVentoyRelease)
        val token = OperationTokenGenerator.next()
        val running = begunDownload(requested.state, "1.1.21", token)

        val again = UiReducer.reduce(running, UiIntent.RequestDownloadVentoyRelease)
        assertTrue(again.effects.isEmpty())
        assertEquals(token, again.state.operation?.token)

        val landed = UiReducer.reduce(
            running,
            UiIntent.VentoyReleaseDownloaded(token, provenance("1.1.20")),
        ).state
        assertEquals("1.1.20", landed.downloadedVentoyRelease?.release)
    }

    @Test
    fun unknownOrCorruptStoreBlocksInstallWithoutBundledFallback() {
        for (bad in listOf(
            usb.ventoy.VentoyReleaseStoreState.Unknown,
            usb.ventoy.VentoyReleaseStoreState.Corrupt,
        )) {
            val state = ready().copy(
                bundledVentoyRelease = "1.1.18",
                ventoyStoreState = bad,
            )
            assertFalse(state.ventoyInstallAvailable)
            for (action in listOf(
                DestructiveAction.VENTOY_INSTALL,
                DestructiveAction.VENTOY_UPDATE,
            )) {
                val result = UiReducer.reduce(state, UiIntent.RequestDestructive(action))
                assertNull(result.state.confirmation())
                assertEquals(
                    UiMessage.Key(UiMessageKey.VentoyStoreUnavailable),
                    result.state.statusMessage,
                )
            }
        }
    }

    @Test
    fun absentStoreStillAllowsBundledInstall() {
        val state = ready().copy(
            bundledVentoyRelease = "1.1.18",
            ventoyStoreState = usb.ventoy.VentoyReleaseStoreState.Absent,
        )
        assertTrue(state.ventoyInstallAvailable)
        val pending = UiReducer.reduce(
            state,
            UiIntent.RequestDestructive(DestructiveAction.VENTOY_INSTALL),
        ).state.confirmation()
        val source = pending?.ventoyRelease as? usb.ventoy.VentoyReleaseSource.Bundled
        assertEquals("1.1.18", source?.release)
    }

    @Test
    fun updateLabelNamesTheCheckedUpstreamWhileInstallStaysLocal() {
        // No checked upstream: both actions name the local payload.
        assertEquals(
            "1.1.18",
            ventoyUpdateTargetRelease(
                bundled = "1.1.18",
                downloaded = null,
                upstream = null,
                upstreamPinned = null,
            ),
        )
        // A checked newer upstream is what Update will download and install.
        assertEquals(
            "1.1.21",
            ventoyUpdateTargetRelease(
                bundled = "1.1.18",
                downloaded = null,
                upstream = "1.1.21",
                upstreamPinned = true,
            ),
        )
        // Downloaded payload shadows bundled, but an even newer upstream still wins.
        assertEquals(
            "1.1.21",
            ventoyUpdateTargetRelease(
                bundled = "1.1.18",
                downloaded = "1.1.20",
                upstream = "1.1.21",
                upstreamPinned = true,
            ),
        )
        // An older upstream never retargets the label away from the newer local payload.
        assertEquals(
            "1.1.20",
            ventoyUpdateTargetRelease(
                bundled = "1.1.18",
                downloaded = "1.1.20",
                upstream = "1.1.19",
                upstreamPinned = true,
            ),
        )
        // Upstream without a pinned answer is not the click target: no fence, no claim.
        assertEquals(
            "1.1.18",
            ventoyUpdateTargetRelease(
                bundled = "1.1.18",
                downloaded = null,
                upstream = "1.1.21",
                upstreamPinned = null,
            ),
        )
        // Install always names the local bundled/downloaded payload.
        assertEquals("1.1.18", ventoyTargetRelease("1.1.18", null))
    }

    @Test
    fun verifiedNewerDownloadContinuesIntoExactlyOneConfirmation() {
        val start = ready().copy(
            installedVentoyRelease = "1.1.18",
            bundledVentoyRelease = "1.1.18",
        )
        val requested = UiReducer.reduce(start, UiIntent.RequestDownloadVentoyRelease)
        val token = OperationTokenGenerator.next()
        val running = UiReducer.reduce(
            requested.state,
            UiIntent.OperationBegan(
                OperationProgress(
                    state = OperationState.Running,
                    title = OperationTitle.DownloadVentoyRelease("1.1.20"),
                    token = token,
                ),
            ),
        ).state
        val downloaded = UiReducer.reduce(
            running,
            UiIntent.VentoyReleaseDownloaded(token, provenance("1.1.20")),
        ).state
        val completed = UiReducer.reduce(
            downloaded,
            UiIntent.OperationUpdated(
                OperationProgress(
                    state = OperationState.Completed,
                    title = OperationTitle.DownloadVentoyRelease("1.1.20"),
                    token = token,
                ),
            ),
        ).state

        assertTrue(ventoyUpdateAfterDownloadAllowed(completed))
        val withDecision = UiReducer.reduce(
            completed,
            UiIntent.RequestDestructive(DestructiveAction.VENTOY_UPDATE),
        ).state
        val confirmation = withDecision.confirmation()
        val source = confirmation?.ventoyRelease as? usb.ventoy.VentoyReleaseSource.Downloaded
        assertEquals("1.1.20", source?.provenance?.release)

        // A second continuation request while the dialog is open cannot stack another.
        val again = UiReducer.reduce(
            withDecision,
            UiIntent.RequestDestructive(DestructiveAction.VENTOY_UPDATE),
        ).state
        assertEquals(withDecision.decisionGeneration, again.decisionGeneration)
        assertEquals(confirmation, again.confirmation())
    }

    @Test
    fun autoUpdateOnlyForAStrictlyNewerVerifiedDownloadOnInstalledVentoy() {
        val installed = ready().copy(
            installedVentoyRelease = "1.1.18",
            bundledVentoyRelease = "1.1.18",
            ventoyStoreState = verified("1.1.20"),
        )
        assertTrue(ventoyUpdateAfterDownloadAllowed(installed))

        assertFalse(
            "first install must not auto-continue",
            ventoyUpdateAfterDownloadAllowed(installed.copy(installedVentoyRelease = null)),
        )
        assertFalse(
            "equal download is already installed",
            ventoyUpdateAfterDownloadAllowed(
                installed.copy(ventoyStoreState = verified("1.1.18")),
            ),
        )
        assertFalse(
            "older download is not an update",
            ventoyUpdateAfterDownloadAllowed(
                installed.copy(ventoyStoreState = verified("1.1.17")),
            ),
        )
        assertFalse(
            "non-numeric releases stay manual",
            ventoyUpdateAfterDownloadAllowed(
                installed.copy(ventoyStoreState = verified("nightly")),
            ),
        )
        assertFalse(
            "4K-native media cannot run Update",
            ventoyUpdateAfterDownloadAllowed(installed.copy(diskSectorSize = 4096)),
        )
        assertFalse(
            "an open decision owns the screen",
            ventoyUpdateAfterDownloadAllowed(
                UiReducer.reduce(
                    installed,
                    UiIntent.RequestDestructive(DestructiveAction.WIPE),
                ).state,
            ),
        )
        assertFalse(
            "a running operation owns the USB lane",
            ventoyUpdateAfterDownloadAllowed(
                installed.copy(
                    operation = OperationProgress(
                        state = OperationState.Running,
                        title = OperationTitle.DownloadVentoyRelease("1.1.20"),
                        token = OperationTokenGenerator.next(),
                    ),
                ),
            ),
        )
        assertFalse(
            "detached stick has no update target",
            ventoyUpdateAfterDownloadAllowed(
                installed.copy(device = null, presence = DevicePresence.Absent),
            ),
        )
    }

    @Test
    fun completedUpdateRereadsInstalledReleaseForTheSameAttachment() {
        val state = ready(gen = 1L).copy(
            installedVentoyRelease = "1.1.18",
            ventoyStoreState = verified("1.1.20"),
        )
        val completed = reduceTerminalOperation(
            state,
            OperationProgress(
                state = OperationState.Completed,
                token = OperationTokenGenerator.next(),
                title = OperationTitle.Destructive(DestructiveAction.VENTOY_UPDATE),
            ),
        )
        val effect = completed.effects
            .filterIsInstance<UiEffect.RecheckVentoyInstalledRelease>()
            .single()
        assertEquals(1L, effect.attachGeneration)
        assertEquals(device(1L).identity, effect.identity)
        assertEquals("1.1.18", completed.state.installedVentoyRelease)

        // A terminal result from an older attachment never probes the newer one.
        val newerStick = state.copy(
            device = device(gen = 2L),
            installedVentoyRelease = "1.1.21",
        )
        val wrongGeneration = UiReducer.reduce(
            newerStick,
            UiIntent.OperationCompletionEffects(
                token = OperationTokenGenerator.next(),
                attachmentGeneration = 1L,
                title = OperationTitle.Destructive(DestructiveAction.VENTOY_UPDATE),
                state = OperationState.Completed,
            ),
        )
        assertTrue(
            wrongGeneration.effects.none {
                it is UiEffect.RecheckVentoyInstalledRelease
            },
        )
        assertEquals(
            "the newer attachment's installed facts stay untouched",
            "1.1.21",
            wrongGeneration.state.installedVentoyRelease,
        )
    }


    @Test
    fun recoveryActionBlocksAnUnpinnedUpstreamInsteadOfOpeningADialog() {
        // The screen disables the recovery button and shows its explanation exactly
        // when this resolves to BlockedUnpinned; pinned downloads and unchecked
        // upstream checks keep working.
        assertEquals(
            VentoyRecoveryAction.BlockedUnpinned,
            ventoyRecoveryAction(upstream = "1.1.21", pinned = false),
        )
        assertEquals(
            VentoyRecoveryAction.DownloadPinned,
            ventoyRecoveryAction(upstream = "1.1.21", pinned = true),
        )
        assertEquals(
            VentoyRecoveryAction.CheckUpstream,
            ventoyRecoveryAction(upstream = null, pinned = null),
        )
        assertEquals(
            VentoyRecoveryAction.CheckUpstream,
            ventoyRecoveryAction(upstream = "1.1.21", pinned = null),
        )
        assertEquals(
            VentoyRecoveryAction.CheckUpstream,
            ventoyRecoveryAction(upstream = null, pinned = false),
        )
    }

    @Test
    fun bundledReleaseIsIndependentOfDownloadedRelease() {
        val state = ready().copy(
            bundledVentoyRelease = "1.1.18",
            ventoyStoreState = verified("1.1.21"),
        )
        assertEquals("1.1.18", state.bundledVentoyRelease)
        assertEquals("1.1.21", ventoyTargetRelease(state.bundledVentoyRelease, state.downloadedVentoyRelease?.release))
    }
}
