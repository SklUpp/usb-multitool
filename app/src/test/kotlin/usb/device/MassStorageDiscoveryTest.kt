package usb.device

import android.hardware.usb.UsbConstants
import org.junit.Assert.assertEquals
import org.junit.Test

class MassStorageDiscoveryTest {

    private val massStorage = UsbConstants.USB_CLASS_MASS_STORAGE

    @Test
    fun scsiBotWithBulkEndpointsIsBot() {
        assertEquals(
            MassStorageProtocol.Bot,
            MassStorageDiscovery.classifyProtocol(
                interfaceClass = massStorage,
                interfaceSubclass = 0x06,
                interfaceProtocol = 0x50,
                hasBulkIn = true,
                hasBulkOut = true,
            ),
        )
    }

    @Test
    fun protocol62IsUasEvenWithoutBulkEndpoints() {
        assertEquals(
            MassStorageProtocol.Uas,
            MassStorageDiscovery.classifyProtocol(
                interfaceClass = massStorage,
                interfaceSubclass = 0x06,
                interfaceProtocol = MassStorageDiscovery.PROTOCOL_UAS,
                hasBulkIn = true,
                hasBulkOut = false,
            ),
        )
    }

    @Test
    fun botWithoutBothBulkEndpointsIsUnsupported() {
        assertEquals(
            MassStorageProtocol.Unsupported,
            MassStorageDiscovery.classifyProtocol(
                interfaceClass = massStorage,
                interfaceSubclass = 0x06,
                interfaceProtocol = 0x50,
                hasBulkIn = true,
                hasBulkOut = false,
            ),
        )
    }

    @Test
    fun nonMassStorageClassIsUnsupported() {
        assertEquals(
            MassStorageProtocol.Unsupported,
            MassStorageDiscovery.classifyProtocol(
                interfaceClass = UsbConstants.USB_CLASS_HID,
                interfaceSubclass = 0x06,
                interfaceProtocol = 0x50,
                hasBulkIn = true,
                hasBulkOut = true,
            ),
        )
    }

    @Test
    fun maxLunFallsBackToZeroOnStallShortOrGarbage() {
        assertEquals(0, MassStorageDiscovery.maxLunFrom(-1, ByteArray(1) { 3 }))
        assertEquals(0, MassStorageDiscovery.maxLunFrom(0, ByteArray(1) { 3 }))
        assertEquals(0, MassStorageDiscovery.maxLunFrom(1, ByteArray(0)))
        assertEquals(3, MassStorageDiscovery.maxLunFrom(1, byteArrayOf(3)))
        // The spec caps BOT LUNs at 15; a hostile byte must not widen the range.
        assertEquals(15, MassStorageDiscovery.maxLunFrom(1, byteArrayOf(0xFF.toByte())))
        assertEquals(15, MassStorageDiscovery.maxLunFrom(1, byteArrayOf(15)))
    }
}
