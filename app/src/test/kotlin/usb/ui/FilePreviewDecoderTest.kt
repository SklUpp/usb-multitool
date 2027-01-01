package usb.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FilePreviewDecoderTest {
    @Test
    fun asciiTextDecodesIncludingAllowedWhitespace() {
        val input = "hello\tworld\r\nnext line"
        assertEquals(input, FilePreviewDecoder.decodeText(input.toByteArray(Charsets.UTF_8)))
    }

    @Test
    fun cyrillicUtf8DecodesAsText() {
        val input = "Привет, мир! файл.txt"
        assertEquals(input, FilePreviewDecoder.decodeText(input.toByteArray(Charsets.UTF_8)))
    }

    @Test
    fun optionalUtf8BomIsStripped() {
        val bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
        val text = "Привет".toByteArray(Charsets.UTF_8)
        assertEquals("Привет", FilePreviewDecoder.decodeText(bom + text))
        assertEquals("", FilePreviewDecoder.decodeText(bom))
    }

    @Test
    fun invalidUtf8IsRejected() {
        assertNull(FilePreviewDecoder.decodeText(byteArrayOf(0xC3.toByte(), 0x28)))
        assertNull(FilePreviewDecoder.decodeText(byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 0x00)))
    }

    @Test
    fun nulAndBinaryControlsAreRejected() {
        assertNull(FilePreviewDecoder.decodeText(byteArrayOf(0x41, 0x00, 0x42)))
        assertNull(FilePreviewDecoder.decodeText(byteArrayOf(0x1F)))
        assertNull(FilePreviewDecoder.decodeText(byteArrayOf(0x7F)))
        assertNull(FilePreviewDecoder.decodeText(byteArrayOf(0xC2.toByte(), 0x85.toByte())))
    }

    @Test
    fun emptyInputIsEmptyText() {
        assertEquals("", FilePreviewDecoder.decodeText(ByteArray(0)))
    }

    @Test
    fun splitTextLinesDropsLfCrAndCrlfBoundaries() {
        assertEquals(
            listOf("a", "b", "c", "d"),
            FilePreviewDecoder.splitTextLines("a\r\nb\rc\nd"),
        )
        // Empty text yields one empty line (the sheet still shows the text label).
        assertEquals(listOf(""), FilePreviewDecoder.splitTextLines(""))
    }

    @Test
    fun splitTextLinesChunksLongLinesAtCap() {
        val line = "x".repeat(481)
        val lines = FilePreviewDecoder.splitTextLines(line)
        assertEquals(listOf(240, 240, 1), lines.map { it.length })
        assertEquals(line, lines.joinToString(""))
        // Exact multiple of the cap: no trailing empty chunk.
        assertEquals(
            listOf(240, 240),
            FilePreviewDecoder.splitTextLines("x".repeat(480)).map { it.length },
        )
    }

    @Test
    fun splitTextLinesNeverSplitsSurrogatePair() {
        val text = "a".repeat(239) + "\uD83D\uDE00" + "bbb"
        val lines = FilePreviewDecoder.splitTextLines(text)
        assertEquals(listOf(239, 5), lines.map { it.length })
        assertEquals(text, lines.joinToString(""))
    }

    @Test
    fun hexLinesFormatsLowercaseSpaceSeparatedBytes() {
        assertEquals(
            listOf("00 ff 0a 41"),
            FilePreviewDecoder.hexLines(byteArrayOf(0x00, 0xFF.toByte(), 0x0A, 0x41)),
        )
        assertEquals(emptyList<String>(), FilePreviewDecoder.hexLines(ByteArray(0)))
    }

    @Test
    fun hexLinesWrapsAtSixteenBytes() {
        val lines = FilePreviewDecoder.hexLines(ByteArray(17) { it.toByte() })
        assertEquals(2, lines.size)
        assertEquals("00 01 02 03 04 05 06 07 08 09 0a 0b 0c 0d 0e 0f", lines[0])
        assertEquals("10", lines[1])
    }

    @Test
    fun undecodableBytesFallBackToHexLines() {
        val bytes = byteArrayOf(0xC3.toByte(), 0x28)
        assertNull(FilePreviewDecoder.decodeText(bytes))
        assertEquals(listOf("c3 28"), FilePreviewDecoder.hexLines(bytes))
    }
}
