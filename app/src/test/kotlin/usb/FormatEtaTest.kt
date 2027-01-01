package usb

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FormatEtaTest {
    @Test fun zeroSpeedOmitsEta() {
        assertNull(remainingSeconds(bytesDone = 50L, bytesTotal = 100L, bytesPerSecond = 0L))
    }

    @Test fun negativeSpeedOmitsEta() {
        assertNull(remainingSeconds(50L, 100L, -1L))
    }

    @Test fun unknownTotalOmitsEta() {
        assertNull(remainingSeconds(50L, -1L, 10L))
        assertNull(remainingSeconds(50L, 0L, 10L))
    }

    @Test fun completeOmitsEta() {
        assertNull(remainingSeconds(100L, 100L, 10L))
        assertNull(remainingSeconds(150L, 100L, 10L))
    }

    @Test fun roundsUpPartialSecond() {
        assertEquals(10L, remainingSeconds(0L, 100L, 10L))
        assertEquals(11L, remainingSeconds(0L, 101L, 10L))
        assertEquals(1L, remainingSeconds(99L, 100L, 10L))
    }

    @Test fun largeValuesDoNotOverflow() {
        assertEquals(Long.MAX_VALUE, remainingSeconds(0L, Long.MAX_VALUE, 1L))
        assertEquals(1L, remainingSeconds(0L, Long.MAX_VALUE, Long.MAX_VALUE))
        assertEquals(2L, remainingSeconds(0L, Long.MAX_VALUE, Long.MAX_VALUE - 1L))
    }

    @Test fun negativeDoneClampsToZero() {
        assertEquals(10L, remainingSeconds(-50L, 100L, 10L))
    }

    @Test fun binarySizeStepsUpToTiB() {
        assertEquals("1023.00 GiB", formatBinarySize(1023L * 1024 * 1024 * 1024))
        assertEquals("1.00 TiB", formatBinarySize(1024L * 1024 * 1024 * 1024))
        assertEquals("1.50 TiB", formatBinarySize(1536L * 1024 * 1024 * 1024))
        assertEquals(
            "1,00 ТиБ",
            formatBinarySize(1024L * 1024 * 1024 * 1024, java.util.Locale("ru")),
        )
    }

    @Test fun binaryRateStepsUpToTiB() {
        val tibPerSecond = 1024L * 1024 * 1024 * 1024
        assertEquals("1.00 TiB/s", formatBinaryBytesPerSecond(tibPerSecond))
        assertEquals(
            "1,00 ТиБ/с",
            formatBinaryBytesPerSecond(tibPerSecond, java.util.Locale("ru")),
        )
    }

    @Test fun spokenEtaUsesWordsNotClockDigits() {
        assertEquals("0 seconds", formatEtaDurationSpoken(0L))
        assertEquals("1 second", formatEtaDurationSpoken(1L))
        assertEquals("1 minute, 1 second", formatEtaDurationSpoken(61L))
        assertEquals("1 hour, 5 minutes, 9 seconds", formatEtaDurationSpoken(3909L))
        assertEquals("2 hours", formatEtaDurationSpoken(7200L))
    }

    @Test fun spokenEtaRussianPlurals() {
        val ru = java.util.Locale("ru")
        assertEquals("0 секунд", formatEtaDurationSpoken(0L, ru))
        assertEquals("1 секунда", formatEtaDurationSpoken(1L, ru))
        assertEquals("3 секунды", formatEtaDurationSpoken(3L, ru))
        assertEquals("5 секунд", formatEtaDurationSpoken(5L, ru))
        assertEquals("11 секунд", formatEtaDurationSpoken(11L, ru))
        assertEquals("21 секунда", formatEtaDurationSpoken(21L, ru))
        assertEquals("1 час, 2 минуты, 4 секунды", formatEtaDurationSpoken(3724L, ru))
    }

    @Test fun formatsClockLabels() {
        assertEquals("0:00", formatEtaDuration(0L))
        assertEquals("0:59", formatEtaDuration(59L))
        assertEquals("1:00", formatEtaDuration(60L))
        assertEquals("1:01", formatEtaDuration(61L))
        assertEquals("59:59", formatEtaDuration(3599L))
        assertEquals("1:00:00", formatEtaDuration(3600L))
        assertEquals("1:01:01", formatEtaDuration(3661L))
        assertEquals("25:01:01", formatEtaDuration(90061L))
    }
}
