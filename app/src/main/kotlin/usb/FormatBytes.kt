package usb

import java.util.Locale

/** Binary rate label; Locale.US default keeps unit tests deterministic; UI passes app locale. */
fun formatBinaryBytesPerSecond(bytesPerSecond: Long, locale: Locale = Locale.US): String {
    require(bytesPerSecond >= 0L) { "rate must be non-negative" }
    val ru = locale.language == "ru"
    if (bytesPerSecond < 1024L) return if (ru) "$bytesPerSecond Б/с" else "$bytesPerSecond B/s"
    val kib = bytesPerSecond / 1024.0
    if (kib < 1024.0) return String.format(locale, if (ru) "%.1f КиБ/с" else "%.1f KiB/s", kib)
    val mib = kib / 1024.0
    if (mib < 1024.0) return String.format(locale, if (ru) "%.2f МиБ/с" else "%.2f MiB/s", mib)
    val gib = mib / 1024.0
    return String.format(locale, if (ru) "%.2f ГиБ/с" else "%.2f GiB/s", gib)
}
/** Binary byte count; default stays deterministic for host tests, UI passes app locale. */
fun formatBinarySize(bytes: Long, locale: Locale = Locale.US): String {
    require(bytes >= 0L) { "size must be non-negative" }
    val ru = locale.language == "ru"
    if (bytes < 1024L) return if (ru) "$bytes Б" else "$bytes B"
    val kib = bytes / 1024.0
    if (kib < 1024.0) return String.format(locale, if (ru) "%.1f КиБ" else "%.1f KiB", kib)
    val mib = kib / 1024.0
    if (mib < 1024.0) return String.format(locale, if (ru) "%.2f МиБ" else "%.2f MiB", mib)
    return String.format(locale, if (ru) "%.2f ГиБ" else "%.2f GiB", mib / 1024.0)
}
/**
 * Whole seconds left from [bytesDone] to [bytesTotal] at [bytesPerSecond].
 * Null (omit ETA) when the total is unknown, speed is not positive, or nothing
 * remains. Ceiling division without `remaining + speed - 1` overflow.
 */
fun remainingSeconds(bytesDone: Long, bytesTotal: Long, bytesPerSecond: Long): Long? {
    if (bytesTotal <= 0L || bytesPerSecond <= 0L) return null
    val remaining = bytesTotal - bytesDone.coerceAtLeast(0L)
    if (remaining <= 0L) return null
    return (remaining - 1L) / bytesPerSecond + 1L
}

/** Numeric clock label; the surrounding sentence stays a localized resource. */
fun formatEtaDuration(totalSeconds: Long): String {
    require(totalSeconds >= 0L) { "ETA must be non-negative" }
    val hours = totalSeconds / 3600L
    val minutes = (totalSeconds % 3600L) / 60L
    val seconds = totalSeconds % 60L
    val mm = minutes.toString().padStart(2, '0')
    val ss = seconds.toString().padStart(2, '0')
    return if (hours > 0L) "$hours:$mm:$ss" else "${totalSeconds / 60L}:$ss"
}
