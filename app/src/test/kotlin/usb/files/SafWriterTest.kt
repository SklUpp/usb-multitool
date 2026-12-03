package usb.files

import android.net.Uri
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Empty-destination table and cleanup notes live in
 * [usb.saf.SafCleanupPolicyTest]. Open-order failure paths live in
 * [usb.saf.SafOpenPolicyTest]. Integration coverage stays in
 * [FilesOperationsBatchTest].
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class SafWriterTest {
    @Test
    fun partialWriteCountsBytesAndKeepsDestination() {
        val resolver = FilesOperationsBatchTest.RecordingResolver()
        val uri =
            Uri.parse(
                "content://${FilesOperationsBatchTest.RecordingResolver.DOC_AUTHORITY}/partial-write",
            )
        resolver.trackOutput(uri, reportedSize = 4L)

        val failure =
            assertThrows(SafWriteException::class.java) {
                SafWriter(resolver.resolver).write(uri, expectedSize = 8L) { out ->
                    out.write(byteArrayOf(1, 2, 3, 4))
                    throw IOException("source failed mid-write")
                }
            }

        // A partial stream write is not an empty destination: count it instead of assuming 0.
        assertEquals(4L, failure.bytesWritten)
        assertEquals("destination retained", failure.cleanupNote)
        assertTrue(uri in resolver.written)
        assertEquals(4, resolver.written.getValue(uri).size)
    }
}
