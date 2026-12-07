// Host-only stand-ins for exception types that live beside Android/native code.
// Compiled instead of those files by scripts/run-ui-host-check.sh; never shipped.
package usb.ventoy

import java.io.IOException

class ImageTooLargeException(message: String) : IOException(message)

class ImageEmptyException(message: String) : IOException(message)

class ImageSizeMismatchException(message: String) : IOException(message)
