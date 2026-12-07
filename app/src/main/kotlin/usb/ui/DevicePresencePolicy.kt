package usb.ui

/** Content can act on a live stick: ready or mid-operation (Busy still shows it). */
internal fun usbContentAvailable(presence: DevicePresence): Boolean =
    presence == DevicePresence.Ready || presence == DevicePresence.Busy

/** No stick to act on: absent or physically detached (unlike Busy/PermissionRequired). */
internal fun isUsbDetached(presence: DevicePresence): Boolean =
    presence == DevicePresence.Absent || presence == DevicePresence.Disconnected
