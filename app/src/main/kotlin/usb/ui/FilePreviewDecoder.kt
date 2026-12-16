package usb.ui

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets

/**
 * Pure classifier/decoder for the read-only file preview.
 *
 * Returns the decoded text when [bytes] are strict UTF-8 whose only control characters are
 * tab/LF/CR (an optional leading UTF-8 BOM is stripped); otherwise null so the sheet shows
 * a hex dump instead of replacement glyphs or control characters.
 */
internal object FilePreviewDecoder {
    fun decodeText(bytes: ByteArray): String? {
        val start = if (hasUtf8Bom(bytes)) 3 else 0
        val decoder = StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        val text = try {
            decoder.decode(ByteBuffer.wrap(bytes, start, bytes.size - start)).toString()
        } catch (_: CharacterCodingException) {
            return null
        }
        for (char in text) {
            if (char.isDisallowedPreviewControl()) return null
        }
        return text
    }

    private fun hasUtf8Bom(bytes: ByteArray): Boolean =
        bytes.size >= 3 &&
            bytes[0] == 0xEF.toByte() &&
            bytes[1] == 0xBB.toByte() &&
            bytes[2] == 0xBF.toByte()

    private fun Char.isDisallowedPreviewControl(): Boolean =
        Character.isISOControl(this) && this != '\t' && this != '\n' && this != '\r'
}
