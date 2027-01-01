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
    /** Visual lines are capped at this many chars so LazyColumn items stay cheap to measure. */
    const val TEXT_LINE_CHARS = 240

    /** Bytes per hex dump line. */
    const val HEX_BYTES_PER_LINE = 16

    private val HEX_DIGITS = "0123456789abcdef".toCharArray()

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

    /**
     * Splits decoded [text] into visual lines: source line boundaries (LF, CRLF or CR)
     * are dropped and over-long lines are hard-chunked at [TEXT_LINE_CHARS], backing off
     * one char rather than splitting a surrogate pair across items. Pure; callers run
     * this once per content off the main thread and cache the result.
     */
    fun splitTextLines(text: String): List<String> {
        val lines = ArrayList<String>()
        for (line in text.lineSequence()) {
            if (line.length <= TEXT_LINE_CHARS) {
                lines.add(line)
            } else {
                var start = 0
                while (start < line.length) {
                    var end = minOf(start + TEXT_LINE_CHARS, line.length)
                    if (end < line.length && line[end - 1].isHighSurrogate() &&
                        line[end].isLowSurrogate()
                    ) {
                        end--
                    }
                    lines.add(line.substring(start, end))
                    start = end
                }
            }
        }
        return lines
    }

    /**
     * Lowercase hex lines of [bytes], [HEX_BYTES_PER_LINE] bytes each, space separated.
     * Index-based (no boxed Byte list) so a 64 KiB dump stays a flat list of short lines.
     */
    fun hexLines(bytes: ByteArray): List<String> {
        if (bytes.isEmpty()) return emptyList()
        val lines = ArrayList<String>((bytes.size + HEX_BYTES_PER_LINE - 1) / HEX_BYTES_PER_LINE)
        var offset = 0
        while (offset < bytes.size) {
            val end = minOf(offset + HEX_BYTES_PER_LINE, bytes.size)
            val line = StringBuilder((end - offset) * 3 - 1)
            for (index in offset until end) {
                if (index > offset) line.append(' ')
                val value = bytes[index].toInt() and 0xFF
                line.append(HEX_DIGITS[value ushr 4]).append(HEX_DIGITS[value and 0x0F])
            }
            lines.add(line.toString())
            offset = end
        }
        return lines
    }
}
