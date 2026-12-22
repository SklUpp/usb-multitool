package usb.device

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class BotSessionImplTest {

    private class ScriptedBulkChannel(
        private var connected: Boolean = true,
    ) : UsbBulkChannel {
        override val interfaceId: Int = 0
        val inCalls = mutableListOf<Int>()
        val inTimeouts = mutableListOf<Int>()
        val outCalls = mutableListOf<ByteArray>()
        val outTimeouts = mutableListOf<Int>()
        // Queued responses for bulkIn
        private val inResponses = ArrayDeque<ByteArray>()
        private var zeroNextIn = false
        private var failNextIn = false
        var clearHaltInCount = 0

        fun queueIn(bytes: ByteArray) {
            inResponses.addLast(bytes)
        }

        fun queueZlp() {
            zeroNextIn = true
        }

        fun failNextBulkIn() {
            failNextIn = true
        }

        fun queueCsw(tag: Int, residue: Int = 0, status: CswStatus = CswStatus.PASSED) {
            val buf = ByteBuffer.allocate(BotConstants.CSW_SIZE).order(ByteOrder.LITTLE_ENDIAN)
            buf.putInt(BotConstants.CSW_SIGNATURE)
            buf.putInt(tag)
            buf.putInt(residue)
            buf.put(status.code.toByte())
            inResponses.addLast(buf.array())
        }

        override fun bulkIn(destination: ByteBuffer, length: Int, timeoutMs: Int): Int {
            if (!connected) throw DiskException.Disconnected()
            inCalls.add(length)
            inTimeouts.add(timeoutMs)
            if (zeroNextIn) {
                zeroNextIn = false
                return 0
            }
            if (failNextIn) {
                failNextIn = false
                return -1
            }
            val resp = if (inResponses.isNotEmpty()) inResponses.removeFirst() else ByteArray(0)
            val toTake = minOf(length, resp.size)
            destination.put(resp, 0, toTake)
            if (resp.size > toTake) inResponses.addFirst(resp.copyOfRange(toTake, resp.size))
            return toTake
        }

        override fun bulkOut(source: ByteBuffer, length: Int, timeoutMs: Int): Int {
            if (!connected) throw DiskException.Disconnected()
            outTimeouts.add(timeoutMs)
            val bytes = ByteArray(length)
            source.get(bytes)
            outCalls.add(bytes)
            return length
        }

        override fun controlTransfer(
            requestType: Int,
            request: Int,
            value: Int,
            index: Int,
            buffer: ByteArray?,
            length: Int,
        ): Int = 0

        override fun clearHaltIn() { clearHaltInCount++ }
        override fun clearHaltOut() {}
        override fun isConnected(): Boolean = connected
        override fun close() {
            connected = false
        }
    }

    @Test
    fun shortDataInDoesNotConsumeCswIntoDataBuffer() {
        val channel = ScriptedBulkChannel()
        val session = BotSessionImpl(channel)

        // Request 96 bytes (e.g. INQUIRY), device sends only 36 bytes of data,
        // then 13-byte CSW with residue 60.
        val inquiryData = ByteArray(36) { (it + 1).toByte() }
        channel.queueIn(inquiryData)
        channel.queueCsw(tag = 1, residue = 60, status = CswStatus.PASSED)

        val cdb = ScsiCommand.inquiry(96)
        val dataBuf = ByteBuffer.allocate(96)

        val csw = session.transfer(cdb, dataBuf)

        assertEquals(CswStatus.PASSED, csw.status)
        assertEquals(1, csw.tag)
        assertEquals(60, csw.residue)

        // Exactly 36 bytes in data buffer
        assertEquals(36, dataBuf.position())
        for (i in 0 until 36) {
            assertEquals((i + 1).toByte(), dataBuf.get(i))
        }

        // Verify channel bulkIn calls: first asked for 96 bytes (returned 36),
        // then next call MUST BE for 13 bytes (CSW), NOT retrying remaining data!
        assertEquals(listOf(96, BotConstants.CSW_SIZE), channel.inCalls)
    }


    @Test
    fun capacityCommandsRejectShortDataAfterReadingCsw() {
        for (cdb in listOf(ScsiCommand.readCapacity10(), ScsiCommand.readCapacity16(32))) {
            val channel = ScriptedBulkChannel()
            val session = BotSessionImpl(channel)
            val short = ByteArray(4)
            channel.queueIn(short)
            channel.queueCsw(tag = 1, residue = cdb.transferLength - short.size, status = CswStatus.PASSED)

            val failure = assertThrows(DiskException.IoFailure::class.java) {
                session.transfer(cdb, ByteBuffer.allocate(cdb.transferLength))
            }
            assertTrue(failure.message!!.contains("READ CAPACITY"))
            // CSW must still be consumed before failing so the pipe stays aligned.
            assertEquals(listOf(cdb.transferLength, BotConstants.CSW_SIZE), channel.inCalls)
        }
    }

    @Test
    fun capacityBulkInFailureAfterPartialDataStillRejectsShort() {
        val channel = ScriptedBulkChannel()
        val session = BotSessionImpl(channel)
        val cdb = ScsiCommand.readCapacity10()
        // Data phase dies on the first bulk-IN; CSW still reports PASSED.
        // deliveredIn must come from the destination position so the capacity
        // short-transfer guard fires (and UsbDisk can fall back to CAPACITY(16)).
        channel.failNextBulkIn()
        channel.queueCsw(tag = 1, residue = cdb.transferLength, status = CswStatus.PASSED)

        val failure = assertThrows(DiskException.IoFailure::class.java) {
            session.transfer(cdb, ByteBuffer.allocate(cdb.transferLength))
        }
        assertTrue(failure.message!!.contains("READ CAPACITY"))
        assertEquals(1, channel.clearHaltInCount)
    }

    @Test
    fun passedCswResidueDisagreeingWithDeliveredBytesFailsClosed() {
        val channel = ScriptedBulkChannel()
        val session = BotSessionImpl(channel)
        channel.queueIn(ByteArray(36))
        channel.queueCsw(tag = 1, residue = 10, status = CswStatus.PASSED)

        assertThrows(DiskException.InvalidCsw::class.java) {
            session.transfer(ScsiCommand.inquiry(96), ByteBuffer.allocate(96))
        }
    }

    @Test
    fun bulkInFailureClearsHaltThenReadsCswWithoutReset() {
        val channel = ScriptedBulkChannel()
        val session = BotSessionImpl(channel)
        channel.failNextBulkIn()
        channel.queueCsw(tag = 1, residue = 0, status = CswStatus.FAILED)

        val csw = session.transfer(ScsiCommand.read(0UL, 1, 512), ByteBuffer.allocate(512))

        assertEquals(CswStatus.FAILED, csw.status)
        assertEquals(1, channel.clearHaltInCount)
        assertEquals(listOf(512, BotConstants.CSW_SIZE), channel.inCalls)
    }

    @Test
    fun standaloneZlpEndsDataPhaseThenReadsCsw() {
        val channel = ScriptedBulkChannel()
        val session = BotSessionImpl(channel)

        // No data packet: the zero-length bulkIn is a standalone ZLP, not an I/O error.
        channel.queueZlp()
        channel.queueCsw(tag = 1, residue = 96, status = CswStatus.PASSED)

        val csw = session.transfer(ScsiCommand.inquiry(96), ByteBuffer.allocate(96))

        assertEquals(CswStatus.PASSED, csw.status)
        assertEquals(96, csw.residue)
        assertEquals(listOf(96, BotConstants.CSW_SIZE), channel.inCalls)
    }

    @Test
    fun fullDataInConsumesRequestedBytesThenCsw() {
        val channel = ScriptedBulkChannel()
        val session = BotSessionImpl(channel)

        val data = ByteArray(512) { 0x42.toByte() }
        channel.queueIn(data)
        channel.queueCsw(tag = 1, residue = 0, status = CswStatus.PASSED)

        val cdb = ScsiCommand.read(0UL, 1, 512)
        val dataBuf = ByteBuffer.allocate(512)

        val csw = session.transfer(cdb, dataBuf)

        assertEquals(CswStatus.PASSED, csw.status)
        assertEquals(0, csw.residue)
        assertEquals(512, dataBuf.position())
        assertEquals(listOf(512, BotConstants.CSW_SIZE), channel.inCalls)
    }

    @Test
    fun dataOutSendsCbwThenDataThenReadsCsw() {
        val channel = ScriptedBulkChannel()
        val session = BotSessionImpl(channel)

        channel.queueCsw(tag = 1, residue = 0, status = CswStatus.PASSED)

        val cdb = ScsiCommand.write(0UL, 1, 512)
        val dataBuf = ByteBuffer.allocate(512)
        for (i in 0 until 512) dataBuf.put(0x55.toByte())
        dataBuf.flip()

        val csw = session.transfer(cdb, dataBuf)

        assertEquals(CswStatus.PASSED, csw.status)
        assertEquals(0, csw.residue)
        assertEquals(2, channel.outCalls.size) // CBW then data OUT
        assertEquals(BotConstants.CBW_SIZE, channel.outCalls[0].size)
        assertEquals(512, channel.outCalls[1].size)
        assertEquals(listOf(BotConstants.CSW_SIZE), channel.inCalls)
    }

    @Test
    fun badCswSignatureThrowsIoFailure() {
        val channel = ScriptedBulkChannel()
        val session = BotSessionImpl(channel)

        // Queue bad signature (0x12345678 instead of USBS)
        val badCsw = ByteArray(BotConstants.CSW_SIZE) { 0 }
        channel.queueIn(badCsw)

        val cdb = ScsiCommand.testUnitReady()
        assertThrows(DiskException.IoFailure::class.java) {
            session.transfer(cdb, null)
        }
    }

    @Test
    fun cswTagMismatchThrowsIoFailure() {
        val channel = ScriptedBulkChannel()
        val session = BotSessionImpl(channel)

        // Queue wrong tag (99 instead of 1)
        channel.queueCsw(tag = 99)

        val cdb = ScsiCommand.testUnitReady()
        assertThrows(DiskException.IoFailure::class.java) {
            session.transfer(cdb, null)
        }
    }

    @Test
    fun invalidCswReportsTypedFailureWithoutOwningClose() {
        val channel = ScriptedBulkChannel()
        val session = BotSessionImpl(channel)
        channel.queueIn(ByteArray(BotConstants.CSW_SIZE))

        assertThrows(DiskException.InvalidCsw::class.java) {
            session.transfer(ScsiCommand.testUnitReady(), null)
        }
        assertTrue(session.isConnected())
    }

    @Test
    fun residueOutsideCommandLengthReportsTypedFailureWithoutOwningClose() {
        val channel = ScriptedBulkChannel()
        val session = BotSessionImpl(channel)
        channel.queueCsw(tag = 1, residue = 1)

        assertThrows(DiskException.NonMeaningfulCsw::class.java) {
            session.transfer(ScsiCommand.testUnitReady(), null)
        }
        assertTrue(session.isConnected())
    }
    @Test
    fun disconnectedChannelThrowsDisconnected() {
        val channel = ScriptedBulkChannel(connected = false)
        val session = BotSessionImpl(channel)

        assertThrows(DiskException.Disconnected::class.java) {
            session.transfer(ScsiCommand.testUnitReady(), null)
        }
    }

    @Test
    fun callerTimeoutAppliesToCbwAndCsw() {
        val channel = ScriptedBulkChannel()
        channel.queueCsw(1)
        BotSessionImpl(channel).transfer(ScsiCommand.testUnitReady(), null, timeoutMs = 37)
        assertEquals(listOf(37), channel.outTimeouts)
        assertEquals(listOf(37), channel.inTimeouts)
    }
}
