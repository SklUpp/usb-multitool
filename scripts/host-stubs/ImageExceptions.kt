// Host-only stand-ins for exception types that live beside Android/native code.
// Compiled instead of those files by scripts/run-ui-host-check.sh; never shipped.
package usb.image

import java.util.concurrent.CancellationException

class ImageCancelledException(message: String = "image write cancelled") :
    CancellationException(message)

class ImageTooLargeException(message: String) : Exception(message)

class ImageVerifyException(
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)
