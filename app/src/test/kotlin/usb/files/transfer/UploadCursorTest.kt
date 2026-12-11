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
    fun settlingUnknownChildKeepsCursorStable() {
        val park = UploadParkState(listOf("dir"))
        park.beginRoot("dir", "content://tree/dir")
        park.remainingRelative = listOf("keep.bin")
        park.settle("other.bin")
        assertEquals(listOf("keep.bin"), park.snapshot().remainingRelative)
    }
}
