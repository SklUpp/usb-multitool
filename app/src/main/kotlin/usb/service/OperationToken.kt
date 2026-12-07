package usb.service

import java.util.concurrent.atomic.AtomicLong

/** Stable identity for one submitted operation instance. */
@JvmInline
value class OperationToken(val value: Long)

/** Allocates tokens once per process; zero is never issued. */
object OperationTokenGenerator {
    private val next = AtomicLong(0L)

    fun next(): OperationToken = OperationToken(
        next.updateAndGet { current ->
            if (current == Long.MAX_VALUE) {
                throw IllegalStateException("Operation token exhausted")
            }
            current + 1L
        },
    )
}
