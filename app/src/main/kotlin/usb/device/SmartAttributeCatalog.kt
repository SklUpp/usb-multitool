package usb.device

import usb.formatBinarySize

/** Advisory severity for one decoded SMART attribute. */
enum class SmartHealthStatus { Normal, Warning, Critical }

/** How a standard attribute's raw 48-bit value is decoded for humans. */
enum class SmartValueKind {
    /** Vendor-defined counter; shown as a decimal raw value. */
    RAW,
    /** Plain decimal counter with an attribute-specific unit. */
    COUNTER,
    /** Low raw byte is degrees Celsius. */
    TEMPERATURE,
    /** Raw value is power-on hours. */
    HOURS,
    /** Normalized `current` value is remaining life percentage. */
    PERCENT_REMAINING,
    /** Raw value is a 512-byte LBA count. */
    LBA_COUNT,
}

data class SmartAttributeDefinition(
    val id: Int,
    /** Stable key for localized UI labels. */
    val nameKey: String,
    /** English fallback label used by reports and tests. */
    val label: String,
    val kind: SmartValueKind = SmartValueKind.RAW,
)

/**
 * Fully decoded attribute row. [threshold] is the vendor SMART threshold when the caller
 * supplied one (READ THRESHOLDS); it is never guessed here. [healthStatus] is this app's
 * advisory interpretation, not a device verdict.
 */
data class SmartAttributeDetail(
    val id: Int,
    val idHex: String,
    val nameKey: String,
    val label: String,
    val current: Int,
    val worst: Int,
    val threshold: Int?,
    val rawValue: Long,
    /** Primary decoded value in [decodedUnit], or null when the raw value has no general decoding. */
    val decodedValue: Long?,
    val decodedUnit: String?,
    val parsedNote: String,
    val healthStatus: SmartHealthStatus,
)

/**
 * Standard ATA SMART attribute catalog and advisory decoding.
 *
 * Everything here is pure: no transport, no device, no Android. Thresholds are advisory
 * heuristics for reporting; a vendor [SmartAttributeDetail.threshold] passed by the caller
 * always wins when deciding whether the drive is already below its own failure limit.
 */
object SmartAttributeCatalog {

    private class Decoded(val value: Long?, val unit: String?, val note: String)

    private val NAME_KEY_SEPARATORS = Regex("[^a-z0-9]+")

    private fun definition(
        id: Int,
        label: String,
        kind: SmartValueKind = SmartValueKind.RAW,
    ): SmartAttributeDefinition = SmartAttributeDefinition(
        id = id,
        nameKey = "smart.attr." + label.lowercase()
            .replace(NAME_KEY_SEPARATORS, "_")
            .trim('_'),
        label = label,
        kind = kind,
    )

    /** Common standard IDs; unknown IDs still decode through [definitionFor]. */
    val definitions: Map<Int, SmartAttributeDefinition> = listOf(
        definition(0x01, "Raw Read Error Rate", SmartValueKind.RAW),
        definition(0x02, "Throughput Performance", SmartValueKind.RAW),
        definition(0x03, "Spin-Up Time", SmartValueKind.RAW),
        definition(0x04, "Start/Stop Count", SmartValueKind.COUNTER),
        definition(0x05, "Reallocated Sector Count", SmartValueKind.COUNTER),
        definition(0x06, "Read Channel Margin", SmartValueKind.RAW),
        definition(0x07, "Seek Error Rate", SmartValueKind.RAW),
        definition(0x08, "Seek Time Performance", SmartValueKind.RAW),
        definition(0x09, "Power-On Hours", SmartValueKind.HOURS),
        definition(0x0A, "Spin Retry Count", SmartValueKind.COUNTER),
        definition(0x0B, "Recalibration Retries", SmartValueKind.COUNTER),
        definition(0x0C, "Power Cycle Count", SmartValueKind.COUNTER),
        definition(0x0D, "Soft Read Error Rate", SmartValueKind.RAW),
        definition(0x16, "Helium Level", SmartValueKind.RAW),
        definition(0x17, "Helium Level", SmartValueKind.RAW),
        definition(0x18, "Head Amplitude", SmartValueKind.RAW),
        definition(0x64, "Vendor Specific", SmartValueKind.RAW),
        definition(0xAA, "Reserved Block Count", SmartValueKind.RAW),
        definition(0xAB, "Program Fail Count", SmartValueKind.RAW),
        definition(0xAC, "Erase Fail Count", SmartValueKind.RAW),
        definition(0xAD, "Wear Leveling Count", SmartValueKind.COUNTER),
        definition(0xAE, "Unexpected Power Loss Count", SmartValueKind.COUNTER),
        definition(0xAF, "Power Loss Protection Failure", SmartValueKind.RAW),
        definition(0xB0, "Erase Fail Count", SmartValueKind.RAW),
        definition(0xB1, "Wear Range Delta", SmartValueKind.RAW),
        definition(0xB2, "Used Reserved Block Count", SmartValueKind.RAW),
        definition(0xB3, "Used Reserved Block Count Total", SmartValueKind.RAW),
        definition(0xB4, "Unused Reserved Block Count Total", SmartValueKind.RAW),
        definition(0xB5, "Program Fail Count Total", SmartValueKind.RAW),
        definition(0xB6, "Erase Fail Count Total", SmartValueKind.RAW),
        definition(0xB7, "Runtime Bad Block", SmartValueKind.RAW),
        definition(0xB8, "End-to-End Error", SmartValueKind.RAW),
        definition(0xB9, "Head Stability", SmartValueKind.RAW),
        definition(0xBA, "Induced Op-Vibration Detection", SmartValueKind.RAW),
        definition(0xBB, "Reported Uncorrectable Errors", SmartValueKind.COUNTER),
        definition(0xBC, "Command Timeout", SmartValueKind.COUNTER),
        definition(0xBD, "High Fly Writes", SmartValueKind.COUNTER),
        definition(0xBE, "Airflow Temperature", SmartValueKind.TEMPERATURE),
        definition(0xBF, "G-Sense Error Rate", SmartValueKind.RAW),
        definition(0xC0, "Power-Off Retract Count", SmartValueKind.COUNTER),
        definition(0xC1, "Load Cycle Count", SmartValueKind.COUNTER),
        definition(0xC2, "Temperature", SmartValueKind.TEMPERATURE),
        definition(0xC3, "Hardware ECC Recovered", SmartValueKind.RAW),
        definition(0xC4, "Reallocation Event Count", SmartValueKind.COUNTER),
        definition(0xC5, "Current Pending Sector Count", SmartValueKind.COUNTER),
        definition(0xC6, "Offline Uncorrectable Sector Count", SmartValueKind.COUNTER),
        definition(0xC7, "UltraDMA CRC Error Count", SmartValueKind.COUNTER),
        definition(0xC8, "Write Error Rate", SmartValueKind.RAW),
        definition(0xC9, "Soft Read Error Rate", SmartValueKind.RAW),
        definition(0xCA, "Data Address Mark Errors", SmartValueKind.COUNTER),
        definition(0xCB, "Run Out Cancel", SmartValueKind.COUNTER),
        definition(0xCC, "Soft ECC Correction", SmartValueKind.COUNTER),
        definition(0xCD, "Thermal Asperity Rate", SmartValueKind.COUNTER),
        definition(0xCE, "Flying Height", SmartValueKind.RAW),
        definition(0xCF, "Spin High Current", SmartValueKind.RAW),
        definition(0xD0, "Spin Buzz", SmartValueKind.RAW),
        definition(0xD1, "Offline Seek Performance", SmartValueKind.RAW),
        definition(0xD2, "Vibration During Write", SmartValueKind.RAW),
        definition(0xD3, "Vibration During Write", SmartValueKind.RAW),
        definition(0xD4, "Shock During Write", SmartValueKind.RAW),
        definition(0xDC, "Disk Shift", SmartValueKind.RAW),
        definition(0xDD, "G-Sense Error Rate", SmartValueKind.RAW),
        definition(0xDE, "Loaded Hours", SmartValueKind.HOURS),
        definition(0xDF, "Load/Unload Retry Count", SmartValueKind.COUNTER),
        definition(0xE0, "Load Friction", SmartValueKind.RAW),
        definition(0xE1, "Load/Unload Cycle Count", SmartValueKind.COUNTER),
        definition(0xE2, "Load-in Time", SmartValueKind.RAW),
        definition(0xE3, "Torque Amplification Count", SmartValueKind.COUNTER),
        definition(0xE4, "Power-Off Retract Count", SmartValueKind.COUNTER),
        definition(0xE5, "GMR Head Amplitude", SmartValueKind.RAW),
        definition(0xE6, "Temperature", SmartValueKind.TEMPERATURE),
        definition(0xE7, "SSD Life Left", SmartValueKind.PERCENT_REMAINING),
        definition(0xE8, "Available Reserved Space", SmartValueKind.RAW),
        definition(0xE9, "Media Wearout Indicator", SmartValueKind.PERCENT_REMAINING),
        definition(0xEA, "Average Erase Count", SmartValueKind.RAW),
        definition(0xEB, "Unexpected Power Loss Count", SmartValueKind.COUNTER),
        definition(0xF0, "Head Flying Hours", SmartValueKind.HOURS),
        definition(0xF1, "Total Host Writes", SmartValueKind.LBA_COUNT),
        definition(0xF2, "Total Host Reads", SmartValueKind.LBA_COUNT),
        definition(0xFA, "Read Error Retry Rate", SmartValueKind.RAW),
        definition(0xFB, "Minimum Spare", SmartValueKind.RAW),
        definition(0xFC, "Newly Added Bad Flash Block", SmartValueKind.RAW),
        definition(0xFE, "Free Fall Protection", SmartValueKind.RAW),
    ).associateBy { it.id }

    fun definitionFor(id: Int): SmartAttributeDefinition =
        definitions[id] ?: SmartAttributeDefinition(
            id = id,
            nameKey = "smart.attr.unknown",
            label = "Attribute ${idHex(id)}",
        )

    fun detail(attribute: SmartAttribute, threshold: Int? = null): SmartAttributeDetail {
        val def = definitionFor(attribute.id)
        val decoded = decode(attribute, def)
        return SmartAttributeDetail(
            id = attribute.id,
            idHex = idHex(attribute.id),
            nameKey = def.nameKey,
            label = def.label,
            current = attribute.current,
            worst = attribute.worst,
            threshold = threshold,
            rawValue = attribute.raw,
            decodedValue = decoded.value,
            decodedUnit = decoded.unit,
            parsedNote = decoded.note,
            healthStatus = healthStatus(attribute, threshold),
        )
    }

    fun details(
        telemetry: SmartTelemetry,
        thresholds: Map<Int, Int> = emptyMap(),
    ): List<SmartAttributeDetail> =
        telemetry.attributes.map { detail(it, thresholds[it.id]) }

    /** Temperature in °C from attribute 0xC2 or 0xBE; null when neither is reported. */
    fun temperatureCelsius(telemetry: SmartTelemetry): Int? {
        val attribute = telemetry.attributes.firstOrNull { it.id == 0xC2 }
            ?: telemetry.attributes.firstOrNull { it.id == 0xBE }
            ?: return null
        return (attribute.raw and 0xFF).toInt()
    }

    private fun decode(attribute: SmartAttribute, def: SmartAttributeDefinition): Decoded {
        val raw = attribute.raw
        return when (def.kind) {
            SmartValueKind.TEMPERATURE -> {
                val celsius = (raw and 0xFF).toInt()
                Decoded(celsius.toLong(), "°C", "$celsius °C")
            }
            SmartValueKind.HOURS -> Decoded(raw, "h", "$raw h")
            SmartValueKind.PERCENT_REMAINING ->
                Decoded(attribute.current.toLong(), "%", "${attribute.current}% remaining life")
            SmartValueKind.LBA_COUNT -> {
                val bytes = raw * 512L
                val direction = if (def.id == 0xF1) "written" else "read"
                Decoded(
                    raw,
                    "LBA",
                    "$raw LBAs $direction (${formatBinarySize(bytes)})",
                )
            }
            SmartValueKind.COUNTER -> Decoded(raw, counterUnit(def.id), counterNote(def.id, raw))
            SmartValueKind.RAW -> Decoded(raw, null, rawNote(attribute))
        }
    }

    private fun counterUnit(id: Int): String? = when (id) {
        0x05, 0xBB, 0xC5, 0xC6 -> "sectors"
        0x04, 0x0A, 0x0B, 0x0C, 0xC0, 0xC1, 0xDF, 0xE1, 0xE3, 0xE4 -> "count"
        0xC4 -> "events"
        0xC7, 0xCA, 0xCB, 0xCC, 0xCD -> "errors"
        0xBC, 0xBD -> "events"
        else -> null
    }

    private fun counterNote(id: Int, raw: Long): String = when (id) {
        0x05 -> "$raw reallocated sectors"
        0xBB -> "$raw reported uncorrectable errors"
        0xC4 -> "$raw reallocation events"
        0xC5 -> "$raw pending sectors"
        0xC6 -> "$raw offline uncorrectable sectors"
        0xC7 -> "$raw UltraDMA CRC errors"
        0x0C -> "$raw power cycles"
        0x04 -> "$raw start/stop cycles"
        else -> "$raw"
    }

    private fun rawNote(attribute: SmartAttribute): String =
        "raw 0x${attribute.raw.toString(16).uppercase()}"

    /**
     * Advisory severity. The caller's vendor threshold, when present, takes precedence:
     * `current <= threshold` means the drive itself considers the attribute failing.
     */
    private fun healthStatus(attribute: SmartAttribute, threshold: Int?): SmartHealthStatus {
        if (threshold != null && attribute.current <= threshold) return SmartHealthStatus.Critical
        val raw = attribute.raw
        return when (attribute.id) {
            0x05, 0xBB, 0xC5, 0xC6 -> when {
                raw >= 10L -> SmartHealthStatus.Critical
                raw > 0L -> SmartHealthStatus.Warning
                else -> SmartHealthStatus.Normal
            }
            0xC4 -> if (raw > 0L) SmartHealthStatus.Warning else SmartHealthStatus.Normal
            0xBE, 0xC2, 0xE6 -> when (val celsius = (raw and 0xFF).toInt()) {
                in 65..255 -> SmartHealthStatus.Critical
                in 55..64 -> SmartHealthStatus.Warning
                else -> SmartHealthStatus.Normal
            }
            0xE7, 0xE9 -> when {
                attribute.current <= 10 -> SmartHealthStatus.Critical
                attribute.current <= 20 -> SmartHealthStatus.Warning
                else -> SmartHealthStatus.Normal
            }
            else -> SmartHealthStatus.Normal
        }
    }

    fun idHex(id: Int): String =
        "0x" + id.toString(16).uppercase().padStart(2, '0')
}
