package usb.files.transfer

import android.content.ContentResolver
import android.net.Uri
import java.io.IOException
import kotlinx.coroutines.CancellationException
import usb.files.BatchSafFolder
import usb.files.FilesOperationPolicy
import usb.files.OpenableSafHelpers
import usb.fs.UsbFsDirEntry
import usb.fs.UsbFsVolume
import usb.image.MeasurementHandle
import usb.operation.DiskOperation
import usb.saf.SafBackupFolder
import usb.saf.SafDocument
import usb.operation.SizeMismatchException


/** Single-file and tree upload into a USB volume. */
object UploadService {
    /** Refuse hostile/self-referential SAF trees before recursing without bound. */
    private const val MAX_SAF_TREE_DEPTH = 64

    fun upload(
        resolver: ContentResolver,
        uri: Uri,
        target: String,
        volume: UsbFsVolume,
        operation: DiskOperation,
        chunkBytes: Int,
        onCleanupFailure: (Throwable) -> Unit = {},
        /**
         * New uploads land in a deterministic `.name.part` sibling and are renamed to
         * [target] only after the stream is complete (ADR-003 decision 4). Replacement
         * uploads already stage through `t`/`b` siblings, so they pass `false`.
         */
        atomicNewUpload: Boolean = true,
        /**
         * True only when resuming this exact target: an existing `.name.part` is then
         * this engine's interrupted marker and may be reclaimed. Fresh uploads fail
         * closed, because `.name.part` is a legal user file name.
         */
        reclaimStalePart: Boolean = false,
        /** User-visible name shown while [target] (or a short staging sibling for a long
         *  name) is being written; replacement uploads pass the real target name. */
        displayName: String? = null,
    ) {
        // Allocate/validate the staging name before taking an admission slot: the
        // fallback allocator probes the volume (stat/list) and may fail.
        val partTarget =
            if (atomicNewUpload) uploadPartSibling(volume, target) else target
        // Providers often report 0 for documents whose size is not known yet. A real
        // empty file still works through the unknown-size path (stream ends at once).
        val expected = OpenableSafHelpers.openableSizeBytes(resolver, uri)?.takeIf { it > 0L }
        val handle = MeasurementHandle()
        val cancelSource: () -> Unit = { handle.cancel() }
        operation.onInactive(cancelSource)
        var partOwned = false
        var source: java.io.InputStream? = null
        var primary: Throwable? = null
        try {
            if (!handle.isActive()) throw CancellationException("Upload cancelled")
            if (atomicNewUpload) {
                require(volume.statOrNull(target) == null) {
                    FilesOperationPolicy.duplicateMessage(target)
                }
                if (reclaimStalePart) {
                    // The cursor says this exact target was in flight: an existing
                    // deterministic sibling is our interrupted marker and is disposable.
                    removeStaleUploadPart(volume, partTarget)
                } else {
                    // `.name.part` is a legal user file; a fresh upload must never
                    // delete it. Fail closed with the normal duplicate-name message.
                    require(volume.statOrNull(partTarget) == null) {
                        FilesOperationPolicy.duplicateMessage(partTarget)
                    }
                }
            }
            source = resolver.openInputStream(uri) ?: error("cannot open $uri for reading")
            handle.attach(source)
            upload(
                source,
                partTarget,
                volume,
                operation,
                chunkBytes,
                expected,
                onCleanupFailure,
                displayName = displayName ?: target.substringAfterLast('/'),
            )
            if (atomicNewUpload) {
                partOwned = true
                if (!handle.isActive()) throw CancellationException("Upload cancelled")
                if (volume.statOrNull(target) != null) {
                    throw IOException(FilesOperationPolicy.duplicateMessage(target))
                }
                volume.rename(partTarget, target)
                partOwned = false
            }
        } catch (failure: Throwable) {
            if (partOwned) {
                runCatching {
                    if (volume.statOrNull(partTarget) != null) volume.delete(partTarget)
                }.onFailure { cleanup ->
                    failure.addSuppressed(cleanup)
                    onCleanupFailure(cleanup)
                }
            }
            primary = failure
            throw failure
        } finally {
            operation.removeInactiveListener(cancelSource)
            try {
                source?.let(handle::releaseOrThrow)
            } catch (closeFailure: Throwable) {
                // A close failure after a complete upload must not turn a committed
                // file into a reported failure; keep it only as a diagnostic.
                val current = primary
                if (current == null) {
                    onCleanupFailure(closeFailure)
                } else if (closeFailure !== current) {
                    current.addSuppressed(closeFailure)
                }
            } finally {
                handle.abandon()
            }
        }
    }

    internal fun upload(
        input: java.io.InputStream,
        target: String,
        volume: UsbFsVolume,
        operation: DiskOperation,
        chunkBytes: Int,
        knownSizeBytes: Long? = null,
        onCleanupFailure: (Throwable) -> Unit = {},
        targetAlreadyOwned: Boolean = false,
        /** Final user-visible name when [target] is a staging sibling. */
        displayName: String? = null,
    ) {
        if (!targetAlreadyOwned) {
            require(volume.statOrNull(target) == null) { FilesOperationPolicy.duplicateMessage(target) }
        }
        OpenableSafHelpers.requireFreeSpaceBeforeWrite(volume, knownSizeBytes)
        val plannedTotal = knownSizeBytes?.takeIf { it >= 0L } ?: -1L
        operation.beginCurrentFile(plannedTotal, displayName ?: target.substringAfterLast('/'))
        val buffer = ByteArray(chunkBytes)
        var offset = 0L
        var created = targetAlreadyOwned
        try {
            while (true) {
                if (!operation.isActive()) throw CancellationException("Upload cancelled")
                val read = input.read(buffer)
                if (!operation.isActive()) throw CancellationException("Upload cancelled")
                if (read <= 0) break
                if (plannedTotal >= 0L && offset + read > plannedTotal) {
                    throw SizeMismatchException(
                        "upload size mismatch: expected $plannedTotal bytes, stream exceeded it",
                    )
                }
                val data = if (read == buffer.size) buffer else buffer.copyOf(read)
                val firstWrite = !created
                val planned = if (plannedTotal >= 0L) maxOf(plannedTotal, offset + data.size.toLong())
                else offset + data.size.toLong()
                operation.mutationAttempted = true
                volume.write(target, data, offset = offset, create = firstWrite, plannedTotalSize = planned, exclusiveCreate = firstWrite)
                if (firstWrite) created = true
                offset += read
                operation.report(offset)
            }
            if (plannedTotal >= 0L && offset != plannedTotal) {
                throw SizeMismatchException(
                    "upload size mismatch: expected $plannedTotal bytes, got $offset",
                )
            }
            if (!created) {
                operation.mutationAttempted = true
                volume.write(
                    target,
                    ByteArray(0),
                    create = true,
                    plannedTotalSize = if (plannedTotal >= 0L) plannedTotal else 0L,
                    exclusiveCreate = true,
                )
                created = true
            }
            if (!operation.isActive()) throw CancellationException("Upload cancelled")
            volume.sync()
        } catch (failure: Throwable) {
            if (created && !targetAlreadyOwned && failure !is usb.fs.FileExistsException &&
                failure.message?.contains("already exists", ignoreCase = true) != true
            ) {
                try {
                    if (volume.statOrNull(target) != null) {
                        runCatching { volume.delete(target); volume.sync() }
                            .onFailure { cleanup -> failure.addSuppressed(cleanup); onCleanupFailure(cleanup) }
                    }
                } catch (cleanupStat: Throwable) {
                    failure.addSuppressed(cleanupStat)
                    onCleanupFailure(cleanupStat)
                }
            }
            throw failure
        }
    }


    /** Conservative per-component name cap (FAT/exFAT/NTFS/ext all allow 255). */
    private const val MAX_PART_NAME_UNITS = 255

    /**
     * Deterministic sibling that marks an in-progress new upload of [target]:
     * `/dir/name` → `/dir/.name.part`. When the derived name would exceed the
     * conservative 255-unit cap (FAT/exFAT/NTFS/ext), fall back to a collision-free
     * short allocator name. Ownership rule: only a resume attempt may reclaim an
     * existing deterministic marker; fresh uploads fail closed instead of deleting a
     * legal user file named `.name.part`.
     */
    internal fun uploadPartSibling(volume: UsbFsVolume, target: String): String {
        val normalized = FilesOperationPolicy.normalizeVolumePathExact(target)
        val name = normalized.substringAfterLast('/')
        require(normalized != "/" && name.isNotEmpty()) { "invalid upload target \"$target\"" }
        val parent = parentOf(normalized)
        val partName = ".$name.part"
        if (partName.length > MAX_PART_NAME_UNITS ||
            partName.toByteArray(Charsets.UTF_8).size > MAX_PART_NAME_UNITS
        ) {
            return uniqueUploadSibling(volume, parent, "p")
        }
        return if (parent == "/") "/$partName" else "$parent/$partName"
    }

    /** Delete an interrupted upload marker before reusing its deterministic name. */
    internal fun removeStaleUploadPart(volume: UsbFsVolume, partTarget: String) {
        if (volume.statOrNull(partTarget) != null) volume.delete(partTarget)
    }

    internal fun uniqueUploadSibling(volume: UsbFsVolume, parent: String, kind: String): String {
        val base = if (parent.isEmpty() || parent == "/") "/" else parent
        val nonce = "${System.currentTimeMillis().toString(36)}-${System.nanoTime().toString(36)}"
        fun path(suffix: String): String {
            val name = ".up-$kind-$nonce$suffix"
            return if (base == "/") "/$name" else "$base/$name"
        }
        var candidate = path("")
        var n = 0
        while (pathOccupied(volume, candidate)) {
            if (++n > 16) throw IOException("cannot allocate temporary upload name under $base")
            candidate = path("-$n")
        }
        return candidate
    }

    /** Case-insensitive occupancy; true for file or directory. */
    internal fun pathOccupied(volume: UsbFsVolume, path: String): Boolean {
        if (volume.statOrNull(path) != null) return true
        val name = path.substringAfterLast('/')
        val parent = parentOf(path)
        return volume.list(parent).any { it.name.equals(name, ignoreCase = true) }
    }

    internal fun parentOf(path: String): String {
        val normalized = FilesOperationPolicy.normalizeVolumePathExact(path)
        if (normalized == "/") return "/"
        val cut = normalized.lastIndexOf('/')
        return if (cut <= 0) "/" else normalized.substring(0, cut)
    }

    /**
     * Stream a replacement into an operation-owned temp, then swap through a backup.
     * Original survives open/read/space/cancel failures; the temp is removed on failure.
     */
    internal fun replaceUploadedFile(
        resolver: ContentResolver,
        uri: Uri,
        target: String,
        volume: UsbFsVolume,
        operation: DiskOperation,
        chunkBytes: Int,
        onCleanupFailure: (Throwable) -> Unit,
    ) {
        val parent = parentOf(target)
        val temp = uniqueUploadSibling(volume, parent, "t")
        val backup = uniqueUploadSibling(volume, parent, "b")
        val mutationBefore = operation.mutationAttempted
        var tempOwned = false
        var backedUp = false
        var moved = false
        try {
            upload(
                resolver = resolver,
                uri = uri,
                target = temp,
                volume = volume,
                operation = operation,
                chunkBytes = chunkBytes,
                onCleanupFailure = onCleanupFailure,
                // Replacements already own a `t` staging sibling; keep the old direct
                // write contract instead of nesting a `.part` inside the `t` temp.
                atomicNewUpload = false,
                // The stream writes the `.up-t-…` temp; progress must show the real
                // (possibly long) target name, not the staging sibling.
                displayName = target.substringAfterLast('/'),
            )
            tempOwned = true
            if (!operation.isActive()) throw CancellationException("Upload cancelled")
            // No sync here: upload() already synced the completed temp before returning.
            if (volume.statOrNull(target) != null) {
                volume.rename(target, backup)
                backedUp = true
                volume.sync()
                if (!operation.isActive()) throw CancellationException("Upload cancelled")
            }
            volume.rename(temp, target)
            moved = true
            tempOwned = false
            volume.sync()
        } catch (failure: Throwable) {
            if (moved) runCatching { volume.delete(target) }.onFailure { failure.addSuppressed(it) }
            if (backedUp) runCatching { volume.rename(backup, target) }.onFailure { failure.addSuppressed(it) }
            if (tempOwned) {
                runCatching {
                    if (volume.statOrNull(temp) != null) volume.delete(temp)
                }.onFailure { cleanup -> failure.addSuppressed(cleanup); onCleanupFailure(cleanup) }
            }
            var cleanupSynced = true
            runCatching { volume.sync() }.onFailure {
                failure.addSuppressed(it)
                cleanupSynced = false
            }
            if (!moved && !backedUp && cleanupSynced &&
                runCatching { volume.statOrNull(temp) == null }.getOrDefault(false)
            ) {
                // The temp is gone and the original was never renamed: no user-visible
                // mutation remains, so an earlier batch failure is not made Partial here.
                operation.mutationAttempted = mutationBefore
            }
            throw failure
        }
        if (backedUp) {
            try {
                volume.delete(backup)
                volume.sync()
            } catch (failure: Throwable) {
                onCleanupFailure(failure)
                throw IOException("replacement committed but old backup cleanup failed", failure)
            }
        }
    }

    /**
     * Upload SAF tree roots into USB [destDir]. Empty USB directories are reused;
     * nonempty USB directories are fail-closed. ReplaceFile is file-only.
     */
    fun uploadTree(
        resolver: ContentResolver,
        sources: List<SafDocument>,
        sourceTree: SafBackupFolder,
        destDir: String,
        volume: UsbFsVolume,
        operation: DiskOperation,
        chunkBytes: Int,
        conflict: (TransferConflict) -> TransferDecision,
        onCleanupFailure: (Throwable) -> Unit = {},
        onProgress: ((String) -> Unit)? = null,
        resume: UploadCursor? = null,
        onCursor: (UploadCursor) -> Unit = {},
    ) {
        uploadTree(
            resolver = resolver,
            sources = sources,
            sourceTree = BatchSafFolder.of(sourceTree),
            destDir = destDir,
            volume = volume,
            operation = operation,
            chunkBytes = chunkBytes,
            conflict = conflict,
            onCleanupFailure = onCleanupFailure,
            onProgress = onProgress,
            resume = resume,
            onCursor = onCursor,
        )
    }

    internal fun uploadTree(
        resolver: ContentResolver,
        sources: List<SafDocument>,
        sourceTree: BatchSafFolder,
        destDir: String,
        volume: UsbFsVolume,
        operation: DiskOperation,
        chunkBytes: Int,
        conflict: (TransferConflict) -> TransferDecision,
        onCleanupFailure: (Throwable) -> Unit = {},
        onProgress: ((String) -> Unit)? = null,
        resume: UploadCursor? = null,
        onCursor: (UploadCursor) -> Unit = {},
    ) {
        val parent = FilesOperationPolicy.normalizeVolumePathExact(destDir)
        val park = UploadParkState(
            remainingRoots = resume?.remainingRoots ?: sources.map { it.name },
            activeRoot = resume?.activeRoot,
            remainingRelative = resume?.remainingRelative.orEmpty(),
            ancestorUris = resume?.ancestorUris.orEmpty(),
        )
        val startIndex = resume?.activeRoot
            ?.let { active -> sources.indexOfFirst { it.name == active } }
            ?.takeIf { it >= 0 }
            ?: 0
        var resumePath: List<String>? =
            resume?.remainingRelative?.takeIf { resume.activeRoot != null && it.isNotEmpty() }
        val resumeRemainingChildren =
            resume?.remainingChildren?.takeIf { !it.isEmpty() && resumePath != null }
        try {
            for (source in sources.drop(startIndex)) {
                if (!operation.isActive()) throw CancellationException("Upload cancelled")
                val name = FilesOperationPolicy.requireChildName(source.name, parent)
                uploadSafNode(
                    resolver = resolver,
                    source = source,
                    sourceTree = sourceTree,
                    destPath = FilesOperationPolicy.resolveInsideTree(parent, name),
                    volume = volume,
                    operation = operation,
                    chunkBytes = chunkBytes,
                    conflict = conflict,
                    onCleanupFailure = onCleanupFailure,
                    onProgress = onProgress,
                    relativePath = emptyList(),
                    resumePath = resumePath,
                    resumeRemainingChildren = resumeRemainingChildren,
                    resumeTarget = resumePath?.isNotEmpty() == true,
                    park = park,
                    onCursor = onCursor,
                    topRoot = source.name,
                )
                resumePath = null
                park.finishRoot()
            }
            if (operation.mutationAttempted) volume.sync()
        } catch (failure: Throwable) {
            if (operation.mutationAttempted) {
                runCatching { volume.sync() }.onFailure { failure.addSuppressed(it) }
            }
            TransferSupport.markPartialIfMutated(operation, failure)
            throw failure
        }
    }

    internal fun uploadSafNode(
        resolver: ContentResolver,
        source: SafDocument,
        sourceTree: BatchSafFolder,
        destPath: String,
        volume: UsbFsVolume,
        operation: DiskOperation,
        chunkBytes: Int,
        conflict: (TransferConflict) -> TransferDecision,
        onCleanupFailure: (Throwable) -> Unit,
        onProgress: ((String) -> Unit)?,
        visited: MutableSet<String> = mutableSetOf(),
        depth: Int = 0,
        relativePath: List<String> = emptyList(),
        resumePath: List<String>? = null,
        resumeRemainingChildren: List<String>? = null,
        /** True only for the node the resume cursor parked on (may own a `.part`). */
        resumeTarget: Boolean = false,
        park: UploadParkState? = null,
        onCursor: (UploadCursor) -> Unit = {},
        topRoot: String? = null,
    ) {
        require(depth < MAX_SAF_TREE_DEPTH) {
            "SAF upload deeper than $MAX_SAF_TREE_DEPTH at $destPath"
        }
        if (!operation.isActive()) throw CancellationException("Upload cancelled")
        val name = FilesOperationPolicy.requireChildName(
            destPath.trim('/').substringAfterLast('/'),
            destPath,
        )
        val existing = volume.statOrNull(destPath)
        park?.let { state ->
            state.activeRoot = topRoot
            state.pending(relativePath, visited.toList())
            onCursor(state.snapshot())
        }
        if (source.isDirectory) {
            // On resume this directory was created by this batch: reuse it instead of
            // asking again about a now-nonempty destination.
            val destDirReady = if (resumePath != null && existing?.isDirectory == true) {
                destPath
            } else resolveUploadDirectory(
                destPath = destPath,
                name = name,
                existing = existing,
                volume = volume,
                operation = operation,
                conflict = conflict,
            ) ?: return
            // Track only the current recursion path: one directory may legitimately appear
            // under several parents, while a self/ancestor reference is a real cycle.
            val dirKey = source.uri.toString()
            require(visited.add(dirKey)) { "SAF upload cycle at ${source.uri}" }
            try {
                val children = sourceTree.listChildren(source.uri)
                val pendingName = resumePath?.firstOrNull()
                // Provider listings have no order guarantee: when resuming at the level that
                // parked, only names recorded in the cursor are still outstanding.
                val pendingIsDirect = pendingName != null && resumePath?.size == 1
                val ordered = if (pendingIsDirect && !resumeRemainingChildren.isNullOrEmpty()) {
                    children.filter { it.name in resumeRemainingChildren }
                } else {
                    children
                }
                val startAt = if (pendingName != null && !pendingIsDirect) {
                    ordered.indexOfFirst { it.name == pendingName }.takeIf { it >= 0 } ?: 0
                } else {
                    0
                }
                for ((index, child) in ordered.withIndex().drop(startAt)) {
                    if (!operation.isActive()) throw CancellationException("Upload cancelled")
                    val childName = FilesOperationPolicy.requireChildName(child.name, destDirReady)
                    val childResume = if (child.name == pendingName) {
                        resumePath?.drop(1)?.takeIf { it.isNotEmpty() }
                    } else {
                        null
                    }
                    park?.remainingChildren = ordered.drop(index).map { it.name }
                    uploadSafNode(
                        resolver = resolver,
                        source = child,
                        sourceTree = sourceTree,
                        destPath = FilesOperationPolicy.resolveInsideTree(destDirReady, childName),
                        volume = volume,
                        operation = operation,
                        chunkBytes = chunkBytes,
                        conflict = conflict,
                        onCleanupFailure = onCleanupFailure,
                        onProgress = onProgress,
                        visited = visited,
                        depth = depth + 1,
                        relativePath = relativePath + childName,
                        resumePath = childResume,
                        resumeRemainingChildren = resumeRemainingChildren,
                        resumeTarget = child.name == pendingName,
                        park = park,
                        onCursor = onCursor,
                        topRoot = topRoot,
                    )
                }
                onProgress?.invoke(destPath)
            } finally {
                visited.remove(dirKey)
            }
            return
        }
        if (!resolveUploadFile(
                destPath = destPath,
                name = name,
                existing = existing,
                volume = volume,
                operation = operation,
                conflict = conflict,
            )
        ) {
            return
        }
        onProgress?.invoke(destPath)
        if (existing != null && !existing.isDirectory) {
            replaceUploadedFile(
                resolver = resolver,
                uri = source.uri,
                target = destPath,
                volume = volume,
                operation = operation,
                chunkBytes = chunkBytes,
                onCleanupFailure = onCleanupFailure,
            )
        } else {
            upload(
                resolver = resolver,
                uri = source.uri,
                target = destPath,
                volume = volume,
                operation = operation,
                chunkBytes = chunkBytes,
                onCleanupFailure = onCleanupFailure,
                // Only the node the cursor parked on may reclaim its marker.
                reclaimStalePart = resumeTarget,
            )
        }
    }

    internal fun resolveUploadDirectory(
        destPath: String,
        name: String,
        existing: UsbFsDirEntry?,
        volume: UsbFsVolume,
        operation: DiskOperation,
        conflict: (TransferConflict) -> TransferDecision,
    ): String? {
        if (existing == null) {
            operation.mutationAttempted = true
            volume.mkdir(destPath)
            return destPath
        }
        if (!existing.isDirectory) {
            when (
                TransferSupport.decideConflict(
                    TransferConflict(pathLabel = destPath, name = name, isDirectory = false),
                    conflict,
                )
            ) {
                TransferDecision.Skip -> return null
                TransferDecision.Cancel -> throw CancellationException("Upload cancelled")
                TransferDecision.ReplaceFile ->
                    throw IOException("Cannot safely replace file \"$destPath\" with a directory")
            }
        }

        val children = volume.list(destPath)
        if (children.isEmpty()) {
            return destPath
        }
        when (
            TransferSupport.decideConflict(
                TransferConflict(
                    pathLabel = destPath,
                    name = name,
                    isDirectory = true,
                    destinationEmpty = false,
                ),
                conflict,
            )
        ) {
            TransferDecision.Skip -> return null
            TransferDecision.Cancel -> throw CancellationException("Upload cancelled")
            TransferDecision.ReplaceFile ->
                throw IOException(FilesOperationPolicy.nonemptyDirectoryRefuseMessage(destPath))
        }
    }

    internal fun resolveUploadFile(
        destPath: String,
        name: String,
        existing: UsbFsDirEntry?,
        volume: UsbFsVolume,
        operation: DiskOperation,
        conflict: (TransferConflict) -> TransferDecision,
    ): Boolean {
        if (existing == null) return true
        if (existing.isDirectory) {
            val empty = volume.list(destPath).isEmpty()
            when (
                TransferSupport.decideConflict(
                    TransferConflict(
                        pathLabel = destPath,
                        name = name,
                        isDirectory = true,
                        destinationEmpty = empty,
                    ),
                    conflict,
                )
            ) {
                TransferDecision.Skip -> return false
                TransferDecision.Cancel -> throw CancellationException("Upload cancelled")
                TransferDecision.ReplaceFile ->
                    throw IOException(
                        if (empty) {
                            "Cannot replace directory \"$destPath\" with a file"
                        } else {
                            FilesOperationPolicy.nonemptyDirectoryRefuseMessage(destPath)
                        },
                    )
            }
        }
        when (
            TransferSupport.decideConflict(
                TransferConflict(pathLabel = destPath, name = name, isDirectory = false),
                conflict,
            )
        ) {
            TransferDecision.Skip -> return false
            TransferDecision.Cancel -> throw CancellationException("Upload cancelled")
            TransferDecision.ReplaceFile -> return true
        }
    }

}
