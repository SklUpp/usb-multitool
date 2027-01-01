package usb.fs

import java.nio.ByteBuffer
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import usb.EngineMissingException
import usb.device.BlockDevice

/**
 * Host-JVM gate tests for [ExtFs] (no usb_native on the unit-test classpath,
 * matching NtfsFsGateTest): a missing lwext4 engine must surface as
 * [EngineMissingException], never as a raw [UnsatisfiedLinkError], and a
 * failed mkfs must release its mountingDevices reservation.
 */
class ExtFsTest {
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
    fun mountWithoutLinkedEngineThrowsEngineMissing() {
        try {
            ExtFs.mount(FakeBlockDevice())
            fail("mount must not succeed without a linked lwext4 engine")
        } catch (failure: EngineMissingException) {
            assertTrue(
                "gate must name the lwext4 engine: ${failure.message}",
                failure.message?.contains("lwext4") == true,
            )
        } catch (_: ExtException) {
            // Native-linked environment: the gate passed and the engine
            // refused the fake device image instead.
        } catch (_: UnsatisfiedLinkError) {
            fail("mount must map a missing engine via requireLinkedEngine, not leak UnsatisfiedLinkError")
        }
    }

    private fun mkfsFailure(device: BlockDevice): Throwable? = try {
        ExtFs.mkfs(device)
        null
    } catch (failure: Throwable) {
        failure
    }

    @Test
    fun failedMkfsReleasesMountingReservation() {
        val device = FakeBlockDevice()
        val first = mkfsFailure(device)
            ?: throw AssertionError("mkfs must fail against the fake device / missing engine")
        // A leaked mountingDevices reservation would make the second call
        // fail the registry require() (IllegalArgumentException) instead of
        // reaching the engine gate again.
        val second = mkfsFailure(device)
            ?: throw AssertionError("second mkfs must fail the same way, not slip past the reservation")
        assertTrue(
            "first mkfs failure must come from the engine gate/engine, was: $first",
            first is EngineMissingException || first is ExtException,
        )
        assertTrue(
            "second mkfs failure must not be a leaked reservation, was: $second",
            second is EngineMissingException || second is ExtException,
        )
    }
}
