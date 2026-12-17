package usb.multitool

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import androidx.core.content.ContextCompat
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import usb.device.MassStorageDiscovery
import usb.device.UsbPermissionPolicy

/**
 * Owns USB attach/detach receiver registration and permission request fencing.
 * [MainActivity] remains the [Listener] and still owns batch-picker clears on detach.
 */
class UsbAttachController(
    private val context: Context,
    private val listener: Listener,
) {
    interface Listener {
        fun onAttached(device: UsbDevice, hasPermission: Boolean, manager: UsbManager)

        fun onDetached(device: UsbDevice?)

        fun onPermissionResult(device: UsbDevice?, granted: Boolean, manager: UsbManager?)

        /** Fired when the selected device key is cleared by detach (before [onDetached]). */
        fun onSelectionCleared() {}

        /** A mass-storage device exposes only UAS; the BOT engine cannot open it. */
        fun onUasOnlyAttached(device: UsbDevice) {}
    }

    private var pendingUsbPermissionKey: String? = null
    private var pendingUsbPermissionToken: String? = null
    private var deniedUsbPermissionKey: String? = null
    /** Key that already used its single post-denial retry while still attached. */
    private var deniedUsbPermissionRetriedKey: String? = null
    private var selectedUsbDeviceKey: String? = null
    private var usbReceiverRegistered = false

    private val usbReceiver =
        object : BroadcastReceiver() {
            override fun onReceive(ctx: Context, intent: Intent) {
                val usbManager = context.getSystemService(Context.USB_SERVICE) as? UsbManager
                val device =
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
                    } else {
                        @Suppress("DEPRECATION")
                        intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)
                    }

                when (intent.action) {
                    UsbManager.ACTION_USB_DEVICE_ATTACHED -> {
                        if (device != null && usbManager != null) {
                            if (MassStorageDiscovery.findBotInterface(device) != null) {
                                selectUsbDevice(device)
                                val hasPerm = usbManager.hasPermission(device)
                                listener.onAttached(device, hasPerm, usbManager)
                                if (!hasPerm) requestUsbPermission(usbManager, device)
                            } else if (isUasOnly(device)) {
                                listener.onUasOnlyAttached(device)
                            }
                        }
                    }
                    UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                        if (device == null ||
                            selectedUsbDeviceKey ==
                            UsbPermissionPolicy.key(device.deviceId, device.deviceName)
                        ) {
                            forgetSelection()
                            listener.onSelectionCleared()
                        }
                        listener.onDetached(device)
                    }
                    ACTION_USB_PERMISSION -> {
                        val granted =
                            intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                        val callbackKey =
                            device?.let { UsbPermissionPolicy.key(it.deviceId, it.deviceName) }
                        val callbackToken = intent.getStringExtra(EXTRA_USB_PERMISSION_TOKEN)
                        val liveDevice =
                            UsbPermissionPolicy.currentMatch(
                                device,
                                usbManager?.deviceList?.values.orEmpty(),
                            )
                        if (liveDevice != null &&
                            UsbPermissionPolicy.accepts(
                                pendingUsbPermissionKey,
                                callbackKey,
                                selectedUsbDeviceKey,
                                pendingUsbPermissionToken,
                                callbackToken,
                            ) &&
                            MassStorageDiscovery.findBotInterface(liveDevice) != null
                        ) {
                            pendingUsbPermissionKey = null
                            pendingUsbPermissionToken = null
                            if (granted) {
                                deniedUsbPermissionKey = null
                                deniedUsbPermissionRetriedKey = null
                            } else {
                                deniedUsbPermissionKey = callbackKey
                            }
                            listener.onPermissionResult(liveDevice, granted, usbManager)
                        }
                    }
                }
            }
        }

    fun start() {
        if (usbReceiverRegistered) return
        val filter =
            IntentFilter().apply {
                addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
                addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
                addAction(ACTION_USB_PERMISSION)
            }
        // Only system USB attach/detach and our own PendingIntent broadcast arrive here,
        // so the receiver is not exported (ContextCompat keeps the 2-arg call below API 33).
        ContextCompat.registerReceiver(
            context,
            usbReceiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        usbReceiverRegistered = true
    }

    fun stop() {
        if (!usbReceiverRegistered) return
        runCatching { context.unregisterReceiver(usbReceiver) }
        usbReceiverRegistered = false
    }

    fun probeAttachedDevice(intent: Intent?): Boolean {
        val usbManager = context.getSystemService(Context.USB_SERVICE) as? UsbManager ?: return false
        val deviceFromIntent = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent?.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent?.getParcelableExtra(UsbManager.EXTRA_DEVICE)
            }
        }.getOrNull()
        intent?.removeExtra(UsbManager.EXTRA_DEVICE)

        val currentDevices = usbManager.deviceList
        val validFromIntent =
            deviceFromIntent?.let { dev ->
                currentDevices[dev.deviceName]?.takeIf {
                    MassStorageDiscovery.findBotInterface(it) != null
                }
            }
        val device =
            validFromIntent
                ?: currentDevices.values.firstOrNull {
                    MassStorageDiscovery.findBotInterface(it) != null
                }
        if (device != null) {
            val previousKey = selectedUsbDeviceKey
            selectUsbDevice(device)
            if (previousKey != null && previousKey != selectedUsbDeviceKey) {
                listener.onSelectionCleared()
            }
            val hasPerm = usbManager.hasPermission(device)
            listener.onAttached(device, hasPerm, usbManager)
            if (!hasPerm) {
                requestUsbPermission(usbManager, device)
            }
            return true
        }
        // A UAS-only stick has no BOT interface, but the user still needs the reason instead
        // of a bare "connect a drive". Report it and treat the probe as handled so onStart
        // does not overwrite the status with a generic "absent".
        val uasOnly = currentDevices.values.firstOrNull { isUasOnly(it) }
        if (uasOnly != null) {
            // Probe saw no BOT interface: any cached BOT attachment is stale (for example
            // a same-key stick replaced by a UAS-only one while the receiver was stopped).
            listener.onDetached(null)
            listener.onUasOnlyAttached(uasOnly)
            clearSelectionFromProbe()
            return true
        }
        clearSelectionFromProbe()
        return false
    }

    /** Probe-side detach equivalent: clearing/replacing selection drops bound batch picks. */
    private fun clearSelectionFromProbe() {
        val hadSelection = selectedUsbDeviceKey != null
        forgetSelection()
        if (hadSelection) listener.onSelectionCleared()
    }

    /**
     * User-initiated permission retry from the empty state. A previous denial is cleared so
     * the Android dialog can appear again; without this the retry gate would stay closed
     * until the stick is physically re-plugged.
     */
    fun requestPermissionForAttached() {
        val usbManager = context.getSystemService(Context.USB_SERVICE) as? UsbManager ?: return
        val device = usbManager.deviceList.values.firstOrNull {
            MassStorageDiscovery.findBotInterface(it) != null
        } ?: return
        val previousKey = selectedUsbDeviceKey
        selectUsbDevice(device, resetPermission = true)
        if (previousKey != null && previousKey != selectedUsbDeviceKey) {
            listener.onSelectionCleared()
        }
        val hasPerm = usbManager.hasPermission(device)
        listener.onAttached(device, hasPerm, usbManager)
        if (!hasPerm) requestUsbPermission(usbManager, device)
    }

    /** True when no BOT interface exists but a UAS (protocol 0x62) one does. */
    fun isUasOnly(device: UsbDevice): Boolean {
        if (MassStorageDiscovery.findBotInterface(device) != null) return false
        for (i in 0 until device.interfaceCount) {
            val intf = device.getInterface(i)
            if (intf.interfaceClass == USB_CLASS_MASS_STORAGE &&
                intf.interfaceProtocol == PROTOCOL_UAS
            ) {
                return true
            }
        }
        return false
    }

    fun forgetSelection() {
        selectedUsbDeviceKey = null
        pendingUsbPermissionKey = null
        pendingUsbPermissionToken = null
        deniedUsbPermissionKey = null
        deniedUsbPermissionRetriedKey = null
    }

    private fun selectUsbDevice(device: UsbDevice, resetPermission: Boolean = false) {
        val key = UsbPermissionPolicy.key(device.deviceId, device.deviceName)
        if (resetPermission || selectedUsbDeviceKey != key) {
            pendingUsbPermissionKey = null
            pendingUsbPermissionToken = null
            deniedUsbPermissionKey = null
            deniedUsbPermissionRetriedKey = null
        }
        selectedUsbDeviceKey = key
    }

    private fun requestUsbPermission(usbManager: UsbManager, device: UsbDevice) {
        val key = UsbPermissionPolicy.key(device.deviceId, device.deviceName)
        val decision =
            UsbPermissionRetryGate.prepareRequest(
                key,
                UsbPermissionRetryGate.State(
                    pendingKey = pendingUsbPermissionKey,
                    deniedKey = deniedUsbPermissionKey,
                    retriedKey = deniedUsbPermissionRetriedKey,
                ),
            )
        deniedUsbPermissionKey = decision.state.deniedKey
        deniedUsbPermissionRetriedKey = decision.state.retriedKey
        if (!decision.shouldRequest) return
        val requestCode = usbPermissionRequestCounter.incrementAndGet().toInt()
        val token = UUID.randomUUID().toString()
        pendingUsbPermissionKey = key
        pendingUsbPermissionToken = token
        val flags =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            } else {
                PendingIntent.FLAG_UPDATE_CURRENT
            }
        val permissionIntent =
            PendingIntent.getBroadcast(
                context,
                requestCode,
                Intent(ACTION_USB_PERMISSION)
                    .setPackage(context.packageName)
                    .putExtra(EXTRA_USB_PERMISSION_TOKEN, token),
                flags,
            )
        usbManager.requestPermission(device, permissionIntent)
    }

    companion object {
        private const val USB_CLASS_MASS_STORAGE = 0x08
        private const val PROTOCOL_UAS = 0x62
        const val ACTION_USB_PERMISSION = "usb.multitool.USB_PERMISSION"
        const val EXTRA_USB_PERMISSION_TOKEN = "usb.multitool.USB_PERMISSION_TOKEN"
        private val usbPermissionRequestCounter = AtomicLong()
    }
}
