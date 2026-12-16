package usb.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Journal rows accept the dated timestamp and legacy time-only rows, and keep levels. */
class JournalRowParsingTest {

    @Test
    fun datedTimestampCarriesDateTimeAndText() {
        val row = journalRow("[2026-12-16 09:08:07] log copied")
        assertEquals("2026-12-16", row.date)
        assertEquals("09:08:07", row.time)
        assertEquals("log copied", row.text)
        assertEquals(JournalLevel.Success, row.level)
    }

    @Test
    fun legacyTimestampStillParsesWithoutDate() {
        val row = journalRow("[9:08:07] operation failed")
        assertNull(row.date)
        assertEquals("9:08:07", row.time)
        assertEquals("operation failed", row.text)
        assertEquals(JournalLevel.Error, row.level)
    }

    @Test
    fun levelClassificationUsesMessageWords() {
        assertEquals(
            JournalLevel.Warning,
            journalRow("[2026-12-16 09:08:07] verification not verified").level,
        )
        assertEquals(
            JournalLevel.Info,
            journalRow("[2026-12-16 09:08:07] device attached").level,
        )
        assertEquals(
            JournalLevel.Error,
            journalRow("copy denied").level,
        )
    }

    @Test
    fun unstampedLineKeepsRawTextAndNoTimestamp() {
        val row = journalRow("plain message")
        assertNull(row.date)
        assertNull(row.time)
        assertEquals("plain message", row.text)
        assertEquals(JournalLevel.Info, row.level)
    }
}
