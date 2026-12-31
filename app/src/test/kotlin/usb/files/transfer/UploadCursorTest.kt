package usb.files.transfer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Cursor math for resumable SAF→USB tree uploads (pure JVM). */
class UploadCursorTest {
    @Test
    fun beginsWithSiblingRoots() {
        val park = UploadParkState(listOf("a", "b"))
        assertEquals(UploadCursor(remainingRoots = listOf("a", "b")), park.snapshot())
    }

    @Test
    fun activeRootCarriesAncestorChainAndPendingChildren() {
        val park = UploadParkState(listOf("dir"))
        park.beginRoot("dir", "content://tree/dir")
        park.remainingRelative = listOf("x.bin", "y.bin")
        park.settle("x.bin")
        assertEquals(
            UploadCursor(
                remainingRoots = listOf("dir"),
                activeRoot = "dir",
                remainingRelative = listOf("y.bin"),
                ancestorUris = listOf("content://tree/dir"),
            ),
            park.snapshot(),
        )
    }

    @Test
    fun pendingKeepsUnresolvedSiblingSnapshot() {
        val park = UploadParkState(listOf("dir"))
        park.beginRoot("dir", "content://tree/dir")
        park.remainingChildren = listOf("b.bin", "c.bin")
        park.pending(listOf("b.bin"), listOf("content://tree/dir"))
        assertEquals(listOf("b.bin", "c.bin"), park.snapshot().remainingChildren)
    }

    @Test
    fun finishingRootAdvancesAndClearsInsideState() {
        val park = UploadParkState(listOf("dir", "next"))
        park.beginRoot("dir", "content://tree/dir")
        park.finishRoot()
        val snapshot = park.snapshot()
        assertEquals(listOf("next"), snapshot.remainingRoots)
        assertNull(snapshot.activeRoot)
        assertTrue(snapshot.remainingRelative.isEmpty())
        assertTrue(snapshot.ancestorUris.isEmpty())
    }

    @Test
    fun pendingRecordsPathAndAncestorsBeforeConflict() {
        val park = UploadParkState(listOf("dir"))
        park.activeRoot = "dir"
        park.pending(listOf("sub", "file.bin"), listOf("content://tree/dir"))
        assertEquals(
            UploadCursor(
                remainingRoots = listOf("dir"),
                activeRoot = "dir",
                remainingRelative = listOf("sub", "file.bin"),
                ancestorUris = listOf("content://tree/dir"),
            ),
            park.snapshot(),
        )
    }

    @Test
    fun snapshotDoesNotAliasMutableParkLists() {
        val roots = mutableListOf("dir", "next")
        val park = UploadParkState(roots)
        val relative = mutableListOf("b.bin")
        val children = mutableListOf("b.bin", "c.bin")
        val ancestors = mutableListOf("content://tree/dir")
        park.remainingRelative = relative
        park.remainingChildren = children
        park.ancestorUris = ancestors
        val snapshot = park.snapshot()
        // Mutating the lists handed to the park must not rewrite a published cursor.
        roots.removeAt(0)
        relative.clear()
        children.clear()
        ancestors.clear()
        assertEquals(
            UploadCursor(
                remainingRoots = listOf("dir", "next"),
                remainingRelative = listOf("b.bin"),
                remainingChildren = listOf("b.bin", "c.bin"),
                ancestorUris = listOf("content://tree/dir"),
            ),
            snapshot,
        )
    }

    @Test
    fun pendingDoesNotAliasCallerLists() {
        val park = UploadParkState(listOf("dir"))
        val path = mutableListOf("sub", "file.bin")
        val ancestors = mutableListOf("content://tree/dir")
        park.pending(path, ancestors)
        path.clear()
        ancestors.clear()
        val snapshot = park.snapshot()
        assertEquals(listOf("sub", "file.bin"), snapshot.remainingRelative)
        assertEquals(listOf("content://tree/dir"), snapshot.ancestorUris)
    }

    @Test
    fun nestedLevelChildrenSnapshotStaysAtItsOwnLevel() {
        val park = UploadParkState(listOf("dir"))
        park.beginRoot("dir", "content://tree/dir")
        val parentChildren = mutableListOf("sub", "z.bin")
        park.remainingChildren = parentChildren
        val parentSnapshot = park.snapshot()
        // Descending overwrites remainingChildren with the nested level; the
        // already-published parent snapshot must keep its own sibling list.
        val nestedChildren = mutableListOf("a.bin", "b.bin")
        park.remainingChildren = nestedChildren
        park.pending(listOf("sub", "a.bin"), listOf("content://tree/dir", "content://tree/sub"))
        val nestedSnapshot = park.snapshot()
        parentChildren.clear()
        nestedChildren.clear()
        assertEquals(listOf("sub", "z.bin"), parentSnapshot.remainingChildren)
        assertEquals(listOf("a.bin", "b.bin"), nestedSnapshot.remainingChildren)
    }

    @Test
    fun finishingRootClearsRemainingChildren() {
        val park = UploadParkState(listOf("dir", "next"))
        park.beginRoot("dir", "content://tree/dir")
        park.remainingChildren = listOf("deep.bin")
        park.finishRoot()
        val snapshot = park.snapshot()
        assertEquals(listOf("next"), snapshot.remainingRoots)
        assertTrue(snapshot.remainingChildren.isEmpty())
        // Entering the next root must not resurrect the previous root's children.
        park.beginRoot("next", "content://tree/next")
        assertTrue(park.snapshot().remainingChildren.isEmpty())
    }

    @Test
    fun settlingUnknownChildKeepsCursorStable() {
        val park = UploadParkState(listOf("dir"))
        park.beginRoot("dir", "content://tree/dir")
        park.remainingRelative = listOf("keep.bin")
        park.settle("other.bin")
        assertEquals(listOf("keep.bin"), park.snapshot().remainingRelative)
    }
}
