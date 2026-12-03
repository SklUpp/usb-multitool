package usb.device

import java.nio.ByteBuffer
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UsbResetDelegationTest {
    private class ResetChannel(private val resetResult: Boolean) : UsbBulkChannel {
        override val interfaceId: Int = 0

        override fun bulkIn(destination: ByteBuffer, length: Int, timeoutMs: Int): Int = 0

        override fun bulkOut(source: ByteBuffer, length: Int, timeoutMs: Int): Int = 0

        override fun controlTransfer(
            requestType: Int,
            request: Int,
            value: Int,
            index: Int,
            buffer: ByteArray?,
            length: Int,
        ): Int = 0

        override fun clearHaltIn() = Unit

        override fun clearHaltOut() = Unit

        override fun isConnected(): Boolean = true

        override fun resetDevice(): Boolean = resetResult

        override fun close() = Unit
    }

    @Test
    fun sessionDelegatesResetDeviceToChannel() {
        assertTrue(BotSessionImpl(ResetChannel(true)).resetDevice())
        assertFalse(BotSessionImpl(ResetChannel(false)).resetDevice())
    }
}
