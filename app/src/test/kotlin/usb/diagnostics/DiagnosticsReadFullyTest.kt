package usb.diagnostics

import java.io.IOException
import java.io.InputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import usb.image.CountedInputStream

class DiagnosticsReadFullyTest {
    private class ScriptedStream(private val chunks: Iterator<Int>) : InputStream() {
        override fun read(): Int = chunks.next()

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val n = chunks.next()
            if (n <= 0) return n
            for (i in 0 until n) b[off + i] = (i + 1).toByte()
            return n
        }
    }

    @Test
    fun stalledStreamFailsInsteadOfHanging() {
        val stream = CountedInputStream(ScriptedStream(generateSequence { 0 }.iterator()))
        val failure = runCatching { Diagnostics.readFully(stream, ByteArray(8), 8) }.exceptionOrNull()
        assertEquals(IOException::class.java, failure?.javaClass)
        assertEquals("stream made no progress during restore verify", failure?.message)
    }

    @Test
    fun zeroReadsBetweenProgressAreTolerated() {
        val stream = CountedInputStream(ScriptedStream(listOf(0, 3, 0, 0, 2, -1).iterator()))
        val buffer = ByteArray(8)
        assertEquals(5, Diagnostics.readFully(stream, buffer, 8))
        assertArrayEquals(byteArrayOf(1, 2, 3, 1, 2, 0, 0, 0), buffer)
    }

    @Test
    fun eofBeforeLengthReturnsBytesRead() {
        val stream = CountedInputStream(ScriptedStream(listOf(2, -1).iterator()))
        assertEquals(2, Diagnostics.readFully(stream, ByteArray(8), 8))
    }
}
