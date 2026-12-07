// Host-only stub: the real normalizedRestorePath lives in DiagnosticsScreen.kt and needs
// android.net.Uri/DocumentsContract. script/run-ui-host-check.sh compiles this instead.
package usb.ui

internal fun normalizedRestorePath(uri: String): String = uri
