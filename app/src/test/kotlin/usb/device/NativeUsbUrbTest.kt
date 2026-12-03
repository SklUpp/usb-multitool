package usb.device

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
}
