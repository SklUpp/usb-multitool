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
    fun missingNativeLibraryYieldsZeroContextAndNoThrow() {
        // JVM host tests have no libusb_native: the channel must fall back cleanly
        // instead of propagating UnsatisfiedLinkError.
        assertEquals(0L, NativeUsbUrb.createContext())
        NativeUsbUrb.destroyContext(0L)
    }
}
