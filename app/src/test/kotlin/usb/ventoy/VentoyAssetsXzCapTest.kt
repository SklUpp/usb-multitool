package usb.ventoy

import java.io.ByteArrayOutputStream
import org.apache.commons.compress.compressors.xz.XZCompressorOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class VentoyAssetsXzCapTest {

    @Test
    fun decompressXzRejectsOutputBeyondTheCap() {
        val compressed = xz(ByteArray(8 * 1024) { 0x5A })
        try {
            VentoyAssets.decompressXz(compressed, maxBytes = 1024)
            fail("Expected IllegalStateException")
        } catch (e: IllegalStateException) {
            assertTrue(e.message!!.contains("limit"))
        }
    }

    @Test
    fun decompressXzAllowsOutputExactlyAtTheCap() {
        val payload = ByteArray(1024) { 0x33 }
        assertArrayEquals(payload, VentoyAssets.decompressXz(xz(payload), maxBytes = 1024))
    }

    @Test
    fun defaultCapIs64MiB() {
        assertEquals(64L * 1024 * 1024, VentoyAssets.MAX_DECOMPRESSED_ASSET_BYTES)
    }

    @Test
    fun loadFromDirectoryRejectsOversizedMemberBeforeReading() {
        val dir = java.io.File(System.getProperty("java.io.tmpdir"), "ventoy-cap-" + System.nanoTime())
        dir.mkdirs()
        try {
            java.io.File(dir, "boot.img").writeBytes(ByteArray(512))
            java.io.RandomAccessFile(java.io.File(dir, "core.img.xz"), "rw").use {
                it.setLength(VentoyAssets.MAX_COMPRESSED_ASSET_BYTES + 1L)
            }
            try {
                VentoyAssets.loadFromDirectory(dir, strict = false)
                fail("Expected the compressed asset limit to reject the member")
            } catch (e: IllegalArgumentException) {
                assertTrue(e.message!!.contains("limit"))
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun xz(payload: ByteArray): ByteArray =
        ByteArrayOutputStream().also { out ->
            XZCompressorOutputStream(out).use { it.write(payload) }
        }.toByteArray()
}
