package usb.diagnostics

import java.time.Instant
import java.util.Locale
import usb.device.SmartAttributeCatalog
import usb.device.SmartTelemetry
import usb.formatBinarySize
import usb.fs.F3ProbeReport

/**
 * Pure diagnostics report formatter for SMART telemetry, read scans and F3 capacity probes.
 *
 * The exporter never touches Android, the filesystem, or the device. Callers pass already
 * collected results and a format; the returned text can be shared, logged or saved by the
 * host. Device serial numbers and firmware revisions are deliberately never included:
 * reports stay safe to hand to someone else without leaking unit identity.
 */
object DiagnosticsReportExporter {

    enum class Format(val extension: String) {
        TXT("txt"),
        JSON("json"),
        CSV("csv"),
    }

    /**
     * One export request. Absent reports are omitted from the output; at least one must be
     * present. [smartThresholds] maps attribute IDs to the vendor thresholds from a separate
     * READ THRESHOLDS command; absent entries stay unknown instead of being invented.
     */
    data class Reports(
        val smart: SmartTelemetry? = null,
        val readScan: ScanReport? = null,
        val f3Probe: F3ProbeReport? = null,
        val smartThresholds: Map<Int, Int> = emptyMap(),
    )

    fun export(
        format: Format,
        reports: Reports,
        generatedAtEpochMs: Long? = null,
    ): String {
        require(reports.smart != null || reports.readScan != null || reports.f3Probe != null) {
            "no diagnostics report to export"
        }
        return when (format) {
            Format.TXT -> exportTxt(reports, generatedAtEpochMs)
            Format.JSON -> exportJson(reports, generatedAtEpochMs)
            Format.CSV -> exportCsv(reports, generatedAtEpochMs)
        }
    }

    fun exportTxt(reports: Reports, generatedAtEpochMs: Long? = null): String {
        val out = StringBuilder()
        out.appendLine("USB Multitool diagnostics report")
        generatedAtEpochMs?.let { out.appendLine("Generated: ${timestamp(it)}") }
        reports.smart?.let { appendSmartTxt(out, it, reports.smartThresholds) }
        reports.readScan?.let { appendReadScanTxt(out, it) }
        reports.f3Probe?.let { appendF3Txt(out, it) }
        return out.toString().trimEnd('\n') + "\n"
    }

    fun exportJson(reports: Reports, generatedAtEpochMs: Long? = null): String {
        val root = linkedMapOf<String, Any?>()
        root["schema"] = SCHEMA
        generatedAtEpochMs?.let { root["generatedAt"] = timestamp(it) }

        reports.smart?.let { smart ->
            val details = SmartAttributeCatalog.details(smart, reports.smartThresholds)
            root["smart"] = linkedMapOf<String, Any?>(
                "availability" to smart.availability.name,
                "checksumOk" to smart.checksumOk,
                "ataStatus" to smart.ataStatus,
                "ataError" to smart.ataError,
                "detail" to smart.detail,
                "model" to smart.identify?.model,
                "smartSupported" to smart.identify?.smartSupported,
                "smartEnabled" to smart.identify?.smartEnabled,
                "attributes" to details.map { detail ->
                    linkedMapOf<String, Any?>(
                        "id" to detail.id,
                        "idHex" to detail.idHex,
                        "name" to detail.label,
                        "nameKey" to detail.nameKey,
                        "current" to detail.current,
                        "worst" to detail.worst,
                        "threshold" to detail.threshold,
                        "raw" to detail.rawValue,
                        "decoded" to detail.decodedValue,
                        "unit" to detail.decodedUnit,
                        "note" to detail.parsedNote,
                        "status" to detail.healthStatus.name,
                    )
                },
            )
        }
        reports.readScan?.let { scan ->
            root["readScan"] = linkedMapOf<String, Any?>(
                "sectorsRead" to RawJson(scan.sectorsRead.toString()),
                "successfulBytes" to scan.successfulBytes,
                "elapsedNanos" to scan.elapsedNanos,
                "averageBytesPerSecond" to scan.averageBytesPerSecond,
                "failedRanges" to scan.failed.map { range ->
                    linkedMapOf<String, Any?>(
                        "first" to RawJson(range.first.toString()),
                        "last" to RawJson(range.last.toString()),
                    )
                },
            )
        }
        reports.f3Probe?.let { report ->
            root["f3Probe"] = linkedMapOf<String, Any?>(
                "fakeType" to report.fakeType.name,
                "realSizeBytes" to report.realSizeBytes,
                "announcedSizeBytes" to report.announcedSizeBytes,
                "wrap" to report.wrap,
                "cacheSizeBytes" to report.cacheSizeBytes,
                "blockOrder" to report.blockOrder,
                "blockSizeBytes" to blockSizeBytes(report.blockOrder),
                "restoredOk" to report.restoredOk,
            )
        }
        return jsonValue(root) + "\n"
    }

    fun exportCsv(reports: Reports, generatedAtEpochMs: Long? = null): String {
        val csv = CsvBuilder()
        csv.row("report", "schema", SCHEMA)
        generatedAtEpochMs?.let { csv.row("report", "generated_at", timestamp(it)) }

        reports.smart?.let { smart ->
            val details = SmartAttributeCatalog.details(smart, reports.smartThresholds)
            csv.row("smart", "availability", smart.availability.name)
            csv.row("smart", "checksum_ok", smart.checksumOk)
            csv.row("smart", "ata_status", smart.ataStatus)
            csv.row("smart", "ata_error", smart.ataError)
            csv.row("smart", "detail", smart.detail)
            csv.row("smart", "model", smart.identify?.model)
            csv.row("smart", "attribute_count", details.size)
            for (detail in details) {
                val prefix = "attribute.${detail.idHex}"
                csv.row("smart", "$prefix.name", detail.label)
                csv.row("smart", "$prefix.current", detail.current)
                csv.row("smart", "$prefix.worst", detail.worst)
                csv.row("smart", "$prefix.threshold", detail.threshold)
                csv.row("smart", "$prefix.raw", detail.rawValue)
                csv.row("smart", "$prefix.decoded", detail.decodedValue)
                csv.row("smart", "$prefix.unit", detail.decodedUnit)
                csv.row("smart", "$prefix.note", detail.parsedNote)
                csv.row("smart", "$prefix.status", detail.healthStatus.name)
            }
        }

        reports.readScan?.let { scan ->
            csv.row("read_scan", "sectors_read", scan.sectorsRead)
            csv.row("read_scan", "successful_bytes", scan.successfulBytes)
            csv.row("read_scan", "elapsed_nanos", scan.elapsedNanos)
            csv.row("read_scan", "average_bytes_per_second", scan.averageBytesPerSecond)
            csv.row("read_scan", "failed_count", scan.failed.size)
            for ((index, range) in scan.failed.withIndex()) {
                csv.row("read_scan", "failed_range.$index", "${range.first}..${range.last}")
            }
        }

        reports.f3Probe?.let { report ->
            csv.row("f3_probe", "fake_type", report.fakeType.name)
            csv.row("f3_probe", "real_size_bytes", report.realSizeBytes)
            csv.row("f3_probe", "announced_size_bytes", report.announcedSizeBytes)
            csv.row("f3_probe", "wrap", report.wrap)
            csv.row("f3_probe", "cache_size_bytes", report.cacheSizeBytes)
            csv.row("f3_probe", "block_order", report.blockOrder)
            csv.row("f3_probe", "block_size_bytes", blockSizeBytes(report.blockOrder))
            csv.row("f3_probe", "restored_ok", report.restoredOk)
        }
        return csv.build()
    }

    private fun appendSmartTxt(
        out: StringBuilder,
        smart: SmartTelemetry,
        thresholds: Map<Int, Int>,
    ) {
        val details = SmartAttributeCatalog.details(smart, thresholds)
        out.appendLine()
        out.appendLine("[SMART]")
        out.appendLine("Availability: ${smart.availability.name}")
        smart.identify?.model?.let { out.appendLine("Model: $it") }
        out.appendLine(
            "Checksum: " + when (smart.checksumOk) {
                true -> "ok"
                false -> "mismatch"
                null -> "unknown"
            },
        )
        smart.ataStatus?.let { out.appendLine("ATA status: ${hexByte(it)}") }
        smart.ataError?.let { out.appendLine("ATA error: ${hexByte(it)}") }
        smart.detail?.let { out.appendLine("Detail: $it") }
        out.appendLine("Attributes: ${details.size}")
        if (details.isEmpty()) {
            out.appendLine("  (no SMART attributes reported)")
            return
        }
        out.appendLine(
            String.format(
                Locale.US,
                "  %-5s %-32s %3s %5s %4s %18s %-8s %s",
                "ID",
                "ATTRIBUTE",
                "CUR",
                "WORST",
                "THR",
                "RAW",
                "STATUS",
                "DECODED",
            ),
        )
        for (detail in details) {
            out.appendLine(
                String.format(
                    Locale.US,
                    "  %-5s %-32s %3d %5d %4s %18d %-8s %s",
                    detail.idHex,
                    detail.label,
                    detail.current,
                    detail.worst,
                    detail.threshold?.toString() ?: "-",
                    detail.rawValue,
                    detail.healthStatus.name,
                    detail.parsedNote,
                ),
            )
        }
    }

    private fun appendReadScanTxt(out: StringBuilder, scan: ScanReport) {
        out.appendLine()
        out.appendLine("[READ SCAN]")
        out.appendLine("Sectors read: ${scan.sectorsRead}")
        out.appendLine(
            "Successful bytes: ${scan.successfulBytes} (${formatBinarySize(scan.successfulBytes)})",
        )
        out.appendLine(
            String.format(Locale.US, "Elapsed: %.3f s", scan.elapsedNanos / 1_000_000_000.0),
        )
        scan.formatAverageReadSpeed()?.let { out.appendLine("Average read speed: $it") }
        out.appendLine("Failed ranges: ${scan.failed.size}")
        for (range in scan.failed) out.appendLine("  ${range.first}..${range.last}")
    }

    private fun appendF3Txt(out: StringBuilder, report: F3ProbeReport) {
        out.appendLine()
        out.appendLine("[F3 CAPACITY PROBE]")
        out.appendLine("Fake type: ${report.fakeType.name}")
        out.appendLine(
            "Announced size: ${report.announcedSizeBytes} (${formatBinarySize(report.announcedSizeBytes)})",
        )
        out.appendLine("Real size: ${report.realSizeBytes} (${formatBinarySize(report.realSizeBytes)})")
        out.appendLine("Wrap: ${report.wrap}")
        out.appendLine(
            "Cache size: ${report.cacheSizeBytes} (${formatBinarySize(report.cacheSizeBytes)})",
        )
        val blockSize = blockSizeBytes(report.blockOrder)
        out.appendLine(
            if (blockSize != null) {
                "Block order: ${report.blockOrder} ($blockSize B blocks)"
            } else {
                "Block order: ${report.blockOrder}"
            },
        )
        out.appendLine("Restored: ${if (report.restoredOk) "ok" else "failed"}")
    }

    private fun blockSizeBytes(blockOrder: Int): Long? =
        if (blockOrder in 0..30) 1L shl blockOrder else null

    private fun hexByte(value: Int): String =
        "0x" + (value and 0xFF).toString(16).uppercase().padStart(2, '0')

    private fun timestamp(epochMs: Long): String = Instant.ofEpochMilli(epochMs).toString()

    private const val SCHEMA = "usb-multitool.diagnostics/1"

    /**
     * ULong does not extend [Number]; keep it as an exact decimal token in JSON instead of
     * narrowing it to Long.
     */
    private class RawJson(val token: String)

    private fun jsonValue(value: Any?, indent: Int = 0): String {
        val spaces = "  ".repeat(indent)
        val inner = "  ".repeat(indent + 1)
        return when (value) {
            null -> "null"
            is RawJson -> value.token
            is String -> "\"${jsonEscape(value)}\""
            is Boolean -> value.toString()
            is Number -> value.toString()
            is ULong -> value.toString()
            is Map<*, *> -> {
                if (value.isEmpty()) {
                    "{}"
                } else {
                    value.entries.joinToString(",\n") { (key, item) ->
                        "$inner\"${jsonEscape(key.toString())}\": ${jsonValue(item, indent + 1)}"
                    }.let { "{\n$it\n$spaces}" }
                }
            }
            is List<*> -> {
                if (value.isEmpty()) {
                    "[]"
                } else {
                    value.joinToString(",\n") { item ->
                        "$inner${jsonValue(item, indent + 1)}"
                    }.let { "[\n$it\n$spaces]" }
                }
            }
            else -> "\"${jsonEscape(value.toString())}\""
        }
    }

    private fun jsonEscape(text: String): String {
        val out = StringBuilder(text.length + 8)
        for (ch in text) {
            when (ch) {
                '\\' -> out.append("\\\\")
                '"' -> out.append("\\\"")
                '\b' -> out.append("\\b")
                '\u000C' -> out.append("\\f")
                '\n' -> out.append("\\n")
                '\r' -> out.append("\\r")
                '\t' -> out.append("\\t")
                else -> if (ch.code < 0x20) {
                    out.append("\\u").append(ch.code.toString(16).padStart(4, '0'))
                } else {
                    out.append(ch)
                }
            }
        }
        return out.toString()
    }

    private class CsvBuilder {
        private val out = StringBuilder("section,field,value\n")

        fun row(section: String, field: String, value: Any?) {
            out.append(csvField(section)).append(',')
                .append(csvField(field)).append(',')
                .append(csvField(value?.toString() ?: ""))
                .append('\n')
        }

        fun build(): String = out.toString()

        private fun csvField(value: String): String {
            val needsQuotes = value.any { it == ',' || it == '"' || it == '\n' || it == '\r' } ||
                value != value.trim()
            if (!needsQuotes) return value
            return "\"" + value.replace("\"", "\"\"") + "\""
        }
    }
}
