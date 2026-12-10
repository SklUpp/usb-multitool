package usb.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import usb.device.SmartAttribute
import usb.device.SmartAvailability
import usb.device.SmartIdentifyInfo
import usb.device.SmartTelemetry
import usb.fs.F3FakeType
import usb.fs.F3ProbeReport

class DiagnosticsReportExporterTest {

    private fun attribute(
        id: Int,
        current: Int = 100,
        worst: Int = 100,
        raw: Long = 0L,
    ): SmartAttribute = SmartAttribute(id = id, flags = 0, current = current, worst = worst, raw = raw)

    private val telemetry = SmartTelemetry(
        availability = SmartAvailability.Available,
        identify = SmartIdentifyInfo(
            model = "Test SSD 1TB",
            serial = "SERIAL-SECRET",
            firmware = "FW-SECRET",
            smartSupported = true,
            smartEnabled = true,
        ),
        attributes = listOf(
            attribute(0x05, current = 100, worst = 99, raw = 3),
            attribute(0x09, current = 100, worst = 100, raw = 1_234),
            attribute(0xC2, current = 100, worst = 100, raw = 40),
        ),
        checksumOk = true,
        ataStatus = 0x50,
        ataError = 0,
    )

    private val scan = ScanReport(
        sectorsRead = 1_000uL,
        failed = listOf(0uL..3uL, 10uL..10uL),
        successfulBytes = 512_000L,
        elapsedNanos = 2_000_000_000L,
    )

    private val probe = F3ProbeReport(
        fakeType = F3FakeType.WRAPAROUND,
        realSizeBytes = 8L * 1024L * 1024L * 1024L,
        announcedSizeBytes = 64L * 1024L * 1024L * 1024L,
        wrap = 1,
        cacheSizeBytes = 8L * 1024L * 1024L,
        blockOrder = 9,
        restoredOk = true,
    )

    @Test
    fun txtContainsAllSectionsAndDecodedAttributes() {
        val text = DiagnosticsReportExporter.exportTxt(
            DiagnosticsReportExporter.Reports(smart = telemetry, readScan = scan, f3Probe = probe),
            generatedAtEpochMs = 0L,
        )
        assertTrue(text.startsWith("USB Multitool diagnostics report\n"))
        assertTrue(text.contains("Generated: 1970-01-01T00:00:00Z"))
        assertTrue(text.contains("[SMART]"))
        assertTrue(text.contains("Availability: Available"))
        assertTrue(text.contains("Checksum: ok"))
        assertTrue(text.contains("ATA status: 0x50"))
        assertTrue(text.contains(ModelLine))
        assertTrue(text.contains("0x05"))
        assertTrue(text.contains("Reallocated Sector Count"))
        assertTrue(text.contains("3 reallocated sectors"))
        assertTrue(text.contains("Warning"))
        assertTrue(text.contains("40 °C"))
        assertTrue(text.contains("[READ SCAN]"))
        assertTrue(text.contains("Sectors read: 1000"))
        assertTrue(text.contains("250.0 KiB/s"))
        assertTrue(text.contains("Failed ranges: 2"))
        assertTrue(text.contains("  10..10"))
        assertTrue(text.contains("[F3 CAPACITY PROBE]"))
        assertTrue(text.contains("Fake type: WRAPAROUND"))
        assertTrue(text.contains("Block order: 9 (512 B blocks)"))
        assertTrue(text.contains("Restored: ok"))
        assertTrue(text.endsWith("\n"))
    }

    @Test
    fun reportsNeverLeakSerialOrFirmware() {
        val reports = DiagnosticsReportExporter.Reports(smart = telemetry, readScan = scan, f3Probe = probe)
        for (format in DiagnosticsReportExporter.Format.entries) {
            val text = DiagnosticsReportExporter.export(format, reports, generatedAtEpochMs = 1L)
            assertFalse("$format leaked the serial", text.contains("SERIAL-SECRET"))
            assertFalse("$format leaked the firmware", text.contains("FW-SECRET"))
        }
    }

    @Test
    fun jsonIsStructuredAndUsesExactUnsignedCounts() {
        val text = DiagnosticsReportExporter.exportJson(
            DiagnosticsReportExporter.Reports(smart = telemetry, readScan = scan, f3Probe = probe),
            generatedAtEpochMs = 0L,
        )
        assertTrue(text.startsWith("{\n"))
        assertTrue(text.contains("\"schema\": \"usb-multitool.diagnostics/1\""))
        assertTrue(text.contains("\"generatedAt\": \"1970-01-01T00:00:00Z\""))
        assertTrue(text.contains("\"availability\": \"Available\""))
        assertTrue(text.contains("\"checksumOk\": true"))
        assertTrue(text.contains("\"idHex\": \"0x05\""))
        assertTrue(text.contains("\"status\": \"Warning\""))
        assertTrue(text.contains("\"threshold\": null"))
        assertTrue(text.contains("\"sectorsRead\": 1000"))
        assertTrue(text.contains("\"averageBytesPerSecond\": 256000"))
        assertTrue(text.contains("\"first\": 0"))
        assertTrue(text.contains("\"fakeType\": \"WRAPAROUND\""))
        assertTrue(text.contains("\"blockSizeBytes\": 512"))
        assertTrue(text.contains("\"restoredOk\": true"))
        assertTrue(text.endsWith("}\n"))
    }

    @Test
    fun jsonOmitsAbsentReportsAndUnknownTimestamp() {
        val text = DiagnosticsReportExporter.exportJson(
            DiagnosticsReportExporter.Reports(f3Probe = probe),
        )
        assertTrue(text.contains("\"f3Probe\""))
        assertFalse(text.contains("\"smart\""))
        assertFalse(text.contains("\"readScan\""))
        assertFalse(text.contains("generatedAt"))
    }

    @Test
    fun jsonEscapesControlCharacters() {
        val text = DiagnosticsReportExporter.exportJson(
            DiagnosticsReportExporter.Reports(
                smart = telemetry.copy(detail = "a\"b\\c\nd"),
            ),
        )
        assertTrue(text.contains("\"detail\": \"a\\\"b\\\\c\\nd\""))
    }

    @Test
    fun csvIsLongFormatWithStableRows() {
        val text = DiagnosticsReportExporter.exportCsv(
            DiagnosticsReportExporter.Reports(smart = telemetry, readScan = scan, f3Probe = probe),
            generatedAtEpochMs = 0L,
        )
        assertTrue(text.startsWith("section,field,value\n"))
        assertTrue(text.contains("report,schema,usb-multitool.diagnostics/1\n"))
        assertTrue(text.contains("smart,availability,Available\n"))
        assertTrue(text.contains("smart,attribute.0x05.name,Reallocated Sector Count\n"))
        assertTrue(text.contains("smart,attribute.0x05.status,Warning\n"))
        assertTrue(text.contains("smart,attribute.0x05.threshold,\n"))
        assertTrue(text.contains("read_scan,sectors_read,1000\n"))
        assertTrue(text.contains("read_scan,failed_range.0,0..3\n"))
        assertTrue(text.contains("f3_probe,fake_type,WRAPAROUND\n"))
        assertTrue(text.contains("f3_probe,block_size_bytes,512\n"))
    }

    @Test
    fun csvQuotesValuesContainingSeparators() {
        val text = DiagnosticsReportExporter.exportCsv(
            DiagnosticsReportExporter.Reports(
                smart = telemetry.copy(detail = "comma, quote\" and\nnewline"),
            ),
        )
        assertTrue(text.contains("smart,detail,\"comma, quote\"\" and\nnewline\"\n"))
    }

    @Test
    fun emptyReportIsRejected() {
        assertThrows(IllegalArgumentException::class.java) {
            DiagnosticsReportExporter.export(
                DiagnosticsReportExporter.Format.TXT,
                DiagnosticsReportExporter.Reports(),
            )
        }
    }

    @Test
    fun formatExtensionsAreStable() {
        assertEquals("txt", DiagnosticsReportExporter.Format.TXT.extension)
        assertEquals("json", DiagnosticsReportExporter.Format.JSON.extension)
        assertEquals("csv", DiagnosticsReportExporter.Format.CSV.extension)
    }

    @Test
    fun unsupportedSmartTelemetryStillExportsStatus() {
        val text = DiagnosticsReportExporter.exportTxt(
            DiagnosticsReportExporter.Reports(
                smart = SmartTelemetry(
                    availability = SmartAvailability.Unsupported,
                    detail = "SAT pass-through rejected",
                ),
            ),
        )
        assertTrue(text.contains("Availability: Unsupported"))
        assertTrue(text.contains("Checksum: unknown"))
        assertTrue(text.contains("Detail: SAT pass-through rejected"))
        assertTrue(text.contains("(no SMART attributes reported)"))
    }

    private companion object {
        const val ModelLine = "Model: Test SSD 1TB"
    }
}
