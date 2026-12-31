package usb.device

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SmartAttributeCatalogTest {

    private fun attribute(
        id: Int,
        current: Int = 100,
        worst: Int = 100,
        raw: Long = 0L,
    ): SmartAttribute = SmartAttribute(id = id, flags = 0, current = current, worst = worst, raw = raw)

    private fun telemetry(vararg attributes: SmartAttribute): SmartTelemetry =
        SmartTelemetry(
            availability = SmartAvailability.Available,
            attributes = attributes.toList(),
        )

    @Test
    fun knownIdsHaveLabelsAndUnknownIdsFallBack() {
        assertEquals("Reallocated Sector Count", SmartAttributeCatalog.definitionFor(0x05).label)
        assertEquals("Reported Uncorrectable Errors", SmartAttributeCatalog.definitionFor(0xBB).label)
        assertEquals("SSD Life Left", SmartAttributeCatalog.definitionFor(0xE7).label)
        assertEquals("Total Host Writes", SmartAttributeCatalog.definitionFor(0xF1).label)

        val unknown = SmartAttributeCatalog.definitionFor(0xF5)
        assertEquals("Attribute 0xF5", unknown.label)
        assertEquals("smart.attr.unknown", unknown.nameKey)
    }

    @Test
    fun idHexIsPaddedAndUppercase() {
        assertEquals("0x05", SmartAttributeCatalog.idHex(0x05))
        assertEquals("0x0C", SmartAttributeCatalog.idHex(0x0C))
        assertEquals("0xBB", SmartAttributeCatalog.idHex(0xBB))
        assertEquals("0xF2", SmartAttributeCatalog.idHex(0xF2))
    }

    @Test
    fun temperatureDecodesLowRawByteForBothStandardIds() {
        val primary = SmartAttributeCatalog.detail(attribute(0xC2, raw = 0x000000000000003D))
        assertEquals("61 °C", primary.parsedNote)
        assertEquals(61L, primary.decodedValue)
        assertEquals("°C", primary.decodedUnit)
        assertEquals(SmartHealthStatus.Warning, primary.healthStatus)

        val airflow = SmartAttributeCatalog.detail(attribute(0xBE, raw = 0x2A))
        assertEquals("42 °C", airflow.parsedNote)
        assertEquals(SmartHealthStatus.Normal, airflow.healthStatus)

        val hot = SmartAttributeCatalog.detail(attribute(0xC2, raw = 0x46))
        assertEquals(SmartHealthStatus.Critical, hot.healthStatus)
    }

    @Test
    fun temperatureHelperPrefersPrimarySensor() {
        val value = SmartAttributeCatalog.temperatureCelsius(
            telemetry(attribute(0xBE, raw = 40), attribute(0xC2, raw = 35)),
        )
        assertEquals(35, value)
        assertNull(SmartAttributeCatalog.temperatureCelsius(telemetry()))
        assertEquals(40, SmartAttributeCatalog.temperatureCelsius(telemetry(attribute(0xBE, raw = 40))))
    }

    @Test
    fun powerOnHoursAndPowerCyclesDecode() {
        val hours = SmartAttributeCatalog.detail(attribute(0x09, raw = 12_345L))
        assertEquals("12345 h", hours.parsedNote)
        assertEquals(12_345L, hours.decodedValue)

        val cycles = SmartAttributeCatalog.detail(attribute(0x0C, raw = 321L))
        assertEquals("321 power cycles", cycles.parsedNote)
        assertEquals(SmartHealthStatus.Normal, cycles.healthStatus)
    }

    @Test
    fun reallocatedSectorsEscalate() {
        assertEquals(SmartHealthStatus.Normal, SmartAttributeCatalog.detail(attribute(0x05)).healthStatus)
        assertEquals(SmartHealthStatus.Warning, SmartAttributeCatalog.detail(attribute(0x05, raw = 3)).healthStatus)
        assertEquals(SmartHealthStatus.Critical, SmartAttributeCatalog.detail(attribute(0x05, raw = 12)).healthStatus)

        val detail = SmartAttributeCatalog.detail(attribute(0x05, raw = 3))
        assertEquals("3 reallocated sectors", detail.parsedNote)
        assertEquals("sectors", detail.decodedUnit)
    }

    @Test
    fun pendingAndUncorrectableCountsAreFlagged() {
        assertEquals(SmartHealthStatus.Warning, SmartAttributeCatalog.detail(attribute(0xC5, raw = 1)).healthStatus)
        assertEquals(SmartHealthStatus.Critical, SmartAttributeCatalog.detail(attribute(0xC5, raw = 10)).healthStatus)
        assertEquals(SmartHealthStatus.Warning, SmartAttributeCatalog.detail(attribute(0xC6, raw = 2)).healthStatus)
        assertEquals(SmartHealthStatus.Warning, SmartAttributeCatalog.detail(attribute(0xBB, raw = 2)).healthStatus)
        assertEquals(SmartHealthStatus.Normal, SmartAttributeCatalog.detail(attribute(0xC6)).healthStatus)
    }

    @Test
    fun e6IsRawGmrHeadAmplitudeNeverTemperature() {
        val definition = SmartAttributeCatalog.definitionFor(0xE6)
        assertEquals("GMR Head Amplitude / Drive Life Protection", definition.label)
        assertEquals(SmartValueKind.RAW, definition.kind)
        assertEquals("smart.attr.gmr_head_amplitude_drive_life_protection", definition.nameKey)

        // current=15, raw=45000 deliberately diverge: 0xE6 must display the raw value
        // and stay Normal, never "200 C" from the raw low byte or a life percentage.
        val detail = SmartAttributeCatalog.detail(attribute(0xE6, current = 15, raw = 45_000L))
        assertEquals("GMR Head Amplitude / Drive Life Protection", detail.label)
        assertEquals(15, detail.current)
        assertEquals(45_000L, detail.rawValue)
        assertEquals(45_000L, detail.decodedValue)
        assertNull(detail.decodedUnit)
        assertEquals("raw 0xAFC8", detail.parsedNote)
        assertEquals(SmartHealthStatus.Normal, detail.healthStatus)

        // raw=100 used to decode as a critical 100 C temperature on a healthy drive.
        val hot = SmartAttributeCatalog.detail(attribute(0xE6, raw = 100L))
        assertEquals(SmartHealthStatus.Normal, hot.healthStatus)
        assertEquals("raw 0x64", hot.parsedNote)

        // The temperature helper must ignore 0xE6 entirely.
        assertNull(SmartAttributeCatalog.temperatureCelsius(telemetry(attribute(0xE6, raw = 40))))
        assertEquals(
            35,
            SmartAttributeCatalog.temperatureCelsius(
                telemetry(attribute(0xE6, raw = 100), attribute(0xC2, raw = 35)),
            ),
        )
    }

    @Test
    fun wearIndicatorsUseRemainingLifePercent() {
        // current deliberately differs from raw (45000): display and health must use
        // `current`, never the raw counter, for both 0xE7 and 0xE9.
        val e7Warning = SmartAttributeCatalog.detail(attribute(0xE7, current = 15, raw = 45_000L))
        assertEquals(SmartHealthStatus.Warning, e7Warning.healthStatus)
        assertEquals(15, e7Warning.current)
        assertEquals(45_000L, e7Warning.rawValue)
        assertEquals(15L, e7Warning.decodedValue)
        assertEquals("%", e7Warning.decodedUnit)
        assertEquals("15% remaining life", e7Warning.parsedNote)

        val e9Warning = SmartAttributeCatalog.detail(attribute(0xE9, current = 15, raw = 45_000L))
        assertEquals(SmartHealthStatus.Warning, e9Warning.healthStatus)
        assertEquals(15L, e9Warning.decodedValue)
        assertEquals("15% remaining life", e9Warning.parsedNote)

        val e9Critical = SmartAttributeCatalog.detail(attribute(0xE9, current = 5, raw = 45_000L))
        assertEquals(SmartHealthStatus.Critical, e9Critical.healthStatus)
        assertEquals(5L, e9Critical.decodedValue)

        assertEquals(
            "88% remaining life",
            SmartAttributeCatalog.detail(attribute(0xE7, current = 88, raw = 45_000L)).parsedNote,
        )

        // Converse: a small raw must not drag a healthy `current` down.
        val e9Healthy = SmartAttributeCatalog.detail(attribute(0xE9, current = 100, raw = 5L))
        assertEquals(SmartHealthStatus.Normal, e9Healthy.healthStatus)
        assertEquals(100L, e9Healthy.decodedValue)
        assertEquals("100% remaining life", e9Healthy.parsedNote)
    }

    @Test
    fun hostWriteReadCountersStayRawWithoutByteConversion() {
        // Vendor units for 0xF1/0xF2 vary; never present raw*512 as bytes or LBAs.
        val writes = SmartAttributeCatalog.detail(attribute(0xF1, current = 100, raw = 2_000_000L))
        assertEquals(2_000_000L, writes.decodedValue)
        assertEquals(2_000_000L, writes.rawValue)
        assertNull(writes.decodedUnit)
        assertEquals("2000000 written", writes.parsedNote)
        assertEquals(SmartHealthStatus.Normal, writes.healthStatus)

        val reads = SmartAttributeCatalog.detail(attribute(0xF2, current = 100, raw = 512L))
        assertEquals(512L, reads.decodedValue)
        assertEquals(512L, reads.rawValue)
        assertNull(reads.decodedUnit)
        assertEquals("512 read", reads.parsedNote)
        assertEquals(SmartHealthStatus.Normal, reads.healthStatus)
    }

    @Test
    fun vendorThresholdOverridesAdvisoryHeuristics() {
        val threshold = SmartAttributeCatalog.detail(attribute(0x05, current = 50, raw = 0), threshold = 50)
        assertEquals(50, threshold.threshold)
        assertEquals(SmartHealthStatus.Critical, threshold.healthStatus)

        val above = SmartAttributeCatalog.detail(attribute(0x05, current = 51, raw = 0), threshold = 50)
        assertEquals(SmartHealthStatus.Normal, above.healthStatus)
    }

    @Test
    fun unknownAttributeKeepsRawValueReadable() {
        val detail = SmartAttributeCatalog.detail(attribute(0xEE, raw = 0xAB))
        assertEquals("Attribute 0xEE", detail.label)
        assertEquals("raw 0xAB", detail.parsedNote)
        assertEquals(0xABL, detail.rawValue)
        assertEquals(SmartHealthStatus.Normal, detail.healthStatus)
    }

    @Test
    fun detailsMapsEveryAttributeInOrderWithThresholds() {
        val details = SmartAttributeCatalog.details(
            telemetry(
                attribute(0xC2, raw = 40),
                attribute(0x05, raw = 2),
                attribute(0x09, raw = 100),
            ),
            thresholds = mapOf(0x05 to 1),
        )
        assertEquals(listOf(0xC2, 0x05, 0x09), details.map { it.id })
        assertNull(details[0].threshold)
        assertEquals(1, details[1].threshold)
        assertEquals(SmartHealthStatus.Warning, details[1].healthStatus)
        assertNotNull(details[0].parsedNote)
        assertTrue(details.all { it.idHex.startsWith("0x") })
    }

    @Test
    fun catalogCoversTheDocumentedStandardIds() {
        val required = listOf(
            0x01, 0x05, 0x09, 0x0C, 0xBB, 0xC2, 0xC4, 0xC5, 0xC6, 0xE6, 0xE7, 0xE9, 0xF1, 0xF2,
        )
        for (id in required) {
            val definition = SmartAttributeCatalog.definitions[id]
            assertNotNull("missing SMART id ${SmartAttributeCatalog.idHex(id)}", definition)
            assertTrue(definition!!.nameKey.startsWith("smart.attr."))
        }
    }
}
