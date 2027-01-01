package usb.device

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NativeUsbUrbTest {
    @Test
    fun onlyUnsupportedIoctlErrnosDisableFastPath() {
        intArrayOf(1, 12, 22, 25, 38).forEach { errno ->
            assertTrue(
                "errno $errno must disable the URB fast path",
                NativeUsbUrb.isUnsupported(errno),
            )
        }
        intArrayOf(5, 16, 32, 110, 121).forEach { errno ->
            assertFalse(
                "errno $errno is transient, not a disable signal",
                NativeUsbUrb.isUnsupported(errno),
            )
        }
    }

    @Test
    fun heapBulkTransferValidatesBoundsBeforeNativeCall() {
        val submitted = intArrayOf(-1)
        val array = ByteArray(16)
        assertEquals(
            -22,
            NativeUsbUrb.bulkTransferHeap(0L, 7, 0x81, array, -1, 8, 100, submitted),
        )
        assertEquals(0, submitted[0])
        assertEquals(
            -22,
            NativeUsbUrb.bulkTransferHeap(0L, 7, 0x81, array, 8, 9, 100, submitted),
        )
        assertEquals(
            -22,
            NativeUsbUrb.bulkTransferHeap(0L, 7, 0x81, array, 0, 0, 100, submitted),
        )
        assertEquals(0, submitted[0])
    }

    @Test
    fun heapBulkTransferWithoutNativeLibraryReturnsEnosys() {
        val submitted = intArrayOf(-1)
        val array = ByteArray(16)
        assertEquals(
            -38,
            NativeUsbUrb.bulkTransferHeap(0L, 7, 0x81, array, 4, 8, 100, submitted),
        )
        assertEquals(0, submitted[0])
        // One-shot overload delegates to the same guarded path.
        assertEquals(
            -38,
            NativeUsbUrb.bulkTransferHeap(7, 0x02, array, 0, 16, 100, submitted),
        )
        assertEquals(0, submitted[0])
    }

    @Test
    fun missingNativeLibraryYieldsZeroContextAndNoThrow() {
        // JVM host tests have no libusb_native: the channel must fall back cleanly
        // instead of propagating UnsatisfiedLinkError.
        assertEquals(0L, NativeUsbUrb.createContext())
        NativeUsbUrb.destroyContext(0L)
    }
}
