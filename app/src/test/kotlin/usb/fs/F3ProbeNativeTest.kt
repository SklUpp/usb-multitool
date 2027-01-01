package usb.fs

import java.nio.ByteBuffer
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import usb.EngineMissingException
import usb.device.BlockDevice

/**
 * Host-JVM gate test for [F3ProbeNative] (no usb_native on the unit-test
 * classpath, matching ExtFsTest/NtfsFsGateTest): a missing f3 engine must
 * surface as [EngineMissingException] via requireLinkedEngine("f3"), never
 * as a raw [UnsatisfiedLinkError] or the old IllegalStateException
 * ("F3 engine not built into this APK").
 */
class F3ProbeNativeTest {
    private class FakeBlockDevice : BlockDevice {
        override val sectorSize: Int = 512
        override val sectorCount: ULong = 4096uL
        override fun read(lba: Long, destination: ByteBuffer) = Unit
        override fun write(lba: Long, source: ByteBuffer) = Unit
        override fun read(lba: ULong, destination: ByteBuffer) = read(lba.toLong(), destination)
        override fun write(lba: ULong, source: ByteBuffer) = write(lba.toLong(), source)
        override fun sync() = Unit
    }

    @Test
    fun probeWithoutLinkedEngineThrowsEngineMissing() {
        try {
            F3ProbeNative.probe(FakeBlockDevice())
            fail("probe must not succeed without a linked f3 engine")
        } catch (failure: EngineMissingException) {
            assertTrue(
                "gate must name the f3 engine: ${failure.message}",
                failure.message?.contains("f3") == true,
            )
            assertTrue(
                "gate must keep the link error as cause, was: ${failure.cause}",
                failure.cause is UnsatisfiedLinkError,
            )
        } catch (_: F3ProbeIoException) {
            // Native-linked environment: the gate passed and the engine
            // refused the fake device image instead.
        } catch (_: F3ProbeException) {
            // Native-linked environment, same as above (cap/geometry paths).
        } catch (_: UnsatisfiedLinkError) {
            fail("probe must map a missing engine via requireLinkedEngine, not leak UnsatisfiedLinkError")
        } catch (failure: IllegalStateException) {
            fail("probe must not throw the old IllegalStateException gate: ${failure.message}")
        }
    }
}
