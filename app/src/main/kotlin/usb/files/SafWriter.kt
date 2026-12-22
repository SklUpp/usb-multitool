package usb.files

import android.content.ContentResolver
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicLong
import usb.saf.SafCleanupPolicy
import usb.saf.SafOpenPolicy
import usb.saf.SafOpenResult
import usb.operation.SizeMismatchException


class SafWriteException(
    val bytesWritten: Long,
    val cleanupNote: String,
    cause: Throwable,
) : Exception(cause)

/**
 * One-shot SAF destination writes for download operations:
 * [SafOpenPolicy.openDownload] (`wt`/`w`/stream), synced writes,
 * size validation, and empty-destination cleanup via [SafCleanupPolicy].
 * Held-handle writers stay on [usb.saf.SafSyncedOutput].
 */
class SafWriter(
    private val resolver: ContentResolver,
) {
    /** Streams into [destination], flushes/syncs, validates size, and removes an empty failure. */
    fun write(
        destination: Uri,
        expectedSize: Long,
        written: AtomicLong = AtomicLong(),
        writer: (OutputStream) -> Long,
    ): Long {
        var reportedSize: Long? = null
        try {
            val offset = writeSynced(destination, written) { stream -> writer(stream) }
            if (offset != expectedSize) {
                throw SizeMismatchException("download size mismatch: got $offset, expected $expectedSize")
            }
            reportedSize = OpenableSafHelpers.openableSizeBytes(resolver, destination)
            if (expectedSize > 0L && reportedSize != null && reportedSize < expectedSize) {
                throw SizeMismatchException(
                    "provider reports $reportedSize bytes at destination, expected $expectedSize",
                )
            }
            return offset
        } catch (failure: Throwable) {
            // Count real bytes even when the writer threw mid-stream: a partial write is not empty.
            val offset = written.get()
            val emptyDestination = SafCleanupPolicy.isEmptyDestination(
                offset = offset,
                reportedSize = reportedSize,
                hasData = destinationHasData(resolver, destination),
            )
            val deleted = emptyDestination && deleteDocument(resolver, destination, failure)
            throw SafWriteException(offset, SafCleanupPolicy.emptyDestinationNote(deleted), failure)
        }
    }

    /**
     * Opens [destination] via [SafOpenPolicy.openDownload].
     * Descriptor path flushes then `fd.sync`; stream fallback flushes only.
     * Counts bytes accepted by the stream into [written] and returns that count.
     */
    fun writeSynced(
        destination: Uri,
        written: AtomicLong = AtomicLong(),
        write: (OutputStream) -> Long,
    ): Long {
        when (val opened = SafOpenPolicy.openDownload(resolver, destination)) {
            is SafOpenResult.Stream -> {
                val counting = CountingOutputStream(opened.stream, written)
                try {
                    write(counting)
                    counting.flush()
                    return written.get()
                } finally {
                    counting.close()
                }
            }
            is SafOpenResult.Descriptor -> {
                val descriptor = opened.descriptor
                val stream = try {
                    ParcelFileDescriptor.AutoCloseOutputStream(descriptor)
                } catch (failure: Throwable) {
                    try {
                        descriptor.close()
                    } catch (closeFailure: Throwable) {
                        failure.addSuppressed(closeFailure)
                    }
                    throw failure
                }
                val counting = CountingOutputStream(stream, written)
                try {
                    write(counting)
                    counting.flush()
                    descriptor.fileDescriptor.sync()
                } catch (failure: Throwable) {
                    try {
                        counting.close()
                    } catch (closeFailure: Throwable) {
                        failure.addSuppressed(closeFailure)
                    }
                    throw failure
                }
                counting.close()
                return written.get()
            }
        }
    }
    companion object {
        /** Probe if provider destination can be opened and contains data. */
        fun destinationHasData(resolver: ContentResolver, destination: Uri): Boolean? =
            runCatching {
                resolver.openInputStream(destination)?.use { it.read() != -1 }
            }.getOrNull()

        /** Remove a destination document. Trust-boundary: provider may reject. */
        fun deleteDocument(
            resolver: ContentResolver,
            destination: Uri,
            failure: Throwable? = null,
        ): Boolean {
            val byDocuments = runCatching {
                DocumentsContract.deleteDocument(resolver, destination)
            }.also { res ->
                failure?.let { f -> res.exceptionOrNull()?.let(f::addSuppressed) }
            }.getOrDefault(false)
            if (byDocuments) return true
            return runCatching { resolver.delete(destination, null, null) }
                .also { res ->
                    failure?.let { f -> res.exceptionOrNull()?.let(f::addSuppressed) }
                }
                .getOrDefault(0) > 0
        }
    }
}

/** Counts bytes actually accepted by the delegate, including partial writes before a throw. */
private class CountingOutputStream(
    private val delegate: OutputStream,
    private val count: AtomicLong,
) : OutputStream() {
    override fun write(b: Int) {
        delegate.write(b)
        count.incrementAndGet()
    }

    override fun write(b: ByteArray, off: Int, len: Int) {
        delegate.write(b, off, len)
        count.addAndGet(len.toLong())
    }

    override fun flush() = delegate.flush()

    override fun close() = delegate.close()
}
