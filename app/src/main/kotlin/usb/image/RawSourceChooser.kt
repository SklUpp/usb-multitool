package usb.image

import java.util.Locale
import java.util.PriorityQueue
import kotlinx.coroutines.CancellationException
import usb.fs.UsbFsVolume

/**
 * One regular file on the mounted source volume. No extension or MIME filter:
 * a raw image may legitimately be called anything.
 */
data class RawSourceFile(
    val path: String,
    val name: String,
    val sizeBytes: Long,
)

/**
 * Bounded, read-only scan of a mounted volume for raw-write sources.
 *
 * The scan is deliberately finite: [maxDepth] and [maxEntries] cap how long an
 * unexpected volume can hold the USB lock. [truncated] says the cap was hit, so the
 * caller can tell the user to pick through the Files tab instead of silently hiding files.
 * Unreadable subdirectories do not abort the whole listing; their paths are returned in
 * [unreadable] so the caller can surface a real diagnostic. The root listing still throws.
 */
object RawSourceChooser {
    data class Listing(
        val candidates: List<RawSourceFile>,
        val truncated: Boolean,
        val unreadable: List<String>,
    )

    fun list(
        volume: UsbFsVolume,
        root: String = "/",
        maxEntries: Int = 1000,
        maxDepth: Int = 4,
        isActive: () -> Boolean = { true },
    ): Listing {
        require(maxEntries > 0) { "maxEntries must be positive" }
        require(maxDepth >= 0) { "maxDepth must not be negative" }
        val found = ArrayList<RawSourceFile>()
        val unreadable = ArrayList<String>()
        var truncated = false
        var entryLimitReached = false
        var visited = 0

        fun walk(dir: String, depth: Int) {
            if (entryLimitReached) return
            checkActive(isActive)
            if (visited >= maxEntries) {
                truncated = true
                return
            }
            val entries =
                if (depth == 0 || dir == root) {
                    volume.list(dir)
                } else {
                    try {
                        volume.list(dir)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Throwable) {
                        unreadable.add("$dir: ${failure.message ?: failure.javaClass.simpleName}")
                        return
                    }
                }
            // Deterministic traversal: directories first, then files, both by name.
            // Drop dot entries before the budget so they never consume a selection slot.
            // Keep the smallest [remaining] entries in an O(maxEntries) max-heap: the
            // chosen set matches sorting the full filtered directory, independent of
            // the filesystem's list order, and huge listings never get fully sorted.
            val comparator =
                compareByDescending<usb.fs.UsbFsDirEntry> { it.isDirectory }
                    .thenBy { it.name.lowercase(Locale.ROOT) }
                    .thenBy { it.name }
            val remaining = maxEntries - visited
            val candidates = entries.asSequence().filter { it.name != "." && it.name != ".." }
            val visible =
                if (candidates.count() <= remaining) {
                    candidates.toList()
                } else {
                    truncated = true
                    val keep = PriorityQueue(remaining, comparator.reversed())
                    for (entry in candidates) {
                        if (keep.size < remaining) {
                            keep.add(entry)
                        } else if (comparator.compare(entry, keep.peek()) < 0) {
                            keep.poll()
                            keep.add(entry)
                        }
                    }
                    keep.toList()
                }
            for (entry in visible.sortedWith(comparator)) {
                checkActive(isActive)
                if (visited >= maxEntries) {
                    entryLimitReached = true
                    truncated = true
                    return
                }
                visited++
                val path = join(dir, entry.name)
                if (entry.isDirectory) {
                    if (depth < maxDepth) {
                        walk(path, depth + 1)
                    } else {
                        truncated = true
                    }
                    continue
                }
                found.add(RawSourceFile(path = path, name = entry.name, sizeBytes = entry.size.coerceAtLeast(0L)))
            }
        }

        walk(root, 0)
        return Listing(
            // Full-path order is case-sensitive so "README" sorts before "archive"
            // (ASCII 'R' < 'a'). Walk order still uses lowercase names for stability.
            candidates = found.sortedBy { it.path },
            truncated = truncated,
            unreadable = unreadable,
        )
    }

    private fun checkActive(isActive: () -> Boolean) {
        if (!isActive()) throw CancellationException("raw source listing cancelled")
    }

    private fun join(dir: String, name: String): String =
        if (dir == "/" || dir.isEmpty()) "/$name" else "$dir/$name"
}
