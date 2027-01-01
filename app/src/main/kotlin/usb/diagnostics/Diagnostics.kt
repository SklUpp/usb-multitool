package usb.diagnostics

import usb.operation.DestructiveConfirmation

import java.io.IOException
import java.io.OutputStream
import java.nio.ByteBuffer
import usb.device.DiskException
import usb.device.TransferTuning
import usb.device.UsbDisk
import usb.image.CountedInputStream
import usb.image.ImageCancelledException
import usb.image.ImageSource
import usb.image.ImageVerifyException
import usb.operation.DiskOperation
import usb.operation.OperationState

data class BenchmarkReport(
    val bytesWritten: Long,
    val elapsedMs: Long,
    val startLba: ULong,
    val sectors: ULong,
)

class UnsafeBenchmarkTargetException(message: String) : Exception(message)

/** Consecutive zero-byte reads tolerated before a restore stream is declared stalled. */
private const val ZERO_READ_LIMIT = 8

object Diagnostics {
    /** One SCSI-sized batch per iteration; on a medium error the chunk is bisected down to single sectors. */
    internal const val SCAN_CHUNK_BYTES = 1024 * 1024

    /** Hard ceiling for one wipe batch buffer, independent of the tuning ceiling. */
    internal const val WIPE_MAX_BATCH_BYTES = 1024 * 1024

    /**
     * Read-only surface scan. Reads [SCAN_CHUNK_BYTES] at a time; when the device
     * reports a medium error it bisects the chunk in half until single sectors
     * remain, so healthy neighbours are re-read in multi-sector requests instead
     * of a sector-by-sector retry of the whole chunk. Only single sectors that
     * still report a medium error are marked failed.
     * Disconnect, closed session and every other non-medium error abort the scan
     * instead of painting the rest of the disk as unreadable.
     *
     * Average read speed uses only successful read bytes over monotonic elapsed time
     * for this scan window. Failed sectors and cancellation shrink the numerator
     * honestly; no extra I/O is issued for timing.
     *
     * @param monotonicNanos injectable monotonic clock (defaults to [System.nanoTime])
     */
    fun readScan(
        disk: UsbDisk,
        operation: DiskOperation = DiskOperation("read-scan"),
        monotonicNanos: () -> Long = System::nanoTime,
    ): ScanReport {
        val sectorSize = disk.geometry.sectorSize
        val total = disk.geometry.sectorCount
        require(disk.geometry.capacityBytes <= Long.MAX_VALUE.toULong()) { "Disk capacity exceeds supported progress range" }
        operation.bytesTotal = disk.geometry.capacityBytes.toLong()
        val chunkSectors = maxOf(1, SCAN_CHUNK_BYTES / sectorSize).toULong()
        val buf = ByteBuffer.allocate(chunkSectors.toInt() * sectorSize)
        val failed = mutableListOf<ULongRange>()
        fun markFailed(lba: ULong) {
            val last = failed.lastOrNull()
            if (last != null && last.last + 1UL == lba) failed[failed.lastIndex] = last.first..lba
            else failed += lba..lba
        }
        var successfulBytes = 0L
        val started = monotonicNanos()
        var lba = 0UL
        while (lba < total) {
            if (!operation.isActive()) break
            val n = minOf(chunkSectors, total - lba).toInt()
            // Iterative bisection of this chunk on medium errors. The explicit
            // stack holds at most log2(chunkSectors) + 1 pending segments (each
            // split keeps one right sibling per level), so depth is bounded and
            // off the call stack however large the chunk is. Segments are visited
            // left-to-right, so they resolve contiguously from the chunk start:
            // `resolvedSectors` is exactly the scanned count on cancellation and
            // `failed` stays ordered for merging.
            var resolvedSectors = 0
            val pending = ArrayDeque<Pair<ULong, Int>>()
            pending.addLast(lba to n)
            while (pending.isNotEmpty()) {
                if (!operation.isActive()) {
                    val scanned = lba + resolvedSectors.toULong()
                    operation.report((scanned * sectorSize.toULong()).toLong())
                    val elapsed = (monotonicNanos() - started).coerceAtLeast(0L)
                    return ScanReport(
                        sectorsRead = scanned,
                        failed = failed,
                        successfulBytes = successfulBytes,
                        elapsedNanos = elapsed,
                    )
                }
                val (segmentLba, segmentSectors) = pending.removeLast()
                buf.clear()
                buf.limit(segmentSectors * sectorSize)
                try {
                    disk.read(segmentLba, buf) // never writes
                    successfulBytes += segmentSectors.toLong() * sectorSize.toLong()
                    resolvedSectors += segmentSectors
                } catch (e: DiskException.SenseError) {
                    if (!e.isMediumError) throw e
                    if (segmentSectors == 1) {
                        markFailed(segmentLba)
                        resolvedSectors++
                    } else {
                        val leftSectors = segmentSectors / 2
                        val rightSectors = segmentSectors - leftSectors
                        // Right half first so the left half is popped and resolved first.
                        pending.addLast((segmentLba + leftSectors.toULong()) to rightSectors)
                        pending.addLast(segmentLba to leftSectors)
                    }
                }
            }
            lba += n.toULong()
            operation.report((lba * sectorSize.toULong()).toLong())
        }
        val elapsed = (monotonicNanos() - started).coerceAtLeast(0L)
        return ScanReport(
            sectorsRead = lba,
            failed = failed,
            successfulBytes = successfulBytes,
            elapsedNanos = elapsed,
        )
    }

    /**
     * Write-speed probe over an explicit target range that must sit entirely
     * outside partition metadata (LBA 0..[PARTITION_METADATA_SECTORS]-1).
     * Confirmation mismatch throws before any write.
     *
     * Writes [TransferTuning.scsiChunkBytes] (sector aligned) per call from one
     * preallocated zero buffer, so the measured throughput is the transport's,
     * not one 512-byte SCSI command per iteration.
     */
    fun writeBenchmark(
        disk: UsbDisk,
        identity: String,
        confirmation: DestructiveConfirmation,
        startLba: ULong,
        sectors: ULong,
        operation: DiskOperation = DiskOperation("write-bench"),
    ): BenchmarkReport {
        confirmation.requireMatch(identity, disk)
        require(sectors > 0UL) { "benchmark sector count must be > 0" }
        if (startLba < PARTITION_METADATA_SECTORS) {
            throw UnsafeBenchmarkTargetException(
                "benchmark startLba=$startLba overlaps partition metadata 0..${PARTITION_METADATA_SECTORS - 1UL}",
            )
        }
        require(startLba < disk.geometry.sectorCount) { "startLba out of range" }
        require(startLba + sectors <= disk.geometry.sectorCount) {
            "benchmark range past end of disk"
        }
        val sectorSize = disk.geometry.sectorSize
        val chunkSectors = (TransferTuning.scsiChunkBytes / sectorSize).coerceAtLeast(1)
        val buf = ByteBuffer.allocate(chunkSectors * sectorSize)
        val start = System.nanoTime()
        var written = 0L
        var lba = startLba
        val end = startLba + sectors
        while (lba < end) {
            if (!operation.isActive()) break
            val count = minOf(chunkSectors.toULong(), end - lba).toInt()
            val bytes = count * sectorSize
            buf.clear()
            buf.limit(bytes)
            operation.mutationAttempted = true
            disk.write(lba, buf)
            written += bytes.toLong()
            lba += count.toULong()
            operation.report(written)
        }
        val elapsed = (System.nanoTime() - start) / 1_000_000L
        return BenchmarkReport(
            bytesWritten = written,
            elapsedMs = elapsed.coerceAtLeast(0L),
            startLba = startLba,
            sectors = lba - startLba,
        )
    }

    fun wipe(
        disk: UsbDisk,
        identity: String,
        confirmation: DestructiveConfirmation,
        operation: DiskOperation = DiskOperation("wipe"),
    ) {
        confirmation.requireMatch(identity, disk)
        val sectorSize = disk.geometry.sectorSize
        // Batched writes of the tuned SCSI chunk, sector aligned and capped at
        // [WIPE_MAX_BATCH_BYTES] so the single preallocated buffer (and the one
        // request handed to the transport per batch) stays bounded even if the
        // tuning ceiling grows. Read once here, like writeBenchmark, so a
        // settings change cannot resize an in-flight wipe.
        val tunedSectors = (TransferTuning.scsiChunkBytes / sectorSize).coerceAtLeast(1)
        val maxBatchSectors = (WIPE_MAX_BATCH_BYTES / sectorSize).coerceAtLeast(1)
        val chunkSectors = minOf(tunedSectors, maxBatchSectors)
        val zeros = ByteBuffer.allocate(chunkSectors * sectorSize)
        var lba = 0UL
        try {
            while (lba < disk.geometry.sectorCount) {
                if (!operation.isActive()) {
                    if (operation.mutationAttempted) operation.state = OperationState.Partial
                    break
                }
                val count = minOf(chunkSectors.toULong(), disk.geometry.sectorCount - lba).toInt()
                zeros.clear()
                zeros.limit(count * sectorSize)
                operation.mutationAttempted = true
                disk.write(lba, zeros)
                lba += count.toULong()
                operation.report((lba * sectorSize.toULong()).toLong())
            }
            // Coordinator performs single disk.sync after mutation.
        } catch (failure: Throwable) {
            if (operation.mutationAttempted && operation.state != OperationState.Partial) {
                operation.state = OperationState.Partial
                operation.failureCause = failure
            }
            throw failure
        }
    }
}

/**
 * Sector-oriented sink for rescue copies; never buffers a full disk.
 * The rescue image is dense and positional: the sector for [lba] lives at
 * offset `lba * sectorSize`, so a failed sector leaves a zero-filled gap and
 * [Rescue.restore] can walk the image LBA by LBA without shifting data.
 */
fun interface RescueSink {
    fun writeSector(lba: ULong, sector: ByteArray)

    /**
     * True when the sink can write any LBA out of order, i.e. a seekable image file.
     * sf-core retries damaged sectors by seeking back in the image, so a run that can
     * revisit sectors (retries, or a resume with FAILED ranges) needs this. A fresh
     * single-pass archive copy may append monotonically (see [asRescueSink]).
     */
    val positional: Boolean get() = false

    /** Grow seekable destination before publishing map checkpoints. */
    fun ensureLength(bytes: Long) {}

    /** Finish dense image after engine stops; append sinks pad an unread tail with zeros. */
    fun completeLength(bytes: Long) = ensureLength(bytes)

    fun writeBatch(lba: ULong, bytes: ByteArray, length: Int, sectorSize: Int) {
        for (offset in 0 until length step sectorSize) {
            writeSector(lba + (offset / sectorSize).toULong(), bytes.copyOfRange(offset, offset + sectorSize))
        }
    }
}

/**
 * Adapt an append-only [OutputStream] to a monotonic [RescueSink]: writes at or after
 * the current cursor are accepted, a forward gap is zero-filled, and a write behind the
 * cursor fails. Single-pass archive copies therefore work on providers that only append
 * (SAF), while the first backward seek from the engine aborts the run as Partial.
 */
fun OutputStream.asRescueSink(sectorSize: Int): RescueSink {
    // Zero-fill a forward gap without allocating the whole gap at once.
    val zeroFillChunk = 4096
    var cursor = 0L
    fun padUntil(offset: Long) {
        if (offset <= cursor) return
        val zeros = ByteArray(minOf(zeroFillChunk.toLong(), offset - cursor).toInt())
        var remaining = offset - cursor
        while (remaining > 0) {
            val n = minOf(remaining, zeros.size.toLong()).toInt()
            write(zeros, 0, n)
            remaining -= n
        }
        cursor = offset
    }
    return object : RescueSink {
        override fun writeSector(lba: ULong, sector: ByteArray) =
            writeBatch(lba, sector, sector.size, sectorSize)

        override fun writeBatch(lba: ULong, bytes: ByteArray, length: Int, sectorSize: Int) {
            require(length > 0 && length <= bytes.size && length % sectorSize == 0)
            val offset = lba * sectorSize.toULong()
            check(offset <= Long.MAX_VALUE.toULong()) { "rescue offset exceeds the signed range" }
            val target = offset.toLong()
            if (target < cursor) throw IOException("Sequential rescue sink cannot seek backwards")
            padUntil(target)
            write(bytes, 0, length)
            cursor += length
        }

        // An append-only stream cannot preallocate: padding here would move the
        // cursor past unwritten sectors and turn the next forward write into a
        // backward seek.
        override fun ensureLength(bytes: Long) = Unit

        override fun completeLength(bytes: Long) {
            require(bytes >= 0)
            check(bytes >= cursor) { "dense image length moved behind stream cursor" }
            padUntil(bytes)
        }
    }
}

object Rescue {
    /**
     * Disk → dense positional image through the real SectorForge `sf-core` engine
     * ([SectorForgeEngine], MIT). The engine copies healthy chunks first, parking
     * damaged ones, then binary-splits them down to single sectors.
     * Only [DiskException.SenseError.isMediumError] marks a sector FAILED (zero-filled
     * gap). Disconnect / transport / sink errors abort immediately without marking
     * FAILED. [checkpoint] runs only after the caller has synced image data for the
     * painted sectors (see MainActivity).
     *
     * A seekable [destination] is required when the engine may revisit damaged
     * sectors ([maxRetries] > 0, or a resume with FAILED ranges). A fresh single-pass
     * archive copy ([maxRetries] = 0) may append monotonically through [asRescueSink];
     * its first backward seek fails the run as Partial.
     */
    fun copy(
        disk: UsbDisk,
        destination: RescueSink,
        map: RescueMap = RescueMap.forCopy(disk.geometry.sectorCount),
        checkpointEverySectors: ULong = 4096UL,
        checkpoint: (RescueMap) -> Unit = {},
        operation: DiskOperation = DiskOperation("rescue-copy"),
        maxRetries: Int = 1,
    ): RescueMap {
        require(map.kind == MapKind.COPY) { "rescue copy needs a COPY map" }
        require(map.sectorCount == disk.geometry.sectorCount) {
            "COPY map sectorCount ${map.sectorCount} != disk ${disk.geometry.sectorCount}"
        }
        val sectorSize = disk.geometry.sectorSize
        require(disk.geometry.capacityBytes <= Long.MAX_VALUE.toULong()) {
            "Disk capacity exceeds supported progress range"
        }
        if (map.sectorSize != null) {
            require(map.sectorSize == sectorSize) {
                "COPY map sectorSize ${map.sectorSize} != disk $sectorSize"
            }
        }
        return SectorForgeEngine.run(
            disk,
            destination,
            map,
            checkpointEverySectors,
            checkpoint,
            operation,
            maxRetries,
        )
    }

    /**
     * Image → disk. Requires a [MapKind.RESTORE] map (never a COPY map). Confirmation,
     * identity and size checks run before the first write.
     * A COPIED range is skipped only after its disk content has been read back and
     * compared with the image bytes in the same pass; whatever the selected image
     * currently serves is compared, and ranges that differ are rewritten.
     * After sync the whole restored region is read back and compared with a fresh full
     * read of the image: Completed therefore means the disk matched that fresh read byte
     * for byte. This is not a snapshot-consistency proof — a source modified during the
     * operation is not guaranteed to be detected, and the source must be kept unchanged
     * for the whole restore.
     * Medium write errors → FAILED sectors; disconnect/transport → abort Partial.
     * The first write attempt is recorded before `disk.write` runs, so a command that
     * lands bytes and then fails is reported Partial instead of Failed.
     */
    fun restore(
        source: ImageSource,
        disk: UsbDisk,
        map: RescueMap,
        identity: String,
        confirmation: DestructiveConfirmation,
        checkpointEverySectors: ULong = 4096UL,
        checkpoint: (RescueMap) -> Unit = {},
        operation: DiskOperation = DiskOperation("rescue-restore"),
    ): RescueMap {
        require(map.kind == MapKind.RESTORE) {
            "rescue restore needs a RESTORE map (got ${map.kind}); refuse COPY map to avoid skipping good sectors"
        }
        confirmation.requireMatch(identity, disk)
        require(map.sectorCount <= disk.geometry.sectorCount) {
            "RESTORE map covers ${map.sectorCount} sectors but disk has only ${disk.geometry.sectorCount}"
        }
        val sectorSize = disk.geometry.sectorSize
        if (map.sectorSize != null) {
            require(map.sectorSize == sectorSize) {
                "RESTORE map sectorSize ${map.sectorSize} != disk $sectorSize"
            }
        }
        val expectedBytes = map.sectorCount.toLong() * sectorSize.toLong()
        require(expectedBytes / sectorSize.toLong() == map.sectorCount.toLong()) {
            "sectorCount*sectorSize overflows Long"
        }
        val declared = source.declaredDecodedSize
        if (declared != null) {
            require(declared >= expectedBytes) {
                "rescue image declares $declared bytes; need at least $expectedBytes for this map"
            }
        }

        // Resume only for the same destination. Without a proven disk identity, matching
        // geometry and the checkpoint's own geometry the map may describe another stick,
        // so inherited COPIED runs are discarded. Content is still verified per range.
        if (map.copied.isNotEmpty() &&
            (map.identity == null || map.identity != identity || map.sectorSize != sectorSize)
        ) {
            map.resetProgress()
        }
        var sinceCheckpoint = 0UL
        var aborted: Throwable? = null
        var wroteAny = false
        var coveredSectors = 0UL
        try {
            source.open().use { input ->
                val chunkSectors =
                    minOf(
                        maxOf(1, Diagnostics.SCAN_CHUNK_BYTES / sectorSize).toULong(),
                        map.sectorCount,
                    )
                val chunk = ByteArray((chunkSectors * sectorSize.toULong()).toInt())
                // Every sector is visited in one dense pass. COPIED runs are read back
                // from the disk and compared with the image bytes before they may be
                // skipped, so a stale or differently-sourced checkpoint rewrites what no
                // longer matches instead of being trusted. NON_TRIED/FAILED runs are
                // written; each run becomes one multi-sector command, not per sector.
                // ponytail: adjacent status runs stay separate commands; merge if a
                // profile shows status-boundary chatter.
                val schedule = rescueSchedule(map)
                val diskSectors by lazy { ByteArray(chunk.size) }
                var scheduleIndex = 0
                var lba = 0UL
                batches@ while (lba < map.sectorCount) {
                    val batchSectors = minOf(chunkSectors, map.sectorCount - lba).toInt()
                    val wantBytes = batchSectors * sectorSize
                    val have = readFully(input, chunk, wantBytes)
                    val full = have / sectorSize
                    var i = 0
                    while (i < full) {
                        if (!operation.isActive()) {
                            aborted = ImageCancelledException("rescue restore cancelled")
                            break@batches
                        }
                        val cur = lba + i.toULong()
                        while (scheduleIndex < schedule.size &&
                            schedule[scheduleIndex].first.last < cur
                        ) {
                            scheduleIndex++
                        }
                        val entry = schedule.getOrNull(scheduleIndex)
                        if (entry == null || entry.first.first > cur) {
                            // The map must cover every sector; never skip an unclassified one.
                            aborted =
                                IllegalStateException(
                                    "rescue map has no status for LBA $cur; refusing to skip unverified sectors",
                                )
                            break@batches
                        }
                        val run =
                            minOf((full - i).toULong(), entry.first.last - cur + 1UL).toInt()
                        val offset = i * sectorSize
                        val runBytes = run * sectorSize
                        if (entry.second == RescueStatus.COPIED) {
                            var matches = false
                            try {
                                matches =
                                    diskRegionMatches(
                                        disk,
                                        diskSectors,
                                        chunk,
                                        offset,
                                        cur,
                                        runBytes,
                                    )
                            } catch (e: DiskException.SenseError) {
                                if (!e.isMediumError) {
                                    aborted = e
                                    break@batches
                                }
                                // Unreadable sector: the checkpoint value cannot be
                                // trusted, so fall through and rewrite it.
                            } catch (e: Exception) {
                                aborted = e
                                break@batches
                            }
                            if (matches) {
                                i += run
                                continue
                            }
                        }
                        // Attempt is recorded before the command, not after its return:
                        // UsbDisk.write splits one call into several SCSI commands, so a
                        // disconnect can land bytes and still throw. Such a partial
                        // low-level write must report Partial, never a clean Failed.
                        if (!wroteAny) {
                            wroteAny = true
                            operation.mutationAttempted = true
                        }
                        try {
                            disk.write(cur, ByteBuffer.wrap(chunk, offset, run * sectorSize))
                            map.markCopied(cur, run.toULong())
                        } catch (e: DiskException.SenseError) {
                            if (!e.isMediumError) {
                                aborted = e
                                break@batches
                            }
                            // A multi-sector command cannot attribute the medium error:
                            // retry sector by sector so only the culprit becomes FAILED.
                            if (run == 1) {
                                map.markFailed(cur, 1UL)
                            } else {
                                var j = 0
                                while (j < run) {
                                    if (!operation.isActive()) {
                                        aborted =
                                            ImageCancelledException("rescue restore cancelled")
                                        break@batches
                                    }
                                    val sub = cur + j.toULong()
                                    try {
                                        disk.write(
                                            sub,
                                            ByteBuffer.wrap(
                                                chunk,
                                                offset + j * sectorSize,
                                                sectorSize,
                                            ),
                                        )
                                        map.markCopied(sub, 1UL)
                                    } catch (inner: DiskException.SenseError) {
                                        if (!inner.isMediumError) {
                                            aborted = inner
                                            break@batches
                                        }
                                        map.markFailed(sub, 1UL)
                                    } catch (inner: DiskException) {
                                        aborted = inner
                                        break@batches
                                    } catch (inner: Exception) {
                                        aborted = inner
                                        break@batches
                                    }
                                    j++
                                }
                            }
                        } catch (e: DiskException) {
                            aborted = e
                            break@batches
                        } catch (e: Exception) {
                            aborted = e
                            break@batches
                        }
                        i += run
                    }
                    lba += i.toULong()
                    sinceCheckpoint += i.toULong()
                    operation.report((lba * sectorSize.toULong()).toLong())
                    if (have < wantBytes) {
                        val rem = have % sectorSize
                        aborted =
                            if (rem == 0) {
                                IllegalStateException(
                                    "rescue image ended at LBA $lba; map expects ${map.sectorCount} sectors",
                                )
                            } else {
                                IllegalStateException(
                                    "rescue image truncated mid-sector at LBA $lba ($rem of $sectorSize bytes)",
                                )
                            }
                        break
                    }
                    if (sinceCheckpoint >= checkpointEverySectors) {
                        try {
                            disk.sync()
                        } catch (syncErr: Exception) {
                            aborted = syncErr
                            break
                        }
                        checkpoint(map.snapshot())
                        sinceCheckpoint = 0UL
                    }
                }
                coveredSectors = lba
            }
        } catch (e: Exception) {
            // Anything escaping the loop is still an aborted run: never publish Completed.
            aborted = mergeAbort(aborted, e)
            throw e
        } finally {
            var syncOk = !wroteAny
            try {
                if (wroteAny) {
                    disk.sync()
                    syncOk = true
                }
            } catch (syncErr: Exception) {
                aborted = mergeAbort(aborted, syncErr)
                syncOk = false
            }
            // Compare the settled disk with a fresh read of the image (byte equality,
            // the RawWriter standard). This does not prove the source stayed immutable;
            // a concurrent modification is not guaranteed to be detected.
            if (syncOk &&
                aborted == null &&
                coveredSectors >= map.sectorCount &&
                map.failed.isEmpty() &&
                operation.isActive()
            ) {
                try {
                    verifyRestored(source, disk, expectedBytes, sectorSize, operation)
                } catch (e: Exception) {
                    aborted = mergeAbort(aborted, e)
                }
            }
            // Data-before-map: never publish COPIED past an unconfirmed sync.
            if (syncOk) {
                try {
                    checkpoint(map.snapshot())
                } catch (cp: Exception) {
                    aborted = mergeAbort(aborted, cp)
                }
            }
            if (operation.state == OperationState.Queued || operation.state == OperationState.Running) {
                when {
                    aborted is ImageCancelledException ||
                        (aborted == null && !operation.isActive()) -> {
                        operation.state = OperationState.Partial
                        operation.failureCause =
                            mergeAbort(
                                operation.failureCause,
                                aborted ?: ImageCancelledException("rescue restore cancelled"),
                            )
                    }
                    aborted != null -> {
                        // Writes may already have landed — Partial, never silent Failed-as-clean.
                        operation.state =
                            if (wroteAny) OperationState.Partial
                            else OperationState.Failed(aborted)
                        operation.failureCause = mergeAbort(operation.failureCause, aborted)
                    }
                    map.failed.isNotEmpty() || map.partial -> operation.state = OperationState.Partial
                    else -> {
                        operation.commitReached = true
                        operation.state = OperationState.Completed
                    }
                }
            }
        }
        if (aborted != null && operation.state is OperationState.Failed) {
            throw aborted
        }
        return map
    }

    /**
     * Sorted status schedule covering every sector of [map] exactly once.
     */
    private fun rescueSchedule(map: RescueMap): List<Pair<ULongRange, RescueStatus>> {
        val schedule = ArrayList<Pair<ULongRange, RescueStatus>>(3)
        for (r in map.copied) schedule += r to RescueStatus.COPIED
        for (r in map.failed) schedule += r to RescueStatus.FAILED
        for (r in map.nonTried) schedule += r to RescueStatus.NON_TRIED
        schedule.sortBy { it.first.first }
        return schedule
    }

    /**
     * Re-open the image and compare the whole restored region against the disk after
     * sync, mirroring [usb.image.RawWriter]'s verify pass. This proves byte equality
     * between the settled disk and one fresh read of the source; it does not prove
     * snapshot consistency across the operation, and a concurrent source modification
     * is not guaranteed to be detected. The source must not change during a restore.
     * Read/cancel failures propagate.
     */
    private fun verifyRestored(
        source: ImageSource,
        disk: UsbDisk,
        expectedBytes: Long,
        sectorSize: Int,
        operation: DiskOperation,
    ) {
        val chunkBytes = Diagnostics.SCAN_CHUNK_BYTES
        require(chunkBytes % sectorSize == 0) {
            "SCAN_CHUNK_BYTES must be a multiple of sectorSize"
        }
        val srcChunk = ByteArray(chunkBytes)
        val diskChunk = ByteArray(chunkBytes)
        source.open().use { input ->
            var offset = 0L
            var lba = 0UL
            while (offset < expectedBytes) {
                if (!operation.isActive()) {
                    throw ImageCancelledException("rescue verification cancelled after sync")
                }
                val want = minOf(chunkBytes.toLong(), expectedBytes - offset).toInt()
                val n = readFully(input, srcChunk, want)
                if (n < want) {
                    throw ImageVerifyException(
                        "restore verify source short at byte ${offset + n}: got $n of $want",
                    )
                }
                disk.read(lba, ByteBuffer.wrap(diskChunk, 0, want))
                var k = 0
                while (k < want) {
                    if (srcChunk[k] != diskChunk[k]) {
                        val abs = offset + k
                        throw ImageVerifyException(
                            "restore verification mismatch at byte $abs (LBA ${abs / sectorSize})",
                        )
                    }
                    k++
                }
                offset += want
                lba += (want / sectorSize).toULong()
            }
        }
    }

    /**
     * Read back [bytes] at [lba] and compare them with the image bytes at
     * [expectedOffset]. A checkpoint's COPIED range is skipped only on an exact match;
     * read failures propagate so the caller fails closed instead of trusting the map.
     */
    private fun diskRegionMatches(
        disk: UsbDisk,
        scratch: ByteArray,
        expected: ByteArray,
        expectedOffset: Int,
        lba: ULong,
        bytes: Int,
    ): Boolean {
        disk.read(lba, ByteBuffer.wrap(scratch, 0, bytes))
        var k = 0
        while (k < bytes) {
            if (scratch[k] != expected[expectedOffset + k]) return false
            k++
        }
        return true
    }

    internal fun mergeAbort(existing: Throwable?, next: Throwable): Throwable {
        if (existing == null) return next
        if (existing !== next) existing.addSuppressed(next)
        return existing
    }

    internal fun readFully(input: CountedInputStream, buffer: ByteArray, length: Int): Int {
        var off = 0
        var zeroReads = 0
        while (off < length) {
            val n = input.read(buffer, off, length - off)
            if (n < 0) return off
            if (n == 0) {
                // Providers may return 0 indefinitely; without this guard the verify loop hangs.
                if (++zeroReads >= ZERO_READ_LIMIT) {
                    throw IOException("stream made no progress during restore verify")
                }
                continue
            }
            zeroReads = 0
            off += n
        }
        return off
    }
}
