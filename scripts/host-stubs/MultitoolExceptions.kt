// Host-only stand-ins for exception types that live beside Android/native code.
// Compiled instead of those files by scripts/run-ui-host-check.sh; never shipped.
package usb.multitool

class EjectStaleCloseException(cause: Throwable) : IllegalStateException(
    "USB attachment changed during eject and the fenced close was not confirmed: " +
        (cause.message ?: cause.javaClass.simpleName),
    cause,
)
