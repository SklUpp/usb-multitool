package usb.files

import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import usb.device.BlockGeometry
import usb.device.FakeBotSession
import usb.device.UsbDisk
import usb.device.UsbExclusiveClaim
import usb.fs.CloseAfterSuccessException
import usb.fs.UsbFsDirEntry
import usb.fs.FilesystemId
import usb.fs.FilesystemSpace
import usb.fs.FilesystemUsage
import usb.fs.UsbFsUsageVolume
import usb.fs.FilesystemUsageKey
import usb.fs.UsbFsVolume
import usb.operation.DiskOperation
import usb.operation.OperationState

/**
 * Session owns one mounted volume + coarse lock. Behavioral contracts:
 * close failure refuses remount and fail-closed gate; volume closes before disk;
 * writable mutation + close fail → Partial; body fail keeps primary.
 * Detach-style close is epoch-fenced: it drops the mount that existed at the fence and
 * never a mount opened by a later attach, while a close failure stays latched.
 */
class FilesVolumeSessionTest {
    private val pinA = AttachmentPin(1L, "1:stick-a")
    private val pinB = AttachmentPin(2L, "1:stick-b")

    /** Session whose live attachment is [current]; test factory binds lease to opened disk. */
    private fun pinnedSession(
        current: () -> AttachmentPin? = { pinA },
        open: (String, Boolean) -> MountedFilesVolume,
    ): FilesVolumeSession =
        FilesVolumeSession(
            currentAttachment = current,
            openMounted = { partitionId, writable, _, lease ->
                open(partitionId, writable).also { it.bindLease(lease) }
            }
        )

    @Test
    fun withLockOrNullAcquiresWhenFree() {
        val session = pinnedSession { _, _ -> error("must not open") }
        assertEquals("value", session.withLockOrNull { "value" })
    }

    @Test
    fun withLockOrNullRefusesWhileAnotherThreadHoldsLock() {
        val session = pinnedSession { _, _ -> error("must not open") }
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val holder = Thread {
            session.withLock {
                entered.countDown()
                release.await(15, TimeUnit.SECONDS)
            }
        }
        holder.start()
        try {
            assertTrue(entered.await(10, TimeUnit.SECONDS))
            // Deterministic: the holder cannot release while blocked on the
            // latch, so the try-lock must refuse without queueing.
            var ran = false
            assertNull(session.withLockOrNull { ran = true; "acquired" })
            assertFalse("body must not run when refused", ran)
        } finally {
            release.countDown()
        }
        holder.join(10_000)
        assertFalse(holder.isAlive)
        assertEquals("after", session.withLockOrNull { "after" })
    }

    @Test
    fun withLockOrNullReentersOnHoldingThread() {
        val session = pinnedSession { _, _ -> error("must not open") }
        session.withLock {
            assertEquals("inner", session.withLockOrNull { "inner" })
        }
    }

    @Test
    fun closeReturnsNullWhenNothingOpen() {
        val session = pinnedSession { _, _ -> error("must not open") }
        assertNull(session.close())
    }

    @Test
    fun closeOrderIsVolumeThenDisk() {
        val events = mutableListOf<String>()
        val session =
            pinnedSession { partitionId, writable ->
                mounted(partitionId, writable, events, volumeClose = null, diskClose = null)
            }
        session.withLock { session.volumeForLocked(pinA, "1") }
        assertNull(session.close())
        assertEquals(listOf("volume", "disk"), events)
    }
    @Test
    fun earlyBotCloseCannotReleaseClaimBeforeFilesystemClose() {
        val claim = UsbExclusiveClaim()
        lateinit var second: FilesVolumeSession
        var claimWasBlockedAfterBotClose = false
        val first = FilesVolumeSession(
            currentAttachment = { pinA },
            openMounted = { partitionId, writable, _, lease ->
                mounted(
                    partitionId,
                    writable,
                    volumeClose = null,
                    diskClose = null,
                    lease = lease,
                    closeDiskBeforeVolumeClose = true,
                    beforeVolumeClose = {
                        assertThrows(UsbExclusiveClaim.BusyException::class.java) {
                            second.withLock { second.volumeForLocked(pinA, "1") }
                        }
                        claimWasBlockedAfterBotClose = true
                    },
                )
            },
            claim = claim,
        )
        second = FilesVolumeSession(
            currentAttachment = { pinA },
            openMounted = { _, _, _, _ -> error("second session must not open") },
            claim = claim,
        )
        first.withLock { first.volumeForLocked(pinA, "1") }
        assertNull(first.close())
        assertTrue("claim stays held after BOT close until filesystem close", claimWasBlockedAfterBotClose)
        assertFalse(claim.isHeld())
    }
    @Test
    fun failedVolumeCloseKeepsClaimBlockedForIndependentSession() {
        val closeErr = IOException("volume close unconfirmed")
        val claim = UsbExclusiveClaim()
        val first = FilesVolumeSession(
            currentAttachment = { pinA },
            openMounted = { partitionId, writable, _, lease ->
                mounted(partitionId, writable, volumeClose = closeErr, diskClose = null, lease = lease)
            },
            claim = claim,
        )
        val second = FilesVolumeSession(
            currentAttachment = { pinA },
            openMounted = { _, _, _, _ -> error("blocked session must not open") },
            claim = claim,
        )
        first.withLock { first.volumeForLocked(pinA, "1") }
        assertSame(closeErr, first.close())
        assertThrows(UsbExclusiveClaim.BusyException::class.java) {
            second.withLock { second.volumeForLocked(pinA, "1") }
        }
        assertSame(closeErr, first.close())
        assertTrue(claim.isHeld())
    }
    @Test
    fun successfulMountFailureReleasesClaimForIndependentSession() {
        val claim = UsbExclusiveClaim()
        var opens = 0
        val first = FilesVolumeSession(
            currentAttachment = { pinA },
            openMounted = { _, _, _, _ ->
                opens++
                throw IOException("mount failed before publication")
            },
            claim = claim,
        )
        assertThrows(IOException::class.java) {
            first.withLock { first.volumeForLocked(pinA, "1") }
        }
        assertEquals(1, opens)
        assertFalse(claim.isHeld())

        val second = FilesVolumeSession(
            currentAttachment = { pinA },
            openMounted = { partitionId, writable, _, lease ->
                mounted(partitionId, writable, volumeClose = null, diskClose = null, lease = lease)
            },
            claim = claim,
        )
        second.withLock { second.volumeForLocked(pinA, "1") }
        assertTrue(claim.isHeld())
        assertNull(second.close())
        assertFalse(claim.isHeld())
    }

    @Test
    fun closeFailureReturnedAndGateRefusesContinuation() {
        val closeErr = IOException("volume sync unconfirmed")
        val session =
            pinnedSession { partitionId, writable ->
                mounted(partitionId, writable, volumeClose = closeErr, diskClose = null)
            }
        session.withLock { session.volumeForLocked(pinA, "1") }
        val err = session.close()
        assertSame(closeErr, err)

        var continued = false
        try {
            requireFilesVolumeClosed(err)
            continued = true
            fail("gate must throw")
        } catch (t: Throwable) {
            assertSame(closeErr, t)
        }
        assertEquals(false, continued)
    }

    @Test
    fun remountRefusedAfterUnconfirmedClose() {
        val closeErr = IOException("umount failed")
        var opens = 0
        val session =
            pinnedSession { partitionId, writable ->
                opens++
                mounted(partitionId, writable, volumeClose = closeErr, diskClose = null)
            }
        session.withLock {
            session.volumeForLocked(pinA, "1", writable = false)
            val thrown =
                assertThrows(IllegalStateException::class.java) {
                    // RO → RW forces close of current before reopen.
                    session.volumeForLocked(pinA, "1", writable = true)
                }
            assertTrue(thrown.message!!.contains("refusing remount"))
            assertSame(closeErr, thrown.cause)
        }
        assertEquals("second open must not run after refuse", 1, opens)
        // Latched: second close still reports the same error (never null-success).
        assertSame(closeErr, session.close())
        assertSame(closeErr, session.close())
        // Fresh mount after latch still refused (process-lifetime fail-closed).
        session.withLock {
            val again =
                assertThrows(IllegalStateException::class.java) {
                    session.volumeForLocked(pinA, "2", writable = false)
                }
            assertSame(closeErr, again.cause)
        }
        assertEquals(1, opens)
    }

    @Test
    fun explicitCloseFailureLatchedAndBlocksRemount() {
        val closeErr = IOException("EXT close/sync failed")
        var opens = 0
        val session =
            pinnedSession { partitionId, writable ->
                opens++
                mounted(partitionId, writable, volumeClose = closeErr, diskClose = null)
            }
        session.withLock { session.volumeForLocked(pinA, "1") }
        assertSame(closeErr, session.close())
        // Gate sees latched error on every subsequent close.
        assertSame(closeErr, session.close())
        var continued = false
        try {
            requireFilesVolumeClosed(session.close())
            continued = true
            fail("gate must throw latched close")
        } catch (t: Throwable) {
            assertSame(closeErr, t)
        }
        assertFalse(continued)
        session.withLock {
            val thrown =
                assertThrows(IllegalStateException::class.java) {
                    session.volumeForLocked(pinA, "1")
                }
            assertTrue(thrown.message!!.contains("refusing remount"))
            assertSame(closeErr, thrown.cause)
        }
        assertEquals(1, opens)
    }

    @Test
    fun writableCloseFailLatchesAgainstNextWritable() {
        val closeErr = IOException("umount failed")
        var opens = 0
        val session =
            pinnedSession { partitionId, writable ->
                opens++
                mounted(partitionId, writable, volumeClose = closeErr, diskClose = null)
            }
        val op = DiskOperation(name = "mkdir")
        op.state = OperationState.Running
        session.withLock {
            try {
                session.withWritableVolume(pinA, "1", op) { /* ok body */ }
                fail("expected CloseAfterSuccessException")
            } catch (_: CloseAfterSuccessException) {
                assertEquals(OperationState.Partial, op.state)
            }
            val thrown =
                assertThrows(IllegalStateException::class.java) {
                    session.withWritableVolume(pinA, "1", DiskOperation(name = "retry")) { }
                }
            assertSame(closeErr, thrown.cause)
        }
        assertEquals(1, opens)
        assertSame(closeErr, session.close())
    }

    @Test
    fun writableSuccessPlusCloseFailMarksPartial() {
        val closeErr = IOException("EXT close/sync failed")
        val session =
            pinnedSession { partitionId, writable ->
                mounted(partitionId, writable, volumeClose = closeErr, diskClose = null)
            }
        val op = DiskOperation(name = "mkdir")
        op.state = OperationState.Running
        var bodyRan = false
        session.withLock {
            try {
                session.withWritableVolume(pinA, "1", op) {
                    bodyRan = true
                }
                fail("expected CloseAfterSuccessException")
            } catch (e: CloseAfterSuccessException) {
                assertSame(closeErr, e.cause)
                assertEquals(OperationState.Partial, op.state)
                assertSame(e, op.failureCause)
                assertTrue(e.message!!.contains("Change applied"))
            }
        }
        assertTrue(bodyRan)
        assertTrue(op.state != OperationState.Completed)
    }

    @Test
    fun writableBodyFailureKeepsPrimaryAndSuppressesClose() {
        val closeErr = IOException("close failed")
        val session =
            pinnedSession { partitionId, writable ->
                mounted(partitionId, writable, volumeClose = closeErr, diskClose = null)
            }
        val op = DiskOperation(name = "upload")
        op.state = OperationState.Running
        val primary = IllegalStateException("write failed")
        session.withLock {
            try {
                session.withWritableVolume(pinA, "1", op) {
                    throw primary
                }
                fail("expected primary")
            } catch (e: IllegalStateException) {
                assertSame(primary, e)
                assertEquals(1, e.suppressed.size)
                assertSame(closeErr, e.suppressed[0])
            }
        }
        // Close path must not flip Running → Partial when body already failed.
        assertEquals(OperationState.Running, op.state)
    }

    @Test
    fun diskCloseFailureSurfacesWhenVolumeCloseOk() {
        val diskErr = IOException("disk close failed")
        val session =
            pinnedSession { partitionId, writable ->
                mounted(partitionId, writable, volumeClose = null, diskClose = diskErr)
            }
        session.withLock { session.volumeForLocked(pinA, "2") }
        val err = session.close()
        assertSame(diskErr, err)
    }
    @Test
    fun failedDiskCloseKeepsSharedClaimBlockedAcrossSessions() {
        val diskErr = IOException("disk close failed")
        val claim = UsbExclusiveClaim()
        val first =
            FilesVolumeSession(
                currentAttachment = { pinA },
                openMounted = { partitionId, writable, _, lease ->
                    mounted(partitionId, writable, volumeClose = null, diskClose = diskErr, lease = lease)
                },
                claim = claim,
            )
        val second =
            FilesVolumeSession(
                currentAttachment = { pinA },
                openMounted = { partitionId, writable, _, lease ->
                    mounted(partitionId, writable, volumeClose = null, diskClose = null, lease = lease)
                },
                claim = claim,
            )

        first.withLock { first.volumeForLocked(pinA, "1") }
        assertSame(diskErr, first.close())
        assertTrue("failed disk close must retain shared claim", claim.isHeld())
        assertThrows(UsbExclusiveClaim.BusyException::class.java) {
            second.withLock { second.volumeForLocked(pinA, "1") }
        }
        assertSame(diskErr, first.close())
        assertTrue(claim.isHeld())
    }

    @Test
    fun volumeCloseFailureSuppressesDiskCloseFailure() {
        val volumeErr = IOException("volume close failed")
        val diskErr = IOException("disk close failed")
        val events = mutableListOf<String>()
        val session =
            pinnedSession { partitionId, writable ->
                mounted(partitionId, writable, events, volumeClose = volumeErr, diskClose = diskErr)
            }
        session.withLock { session.volumeForLocked(pinA, "1") }
        val err = session.close()
        assertSame(volumeErr, err)
        assertEquals(1, volumeErr.suppressed.size)
        assertSame(diskErr, volumeErr.suppressed[0])
        assertEquals(listOf("volume", "disk"), events)
    }

    @Test
    fun cachedVolumeReusedForSamePartitionAndMode() {
        var opens = 0
        val session =
            pinnedSession { partitionId, writable ->
                opens++
                mounted(partitionId, writable, volumeClose = null, diskClose = null)
            }
        session.withLock {
            val a = session.volumeForLocked(pinA, "1", writable = false)
            val b = session.volumeForLocked(pinA, "1", writable = false)
            assertSame(a, b)
        }
        assertEquals(1, opens)
    }




    @Test
    fun o2FailBeforeAcquireDoesNotCloseForeignMount() {
        val events = mutableListOf<String>()
        val session =
            pinnedSession { partitionId, writable ->
                mounted(partitionId, writable, events, volumeClose = null, diskClose = null)
            }
        // B already holds RO cache.
        session.withLock { session.volumeForLocked(pinA, "B") }
        assertTrue(events.isEmpty())
        session.withLock {
            var token = 0L
            var primary: Throwable? = null
            try {
                session.withAcquireRecorder({ token = it }) {
                    error("binding changed before volume")
                }
            } catch (t: IllegalStateException) {
                primary = t
            } finally {
                if (primary != null && token != 0L) {
                    session.releaseAcquiredAfterErrorLocked(token, primary)
                }
            }
            assertEquals(0L, token)
            // Foreign mount B still open — never closed by fail-before-acquire.
            assertTrue(session.mountEpochLocked() != null)
        }
        assertTrue(events.isEmpty()) // no close
    }

    @Test
    fun o2FailAfterAcquireClosesBeforeNextOpSameMountReuse() {
        val events = mutableListOf<String>()
        val session =
            pinnedSession { partitionId, writable ->
                mounted(partitionId, writable, events, volumeClose = null, diskClose = null)
            }
        // Op A: acquire then fail — O2 closes under same lock.
        session.withLock {
            var token = 0L
            var primary: Throwable? = null
            try {
                session.withAcquireRecorder({ token = it }) {
                    session.volumeForLocked(pinA, "1")
                    error("list failed")
                }
            } catch (t: IllegalStateException) {
                primary = t
            } finally {
                if (primary != null && token != 0L) {
                    session.releaseAcquiredAfterErrorLocked(token, primary)
                }
            }
            assertTrue(token != 0L)
            assertNull(session.mountEpochLocked())
        }
        assertEquals(listOf("volume", "disk"), events)

        // Op B: same partition — fresh open, not poisoned reuse of A's failed handle.
        events.clear()
        session.withLock {
            session.volumeForLocked(pinA, "1")
            assertTrue(session.mountEpochLocked() != null)
        }
        assertTrue(events.isEmpty()) // open only, no prior close in this phase
    }

    @Test
    fun o2SuccessKeepsRoCacheForNextBrowse() {
        val events = mutableListOf<String>()
        val session =
            pinnedSession { partitionId, writable ->
                mounted(partitionId, writable, events, volumeClose = null, diskClose = null)
            }
        session.withLock {
            var token = 0L
            session.withAcquireRecorder({ token = it }) {
                session.volumeForLocked(pinA, "1")
            }
            // Success: do NOT release — RO cache stays.
            assertTrue(token != 0L)
            assertTrue(session.mountEpochLocked() != null)
        }
        assertTrue(events.isEmpty())
        session.withLock {
            val a = session.volumeForLocked(pinA, "1")
            val b = session.volumeForLocked(pinA, "1")
            assertSame(a, b)
        }
        assertEquals(0, events.size)
    }

    @Test
    fun o2CloseErrorSuppressedOntoPrimaryNotReplacing() {
        val closeErr = IOException("volume sync unconfirmed")
        val session =
            pinnedSession { partitionId, writable ->
                mounted(partitionId, writable, volumeClose = closeErr, diskClose = null)
            }
        val primary = IOException("list failed: 5")
        session.withLock {
            var token = 0L
            session.withAcquireRecorder({ token = it }) {
                session.volumeForLocked(pinA, "1")
            }
            val result = session.releaseAcquiredAfterErrorLocked(token, primary)
            assertTrue(result is CloseEpochResult.ClosedFailed)
            assertSame(closeErr, (result as CloseEpochResult.ClosedFailed).error)
            assertEquals(1, primary.suppressed.size)
            assertSame(closeErr, primary.suppressed[0])
            assertEquals("list failed: 5", primary.message)
            assertNull(session.mountEpochLocked())
            // Latch blocks any later mount in this session.
            val blocked =
                assertThrows(IllegalStateException::class.java) {
                    session.volumeForLocked(pinA, "1")
                }
            assertSame(closeErr, blocked.cause)
        }
        val publish =
            FilesOperationPolicy.planCloseDiagnostic(
                primary = primary,
                quiet = true,
                hasBoundFailure = true,
                opStillCurrent = true,
            )
        assertTrue(publish is CloseDiagnosticPublish.LogOnly)
        assertEquals(
            "list failed: 5",
            FilesOperationPolicy.technicalDetail(primary),
        )
        assertSame(closeErr, session.close())
    }

    @Test
    fun o2PartialWritableCloseUnchangedSemantics() {
        val closeErr = IOException("EXT close/sync failed")
        val session =
            pinnedSession { partitionId, writable ->
                mounted(partitionId, writable, volumeClose = closeErr, diskClose = null)
            }
        val op = DiskOperation(name = "mkdir")
        op.state = OperationState.Running
        session.withLock {
            try {
                session.withWritableVolume(pinA, "1", op) { /* body ok */ }
                fail("expected CloseAfterSuccessException")
            } catch (e: CloseAfterSuccessException) {
                assertSame(closeErr, e.cause)
                assertEquals(OperationState.Partial, op.state)
            }
        }
    }

    @Test
    fun o2ReleaseNotOwnedWhenAlreadyClosedIsHarmless() {
        val session =
            pinnedSession { partitionId, writable ->
                mounted(partitionId, writable, volumeClose = null, diskClose = null)
            }
        val primary = IOException("x")
        session.withLock {
            var token = 0L
            session.withAcquireRecorder({ token = it }) {
                session.volumeForLocked(pinA, "1")
            }
            assertEquals(CloseEpochResult.ClosedOk, session.closeIfEpochLocked(token))
            assertEquals(
                CloseEpochResult.NotOwned,
                session.releaseAcquiredAfterErrorLocked(token, primary),
            )
            assertEquals(0, primary.suppressed.size)
        }
    }


    @Test
    fun o2CancelPathCloseFailureSurvivesAsExplicitChannel() {
        // Mirrors submitFilesOperation: body throws cancel-like error after acquire;
        // close fails; host keeps ClosedFailed aside so await Cancelled can still log it
        // even when executor drops failureCause for RO cancel.
        val closeErr = IOException("volume sync unconfirmed")
        val session =
            pinnedSession { partitionId, writable ->
                mounted(partitionId, writable, volumeClose = closeErr, diskClose = null)
            }
        val cancel = RuntimeException("cancelled")
        var explicit: Throwable? = null
        session.withLock {
            var token = 0L
            var bodyError: Throwable? = null
            try {
                session.withAcquireRecorder({ token = it }) {
                    session.volumeForLocked(pinA, "1")
                    throw cancel
                }
            } catch (t: Throwable) {
                bodyError = t
            } finally {
                val err = bodyError
                if (err != null && token != 0L) {
                    when (val r = session.releaseAcquiredAfterErrorLocked(token, err)) {
                        is CloseEpochResult.ClosedFailed -> explicit = r.error
                        else -> Unit
                    }
                }
            }
        }
        assertSame(closeErr, explicit)
        assertSame(closeErr, cancel.suppressed.single())
        // Terminal would stay Cancelled; diagnostic still publishable:
        val d =
            FilesOperationPolicy.planCloseDiagnostic(
                primary = null, // executor cleared
                quiet = true,
                hasBoundFailure = true,
                opStillCurrent = true,
                explicitClose = explicit,
            )
        assertTrue(d is CloseDiagnosticPublish.LogOnly)
        assertNull(session.mountEpochLocked())
    }

    @Test
    fun mountFenceCoversVolumeStillOpening() {
        // The epoch is allocated before openMounted runs, so a detach fence taken while the
        // mount is in flight already covers it and its later close drops the stale mount.
        var fenceDuringOpen = -1L
        lateinit var session: FilesVolumeSession
        session =
            pinnedSession { partitionId, writable ->
                fenceDuringOpen = session.mountFence()
                mounted(partitionId, writable, volumeClose = null, diskClose = null)
            }
        session.withLock { session.volumeForLocked(pinA, "1") }
        assertEquals(1L, fenceDuringOpen)
        assertEquals(
            CloseEpochResult.ClosedOk,
            session.withLock { session.closeIfEpochAtMostLocked(fenceDuringOpen) },
        )
        assertNull(session.mountEpochLocked())
    }

    @Test
    fun mountFenceTracksAllocatedEpochsWithoutLock() {
        val session =
            pinnedSession { partitionId, writable ->
                mounted(partitionId, writable, volumeClose = null, diskClose = null)
            }
        assertEquals(0L, session.mountFence())
        assertNull(session.mountEpochLocked())
        session.withLock { session.volumeForLocked(pinA, "1") }
        val first = session.mountFence()
        assertTrue(first > 0L)
        assertEquals(session.withLock { session.mountEpochLocked() }, first)
        assertEquals(CloseEpochResult.ClosedOk, session.withLock { session.closeIfEpochAtMostLocked(first) })
        assertNull(session.mountEpochLocked())

        session.withLock { session.volumeForLocked(pinA, "1") }
        assertTrue(session.mountFence() > first)
    }

    @Test
    fun detachFenceCloseDropsMountWhenNewAttachWaitsForPermission() {
        // Detach captures the fence; the new attach stays in PermissionRequired so it never
        // mounts. The delayed detach close must still drop the old mount.
        val events = mutableListOf<String>()
        val session =
            pinnedSession { partitionId, writable ->
                mounted(partitionId, writable, events, volumeClose = null, diskClose = null)
            }
        session.withLock { session.volumeForLocked(pinA, "1") }
        val detachedFence = session.mountFence()
        assertTrue(events.isEmpty())

        assertEquals(
            CloseEpochResult.ClosedOk,
            session.withLock { session.closeIfEpochAtMostLocked(detachedFence) },
        )
        assertEquals(listOf("volume", "disk"), events)
        assertNull(session.mountEpochLocked())

        // Permission granted afterwards: a fresh mount is allowed, not blocked by the close.
        session.withLock { session.volumeForLocked(pinA, "1") }
        assertTrue(session.mountEpochLocked() != null)
        assertEquals(listOf("volume", "disk"), events)
    }

    @Test
    fun staleDetachFenceNeverClosesMountOpenedByLaterAttach() {
        val events = mutableListOf<String>()
        val session =
            pinnedSession { partitionId, writable ->
                mounted(partitionId, writable, events, volumeClose = null, diskClose = null)
            }
        session.withLock { session.volumeForLocked(pinA, "1") }
        val detachedFence = session.mountFence()
        // Later attach mounts partition 2 before the detach coroutine runs; the session
        // itself closes the replaced mount.
        session.withLock { session.volumeForLocked(pinA, "2") }
        assertEquals(listOf("volume", "disk"), events)

        assertEquals(
            CloseEpochResult.NotOwned,
            session.withLock { session.closeIfEpochAtMostLocked(detachedFence) },
        )
        assertEquals("stale fence must not close the newer mount", listOf("volume", "disk"), events)
        assertEquals(
            CloseEpochResult.ClosedOk,
            session.withLock { session.closeIfEpochAtMostLocked(session.mountFence()) },
        )
        assertEquals(listOf("volume", "disk", "volume", "disk"), events)
    }

    @Test
    fun staleDetachFenceIsNotOwnedAfterRemountOfSamePartition() {
        val events = mutableListOf<String>()
        val session =
            pinnedSession { partitionId, writable ->
                mounted(partitionId, writable, events, volumeClose = null, diskClose = null)
            }
        session.withLock { session.volumeForLocked(pinA, "1") }
        val detachedFence = session.mountFence()
        session.withLock { session.closeIfEpochAtMostLocked(detachedFence) }
        session.withLock { session.volumeForLocked(pinA, "1") }
        assertTrue("remount must advance the fence", session.mountFence() > detachedFence)
        events.clear()

        assertEquals(
            CloseEpochResult.NotOwned,
            session.withLock { session.closeIfEpochAtMostLocked(detachedFence) },
        )
        assertTrue(events.isEmpty())
        assertTrue(session.mountEpochLocked() != null)
    }

    @Test
    fun detachFenceCloseFailureStaysLatchedAndRepelsRemount() {
        val closeErr = IOException("umount failed on detach")
        var opens = 0
        val session =
            pinnedSession { partitionId, writable ->
                opens++
                mounted(partitionId, writable, volumeClose = closeErr, diskClose = null)
            }
        session.withLock { session.volumeForLocked(pinA, "1") }
        val detachedFence = session.mountFence()
        val first = session.withLock { session.closeIfEpochAtMostLocked(detachedFence) }
        assertTrue(first is CloseEpochResult.ClosedFailed)
        assertSame(closeErr, (first as CloseEpochResult.ClosedFailed).error)

        // A later detach-style retry finds nothing live (NotOwned) but must not clear the
        // latch: close() and any remount still see the same failure, never null-success.
        assertEquals(
            CloseEpochResult.NotOwned,
            session.withLock { session.closeIfEpochAtMostLocked(detachedFence) },
        )
        assertSame(closeErr, session.close())
        assertNull(session.mountEpochLocked())

        session.withLock {
            val thrown =
                assertThrows(IllegalStateException::class.java) {
                    session.volumeForLocked(pinA, "1")
                }
            assertSame(closeErr, thrown.cause)
        }
        assertEquals(1, opens)
    }

    @Test
    fun pausedReadOperationCannotMountNewAttachment() {
        // Upload/list captures the pin, then pauses (contentInfo / SAF query). Detach + attach
        // happens meanwhile; the paused operation must not open the new stick's partition.
        var live: AttachmentPin? = pinA
        var opens = 0
        val session =
            FilesVolumeSession(
                currentAttachment = { live },
                openMounted = { partitionId, writable, _, lease ->
                    opens++
                    mounted(partitionId, writable, volumeClose = null, diskClose = null, lease = lease)
                }
            )
        live = pinB
        val thrown =
            assertThrows(AttachmentChangedException::class.java) {
                session.withLock { session.volumeForLocked(pinA, "1") }
            }
        assertEquals("USB attachment changed", thrown.message)
        assertEquals("must not open a foreign stick", 0, opens)
        assertNull(session.mountEpochLocked())

        // The operation accepted for the new attachment works normally.
        session.withLock { session.volumeForLocked(pinB, "1") }
        assertEquals(1, opens)
    }

    @Test
    fun pausedWritableOperationCannotMutateNewAttachment() {
        var live: AttachmentPin? = pinA
        var mutated = false
        var opens = 0
        val session =
            FilesVolumeSession(
                currentAttachment = { live },
                openMounted = { partitionId, writable, _, lease ->
                    opens++
                    mounted(partitionId, writable, volumeClose = null, diskClose = null, lease = lease)
                }
            )
        live = pinB
        val op = DiskOperation(name = "mkdir")
        op.state = OperationState.Running
        val thrown =
            assertThrows(AttachmentChangedException::class.java) {
                session.withLock {
                    session.withWritableVolume(pinA, "1", op) {
                        mutated = true
                    }
                }
            }
        assertEquals("USB attachment changed", thrown.message)
        assertFalse(mutated)
        assertEquals(0, opens)
        assertEquals(OperationState.Running, op.state)
    }

    @Test
    fun attachmentSwapDuringMountClosesOpenedVolumeAndRefusesPublish() {
        // The stick can be swapped while openMounted runs (USB claim / table read). The
        // freshly opened volume must be closed and never published for the stale pin.
        val events = mutableListOf<String>()
        var live: AttachmentPin? = pinA
        val openedPins = mutableListOf<AttachmentPin>()
        val session =
            FilesVolumeSession(
                currentAttachment = { live },
                openMounted = { partitionId, writable, pin, lease ->
                    openedPins += pin
                    live = pinB
                    mounted(partitionId, writable, events, volumeClose = null, diskClose = null, lease = lease)
                }
            )
        val thrown =
            assertThrows(AttachmentChangedException::class.java) {
                session.withLock { session.volumeForLocked(pinA, "1") }
            }
        assertEquals("USB attachment changed", thrown.message)
        assertEquals(listOf(pinA), openedPins)
        assertEquals(listOf("volume", "disk"), events)
        assertNull(session.mountEpochLocked())
    }

    @Test
    fun attachmentSwapDuringMountWithCloseFailureLatchesAndRepelsRemount() {
        val closeErr = IOException("umount failed after attachment swap")
        var live: AttachmentPin? = pinA
        var opened = false
        val session =
            FilesVolumeSession(
                currentAttachment = { live },
                openMounted = { partitionId, writable, _, lease ->
                    opened = true
                    live = pinB
                    mounted(partitionId, writable, volumeClose = closeErr, diskClose = null, lease = lease)
                }
            )
        assertThrows(AttachmentChangedException::class.java) {
            session.withLock { session.volumeForLocked(pinA, "1") }
        }
        assertTrue(opened)
        // Unconfirmed close of the discarded volume stays latched: no remount under any pin.
        assertSame(closeErr, session.close())
        val thrown =
            assertThrows(IllegalStateException::class.java) {
                session.withLock { session.volumeForLocked(pinB, "1") }
            }
        assertSame(closeErr, thrown.cause)
    }

    @Test
    fun cacheHitRequiresMatchingAttachmentPin() {
        val events = mutableListOf<String>()
        var live: AttachmentPin? = pinA
        val openedPins = mutableListOf<AttachmentPin>()
        val session =
            FilesVolumeSession(
                currentAttachment = { live },
                openMounted = { partitionId, writable, pin, lease ->
                    openedPins += pin
                    mounted(partitionId, writable, events, volumeClose = null, diskClose = null, lease = lease)
                }
            )
        val volumeA = session.withLock { session.volumeForLocked(pinA, "1") }
        assertEquals(listOf(pinA), openedPins)

        // Attach swapped before the detach close ran: a pinB op must close A and open fresh.
        live = pinB
        val volumeB = session.withLock { session.volumeForLocked(pinB, "1") }
        assertTrue("cache must not cross attachments", volumeA !== volumeB)
        assertEquals(listOf(pinA, pinB), openedPins)
        assertEquals(listOf("volume", "disk"), events)

        // The pinned mount is reused only by the matching pin.
        assertSame(volumeB, session.withLock { session.volumeForLocked(pinB, "1") })
        assertEquals(listOf(pinA, pinB), openedPins)
    }

    @Test
    fun oldPinCannotReuseOrCloseMountOfNewerAttachment() {
        val events = mutableListOf<String>()
        var live: AttachmentPin? = pinA
        var opens = 0
        val session =
            FilesVolumeSession(
                currentAttachment = { live },
                openMounted = { partitionId, writable, _, lease ->
                    opens++
                    mounted(partitionId, writable, events, volumeClose = null, diskClose = null, lease = lease)
                }
            )
        session.withLock { session.volumeForLocked(pinA, "1") }
        live = pinB
        val volumeB = session.withLock { session.volumeForLocked(pinB, "1") }
        assertEquals(listOf("volume", "disk"), events)

        // Late op of the old attachment: refused without touching the new mount.
        assertThrows(AttachmentChangedException::class.java) {
            session.withLock { session.volumeForLocked(pinA, "1") }
        }
        assertEquals(listOf("volume", "disk"), events)
        assertSame(volumeB, session.withLock { session.volumeForLocked(pinB, "1") })
        assertEquals(2, opens)
    }

    @Test
    fun detachedPinCannotReuseStaleMountAndFenceCloseStillWorks() {
        val events = mutableListOf<String>()
        var live: AttachmentPin? = pinA
        val session =
            FilesVolumeSession(
                currentAttachment = { live },
                openMounted = { partitionId, writable, _, lease ->
                    mounted(partitionId, writable, events, volumeClose = null, diskClose = null, lease = lease)
                }
            )
        session.withLock { session.volumeForLocked(pinA, "1") }
        val fence = session.mountFence()
        live = null

        // A files op that survived the detach must not touch the stale mount.
        assertThrows(AttachmentChangedException::class.java) {
            session.withLock { session.volumeForLocked(pinA, "1") }
        }
        assertTrue("refusal must not close the mount", events.isEmpty())

        // Detach close (epoch fence) still owns and drops it.
        assertEquals(
            CloseEpochResult.ClosedOk,
            session.withLock { session.closeIfEpochAtMostLocked(fence) },
        )
        assertEquals(listOf("volume", "disk"), events)
    }

    @Test
    fun sameGenerationDifferentDeviceKeyIsForeign() {
        val pinC = AttachmentPin(pinA.attachGeneration, "1:other-stick")
        val live: AttachmentPin? = pinC
        var opens = 0
        val session =
            FilesVolumeSession(
                currentAttachment = { live },
                openMounted = { partitionId, writable, _, lease ->
                    opens++
                    mounted(partitionId, writable, volumeClose = null, diskClose = null, lease = lease)
                }
            )
        assertThrows(AttachmentChangedException::class.java) {
            session.withLock { session.volumeForLocked(pinA, "1") }
        }
        assertEquals(0, opens)
        session.withLock { session.volumeForLocked(pinC, "1") }
        assertEquals(1, opens)
    }

    // ------------------------------------------------------------------
    // Exclusive USB ownership: one claim across close→open→operation→close
    // ------------------------------------------------------------------

    @Test
    fun mountedVolumeHoldsClaimUntilSessionClose() {
        val session =
            FilesVolumeSession(
                currentAttachment = { pinA },
                openMounted = { partitionId, writable, _, lease ->
                    mounted(partitionId, writable, volumeClose = null, diskClose = null, lease = lease)
                },
            )
        assertFalse("nothing open, nothing claimed", session.claim.isHeld())
        session.withLock { session.volumeForLocked(pinA, "1") }
        assertTrue("cache keeps the claim", session.claim.isHeld())
        assertNull(session.close())
        assertFalse("close releases the claim", session.claim.isHeld())
    }

    @Test
    fun rawOpenClosesMountThenClaimsSoAMountAttemptIsRefused() {
        // Same-thread ordering of the primitive: the raw open closes the mount, then takes
        // the claim, and a mount attempted at that point (the probe's code path) is refused.
        // The concurrent variant with a real probe thread is
        // probeThreadLosesTheDeviceWhileRawOpenHoldsTheClaim.
        val events = mutableListOf<String>()
        val session =
            FilesVolumeSession(
                currentAttachment = { pinA },
                openMounted = { partitionId, writable, _, lease ->
                    mounted(partitionId, writable, events, volumeClose = null, diskClose = null, lease = lease)
                },
            )
        session.withLock { session.volumeForLocked(pinA, "1") }
        val rawLease =
            session.openAfterCloseClaimed { lease ->
                // Ordering under the old race: the mount is already closed and the claim is
                // held *before* the raw open starts.
                assertNull("mount closed before the raw claim", session.mountEpochLocked())
                assertTrue("claim is held for the raw open", session.claim.isHeld())
                // A mount attempt at this exact point must lose the claim instead of
                // opening a second session on the same stick.
                assertThrows(UsbExclusiveClaim.BusyException::class.java) {
                    session.volumeForLocked(pinA, "1")
                }
                lease
            }

        assertEquals("mount is closed before the raw claim", listOf("volume", "disk"), events)
        assertTrue("raw session owns the device", session.claim.isHeld())
        assertThrows(UsbExclusiveClaim.BusyException::class.java) {
            session.withLock { session.volumeForLocked(pinA, "1") }
        }

        rawLease.close()
        assertFalse("raw close releases the claim", session.claim.isHeld())
        session.withLock { session.volumeForLocked(pinA, "1") }
        assertTrue(session.claim.isHeld())
    }

    @Test
    fun rawOpenRefusesWhenMountCloseWasNotConfirmed() {
        val closeErr = IOException("umount failed")
        val session =
            FilesVolumeSession(
                currentAttachment = { pinA },
                openMounted = { partitionId, writable, _, lease ->
                    mounted(partitionId, writable, volumeClose = closeErr, diskClose = null, lease = lease)
                },
            )
        session.withLock { session.volumeForLocked(pinA, "1") }
        var opened = false
        val thrown =
            assertThrows(IOException::class.java) {
                session.openAfterCloseClaimed { lease ->
                    opened = true
                    lease.close()
                }
            }
        assertSame("the unconfirmed close error is what aborts the open", closeErr, thrown)
        assertFalse("no raw open after an unconfirmed close", opened)
    }

    @Test
    fun rawOpenFailureReleasesClaim() {
        val session =
            FilesVolumeSession(
                currentAttachment = { pinA },
                openMounted = { _, _, _, _ -> error("must not mount") },
            )
        val boom = IOException("usb open failed")
        assertSame(
            boom,
            assertThrows(IOException::class.java) {
                session.openAfterCloseClaimed { throw boom }
            },
        )
        assertFalse(session.claim.isHeld())
    }

    @Test
    fun failedMountOpenReleasesClaim() {
        var attempts = 0
        val boom = IOException("partition gone")
        val session =
            FilesVolumeSession(
                currentAttachment = { pinA },
                openMounted = { _, _, _, _ ->
                    attempts++
                    throw boom
                },
            )
        assertSame(
            boom,
            assertThrows(IOException::class.java) {
                session.withLock { session.volumeForLocked(pinA, "1") }
            },
        )
        assertEquals(1, attempts)
        assertFalse("a failed open must not keep the claim", session.claim.isHeld())
    }

    @Test
    fun attachmentSwapAfterMountOpenClosesVolumeAndReleasesClaim() {
        var live: AttachmentPin? = pinA
        val events = mutableListOf<String>()
        val session =
            FilesVolumeSession(
                currentAttachment = { live },
                openMounted = { partitionId, writable, _, lease ->
                    live = pinB
                    mounted(partitionId, writable, events, volumeClose = null, diskClose = null, lease = lease)
                },
            )
        assertThrows(AttachmentChangedException::class.java) {
            session.withLock { session.volumeForLocked(pinA, "1") }
        }
        assertEquals(listOf("volume", "disk"), events)
        assertFalse("discarded volume must release the claim", session.claim.isHeld())
    }

    @Test
    fun rawOpenCallbackRunsAfterMountCloseAndAbortReleasesClaim() {
        // Primitive ordering only: the mount close commits (including an attachment change
        // made while closing) before the open callback runs, and throwing there aborts with
        // the claim released. This does NOT exercise MainViewModel.openRawDisk's revalidate
        // and post-open fences (Android types, not unit-testable here); it asserts the
        // session-level ordering those fences rely on.
        var live: AttachmentPin? = pinA
        val session =
            FilesVolumeSession(
                currentAttachment = { live },
                openMounted = { partitionId, writable, _, lease ->
                    mounted(
                        partitionId,
                        writable,
                        volumeClose = null,
                        diskClose = null,
                        lease = lease,
                        beforeVolumeClose = { live = pinB },
                    )
                },
            )
        session.withLock { session.volumeForLocked(pinA, "1") }
        var opened = false
        val thrown =
            assertThrows(AttachmentChangedException::class.java) {
                session.openAfterCloseClaimed { lease ->
                    assertNull("mount close already committed", session.mountEpochLocked())
                    if (live != pinA) {
                        lease.close()
                        throw AttachmentChangedException()
                    }
                    opened = true
                    throw AssertionError("stale attachment must not be opened")
                }
            }
        assertEquals("USB attachment changed", thrown.message)
        assertFalse("stale attachment must not be opened", opened)
        assertEquals(pinB, live)
        assertFalse("aborted open releases the claim", session.claim.isHeld())
    }

    @Test
    fun probeThreadLosesTheDeviceWhileRawOpenHoldsTheClaim() {
        // Real transition, not an inline simulation: a probe on another thread enters the
        // files lock while the raw open callback runs. The open must not hold the lock (or
        // this test times out) and the probe must lose the claim, never mount.
        val session =
            FilesVolumeSession(
                currentAttachment = { pinA },
                openMounted = { partitionId, writable, _, lease ->
                    mounted(partitionId, writable, volumeClose = null, diskClose = null, lease = lease)
                },
            )
        session.withLock { session.volumeForLocked(pinA, "1") }
        val rawOpenEntered = CountDownLatch(1)
        val probeDone = CountDownLatch(1)
        val probeFailure = java.util.concurrent.atomic.AtomicReference<Throwable?>()
        val probe =
            Thread {
                rawOpenEntered.await()
                try {
                    session.withLock { session.volumeForLocked(pinA, "1") }
                } catch (t: Throwable) {
                    probeFailure.set(t)
                } finally {
                    probeDone.countDown()
                }
            }
        probe.start()
        val lease =
            session.openAfterCloseClaimed { held ->
                rawOpenEntered.countDown()
                assertTrue(
                    "probe must finish during the raw open: the lock must be free",
                    probeDone.await(5, java.util.concurrent.TimeUnit.SECONDS),
                )
                held
            }
        probe.join()
        assertTrue(
            "probe must be refused the device",
            probeFailure.get() is UsbExclusiveClaim.BusyException,
        )
        assertNull("no mount exists while the raw claim is held", session.mountEpochLocked())
        lease.close()
        assertFalse(session.claim.isHeld())
    }

    @Test
    fun sessionsSharingTheProcessClaimCannotMountTheSameStickTwice() {
        // Two sessions = two ViewModels in one process; DiskController hands both the same
        // claim, so the second cannot open a second BOT session on the same stick.
        val claim = UsbExclusiveClaim()
        fun session(): FilesVolumeSession =
            FilesVolumeSession(
                currentAttachment = { pinA },
                openMounted = { partitionId, writable, _, lease ->
                    mounted(partitionId, writable, volumeClose = null, diskClose = null, lease = lease)
                },
                claim = claim,
            )
        val first = session()
        val second = session()
        first.withLock { first.volumeForLocked(pinA, "1") }
        assertThrows(UsbExclusiveClaim.BusyException::class.java) {
            second.withLock { second.volumeForLocked(pinA, "1") }
        }
        assertNull(first.close())
        second.withLock { second.volumeForLocked(pinA, "1") }
        assertTrue(claim.isHeld())
        assertNull(second.close())
        assertFalse(claim.isHeld())
    }

    @Test
    fun usageOpensPinnedMountAndMeasuresUnderSessionLock() {
        var opens = 0
        val session = FilesVolumeSession(
            currentAttachment = { pinA },
            openMounted = { partitionId, writable, _, lease ->
                opens++
                mounted(partitionId, writable, volumeClose = null, diskClose = null, lease = lease)
            },
        )
        val key = FilesystemUsageKey(1L, pinA.deviceKey, 2048uL, 4096uL, 512, FilesystemId.FAT)
        val snapshot = session.withLock { session.filesystemUsageForLocked(pinA, "1", key) }
        assertTrue(snapshot.usage is FilesystemUsage.Known)
        assertEquals(1, opens)
        session.close()
    }

    @Test
    fun usageRemountsCachedGeometryAndPublishesFreshUsage() {
        var opens = 0
        val events = mutableListOf<String>()
        val session = FilesVolumeSession(
            currentAttachment = { pinA },
            openMounted = { partitionId, writable, _, lease ->
                opens++
                mounted(
                    partitionId, writable, events, volumeClose = null, diskClose = null, lease = lease,
                    sectorCount = if (opens == 1) 4096uL else 1uL,
                    usageSpace = FilesystemSpace(2uL, 1uL),
                )
            },
        )
        session.withLock { session.volumeForLocked(pinA, "1") }
        val key = FilesystemUsageKey(1L, pinA.deviceKey, 2048uL, 1uL, 512, FilesystemId.FAT)
        val snapshot = session.withLock { session.filesystemUsageForLocked(pinA, "1", key) }
        assertEquals(FilesystemSpace(2uL, 1uL), (snapshot.usage as FilesystemUsage.Known).space)
        assertEquals(2, opens)
        assertEquals(listOf("volume", "disk"), events)
        session.close()
        assertEquals(listOf("volume", "disk", "volume", "disk"), events)
    }

    @Test
    fun cancelledUsageDoesNotOpenReplacementAfterGeometryMismatch() {
        var opens = 0
        var checks = 0
        val session = FilesVolumeSession(
            currentAttachment = { pinA },
            openMounted = { partitionId, writable, _, lease ->
                opens++
                mounted(partitionId, writable, volumeClose = null, diskClose = null, lease = lease,
                    sectorCount = 4096uL)
            },
        )
        session.withLock { session.volumeForLocked(pinA, "1") }
        val key = FilesystemUsageKey(1L, pinA.deviceKey, 2048uL, 1uL, 512, FilesystemId.FAT)
        assertThrows(kotlinx.coroutines.CancellationException::class.java) {
            session.withLock {
                session.filesystemUsageForLocked(pinA, "1", key) {
                    checks++
                    if (checks == 2) throw kotlinx.coroutines.CancellationException("cancelled")
                }
            }
        }
        assertEquals(1, opens)
        assertNull(session.mountEpochLocked())
        assertFalse(session.claim.isHeld())
    }

    @Test
    fun geometryRemountCloseFailureLatchesAndBlocksFreshOpen() {
        var opens = 0
        val closeFailure = IOException("close failed")
        val session = FilesVolumeSession(
            currentAttachment = { pinA },
            openMounted = { partitionId, writable, _, lease ->
                opens++
                mounted(
                    partitionId, writable, volumeClose = closeFailure, diskClose = null, lease = lease,
                    sectorCount = 4096uL,
                )
            },
        )
        session.withLock { session.volumeForLocked(pinA, "1") }
        val key = FilesystemUsageKey(1L, pinA.deviceKey, 2048uL, 1uL, 512, FilesystemId.FAT)
        assertSame(closeFailure, assertThrows(IOException::class.java) {
            session.withLock { session.filesystemUsageForLocked(pinA, "1", key) }
        })
        assertEquals(1, opens)
        assertThrows(IllegalStateException::class.java) {
            session.withLock { session.filesystemUsageForLocked(pinA, "1", key) }
        }
        assertEquals(1, opens)
    }


    @Test
    fun usageProbeDuringActiveRawOpenFailsFastAndReacquirableAfterRawClose() {
        val session = FilesVolumeSession(
            currentAttachment = { pinA },
            openMounted = { partitionId, writable, _, lease ->
                mounted(partitionId, writable, volumeClose = null, diskClose = null, lease = lease)
            },
        )
        val rawClaimHeld = CountDownLatch(1)
        val probeDone = CountDownLatch(1)
        val probeFailure = AtomicReference<Throwable?>()
        val key = FilesystemUsageKey(1L, pinA.deviceKey, 2048uL, 4096uL, 512, FilesystemId.FAT)

        val probeThread = Thread {
            rawClaimHeld.await()
            try {
                session.withLock {
                    session.filesystemUsageForLocked(pinA, "1", key)
                }
            } catch (t: Throwable) {
                probeFailure.set(t)
            } finally {
                probeDone.countDown()
            }
        }
        probeThread.start()

        session.openAfterCloseClaimed { lease ->
            rawClaimHeld.countDown()
            assertTrue("probe must finish while raw claim is held", probeDone.await(5, TimeUnit.SECONDS))
            assertTrue(
                "usage probe must fail with BusyException when contested with raw claim",
                probeFailure.get() is UsbExclusiveClaim.BusyException,
            )
            assertNull("probe failure must not publish or retain mount", session.mountEpochLocked())
            assertTrue("claim is still held exclusively by raw session", session.claim.isHeld())
            lease.close()
        }

        probeThread.join(5000)
        assertFalse(probeThread.isAlive)
        assertFalse("claim released after raw open ends", session.claim.isHeld())

        val snapshot = session.withLock {
            session.filesystemUsageForLocked(pinA, "1", key)
        }
        assertTrue("subsequent probe succeeds", snapshot.usage is FilesystemUsage.Known)
        val usageEpoch = session.mountEpochLocked() ?: error("successful probe must publish mount")
        assertEquals(CloseEpochResult.ClosedOk, session.withLock { session.closeIfEpochLocked(usageEpoch) })
        assertFalse(session.claim.isHeld())
    }

    @Test
    fun rawOpenBlockedWhenCachedUsageVolumeCloseFails() {
        val closeErr = IOException("usage volume close unconfirmed")
        var rawCallbackRan = false
        val session = FilesVolumeSession(
            currentAttachment = { pinA },
            openMounted = { partitionId, writable, _, lease ->
                mounted(partitionId, writable, volumeClose = closeErr, diskClose = null, lease = lease)
            },
        )
        val key = FilesystemUsageKey(1L, pinA.deviceKey, 2048uL, 4096uL, 512, FilesystemId.FAT)
        val snap = session.withLock { session.filesystemUsageForLocked(pinA, "1", key) }
        assertTrue(snap.usage is FilesystemUsage.Known)

        val thrown = assertThrows(IOException::class.java) {
            session.openAfterCloseClaimed {
                rawCallbackRan = true
            }
        }
        assertSame(closeErr, thrown)
        assertFalse("raw open callback must not run after close failure", rawCallbackRan)
        assertTrue("claim remains held fail-closed", session.claim.isHeld())

        assertThrows(IllegalStateException::class.java) {
            session.withLock { session.volumeForLocked(pinA, "1") }
        }
        assertThrows(IOException::class.java) {
            session.openAfterCloseClaimed { }
        }
    }

    @Test
    fun detachDuringSlowMountOpenDiscardsStaleMountAndAllowsRepluggedMount() {
        var liveAttachment: AttachmentPin? = pinA
        val mountOpening = CountDownLatch(1)
        val detachTriggered = CountDownLatch(1)
        val events = mutableListOf<String>()

        val session = FilesVolumeSession(
            currentAttachment = { liveAttachment },
            openMounted = { partitionId, writable, _, lease ->
                mountOpening.countDown()
                assertTrue(detachTriggered.await(5, TimeUnit.SECONDS))
                mounted(partitionId, writable, events, volumeClose = null, diskClose = null, lease = lease)
            },
        )

        val detachFailure = AtomicReference<Throwable?>()
        val detachThread = Thread {
            try {
                assertTrue(mountOpening.await(5, TimeUnit.SECONDS))
                val detachedFence = session.mountFence()
                assertEquals("fence captures in-flight epoch", 1L, detachedFence)
                liveAttachment = pinB
                detachTriggered.countDown()
                val fenceResult = session.withLock { session.closeIfEpochAtMostLocked(detachedFence) }
                assertEquals(CloseEpochResult.NotOwned, fenceResult)
            } catch (t: Throwable) {
                detachFailure.set(t)
            }
        }
        detachThread.start()

        val thrown = assertThrows(AttachmentChangedException::class.java) {
            session.withLock { session.volumeForLocked(pinA, "1") }
        }
        detachThread.join(5000)
        assertFalse(detachThread.isAlive)
        detachFailure.get()?.let { throw it }

        assertEquals("USB attachment changed", thrown.message)
        assertEquals(listOf("volume", "disk"), events)
        assertNull("stale mount was not published", session.mountEpochLocked())
        assertFalse("claim released when stale mount was closed", session.claim.isHeld())

        val volume = session.withLock { session.volumeForLocked(pinB, "1") }
        assertNotNull(volume)
        assertEquals(2L, session.mountEpochLocked())
        assertTrue("replugged mount holds claim", session.claim.isHeld())
        assertEquals(CloseEpochResult.ClosedOk, session.withLock { session.closeIfEpochLocked(2L) })
        assertFalse(session.claim.isHeld())
    }

    @Test
    fun detachDuringSlowMountOpenWithCloseFailureLatchesAndBlocksRepluggedMount() {
        var liveAttachment: AttachmentPin? = pinA
        val mountOpening = CountDownLatch(1)
        val detachTriggered = CountDownLatch(1)
        val closeErr = IOException("umount failed during attachment swap")

        val session = FilesVolumeSession(
            currentAttachment = { liveAttachment },
            openMounted = { partitionId, writable, _, lease ->
                mountOpening.countDown()
                assertTrue(detachTriggered.await(5, TimeUnit.SECONDS))
                mounted(partitionId, writable, volumeClose = closeErr, diskClose = null, lease = lease)
            },
        )

        val detachFailure = AtomicReference<Throwable?>()
        val detachThread = Thread {
            try {
                assertTrue(mountOpening.await(5, TimeUnit.SECONDS))
                liveAttachment = pinB
                detachTriggered.countDown()
            } catch (t: Throwable) {
                detachFailure.set(t)
            }
        }
        detachThread.start()

        assertThrows(AttachmentChangedException::class.java) {
            session.withLock { session.volumeForLocked(pinA, "1") }
        }
        detachThread.join(5000)
        assertFalse(detachThread.isAlive)
        detachFailure.get()?.let { throw it }

        assertSame(closeErr, session.close())
        val thrown = assertThrows(IllegalStateException::class.java) {
            session.withLock { session.volumeForLocked(pinB, "1") }
        }
        assertSame(closeErr, thrown.cause)
        assertTrue(thrown.message!!.contains("refusing remount"))
        assertTrue("claim remains held fail-closed", session.claim.isHeld())
    }

    @Test
    fun competingSessionBlockedByCloseFailureOnSharedClaim() {
        val claim = UsbExclusiveClaim()
        val closeErr = IOException("unconfirmed filesystem close")
        val closeStarted = CountDownLatch(1)
        val closeFinish = CountDownLatch(1)
        val competingDone = CountDownLatch(1)
        val competingFailure = AtomicReference<Throwable?>()

        val session1 = FilesVolumeSession(
            currentAttachment = { pinA },
            openMounted = { partitionId, writable, _, lease ->
                mounted(
                    partitionId, writable, volumeClose = closeErr, diskClose = null, lease = lease,
                    beforeVolumeClose = {
                        closeStarted.countDown()
                        assertTrue(closeFinish.await(5, TimeUnit.SECONDS))
                    },
                )
            },
            claim = claim,
        )
        val session2 = FilesVolumeSession(
            currentAttachment = { pinA },
            openMounted = { _, _, _, _ -> error("must not open") },
            claim = claim,
        )

        session1.withLock { session1.volumeForLocked(pinA, "1") }
        assertTrue(claim.isHeld())

        val closeThreadFailure = AtomicReference<Throwable?>()
        val session1CloseThread = Thread {
            try {
                session1.close()
            } catch (t: Throwable) {
                closeThreadFailure.set(t)
            }
        }
        session1CloseThread.start()

        assertTrue(closeStarted.await(5, TimeUnit.SECONDS))

        val competingThread = Thread {
            try {
                session2.withLock { session2.volumeForLocked(pinA, "1") }
            } catch (t: Throwable) {
                competingFailure.set(t)
            } finally {
                competingDone.countDown()
            }
        }
        competingThread.start()

        // Competing attempt must run and fail while close is still paused at barrier
        assertTrue("competing attempt must complete while close is paused", competingDone.await(5, TimeUnit.SECONDS))
        competingThread.join(5000)
        assertFalse(competingThread.isAlive)

        // Release close and let it complete its unconfirmed failure
        closeFinish.countDown()
        session1CloseThread.join(5000)
        assertFalse(session1CloseThread.isAlive)
        closeThreadFailure.get()?.let { throw it }

        assertTrue(
            "competing session blocked with BusyException",
            competingFailure.get() is UsbExclusiveClaim.BusyException,
        )
        assertTrue("claim remains held fail-closed", claim.isHeld())
        assertSame(closeErr, session1.close())

        assertThrows(IllegalStateException::class.java) {
            session1.withLock { session1.volumeForLocked(pinA, "1") }
        }
        assertThrows(UsbExclusiveClaim.BusyException::class.java) {
            session2.withLock { session2.volumeForLocked(pinA, "1") }
        }
    }

    @Test
    fun ejectMountedFlushesInOrderAndBlocksReuseUntilRescan() {
        val events = mutableListOf<String>()
        val session = pinnedSession { partitionId, writable ->
            val disk = (mounted(partitionId, writable, events, volumeClose = null, diskClose = null) as MountedFilesVolume)
            disk
        }
        session.withLock { session.volumeForLocked(pinA, "1") }
        assertEquals(emptyList<String>(), events)
        val result = session.withLock {
            session.ejectLocked(
                pin = pinA,
                openEjectedDisk = { error("mounted eject must not open raw disk") },
            )
        }
        assertEquals(CloseEpochResult.ClosedOk, result)
        // Mounted eject flushes and closes the filesystem before syncing/closing
        // the underlying disk; the raw-disk opener must stay unused above.
        assertEquals(listOf("volume", "disk"), events)
        assertFalse(session.claim.isHeld())
        assertEquals(pinA, session.withLock { session.ejectedLocked(pinA) })
        assertThrows(EjectedException::class.java) {
            session.withLock { session.volumeForLocked(pinA, "1") }
        }
        assertThrows(EjectedException::class.java) {
            session.openAfterCloseClaimed { }
        }
        assertTrue(session.withLock { session.consumeEjectedForRescan(pinA) })
        assertNull(session.withLock { session.ejectedLocked(pinA) })
    }

    @Test
    fun ejectUnmountedSyncsRawDiskAndReleases() {
        val events = mutableListOf<String>()
        val session = pinnedSession { _, _ -> error("no mount expected") }
        val bot = object : FakeBotSession() {
            override fun close() {
                events += "disk"
                super.close()
            }
        }
        var opened = 0
        val result = session.withLock {
            session.ejectLocked(
                pin = pinA,
                openEjectedDisk = { lease ->
                    opened++
                    UsbDisk(session = bot, geometry = BlockGeometry(512, 64UL), lease = lease)
                },
            )
        }
        assertEquals(CloseEpochResult.ClosedOk, result)
        assertEquals(1, opened)
        assertFalse(session.claim.isHeld())
        assertEquals(pinA, session.withLock { session.ejectedLocked(pinA) })
    }

    @Test
    fun ejectBusyWhenForeignClaimHeldAndTouchesNothing() {
        val claim = UsbExclusiveClaim()
        val foreign = claim.tryAcquire()
        try {
            var live: AttachmentPin? = pinA
            val session = FilesVolumeSession(
                currentAttachment = { live },
                openMounted = { partitionId, writable, _, lease ->
                    mounted(partitionId, writable, volumeClose = null, diskClose = null, lease = lease)
                },
                claim = claim,
            )
            var rawOpened = false
            val result = session.withLock {
                session.ejectLocked(pin = pinA, openEjectedDisk = {
                    rawOpened = true
                    throw AssertionError("busy eject must not open disk")
                })
            }
            assertEquals(CloseEpochResult.NotOwned, result)
            assertFalse(rawOpened)
            assertNull(session.withLock { session.ejectedLocked(pinA) })
        } finally {
            foreign.close()
        }
    }

    @Test
    fun ejectStalePinTouchesNothing() {
        val session = pinnedSession { _, _ -> error("stale eject must not mount") }
        var rawOpened = false
        val result = session.withLock {
            session.ejectLocked(pin = pinB, openEjectedDisk = {
                rawOpened = true
                throw AssertionError("stale eject must not open disk")
            })
        }
        assertEquals(CloseEpochResult.NotOwned, result)
        assertFalse(rawOpened)
        assertNull(session.withLock { session.ejectedLocked(pinA) })
    }

    @Test
    fun ejectFailureLatchesAndBlocksRescan() {
        val closeErr = IOException("eject sync unconfirmed")
        val session = FilesVolumeSession(
            currentAttachment = { pinA },
            openMounted = { partitionId, writable, _, lease ->
                mounted(partitionId, writable, volumeClose = closeErr, diskClose = null, lease = lease)
            },
        )
        session.withLock { session.volumeForLocked(pinA, "1") }
        val result = session.withLock {
            session.ejectLocked(pin = pinA, openEjectedDisk = { error("mounted path must not open raw") })
        }
        assertTrue(result is CloseEpochResult.ClosedFailed)
        assertFalse(session.withLock { session.consumeEjectedForRescan(pinA) })
        assertThrows(IllegalStateException::class.java) {
            session.withLock { session.volumeForLocked(pinA, "1") }
        }
        assertTrue(session.claim.isHeld())
    }

    @Test
    fun rescanClearsOnlyEjectedNeverLatchedFailure() {
        val session = pinnedSession { partitionId, writable ->
            mounted(partitionId, writable, volumeClose = null, diskClose = null)
        }
        assertFalse(session.withLock { session.consumeEjectedForRescan(pinA) })
        session.withLock { session.volumeForLocked(pinA, "1") }
        val ok = session.withLock {
            session.ejectLocked(pin = pinA, openEjectedDisk = { error("mounted path must not open raw") })
        }
        assertEquals(CloseEpochResult.ClosedOk, ok)
        assertFalse(session.withLock { session.consumeEjectedForRescan(pinB) })
        assertTrue(session.withLock { session.consumeEjectedForRescan(pinA) })
    }

    @Test
    fun ejectRawSyncFailureStillClosesDiskAndLatches() {
        val syncErr = IOException("SYNCHRONIZE CACHE failed")
        val closeErr = IOException("fenced close failed")
        var closes = 0
        val session = pinnedSession { _, _ -> error("unmounted eject must not mount") }
        val result = session.withLock {
            session.ejectLocked(
                pin = pinA,
                openEjectedDisk = { lease ->
                    val bot = object : FakeBotSession() {
                        override fun close() {
                            closes++
                            super.close()
                            throw closeErr
                        }
                    }
                    object : UsbDisk(session = bot, geometry = BlockGeometry(512, 64UL), lease = lease) {
                        override fun sync(): Unit = throw syncErr
                    }
                },
            )
        }
        assertTrue(result is CloseEpochResult.ClosedFailed)
        assertSame(syncErr, (result as CloseEpochResult.ClosedFailed).error)
        assertEquals(1, closes)
        assertSame(closeErr, syncErr.suppressed.single())
        // Fenced close not confirmed: bound lease stays held fail-closed; failure latched.
        assertTrue(session.claim.isHeld())
        assertThrows(IllegalStateException::class.java) {
            session.withLock { session.volumeForLocked(pinA, "1") }
        }
    }

    @Test
    fun ejectStaleAfterOpenReleasesBarrierWithoutLatch() {
        var live: AttachmentPin? = pinA
        var closes = 0
        val session = FilesVolumeSession(
            currentAttachment = { live },
            openMounted = { _, _, _, _ -> error("unmounted eject must not mount") },
        )
        val result = session.withLock {
            session.ejectLocked(
                pin = pinA,
                openEjectedDisk = { lease ->
                    val bot = object : FakeBotSession() {
                        override fun close() {
                            closes++
                            super.close()
                        }
                    }
                    val disk = UsbDisk(session = bot, geometry = BlockGeometry(512, 64UL), lease = lease)
                    // Replug after open+hold, before the stale check: fenced close
                    // succeeds, so the barrier must settle (no permanent Busy).
                    live = pinB
                    disk
                },
            )
        }
        assertEquals(CloseEpochResult.NotOwned, result)
        assertEquals(1, closes)
        assertFalse("stale success must not latch or hold the claim", session.claim.isHeld())
        assertNull(session.withLock { session.ejectedLocked(pinA) })
        // New attachment stays fully usable after the stale eject.
        live = pinB
        val second = FilesVolumeSession(
            currentAttachment = { live },
            openMounted = { partitionId, writable, _, lease ->
                mounted(partitionId, writable, volumeClose = null, diskClose = null, lease = lease)
            },
            claim = session.claim,
        )
        second.withLock { second.volumeForLocked(pinB, "1") }
        assertNull(second.close())
    }

    @Test
    fun ejectStaleCloseFailureLatchesInsteadOfNotOwned() {
        var live: AttachmentPin? = pinA
        val closeErr = IOException("stale fenced close failed")
        val session = FilesVolumeSession(
            currentAttachment = { live },
            openMounted = { _, _, _, _ -> error("unmounted eject must not mount") },
        )
        val result = session.withLock {
            session.ejectLocked(
                pin = pinA,
                openEjectedDisk = { lease ->
                    val bot = object : FakeBotSession() {
                        override fun close() {
                            super.close()
                            throw closeErr
                        }
                    }
                    val disk = UsbDisk(session = bot, geometry = BlockGeometry(512, 64UL), lease = lease)
                    live = pinB
                    disk
                },
            )
        }
        // Stale fence, but the fenced close was not confirmed: latch like any
        // unconfirmed close, never silent NotOwned.
        assertTrue(result is CloseEpochResult.ClosedFailed)
        live = pinA
        assertThrows(IllegalStateException::class.java) {
            session.withLock { session.volumeForLocked(pinA, "1") }
        }
    }

    private fun mounted(
        partitionId: String,
        writable: Boolean,
        events: MutableList<String> = mutableListOf(),
        volumeClose: Throwable?,
        diskClose: Throwable?,
        lease: UsbExclusiveClaim.Lease? = null,
        beforeVolumeClose: (() -> Unit)? = null,
        closeDiskBeforeVolumeClose: Boolean = false,
        startLba: ULong? = 2048uL,
        sectorCount: ULong? = 4096uL,
        sectorSize: Int? = 512,
        filesystemId: FilesystemId? = FilesystemId.FAT,
        usageSpace: FilesystemSpace = FilesystemSpace(4096uL, 2048uL),
    ): MountedFilesVolume {
        lateinit var disk: UsbDisk
        val bot =
            object : FakeBotSession() {
                override fun close() {
                    events += "disk"
                    if (diskClose != null) throw diskClose
                    super.close()
                }
            }
        disk = UsbDisk(session = bot, geometry = BlockGeometry(512, 64UL), lease = lease)
        val volume =
            object : UsbFsVolume, UsbFsUsageVolume {
                override fun space(): FilesystemSpace = usageSpace
                override fun list(path: String) = emptyList<UsbFsDirEntry>()
                override fun stat(path: String) = error("unused")
                override fun statOrNull(path: String) = null
                override fun mkdir(path: String) = Unit
                override fun delete(path: String) = Unit
                override fun rename(from: String, to: String) = Unit
                override fun read(path: String, offset: Long, length: Int) = ByteArray(0)
                override fun write(
                    path: String,
                    data: ByteArray,
                    offset: Long,
                    create: Boolean,
                    plannedTotalSize: Long,
                    exclusiveCreate: Boolean,
                ) = Unit
                override fun sync() = Unit
                override fun close() {
                    events += "volume"
                    if (closeDiskBeforeVolumeClose) disk.close()
                    beforeVolumeClose?.invoke()
                    if (volumeClose != null) throw volumeClose
                }
            }
        return MountedFilesVolume(
            partitionId, disk, volume, writable,
            startLba, sectorCount, sectorSize, filesystemId,
        ).also {
            if (lease != null) it.bindLease(lease)
        }
    }
}
