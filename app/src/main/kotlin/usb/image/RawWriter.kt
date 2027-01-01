package usb.image

import java.io.EOFException
import java.nio.ByteBuffer
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import usb.device.BlockDevice
import usb.device.TransferPlan
import usb.device.TransferTuning
import usb.device.capacityBytes
import usb.operation.DestructiveConfirmation
import usb.partition.RawRangePlan
import usb.partition.RawWriteRange
import usb.operation.DiskOperation
import usb.operation.DiskOperationPhase
import usb.operation.OperationState

class ImageTooLargeException(message: String) : Exception(message)

/** The source decoded to zero bytes. */
class EmptyImageException(message: String = "image is empty") : Exception(message)

/** The decoded source changed after the range was confirmed; nothing may be written. */
class SourceChangedException(message: String) : Exception(message)

class ImageCancelledException(message: String = "image write cancelled") : CancellationException(message)
class OverwriteRequiredException(message: String = "raw write requires overwrite=true") : Exception(message)
class ImageVerifyException(
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

/**
 * How much of the written range the readback pass re-reads and compares.
 * [Full] is byte-for-byte; [Quick] samples the first 16 MiB and the last 4 MiB
 * so a multi-gigabyte image finishes its check in bounded time; [None] skips
 * readback and reports [ReadbackVerdict.Skipped].
 */
enum class RawVerifyMode { Full, Quick, None }

private class ReadbackOutcome(
    val verdict: ReadbackVerdict,
)

object RawWriter {
    /**
     * Reserve the bounded source-close budget before the first provider open. Ownership
     * moves to a measurement handle when one is needed and is reacquired before the next
     * open, so every open is admitted and active + deferred streams stay globally capped.
     */
    private class WriteAdmission(private var lease: CloseAdmission?) {
        fun take(): CloseAdmission {
            val current = lease ?: error("write admission was already transferred")
            lease = null
            return current
        }

        fun acquire() {
            if (lease != null) return
            lease =
                MeasurementHandle.admitOrNull()
                    ?: throw java.io.IOException(
                        "too many provider streams are still closing; " +
                            "retry the write after they finish",
                    )
        }

        fun release() {
            lease?.release()
            lease = null
        }
    }

    private inline fun <T> withCloseAdmission(block: (WriteAdmission) -> T): T {
        val admission =
            WriteAdmission(
                MeasurementHandle.admitOrNull()
                    ?: throw java.io.IOException(
                        "too many provider streams are still closing; " +
                            "retry the write after they finish",
                    ),
            )
        return try {
            block(admission)
        } finally {
            admission.release()
        }
    }

    private fun openSource(source: ImageSource, admission: WriteAdmission): CountedInputStream {
        admission.acquire()
        return source.open()
    }

    /**
     * Stream [source] into [range] on [disk] in sector-aligned chunks sized from
     * [TransferTuning.scsiChunkBytes].
     * The range is absolute; every write and the readback use `range.startLba + offset`.
     * Size/bounds rejection happens before any sector write. An uncompressed source uses
     * its declared decoded length; a compressed or unknown stream is decoded once to count
     * its real length (no temporary file), then written streamingly. A source whose decoded
     * length differs from [expectedDecodedBytes] is refused with [SourceChangedException];
     * an empty source with [EmptyImageException]. For a non-snapshot (SAF) source with
     * [expectedSha256], a bounded digest preflight must match before the first write, and
     * the digest is recomputed while streaming: a provider swap after the preflight can
     * still overwrite part of the range, but it is reported as Partial/Unverified and can
     * never be reported as Completed/Verified. Staged files are immutable snapshots and
     * skip the extra digest pass.
     * Caller must release any files volume on the disk first (fail-closed).
     * [confirmation] must match [identity] and the whole-disk capacity.
     * [overwrite] must be true; silent overwrite is refused.
     * After the write the device is synced and the written bytes are read back; a
     * Partial result is always synced and read back as far as the medium allows.
     * A failed write request is never reported as Verified: its whole attempted range
     * becomes [ReadbackVerdict.Unverified] because USB can fail after transferring data.
     * A source-stream close failure never discards the structured result; it downgrades
     * a Completed outcome to Partial and is suppressed onto the primary failure.
     */
    fun write(
        source: ImageSource,
        disk: BlockDevice,
        identity: String,
        confirmation: DestructiveConfirmation,
        overwrite: Boolean,
        range: RawWriteRange,
        /** Decoded size the confirmed range was derived from; a changed source is refused. */
        expectedDecodedBytes: Long? = null,
        /** SHA-256 of the decoded bytes; non-snapshot sources must match before writing. */
        expectedSha256: String? = null,
        /** Run the source+disk readback pass. Disabled only by an explicit user choice. */
        verifyReadback: Boolean = true,
        /**
         * Readback coverage. Defaults to [RawVerifyMode.Full] unless [verifyReadback]
         * is false, which maps to [RawVerifyMode.None]. An explicit mode wins.
         */
        verifyMode: RawVerifyMode = if (verifyReadback) RawVerifyMode.Full else RawVerifyMode.None,
        operation: DiskOperation = DiskOperation("raw-write"),
    ): RawWriteResult = withCloseAdmission { admission ->
        confirmation.requireMatch(identity, disk.capacityBytes)
        if (!overwrite) throw OverwriteRequiredException()

        val sectorSize = disk.sectorSize
        RawRangePlan.requireWritable(range, disk.sectorCount, sectorSize)
        val capacity = range.byteLength(sectorSize)

        val chunkBytes = rawChunkBytes(sectorSize)
        require(chunkBytes % sectorSize == 0) {
            "raw write chunk $chunkBytes must be a multiple of sectorSize $sectorSize"
        }

        // Opening resolves magic. An uncompressed image may use its declared length; a
        // compressed or unknown stream is decoded once to get the real length without a
        // temporary file. A probe stream is opened only when the declared size can be
        // trusted; an unknown-size source goes straight to measurement.
        val measureLimit =
            if (capacity > Long.MAX_VALUE.toULong()) Long.MAX_VALUE else capacity.toLong()
        var input: CountedInputStream? = null
        fun closeProbe() {
            val probe = input ?: return
            input = null
            // A blocking provider close must not stall measurement or cancellation:
            // route the probe through the bounded closer and take a fresh admission.
            val handle = MeasurementHandle(admission.take())
            handle.attach(probe)
            handle.cancel()
            admission.acquire()
        }
        val needsDigestPass = !source.snapshot && expectedSha256 != null
        var knownRaw = source.decodedSizeForRawWrite
        if (knownRaw != null && !needsDigestPass) {
            // The declared length is only a hint until magic is read: a mislabeled
            // compressed file clears knownRaw, so it is remeasured below.
            input = openSource(source, admission)
            knownRaw = source.decodedSizeForRawWrite
        }
        var measuredSha: String? = null
        if (knownRaw == null || needsDigestPass) {
            // Unknown size or a provider that may return different bytes: one bounded pass
            // serves both the decoded length and the confirmation digest. A provider SIZE
            // is only authoritative for an immutable snapshot or when no confirmed decoded
            // length exists; expectedDecodedBytes is checked below instead.
            closeProbe()
            val checked =
                measureWithCancellation(source, operation, measureLimit, admission.take())
            measuredSha = checked.sha256
            if (knownRaw != null &&
                (source.snapshot || expectedDecodedBytes == null) &&
                checked.bytes != knownRaw
            ) {
                throw SourceChangedException(
                    "decoded source is ${checked.bytes} bytes but expected $knownRaw",
                )
            }
            knownRaw = checked.bytes
        }
        if (!source.snapshot && expectedSha256 != null && measuredSha != expectedSha256) {
            throw SourceChangedException(
                "source digest changed after confirmation; refusing to write",
            )
        }
        val known = knownRaw ?: throw IllegalStateException("decoded size is unknown")
        val writeDigest =
            if (!source.snapshot && expectedSha256 != null) {
                java.security.MessageDigest.getInstance("SHA-256")
            } else {
                null
            }
        if (known <= 0L) {
            closeProbe()
            throw EmptyImageException()
        }
        if (expectedDecodedBytes != null && known != expectedDecodedBytes) {
            closeProbe()
            throw SourceChangedException(
                "decoded source is $known bytes but the confirmed range expected " +
                    "$expectedDecodedBytes; refusing to write",
            )
        }
        if (known.toULong() > capacity) {
            closeProbe()
            throw ImageTooLargeException("image $known exceeds selected range $capacity bytes")
        }
        val stream = input ?: openSource(source, admission)
        val writeStarted = System.nanoTime()
        val result =
            streamToRange(
                source = source,
                input = stream,
                disk = disk,
                range = range,
                capacity = capacity,
                sectorSize = sectorSize,
                chunkBytes = chunkBytes,
                known = known,
                digest = writeDigest,
                verifyMode = verifyMode,
                operation = operation,
                admission = admission,
            )
        return finishWithDigest(result, writeDigest, expectedSha256, operation)
            .withAverageSpeed(writeStarted)
    }

    /**
     * Cancellation closes the tracked stream via a best-effort hook. Closing does not
     * guarantee that a provider read blocked inside the provider returns immediately, but
     * it prevents an untracked descriptor and makes the cooperative check honest.
     */
    private fun measureWithCancellation(
        source: ImageSource,
        operation: DiskOperation,
        limitBytes: Long,
        admission: CloseAdmission,
    ): MeasuredSource {
        val handle = MeasurementHandle(admission)
        val closeOnCancel: () -> Unit = { handle.cancel() }
        return try {
            operation.onInactive(closeOnCancel)
            source.measureDecoded(
                isActive = operation::isActive,
                limitBytes = limitBytes,
                handle = handle,
            )
        } finally {
            try {
                operation.removeInactiveListener(closeOnCancel)
            } finally {
                handle.cancel()
                handle.abandon()
            }
        }
    }

    private fun RawWriteResult.withAverageSpeed(startedNanos: Long): RawWriteResult {
        val elapsed = (System.nanoTime() - startedNanos).coerceAtLeast(0L)
        val average = if (elapsed > 0L && writtenBytes > 0L) {
            (writtenBytes.toDouble() * 1_000_000_000.0 / elapsed.toDouble())
                .takeIf { it.isFinite() && it > 0.0 }
                ?.toLong()
        } else {
            null
        }
        return copy(elapsedNanos = elapsed, averageBytesPerSecond = average)
    }

    /**
     * A source that changed between the preflight hash and the streaming read must never
     * report Completed/Verified, even if readback compared against the changed source.
     */
    private fun finishWithDigest(
        result: RawWriteResult,
        digest: java.security.MessageDigest?,
        expectedSha256: String?,
        operation: DiskOperation,
    ): RawWriteResult {
        if (digest == null || expectedSha256 == null || result.failure != null) return result
        val actual = digest.digest().digestHex()
        if (actual == expectedSha256) return result
        val failure =
            SourceChangedException("source digest changed during write; refusing to verify it")
        operation.state = OperationState.Partial
        operation.failureCause = failure
        return result.copy(
            readback =
                ReadbackVerdict.Unverified(
                    range = result.range,
                    detail = "source changed during write; readback was against the changed source",
                ),
            state = RawWriteStatus.Partial,
            failure = failure,
        )
    }

    private fun streamToRange(
        source: ImageSource,
        input: CountedInputStream,
        disk: BlockDevice,
        range: RawWriteRange,
        capacity: ULong,
        sectorSize: Int,
        chunkBytes: Int,
        known: Long?,
        digest: java.security.MessageDigest? = null,
        verifyMode: RawVerifyMode,
        operation: DiskOperation,
        admission: WriteAdmission,
    ): RawWriteResult {
        val streamClose = CloseOnce { input.close() }
        var chunks: SourceReader? = null
        try {
        // A provider's SIZE hint is untrusted; preflight already measured the decoded bytes.
        val expected = known
        if (expected != null && (expected < 0L || expected.toULong() > capacity)) {
            throw ImageTooLargeException("image $expected exceeds selected range $capacity bytes")
        }
        // beginPhase resets counters then publishes Write under one lock.
        operation.beginPhase(DiskOperationPhase.Write, expected ?: -1L)

        var local = 0UL
        var total = 0L
        var stop: Throwable? = null
        var attemptedLocal = 0UL
        var attemptedBlocks = 0UL
        var attemptedDecoded = 0L
        var attemptedWriteFailed = false
        // Hash every padded chunk handed to the disk (including a failed attempt, whose
        // bytes were already consumed) so readback can compare the medium against what
        // was actually written without re-opening the source.
        val writeHashes =
            if (verifyMode == RawVerifyMode.None) {
                null
            } else {
                WriteHashes(
                    blockBytes = hashBlockBytes(sectorSize),
                    recordWindows = verifyMode == RawVerifyMode.Quick,
                )
            }
        // Decode into pooled buffers on a bounded producer while this thread writes.
        val reader =
            startSourcePipeline(
                input = input,
                limitBytes = minOf(capacity, Long.MAX_VALUE.toULong()).toLong(),
                chunkBytes = chunkBytes,
                probeExtra = true,
                operation = operation,
                checkActive = true,
                threadName = "raw-write-source",
                isCancelled = { !operation.isActive() },
                operationActive = { operation.isActive() },
                admission = admission.take(),
                closeInput = streamClose::close,
            )
        chunks = reader
        fun runBody(chunks: SourceReader): RawWriteResult {
            while (true) {
                if (!operation.isActive()) {
                    stop = ImageCancelledException("raw write cancelled after $total bytes")
                    break
                }
                val expectedRemaining = expected?.let { it - total }
                if (expectedRemaining == 0L) {
                    // A source larger than its confirmed size must not spill into the
                    // sector-rounded remainder of the selected range.
                    val extra = try {
                        chunks.readOneByte()
                    } catch (e: Exception) {
                        stop = e
                        break
                    }
                    if (extra > 0) {
                        stop = ImageTooLargeException(
                            "source exceeds confirmed size $expected at byte ${total + extra}",
                        )
                    }
                    break
                }
                val remaining = capacity - total.toULong()
                if (remaining == 0UL) {
                    // The range is full. Any further source byte is refused, never written.
                    val extra = try {
                        chunks.readOneByte()
                    } catch (e: Exception) {
                        stop = e
                        break
                    }
                    if (extra > 0) {
                        stop = ImageTooLargeException(
                            "source exceeds selected range at byte ${total + extra}",
                        )
                    }
                    break
                }
                // Never read past the range end. If the source yields more than its
                // confirmed length, write only the confirmed prefix and fail afterwards.
                val readLimit = minOf(chunkBytes.toULong(), remaining).toInt()
                val piece = try {
                    chunks.take()
                } catch (e: Exception) {
                    stop = e
                    break
                }
                try {
                    if (piece.cancelled) {
                        stop = ImageCancelledException("raw write cancelled after $total bytes")
                        break
                    }
                    if (piece.end) {
                        // The producer may stop at the same moment the operation is
                        // cancelled; never report that race as a clean EOF.
                        if (!operation.isActive()) {
                            stop = ImageCancelledException(
                                "raw write cancelled after $total bytes",
                            )
                        }
                        break
                    }
                    val n = piece.length
                    if (n <= 0) break
                    check(n <= readLimit) {
                        "source chunk $n exceeds requested $readLimit"
                    }
                    val chunk = piece.bytes
                        ?: throw IllegalStateException("source chunk has no buffer")
                    val allowed =
                        if (expected == null) n
                        else minOf(n.toLong(), expected - total).toInt()
                    if (allowed < n) {
                        stop = ImageTooLargeException(
                            "source exceeds confirmed size $expected at byte ${total + n}",
                        )
                    }
                    digest?.update(chunk, 0, allowed)
                    val padded =
                        if (allowed % sectorSize == 0) {
                            allowed
                        } else {
                            // Pad the final partial sector with zeros, inside the range only.
                            val pad = ((allowed + sectorSize - 1) / sectorSize) * sectorSize
                            check(pad.toULong() <= remaining) {
                                "padded final sector exceeds the selected range"
                            }
                            chunk.fill(0, allowed, pad)
                            pad
                        }
                    writeHashes?.update(chunk, 0, padded)
                    operation.mutationAttempted = true
                    try {
                        disk.write(
                            range.startLba + local,
                            ByteBuffer.wrap(chunk, 0, padded),
                        )
                    } catch (e: Exception) {
                        // The transport may have transferred part or all of this request
                        // before failing; the whole attempted range may be modified.
                        stop = e
                        attemptedLocal = local
                        attemptedBlocks = (padded / sectorSize).toULong()
                        attemptedDecoded = allowed.toLong()
                        attemptedWriteFailed = true
                        break
                    }
                    local += (padded / sectorSize).toULong()
                    total += allowed
                    operation.report(total)
                    if (stop != null || n < readLimit) break
                } finally {
                    chunks.recycle(piece)
                }
            }

            writeHashes?.finish()
            if (expected != null && stop == null && total in 1L until expected) {
                stop = EOFException("Premature EOF: wrote $total of $expected bytes")
            }
            if (!operation.mutationAttempted && total == 0L) {
                val failure = stop
                if (failure != null) {
                    if (failure is CancellationException) throw failure
                    operation.state = OperationState.Failed(failure)
                    throw failure
                }
                val ex = IllegalArgumentException("image is empty")
                operation.state = OperationState.Failed(ex)
                throw ex
            }

            // From here at least one write was attempted: sync what may be on the medium,
            // then read back the committed prefix plus the failed attempt's full range.
            if (stop == null) {
                try {
                    operation.beginPhase(DiskOperationPhase.Sync, -1L)
                    disk.sync()
                } catch (e: Exception) {
                    stop = e
                }
            } else {
                // A failed transport may also refuse sync; that must not hide the original.
                try {
                    operation.beginPhase(DiskOperationPhase.Sync, -1L)
                    disk.sync()
                } catch (_: Exception) {
                }
            }

            if (verifyMode == RawVerifyMode.None) {
                val failure = stop
                if (failure != null) {
                    operation.state = OperationState.Partial
                    operation.failureCause = failure
                    return RawWriteResult(
                        range = range,
                        writtenBytes = total,
                        readback = ReadbackVerdict.Skipped,
                        state = RawWriteStatus.Partial,
                        failure = failure,
                    )
                }
                if (operation.state == OperationState.Queued ||
                    operation.state == OperationState.Running
                ) {
                    operation.state = OperationState.Completed
                }
                return RawWriteResult(
                    range = range,
                    writtenBytes = total,
                    readback = ReadbackVerdict.Skipped,
                    state = RawWriteStatus.Completed,
                )
            }

            // The failed request's decoded bytes were already consumed from the stream, so a
            // re-opened source yields prefix followed by exactly those attempted bytes.
            val readbackDecoded = total + attemptedDecoded
            operation.beginPhase(DiskOperationPhase.Verify, readbackDecoded)
            val outcome =
                try {
                    verify(
                        source = source,
                        disk = disk,
                        startLba = range.startLba,
                        totalDecoded = readbackDecoded,
                        sectorSize = sectorSize,
                        operation = operation,
                        requireSourceExhausted = stop == null,
                        checkActive = stop == null,
                        mode = verifyMode,
                        hashes = writeHashes,
                    )
                } catch (e: ImageCancelledException) {
                    ReadbackOutcome(
                        ReadbackVerdict.Incomplete(ReadbackProblem.Cancelled, e.message),
                    )
                } catch (e: ImageVerifyException) {
                    ReadbackOutcome(
                        ReadbackVerdict.Incomplete(ReadbackProblem.SourceChanged, e.message),
                    )
                } catch (e: CancellationException) {
                    ReadbackOutcome(
                        ReadbackVerdict.Incomplete(ReadbackProblem.Cancelled, e.message),
                    )
                } catch (e: Exception) {
                    ReadbackOutcome(
                        ReadbackVerdict.Incomplete(
                            ReadbackProblem.IoError,
                            "${e.javaClass.simpleName}: ${e.message}",
                        ),
                    )
                }
            val writtenPrefixMatches =
                outcome.verdict is ReadbackVerdict.Verified ||
                    outcome.verdict is ReadbackVerdict.VerifiedSampled
            val verdict: ReadbackVerdict =
                if (attemptedWriteFailed && writtenPrefixMatches) {
                    // Content happens to match, but the failed request is not proof enough:
                    // the transport can throw after a partial transfer, so do not claim it.
                    ReadbackVerdict.Unverified(
                        range = RawWriteRange(
                            range.startLba + attemptedLocal,
                            attemptedBlocks,
                        ),
                        detail = "write request failed; the attempted range was not proven",
                    )
                } else {
                    outcome.verdict
                }

            val failure: Throwable? = when {
                stop != null -> stop
                verdict is ReadbackVerdict.Mismatch ->
                    ImageVerifyException(
                        "readback mismatch in ${verdict.mismatchedSectors} sector(s); " +
                            "first at LBA ${verdict.firstMismatchLba}",
                    )
                verdict is ReadbackVerdict.Incomplete ->
                    ImageVerifyException("readback incomplete: ${verdict.reason}")
                verdict is ReadbackVerdict.Unverified ->
                    ImageVerifyException("readback unverified: ${verdict.detail ?: "failed attempt"}")
                else -> null
            }
            if (failure != null) {
                operation.state = OperationState.Partial
                operation.failureCause = failure
                return RawWriteResult(
                    range = range,
                    writtenBytes = total,
                    readback = verdict,
                    state = RawWriteStatus.Partial,
                    failure = failure,
                )
            }
            if (operation.state == OperationState.Queued ||
                operation.state == OperationState.Running
            ) {
                operation.state = OperationState.Completed
            }
            return RawWriteResult(
                range = range,
                writtenBytes = total,
                readback = verdict,
                state = RawWriteStatus.Completed,
            )
        }
        val result = runBody(reader)
        val aborted =
            !operation.isActive() ||
                Thread.currentThread().isInterrupted
        return applyCloseFailure(operation, result, reader.close(aborted))
        } catch (primary: Throwable) {
            val closeFailure =
                chunks?.close(aborted = true) ?: streamClose.close()
            closeFailure?.let(primary::addSuppressed)
            throw primary
        } finally {
            operation.phase = null
        }
    }

    private fun applyCloseFailure(
        operation: DiskOperation,
        result: RawWriteResult,
        closeFailure: Throwable?,
    ): RawWriteResult {
        if (closeFailure == null) return result
        val primary = result.failure
        if (primary != null) {
            primary.addSuppressed(closeFailure)
            return result
        }
        operation.state = OperationState.Partial
        operation.failureCause = closeFailure
        return result.copy(state = RawWriteStatus.Partial, failure = closeFailure)
    }

    /**
     * Chunk size for the write and readback passes: [TransferTuning.scsiChunkBytes]
     * rounded down to a whole sector, so each writer chunk maps to complete SCSI
     * commands. A tuning value that cannot hold one sector falls back to
     * [TransferPlan.MAX_CHUNK].
     */
    private fun rawChunkBytes(sectorSize: Int): Int {
        val tuned = TransferTuning.scsiChunkBytes
        val aligned = tuned - tuned % sectorSize
        return if (aligned >= sectorSize) aligned else TransferPlan.MAX_CHUNK
    }

    /**
     * Readback against the hashes taken during the write pass. On the happy path only
     * the destination disk is read: Full compares every stored block hash, Quick
     * compares exactly the head/tail window hashes (reading every block once when the
     * windows cover the whole image), so the source is never re-opened — and for a
     * compressed source never re-decompressed a third time. A block or window mismatch
     * falls back to [verifyBySourceComparison] restricted to the mismatched ranges,
     * which re-opens the source once to count exact mismatched sectors and the first
     * mismatching LBA, and surfaces a source that shrank or grew as
     * [ImageVerifyException] (SourceChanged). When no usable hashes were stored the
     * source comparison runs over the full compared ranges, as before. The zero pad of
     * a final partial sector is part of the hashed bytes. Cancellation aborts between
     * disk chunks on both paths.
     */
    private fun verify(
        source: ImageSource,
        disk: BlockDevice,
        startLba: ULong,
        totalDecoded: Long,
        sectorSize: Int,
        operation: DiskOperation,
        requireSourceExhausted: Boolean,
        checkActive: Boolean,
        mode: RawVerifyMode = RawVerifyMode.Full,
        hashes: WriteHashes? = null,
    ): ReadbackOutcome {
        if (totalDecoded <= 0L) {
            return ReadbackOutcome(ReadbackVerdict.Verified)
        }
        if (mode == RawVerifyMode.None) {
            return ReadbackOutcome(ReadbackVerdict.Skipped)
        }
        val chunkBytes = rawChunkBytes(sectorSize)
        val expectedDiskBytes =
            ((totalDecoded - 1) / sectorSize + 1) * sectorSize.toLong()
        hashes?.finish()
        val storedHashes = hashes
        val usableHashes =
            storedHashes != null &&
                storedHashes.totalPaddedBytes == expectedDiskBytes &&
                storedHashes.blockHashes.size.toLong() ==
                    (expectedDiskBytes - 1) / storedHashes.blockBytes + 1
        val quickHeadBytes =
            if (mode == RawVerifyMode.Quick) {
                minOf(QUICK_HEAD_BYTES, expectedDiskBytes)
            } else {
                expectedDiskBytes
            }
        val quickTailStart =
            if (mode == RawVerifyMode.Quick && expectedDiskBytes > quickHeadBytes) {
                maxOf(quickHeadBytes, expectedDiskBytes - QUICK_TAIL_BYTES)
            } else {
                expectedDiskBytes
            }
        fun sourceComparison(ranges: List<Pair<Long, Long>>) =
            verifyBySourceComparison(
                source = source,
                disk = disk,
                startLba = startLba,
                totalDecoded = totalDecoded,
                expectedDiskBytes = expectedDiskBytes,
                sectorSize = sectorSize,
                operation = operation,
                requireSourceExhausted = requireSourceExhausted,
                checkActive = checkActive,
                mode = mode,
                compareRanges = ranges,
                chunkBytes = chunkBytes,
            )
        if (mode == RawVerifyMode.Full) {
            if (!usableHashes || storedHashes == null) {
                return sourceComparison(listOf(0L to expectedDiskBytes))
            }
            val mismatchedBlocks =
                hashVerifyBlocks(
                    disk = disk,
                    startLba = startLba,
                    sectorSize = sectorSize,
                    operation = operation,
                    checkActive = checkActive,
                    chunkBytes = chunkBytes,
                    expectedDiskBytes = expectedDiskBytes,
                    hashes = storedHashes,
                )
            if (mismatchedBlocks.isEmpty()) {
                return ReadbackOutcome(ReadbackVerdict.Verified)
            }
            return sourceComparison(
                blockRanges(mismatchedBlocks, storedHashes.blockBytes, expectedDiskBytes),
            )
        }
        // Quick: exact head/tail windows, or every block when they cover the image.
        val headHash = storedHashes?.headHash
        val tailHash = storedHashes?.tailHash
        if (
            usableHashes && storedHashes != null && headHash != null && tailHash != null
        ) {
            if (expectedDiskBytes <= QUICK_HEAD_BYTES + QUICK_TAIL_BYTES) {
                val mismatchedBlocks =
                    hashVerifyBlocks(
                        disk = disk,
                        startLba = startLba,
                        sectorSize = sectorSize,
                        operation = operation,
                        checkActive = checkActive,
                        chunkBytes = chunkBytes,
                        expectedDiskBytes = expectedDiskBytes,
                        hashes = storedHashes,
                    )
                if (mismatchedBlocks.isEmpty()) {
                    return ReadbackOutcome(ReadbackVerdict.VerifiedSampled)
                }
                return sourceComparison(
                    blockRanges(mismatchedBlocks, storedHashes.blockBytes, expectedDiskBytes),
                )
            }
            val headMatches =
                hashVerifyRange(
                    disk = disk,
                    startLba = startLba,
                    sectorSize = sectorSize,
                    operation = operation,
                    checkActive = checkActive,
                    chunkBytes = chunkBytes,
                    rangeStart = 0L,
                    rangeEnd = quickHeadBytes,
                    expectedHash = headHash,
                )
            val tailMatches =
                hashVerifyRange(
                    disk = disk,
                    startLba = startLba,
                    sectorSize = sectorSize,
                    operation = operation,
                    checkActive = checkActive,
                    chunkBytes = chunkBytes,
                    rangeStart = quickTailStart,
                    rangeEnd = expectedDiskBytes,
                    expectedHash = tailHash,
                )
            if (headMatches && tailMatches) {
                return ReadbackOutcome(ReadbackVerdict.VerifiedSampled)
            }
            val ranges = mutableListOf<Pair<Long, Long>>()
            if (!headMatches) ranges.add(0L to quickHeadBytes)
            if (!tailMatches) ranges.add(quickTailStart to expectedDiskBytes)
            return sourceComparison(ranges)
        }
        val ranges = mutableListOf<Pair<Long, Long>>()
        if (quickHeadBytes > 0L) ranges.add(0L to quickHeadBytes)
        if (quickTailStart < expectedDiskBytes) {
            ranges.add(quickTailStart to expectedDiskBytes)
        }
        return sourceComparison(ranges)
    }

    private fun blockRanges(
        blocks: List<Int>,
        blockBytes: Int,
        expectedDiskBytes: Long,
    ): List<Pair<Long, Long>> {
        // Blocks arrive in ascending order; merge adjacent mismatched blocks so the
        // fallback comparison walks ranges once instead of scanning a Pair list per sector.
        val merged = mutableListOf<Pair<Long, Long>>()
        for (block in blocks) {
            val start = block.toLong() * blockBytes
            val end = minOf(start + blockBytes, expectedDiskBytes)
            val last = merged.lastOrNull()
            if (last != null && last.second == start) {
                merged[merged.lastIndex] = last.first to end
            } else {
                merged.add(start to end)
            }
        }
        return merged
    }

    /** Disk-only Full pass: returns indices of blocks whose stored hash differs. */
    private fun hashVerifyBlocks(
        disk: BlockDevice,
        startLba: ULong,
        sectorSize: Int,
        operation: DiskOperation,
        checkActive: Boolean,
        chunkBytes: Int,
        expectedDiskBytes: Long,
        hashes: WriteHashes,
    ): List<Int> {
        val mismatched = mutableListOf<Int>()
        val diskChunk = ByteArray(chunkBytes)
        val digest = newSha256()
        var blockStart = 0L
        var blockIndex = 0
        while (blockStart < expectedDiskBytes) {
            if (checkActive && !operation.isActive()) {
                throw ImageCancelledException("readback cancelled at byte $blockStart")
            }
            val blockEnd = minOf(blockStart + hashes.blockBytes, expectedDiskBytes)
            var offset = blockStart
            while (offset < blockEnd) {
                if (checkActive && !operation.isActive()) {
                    throw ImageCancelledException("readback cancelled at byte $offset")
                }
                val want = minOf(chunkBytes.toLong(), blockEnd - offset).toInt()
                check(want % sectorSize == 0) { "readback chunk is not sector aligned" }
                val lba = startLba + (offset / sectorSize).toULong()
                disk.read(lba, ByteBuffer.wrap(diskChunk, 0, want))
                digest.update(diskChunk, 0, want)
                offset += want
                operation.report(offset)
            }
            // digest() finalizes this block and resets for the next one.
            if (!digest.digest().contentEquals(hashes.blockHashes[blockIndex])) {
                mismatched.add(blockIndex)
            }
            blockStart = blockEnd
            blockIndex++
        }
        return mismatched
    }

    /** Disk-only pass over one Quick window: true when its stored hash matches. */
    private fun hashVerifyRange(
        disk: BlockDevice,
        startLba: ULong,
        sectorSize: Int,
        operation: DiskOperation,
        checkActive: Boolean,
        chunkBytes: Int,
        rangeStart: Long,
        rangeEnd: Long,
        expectedHash: ByteArray,
    ): Boolean {
        val diskChunk = ByteArray(chunkBytes)
        val digest = newSha256()
        var offset = rangeStart
        while (offset < rangeEnd) {
            if (checkActive && !operation.isActive()) {
                throw ImageCancelledException("readback cancelled at byte $offset")
            }
            val want = minOf(chunkBytes.toLong(), rangeEnd - offset).toInt()
            check(want % sectorSize == 0) { "readback chunk is not sector aligned" }
            val lba = startLba + (offset / sectorSize).toULong()
            disk.read(lba, ByteBuffer.wrap(diskChunk, 0, want))
            digest.update(diskChunk, 0, want)
            offset += want
            operation.report(offset)
        }
        return digest.digest().contentEquals(expectedHash)
    }

    /**
     * Fallback/mismatch path: re-open [source] and compare only sectors inside
     * [compareRanges] against the disk, counting exact mismatched sectors and the first
     * mismatching absolute LBA. The source is still streamed sequentially through
     * [totalDecoded] (skipped chunks are length-checked and discarded) so a source that
     * shrank is reported as [ImageVerifyException], and [requireSourceExhausted] still
     * refuses extra bytes past the written range. The zero pad of a final partial
     * sector is compared too when it falls in a compared range.
     */
    private fun verifyBySourceComparison(
        source: ImageSource,
        disk: BlockDevice,
        startLba: ULong,
        totalDecoded: Long,
        expectedDiskBytes: Long,
        sectorSize: Int,
        operation: DiskOperation,
        requireSourceExhausted: Boolean,
        checkActive: Boolean,
        mode: RawVerifyMode,
        compareRanges: List<Pair<Long, Long>>,
        chunkBytes: Int,
    ): ReadbackOutcome {
        val srcChunk = ByteArray(chunkBytes)
        val diskChunk = ByteArray(chunkBytes)
        var mismatched = 0UL
        var firstMismatchLba: ULong? = null
        val verifyAdmission =
            MeasurementHandle.admitOrNull()
                ?: return ReadbackOutcome(
                    ReadbackVerdict.Incomplete(
                        ReadbackProblem.IoError,
                        "readback skipped: too many provider streams are still closing",
                    ),
                )
        val input =
            try {
                source.open()
            } catch (failure: Throwable) {
                verifyAdmission.release()
                throw failure
            }
        var readbackFailure: Throwable? = null
        // The source is decoded on a bounded producer while this thread reads the disk,
        // compares, and advances progress.
        val chunks =
            startSourcePipeline(
                input = input,
                limitBytes = totalDecoded,
                chunkBytes = chunkBytes,
                probeExtra = requireSourceExhausted,
                operation = operation,
                checkActive = checkActive,
                threadName = "raw-verify-source",
                isCancelled = { checkActive && !operation.isActive() },
                operationActive = { operation.isActive() },
                admission = verifyAdmission,
                closeInput = { runCatching { input.close() }.exceptionOrNull() },
            )
        try {
            var offset = 0L
            var rangeIndex = 0
            while (offset < expectedDiskBytes) {
                if (checkActive && !operation.isActive()) {
                    throw ImageCancelledException("readback cancelled at byte $offset")
                }
                val want = minOf(chunkBytes.toLong(), expectedDiskBytes - offset).toInt()
                check(want % sectorSize == 0) { "readback chunk is not sector aligned" }
                val piece =
                    if (offset < totalDecoded) {
                        chunks.take()
                    } else {
                        null
                    }
                try {
                    val sourceBytes: ByteArray
                    if (piece != null) {
                        if (piece.cancelled) {
                            throw ImageCancelledException("readback cancelled at byte $offset")
                        }
                        if (piece.end) {
                            if (checkActive && !operation.isActive()) {
                                throw ImageCancelledException(
                                    "readback cancelled at byte $offset",
                                )
                            }
                            val need = minOf(want.toLong(), totalDecoded - offset).toInt()
                            throw ImageVerifyException(
                                "readback source short at byte ${offset}: got 0 of $need",
                            )
                        }
                        val need = minOf(want.toLong(), totalDecoded - offset).toInt()
                        if (piece.length < need) {
                            throw ImageVerifyException(
                                "readback source short at byte ${offset + piece.length}: " +
                                    "got ${piece.length} of $need",
                            )
                        }
                        sourceBytes = piece.bytes
                            ?: throw IllegalStateException("source chunk has no buffer")
                        if (need < want) sourceBytes.fill(0, need, want)
                    } else {
                        // Past the decoded payload the disk must still hold the zero pad.
                        srcChunk.fill(0, 0, want)
                        sourceBytes = srcChunk
                    }
                    while (rangeIndex < compareRanges.size &&
                        compareRanges[rangeIndex].second <= offset
                    ) {
                        rangeIndex++
                    }
                    var chunkOverlapsRange = false
                    var overlapProbe = rangeIndex
                    while (overlapProbe < compareRanges.size &&
                        compareRanges[overlapProbe].first < offset + want
                    ) {
                        if (compareRanges[overlapProbe].second > offset) {
                            chunkOverlapsRange = true
                            break
                        }
                        overlapProbe++
                    }
                    if (chunkOverlapsRange) {
                        val lba = startLba + (offset / sectorSize).toULong()
                        disk.read(lba, ByteBuffer.wrap(diskChunk, 0, want))
                        var inChunk = 0
                        while (inChunk < want) {
                            val sectorLen = minOf(sectorSize, want - inChunk)
                            val sectorStart = offset + inChunk
                            while (rangeIndex < compareRanges.size &&
                                compareRanges[rangeIndex].second <= sectorStart
                            ) {
                                rangeIndex++
                            }
                            val inRange =
                                rangeIndex < compareRanges.size &&
                                    sectorStart >= compareRanges[rangeIndex].first &&
                                    sectorStart < compareRanges[rangeIndex].second
                            if (inRange) {
                                var differs = false
                                for (i in 0 until sectorLen) {
                                    if (sourceBytes[inChunk + i] != diskChunk[inChunk + i]) {
                                        differs = true
                                        break
                                    }
                                }
                                if (differs) {
                                    mismatched++
                                    if (firstMismatchLba == null) {
                                        firstMismatchLba =
                                            lba + (inChunk / sectorSize).toULong()
                                    }
                                }
                            }
                            inChunk += sectorLen
                        }
                    }
                    offset += want
                    operation.report(offset)
                } finally {
                    if (piece != null) chunks.recycle(piece)
                }
            }
            if (requireSourceExhausted && chunks.readOneByte() > 0) {
                throw ImageVerifyException(
                    "source contains bytes beyond the written range",
                )
            }
        } catch (failure: Throwable) {
            readbackFailure = failure
            throw failure
        } finally {
            val closeFailure =
                chunks.close(
                    aborted =
                        !operation.isActive() ||
                            Thread.currentThread().isInterrupted,
                )
            if (closeFailure != null) {
                val primary = readbackFailure
                if (primary != null) {
                    primary.addSuppressed(closeFailure)
                } else {
                    throw closeFailure
                }
            }
        }
        if (mismatched == 0UL) {
            return ReadbackOutcome(
                if (mode == RawVerifyMode.Quick) {
                    ReadbackVerdict.VerifiedSampled
                } else {
                    ReadbackVerdict.Verified
                },
            )
        }
        return ReadbackOutcome(
            ReadbackVerdict.Mismatch(mismatched, firstMismatchLba ?: startLba),
        )
    }

    /**
     * Hashes of the padded bytes handed to the disk during the write pass, so readback
     * can compare the medium against what was actually written without re-opening (and
     * for compressed sources re-decompressing) the source. [blockHashes] holds one
     * SHA-256 per [blockBytes] block for Full mode; when windows are recorded,
     * [headHash]/[tailHash] hold the exact Quick windows — the first
     * [QUICK_HEAD_BYTES] / last [QUICK_TAIL_BYTES] padded bytes — the tail kept in a
     * rolling ring because its start is only known at [finish]. A failed write attempt
     * is hashed before the attempt, so its range is covered too.
     */
    private class WriteHashes(
        val blockBytes: Int,
        recordWindows: Boolean,
    ) {
        val blockHashes = mutableListOf<ByteArray>()
        var totalPaddedBytes: Long = 0L
            private set
        var headHash: ByteArray? = null
            private set
        var tailHash: ByteArray? = null
            private set

        private var blockDigest = newSha256()
        private var blockFilled = 0
        private val headDigest = if (recordWindows) newSha256() else null
        private var headFilled = 0L
        private val tailRing =
            if (recordWindows) ByteArray(QUICK_TAIL_BYTES.toInt()) else null
        private var finished = false

        fun update(bytes: ByteArray, offset: Int, length: Int) {
            check(!finished) { "write hashes already finished" }
            var consumed = 0
            while (consumed < length) {
                val take = minOf(blockBytes - blockFilled, length - consumed)
                blockDigest.update(bytes, offset + consumed, take)
                blockFilled += take
                if (headDigest != null) {
                    val headTake =
                        minOf(take.toLong(), QUICK_HEAD_BYTES - headFilled).toInt()
                    if (headTake > 0) {
                        headDigest.update(bytes, offset + consumed, headTake)
                        headFilled += headTake
                    }
                }
                tailRing?.let { ring ->
                    var ringConsumed = 0
                    while (ringConsumed < take) {
                        val ringPos =
                            ((totalPaddedBytes + consumed + ringConsumed) % ring.size)
                                .toInt()
                        val copy = minOf(take - ringConsumed, ring.size - ringPos)
                        System.arraycopy(
                            bytes,
                            offset + consumed + ringConsumed,
                            ring,
                            ringPos,
                            copy,
                        )
                        ringConsumed += copy
                    }
                }
                consumed += take
                if (blockFilled == blockBytes) {
                    blockHashes.add(blockDigest.digest())
                    blockDigest = newSha256()
                    blockFilled = 0
                }
            }
            totalPaddedBytes += length
        }

        fun finish() {
            if (finished) return
            finished = true
            if (blockFilled > 0) {
                blockHashes.add(blockDigest.digest())
                blockFilled = 0
            }
            headHash = headDigest?.digest()
            val ring = tailRing ?: return
            val tail = newSha256()
            val tailLength = minOf(totalPaddedBytes, ring.size.toLong()).toInt()
            if (tailLength > 0) {
                val start = ((totalPaddedBytes - tailLength) % ring.size).toInt()
                val first = minOf(tailLength, ring.size - start)
                tail.update(ring, start, first)
                if (first < tailLength) tail.update(ring, 0, tailLength - first)
            }
            tailHash = tail.digest()
        }
    }

    private fun newSha256(): java.security.MessageDigest =
        java.security.MessageDigest.getInstance("SHA-256")

    private fun hashBlockBytes(sectorSize: Int): Int {
        val aligned = HASH_BLOCK_BYTES - HASH_BLOCK_BYTES % sectorSize
        return if (aligned >= sectorSize) aligned else sectorSize
    }

    /**
     * Starts a bounded producer that decodes [input] into pooled 64 KiB buffers while the
     * caller consumes them (write pass) or compares them with disk reads (verify pass).
     * The producer never reads past [limitBytes]; with [probeExtra] it performs one extra
     * byte probe at the limit so the caller can refuse an oversized source. Cancellation
     * still flows through [operation] on both sides.
     */
    private fun startSourcePipeline(
        input: CountedInputStream,
        limitBytes: Long,
        chunkBytes: Int,
        probeExtra: Boolean,
        operation: DiskOperation,
        checkActive: Boolean,
        threadName: String,
        isCancelled: () -> Boolean,
        operationActive: () -> Boolean,
        admission: CloseAdmission,
        closeInput: () -> Throwable?,
    ): SourceReader {
        val pool = ChunkPool(chunkBytes)
        val queue = ArrayBlockingQueue<SourceChunk>(SOURCE_QUEUE_DEPTH)
        val stop = AtomicBoolean(false)
        val producer =
            Thread({
                produceSource(
                    input = input,
                    limitBytes = limitBytes,
                    chunkBytes = chunkBytes,
                    probeExtra = probeExtra,
                    operation = operation,
                    checkActive = checkActive,
                    pool = pool,
                    queue = queue,
                    stop = stop,
                )
            }, threadName)
        producer.isDaemon = true
        try {
            producer.start()
        } catch (failure: Throwable) {
            stop.set(true)
            runCatching { closeInput() }
                .onSuccess { closeFailure -> closeFailure?.let(failure::addSuppressed) }
                .onFailure(failure::addSuppressed)
            admission.release()
            throw failure
        }
        return SourceReader(
            queue,
            pool,
            stop,
            producer,
            isCancelled,
            operationActive,
            admission,
            closeInput,
        )
    }

    private fun produceSource(
        input: CountedInputStream,
        limitBytes: Long,
        chunkBytes: Int,
        probeExtra: Boolean,
        operation: DiskOperation,
        checkActive: Boolean,
        pool: ChunkPool,
        queue: ArrayBlockingQueue<SourceChunk>,
        stop: AtomicBoolean,
    ) {
        fun enqueue(chunk: SourceChunk): Boolean {
            while (!stop.get()) {
                try {
                    if (queue.offer(chunk, 12, TimeUnit.MILLISECONDS)) return true
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return false
                }
            }
            return false
        }
        try {
            var produced = 0L
            val one = ByteArray(1)
            while (!stop.get()) {
                if (checkActive && !operation.isActive()) {
                    enqueue(SourceChunk(cancelled = true))
                    return
                }
                val remaining = limitBytes - produced
                if (remaining <= 0L) {
                    if (!probeExtra) {
                        enqueue(SourceChunk(end = true))
                        return
                    }
                    val extra =
                        try {
                            input.read(one)
                        } catch (failure: Throwable) {
                            enqueue(SourceChunk(failure = failure))
                            return
                        }
                    enqueue(
                        if (extra > 0) {
                            SourceChunk(overflow = true)
                        } else {
                            SourceChunk(end = true)
                        },
                    )
                    return
                }
                val want = minOf(chunkBytes.toLong(), remaining).toInt()
                val buffer = pool.borrow()
                val n =
                    try {
                        readFully(input, buffer, want)
                    } catch (failure: Throwable) {
                        pool.recycle(buffer)
                        enqueue(SourceChunk(failure = failure))
                        return
                    }
                if (n <= 0) {
                    pool.recycle(buffer)
                    enqueue(SourceChunk(end = true))
                    return
                }
                if (!enqueue(SourceChunk(bytes = buffer, length = n))) {
                    pool.recycle(buffer)
                    return
                }
                produced += n
                if (n < want) {
                    enqueue(SourceChunk(end = true))
                    return
                }
            }
            enqueue(SourceChunk(end = true))
        } catch (failure: Throwable) {
            enqueue(SourceChunk(failure = failure))
        }
    }

    private class ChunkPool(private val chunkBytes: Int) {
        private val free = ConcurrentLinkedQueue<ByteArray>()

        fun borrow(): ByteArray = free.poll() ?: ByteArray(chunkBytes)

        fun recycle(buffer: ByteArray) {
            free.offer(buffer)
        }
    }

    /**
     * Closes exactly once and remembers the failure. The pipeline closes early to
     * unblock a producer stuck in `read()`; the caller closes again without touching
     * the underlying stream and gets the same failure for normal Partial handling.
     */
    private class CloseOnce(private val onClose: () -> Unit) {
        private val closed = AtomicBoolean(false)

        @Volatile
        private var failure: Throwable? = null

        fun close(): Throwable? {
            if (closed.compareAndSet(false, true)) {
                try {
                    onClose()
                } catch (error: Throwable) {
                    failure = error
                }
            }
            return failure
        }
    }

    private class SourceChunk(
        val bytes: ByteArray? = null,
        val length: Int = 0,
        val end: Boolean = false,
        val overflow: Boolean = false,
        val cancelled: Boolean = false,
        val failure: Throwable? = null,
    )

    /**
     * Consumer side of [startSourcePipeline]: a terminal [SourceChunk] ends the stream,
     * [SourceChunk.overflow] proves one byte exists past the read limit, and a producer
     * failure is rethrown on the consuming thread.
     */
    private class SourceReader(
        private val queue: ArrayBlockingQueue<SourceChunk>,
        private val pool: ChunkPool,
        private val stop: AtomicBoolean,
        private val producer: Thread,
        private val isCancelled: () -> Boolean,
        private val operationActive: () -> Boolean,
        private val admission: CloseAdmission,
        private val closeInput: () -> Throwable?,
    ) {
        private val closed = AtomicBoolean(false)

        @Volatile
        private var closeFailure: Throwable? = null

        fun take(): SourceChunk {
            while (true) {
                if (isCancelled()) {
                    throw ImageCancelledException("raw source read cancelled")
                }
                if (stop.get()) throw ImageCancelledException("raw source pipeline closed")
                val chunk =
                    try {
                        queue.poll(SOURCE_POLL_MILLIS, TimeUnit.MILLISECONDS)
                    } catch (interrupted: InterruptedException) {
                        Thread.currentThread().interrupt()
                        throw InterruptedException("raw source read interrupted")
                    } ?: continue
                chunk.failure?.let { throw it }
                return chunk
            }
        }

        fun recycle(chunk: SourceChunk) {
            chunk.bytes?.let(pool::recycle)
        }

        /** Mirrors a one-byte read at a boundary: 1 means the source has more bytes. */
        fun readOneByte(): Int {
            val chunk = take()
            if (chunk.cancelled) throw ImageCancelledException("raw source read cancelled")
            if (chunk.end) return 0
            if (chunk.overflow) return 1
            val hasByte = chunk.length > 0
            recycle(chunk)
            return if (hasByte) 1 else 0
        }

        /**
         * Unblock a producer stuck inside the provider: cancel, interrupt, then hand the
         * close and join to the bounded closer so a broken provider cannot stall cleanup.
         * The admission stays reserved until that worker finishes. Normal completion
         * closes on this thread and returns any close failure.
         */
        fun close(aborted: Boolean): Throwable? {
            if (!closed.compareAndSet(false, true)) return closeFailure
            // Always close off-thread: a provider close() or producer join may hang.
            // The admission stays with the closer until it finishes.
            val closer =
                PipelineCloseStream(
                    closeInput = closeInput,
                    awaitProducer = {
                        while (producer.isAlive) {
                            try {
                                producer.join()
                            } catch (_: InterruptedException) {
                                // Cancellation still owns the close worker; keep waiting.
                            }
                        }
                        while (true) {
                            val chunk = queue.poll() ?: break
                            recycle(chunk)
                        }
                    },
                )
            val handle = MeasurementHandle(admission)
            handle.attach(closer)
            val nonBlockingAbort =
                aborted || !operationActive() || Thread.currentThread().isInterrupted
            stop.set(true)
            producer.interrupt()
            handle.cancel()
            if (nonBlockingAbort) return null
            val completed =
                try {
                    closer.awaitDone(SOURCE_CLOSE_WAIT_MS)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    false
                }
            val failure =
                if (completed) {
                    closer.closeError
                } else {
                    java.io.IOException("source stream close timed out")
                }
            closeFailure = failure
            return failure
        }
    }

    /**
     * A close-only stream whose [close] also joins the producer, so [MeasurementHandle]
     * can bound how long a cancelled provider or join may occupy a caller thread.
     */
    private class PipelineCloseStream(
        private val closeInput: () -> Throwable?,
        private val awaitProducer: () -> Unit,
    ) : java.io.InputStream() {
        private val done = CountDownLatch(1)

        @Volatile
        var closeError: Throwable? = null
            private set

        override fun read(): Int =
            throw java.io.IOException("raw source pipeline is closed")

        override fun close() {
            try {
                closeError = closeInput()
                awaitProducer()
            } catch (failure: Throwable) {
                if (closeError == null) closeError = failure
            } finally {
                done.countDown()
            }
        }

        fun awaitDone(timeoutMs: Long): Boolean =
            done.await(timeoutMs, TimeUnit.MILLISECONDS)
    }

    private fun readFully(input: CountedInputStream, buffer: ByteArray, length: Int): Int {
        var offset = 0
        var zeroReads = 0
        while (offset < length) {
            val n = input.read(buffer, offset, length - offset)
            if (n < 0) break
            if (n == 0) {
                if (++zeroReads >= WRITER_ZERO_READ_LIMIT) {
                    throw java.io.IOException("stream made no progress during raw write")
                }
                continue
            }
            zeroReads = 0
            offset += n
        }
        return offset
    }
}

private const val WRITER_ZERO_READ_LIMIT = 3
private const val SOURCE_QUEUE_DEPTH = 3
private const val SOURCE_POLL_MILLIS = 50L
private const val SOURCE_CLOSE_WAIT_MS = 2_000L

/** Quick readback window: verify the first 16 MiB and the last 4 MiB. */
private const val QUICK_HEAD_BYTES = 16L * 1024 * 1024
private const val QUICK_TAIL_BYTES = 4L * 1024 * 1024

/** Write-pass hash granularity for Full readback: one SHA-256 per 1 MiB block. */
private const val HASH_BLOCK_BYTES = 1024 * 1024

private fun ByteArray.digestHex(): String {
    val digits = "0123456789abcdef"
    val out = StringBuilder(size * 2)
    for (b in this) {
        val v = b.toInt() and 0xFF
        out.append(digits[v ushr 4]).append(digits[v and 0x0F])
    }
    return out.toString()
}
