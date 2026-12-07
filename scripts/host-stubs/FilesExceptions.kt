// Host-only stand-ins for exception types that live beside Android/native code.
// Compiled instead of those files by scripts/run-ui-host-check.sh; never shipped.
package usb.files

class AttachmentChangedException : IllegalStateException("USB attachment changed")

class EjectedException :
    IllegalStateException("USB attachment was safely removed; rescan or reconnect")
