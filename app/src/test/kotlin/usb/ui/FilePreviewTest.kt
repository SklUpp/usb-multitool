package usb.ui

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FilePreviewTest {
    private fun state(size: ULong = 16UL) = AppUiState(
        filesScreen = FilesUiState(
            currentPath = "/docs",
            files = listOf(FileEntry("a.txt", isDirectory = false, sizeBytes = size)),
        )
    )

    @Test
    fun openingASmallFileRequestsPreviewBytes() {
        val result = UiReducer.reduce(state(), UiIntent.PreviewFile("a.txt"))
        val preview = result.state.filesScreen.filePreview!!
        assertEquals("/docs", preview.directory)
        assertEquals(
            listOf(UiEffect.ReadFilePreview("/docs", "a.txt")),
            result.effects,
        )
    }

    @Test
    fun largeOrDirectoryEntriesStayPropertiesOnly() {
        val large = UiReducer.reduce(state(FilePreviewTarget.PREVIEW_MAX_BYTES.toULong() + 1UL), UiIntent.PreviewFile("a.txt"))
        assertTrue(large.effects.isEmpty())
        val folder = UiReducer.reduce(
            state().copy(
                filesScreen = state().filesScreen.copy(
                    files = listOf(FileEntry("dir", isDirectory = true, sizeBytes = 0UL)),
                )
            ),
            UiIntent.PreviewFile("dir"),
        )
        assertTrue(folder.effects.isEmpty())
    }

    @Test
    fun bytesApplyOnlyToTheCurrentSheet() {
        val opened = UiReducer.reduce(state(), UiIntent.PreviewFile("a.txt")).state
        val applied = UiReducer.reduce(opened, UiIntent.SetFilePreviewBytes("a.txt", byteArrayOf(1, 2)))
        assertArrayEquals(byteArrayOf(1, 2), applied.state.filesScreen.filePreview!!.bytes)
        val stale = UiReducer.reduce(opened, UiIntent.SetFilePreviewBytes("other.txt", byteArrayOf(3)))
        assertNull(stale.state.filesScreen.filePreview!!.bytes)
    }

    @Test
    fun closingTheSheetDropsTheAnswer() {
        val closed = UiReducer.reduce(state(), UiIntent.PreviewFile(null)).state
        val applied = UiReducer.reduce(closed, UiIntent.SetFilePreviewBytes("a.txt", byteArrayOf(1)))
        assertNull(applied.state.filesScreen.filePreview)
    }
}
