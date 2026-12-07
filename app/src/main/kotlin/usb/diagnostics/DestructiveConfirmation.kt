package usb.diagnostics

/** User-confirmed disk identity and capacity for destructive mutations. */
data class DestructiveConfirmation(
    val identity: String,
    val capacityBytes: ULong,
) {
    fun requireMatch(identity: String, liveCapacityBytes: ULong) {
        if (this.identity != identity || capacityBytes != liveCapacityBytes) {
            throw ConfirmationMismatchException(
                "confirmed identity=${this.identity} capacity=$capacityBytes " +
                    "but live identity=$identity capacity=$liveCapacityBytes",
            )
        }
    }
}

class ConfirmationMismatchException(message: String) : Exception(message)

/** First [PARTITION_METADATA_SECTORS] LBAs hold MBR/GPT/alignment gap. */
const val PARTITION_METADATA_SECTORS: ULong = 2048UL
