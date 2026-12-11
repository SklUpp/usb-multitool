package usb.operation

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
