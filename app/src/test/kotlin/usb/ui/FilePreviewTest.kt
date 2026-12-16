package usb.ui

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FilePreviewTest {
    private fun state(
        size: ULong = 16UL,
        path: String = "/docs",
        name: String = "a.txt",
    ) = AppUiState(
        filesScreen = FilesUiState(
            currentPath = path,
            files = listOf(FileEntry(name, isDirectory = false, sizeBytes = size)),
        )
    )

    private fun openPreview(
        state: AppUiState,
        name: String = "a.txt",
    ): Pair<AppUiState, UiEffect.ReadFilePreview> {
        val result = UiReducer.reduce(state, UiIntent.PreviewFile(name))
        return result.state to (result.effects.single() as UiEffect.ReadFilePreview)
    }

    private fun answer(effect: UiEffect.ReadFilePreview, bytes: ByteArray) =
        UiIntent.SetFilePreviewBytes(effect.generation, effect.path, effect.name, bytes)

    @Test
    fun openingASmallFileRequestsPreviewBytes() {
        val result = UiReducer.reduce(state(), UiIntent.PreviewFile("a.txt"))
        val preview = result.state.filesScreen.filePreview!!
        assertEquals("/docs", preview.directory)
        assertEquals(1L, result.state.filesScreen.filePreviewGeneration)
        assertEquals(
            listOf(UiEffect.ReadFilePreview(1L, "/docs", "a.txt")),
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
    fun currentResultIsAccepted() {
        val (opened, effect) = openPreview(state())
        val applied = UiReducer.reduce(opened, answer(effect, byteArrayOf(1, 2)))
        assertArrayEquals(byteArrayOf(1, 2), applied.state.filesScreen.filePreview!!.bytes)
    }

    @Test
    fun staleResultFromDifferentDirectoryOrNameIsIgnored() {
        val (opened, effect) = openPreview(state())
        val wrongPath = UiReducer.reduce(
            opened,
            UiIntent.SetFilePreviewBytes(effect.generation, "/other", "a.txt", byteArrayOf(3)),
        )
        assertNull(wrongPath.state.filesScreen.filePreview!!.bytes)
        val wrongName = UiReducer.reduce(
            opened,
            UiIntent.SetFilePreviewBytes(effect.generation, "/docs", "other.txt", byteArrayOf(4)),
        )
        assertNull(wrongName.state.filesScreen.filePreview!!.bytes)
    }

    @Test
    fun staleResultFromAnotherDirectoryWithSameNameIsIgnored() {
        val (firstOpened, firstEffect) = openPreview(state(path = "/dir1", name = "notes.txt"), "notes.txt")
        val (secondOpened, secondEffect) = openPreview(
            firstOpened.copy(
                filesScreen = firstOpened.filesScreen.copy(currentPath = "/dir2"),
            ),
            "notes.txt",
        )
        assertEquals("/dir2", secondEffect.path)
        val stale = UiReducer.reduce(secondOpened, answer(firstEffect, byteArrayOf(1)))
        assertNull(stale.state.filesScreen.filePreview!!.bytes)
        val fresh = UiReducer.reduce(stale.state, answer(secondEffect, byteArrayOf(2)))
        assertArrayEquals(byteArrayOf(2), fresh.state.filesScreen.filePreview!!.bytes)
    }

    @Test
    fun staleGenerationFromSamePathIsIgnored() {
        val (firstOpened, firstEffect) = openPreview(state())
        val (secondOpened, secondEffect) = openPreview(firstOpened)
        assertTrue(secondEffect.generation > firstEffect.generation)
        val stale = UiReducer.reduce(secondOpened, answer(firstEffect, byteArrayOf(1)))
        assertNull(stale.state.filesScreen.filePreview!!.bytes)
        val fresh = UiReducer.reduce(stale.state, answer(secondEffect, byteArrayOf(2)))
        assertArrayEquals(byteArrayOf(2), fresh.state.filesScreen.filePreview!!.bytes)
    }

    @Test
    fun closingTheSheetDropsTheAnswer() {
        val (opened, effect) = openPreview(state())
        val closed = UiReducer.reduce(opened, UiIntent.PreviewFile(null)).state
        assertTrue(closed.filesScreen.filePreviewGeneration > opened.filesScreen.filePreviewGeneration)
        val applied = UiReducer.reduce(closed, answer(effect, byteArrayOf(1)))
        assertNull(applied.state.filesScreen.filePreview)
    }
}
