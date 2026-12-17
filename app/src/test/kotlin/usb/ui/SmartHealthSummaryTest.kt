package usb.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import usb.device.SmartAttribute
import usb.device.SmartAvailability

class SmartHealthSummaryTest {
    private fun attribute(
        id: Int,
        current: Int = 100,
        raw: Long = 0L,
    ): SmartAttribute = SmartAttribute(id = id, flags = 0, current = current, worst = current, raw = raw)

    private fun outcome(vararg attributes: SmartAttribute): SmartOutcome =
        SmartOutcome(
            availability = SmartAvailability.Available,
            attributes = attributes.toList(),
        )

    @Test
    fun emptyAttributesProduceNoSummary() {
        assertNull(outcome().healthSummary())
    }

    @Test
    fun summaryPrefersPrimaryTemperatureAndLifeAttributes() {
        val summary = outcome(
            attribute(0xBE, raw = 42),
            attribute(0xC2, raw = 36),
            attribute(0x09, raw = 1_234L),
            attribute(0xE9, current = 80, raw = 80),
            attribute(0xE7, current = 88, raw = 88),
        ).healthSummary()!!

        assertEquals(36, summary.temperatureCelsius)
        assertEquals(1_234L, summary.powerOnHours)
        assertEquals(88, summary.remainingLifePercent)
        assertEquals(0, summary.warningCount)
        assertEquals(0, summary.criticalCount)
    }

    @Test
    fun fallbackSensorsAndAdvisoryCountsAreReported() {
        val summary = outcome(
            attribute(0xBE, raw = 61),
            attribute(0x09, raw = 12L),
            attribute(0xE9, current = 5, raw = 5),
            attribute(0x05, raw = 3),
        ).healthSummary()!!

        assertEquals(61, summary.temperatureCelsius)
        assertEquals(12L, summary.powerOnHours)
        assertEquals(5, summary.remainingLifePercent)
        assertEquals(2, summary.warningCount)
        assertEquals(1, summary.criticalCount)
    }

    @Test
    fun attributeRowsExposeStructuredFieldsForLocalizedUi() {
        val rows = outcome(attribute(0xC2, current = 39, raw = 39L)).attributeRows()
        val temp = rows.firstOrNull { it.name == "Temperature" }
        assertNotNull(temp)
        assertEquals(39, temp!!.current)
        assertEquals(39, temp.worst)
        assertNull(temp.threshold)
        assertEquals("39 °C", temp.note)
        assertTrue(temp.value.contains("worst 39"))
    }

    @Test
    fun attributesWithoutHealthMetricsStillYieldZeroCounts() {
        val summary = outcome(attribute(0x0C, raw = 42)).healthSummary()!!

        assertNull(summary.temperatureCelsius)
        assertNull(summary.powerOnHours)
        assertNull(summary.remainingLifePercent)
        assertEquals(0, summary.warningCount)
        assertEquals(0, summary.criticalCount)
    }
}
