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
}
