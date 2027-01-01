package usb.device

import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import io.mockk.Runs
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * [AndroidUsbBulkChannel] lock discipline (P1.1): controlTransfer and
 * clearHalt must serialize on the same lock as bulkTransfer/close, so an
 * endpoint-zero transfer can never interleave with a bulk data/CSW phase.
 * Each test holds the lock inside a blocking bulk transfer, then proves the
 * control path does not reach the connection until the bulk phase ends.
 * (The URB fast path shares this lock via bulkTransfer; its former nested
 * synchronized was redundant because the monitor is reentrant, and removing
 * it cannot deadlock.)
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class AndroidUsbBulkChannelTest {
    private fun endpoint(addr: Int, dir: Int): UsbEndpoint = mockk {
        every { address } returns addr
        every { direction } returns dir
    }

    /** The channel constructor is private (factory: [AndroidUsbBulkChannel.open]). */
    private fun channel(connection: UsbDeviceConnection): AndroidUsbBulkChannel {
        val iface = mockk<UsbInterface> { every { id } returns 0 }
        val ctor = AndroidUsbBulkChannel::class.java.getDeclaredConstructor(
            UsbDeviceConnection::class.java,
            UsbInterface::class.java,
            UsbEndpoint::class.java,
            UsbEndpoint::class.java,
        )
        ctor.isAccessible = true
        return ctor.newInstance(
            connection,
            iface,
            endpoint(0x81, UsbConstants.USB_DIR_IN),
            endpoint(0x02, UsbConstants.USB_DIR_OUT),
        )
    }

    private class BlockingBulk(
        val bulkEntered: CountDownLatch = CountDownLatch(1),
        val releaseBulk: CountDownLatch = CountDownLatch(1),
        val controlEntered: CountDownLatch = CountDownLatch(1),
    )

    private fun blockingConnection(blocking: BlockingBulk): UsbDeviceConnection {
        val connection = mockk<UsbDeviceConnection>()
        every {
            connection.bulkTransfer(any<UsbEndpoint>(), any<ByteArray>(), any(), any(), any())
        } answers {
            blocking.bulkEntered.countDown()
            blocking.releaseBulk.await(5, TimeUnit.SECONDS)
            args[3] as Int
        }
        every {
            // Both call sites under test pass a null buffer (controlTransfer test + clearHalt).
            connection.controlTransfer(any(), any(), any(), any(), isNull<ByteArray>(), any(), any())
        } answers {
            blocking.controlEntered.countDown()
            0
        }
        every { connection.releaseInterface(any()) } returns true
        every { connection.close() } just Runs
        return connection
    }

    private fun holdBulk(channel: AndroidUsbBulkChannel, blocking: BlockingBulk): Pair<Thread, AtomicReference<Throwable?>> {
        val failure = AtomicReference<Throwable?>()
        val result = AtomicInteger(-1)
        val thread = Thread {
            try {
                result.set(channel.bulkIn(ByteBuffer.wrap(ByteArray(16)), 16, 1_000))
            } catch (t: Throwable) {
                failure.set(t)
            }
        }
        thread.start()
        assertTrue("bulk must enter the connection", blocking.bulkEntered.await(5, TimeUnit.SECONDS))
        return thread to failure
    }

    @Test
    fun controlTransferWaitsForBulkTransferLock() {
        val blocking = BlockingBulk()
        val channel = channel(blockingConnection(blocking))
        val (bulkThread, bulkFailure) = holdBulk(channel, blocking)
        val controlResult = AtomicInteger(Int.MIN_VALUE)
        val controlFailure = AtomicReference<Throwable?>()
        val attempting = CountDownLatch(1)
        val controlThread = Thread {
            attempting.countDown()
            try {
                controlResult.set(channel.controlTransfer(0x40, 0x01, 0, 0, null, 0))
            } catch (t: Throwable) {
                controlFailure.set(t)
            }
        }
        controlThread.start()
        try {
            assertTrue(
                "controlTransfer thread must attempt the call",
                attempting.await(5, TimeUnit.SECONDS),
            )
            assertFalse(
                "controlTransfer must not reach the connection while bulk holds the lock",
                blocking.controlEntered.await(300, TimeUnit.MILLISECONDS),
            )
        } finally {
            blocking.releaseBulk.countDown()
        }
        bulkThread.join(5_000)
        controlThread.join(5_000)
        assertFalse("bulk thread must finish", bulkThread.isAlive)
        assertFalse("control thread must finish", controlThread.isAlive)
        assertNull("bulk failed: ${bulkFailure.get()}", bulkFailure.get())
        assertNull("control failed: ${controlFailure.get()}", controlFailure.get())
        assertEquals(0, controlResult.get())
    }

    @Test
    fun clearHaltWaitsForBulkTransferLock() {
        val blocking = BlockingBulk()
        val channel = channel(blockingConnection(blocking))
        val (bulkThread, bulkFailure) = holdBulk(channel, blocking)
        val clearFailure = AtomicReference<Throwable?>()
        val attempting = CountDownLatch(1)
        val clearThread = Thread {
            attempting.countDown()
            try {
                channel.clearHaltIn()
            } catch (t: Throwable) {
                clearFailure.set(t)
            }
        }
        clearThread.start()
        try {
            assertTrue(
                "clearHalt thread must attempt the call",
                attempting.await(5, TimeUnit.SECONDS),
            )
            assertFalse(
                "clearHalt must not reach the connection while bulk holds the lock",
                blocking.controlEntered.await(300, TimeUnit.MILLISECONDS),
            )
        } finally {
            blocking.releaseBulk.countDown()
        }
        bulkThread.join(5_000)
        clearThread.join(5_000)
        assertFalse("bulk thread must finish", bulkThread.isAlive)
        assertFalse("clearHalt thread must finish", clearThread.isAlive)
        assertNull("bulk failed: ${bulkFailure.get()}", bulkFailure.get())
        assertNull("clearHalt failed: ${clearFailure.get()}", clearFailure.get())
        assertTrue(
            "clearHalt must run after the bulk phase releases the lock",
            blocking.controlEntered.await(1, TimeUnit.SECONDS),
        )
    }

    @Test
    fun closedChannelRefusesControlTransferAndClearHalt() {
        val connection = mockk<UsbDeviceConnection>()
        every { connection.releaseInterface(any()) } returns true
        every { connection.close() } just Runs
        // No controlTransfer stub: calling it on a closed channel would fail
        // here with a MockKException instead of DiskException.Closed.
        val channel = channel(connection)
        channel.close()

        assertThrows(DiskException.Closed::class.java) {
            channel.controlTransfer(0x40, 0x01, 0, 0, null, 0)
        }
        assertThrows(DiskException.Closed::class.java) {
            channel.clearHaltIn()
        }
        assertThrows(DiskException.Closed::class.java) {
            channel.clearHaltOut()
        }
    }
}
