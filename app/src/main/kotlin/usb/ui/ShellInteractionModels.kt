package usb.ui

/**
 * Which tab may render its content. An open Files pick session stays mounted even when the
 * stick disappears: the reducer still owns exit/cancel, and hiding it would strand the
 * session behind a disabled header with no visible close control.
 */
internal fun shellTabContentVisible(
    tab: ShellTab,
    presence: DevicePresence,
    pickOpen: Boolean,
): Boolean =
    when {
        tab == ShellTab.Files && pickOpen -> true
        tab == ShellTab.Files || tab == ShellTab.Partitions -> usbContentAvailable(presence)
        else -> true
    }

/**
 * Navigation-suite gating. Settings and Diagnostics are read-only destinations and stay
 * reachable while a disk operation owns the USB lane; only disk-mutating work tabs lock.
 */
internal fun shellTabSwitchBlocked(
    tab: ShellTab,
    selected: ShellTab,
    operationLocked: Boolean,
    readOnlyReturn: ShellTab?,
): Boolean =
    tab != selected && tab != ShellTab.Diagnostics && tab != ShellTab.Settings &&
        !((selected == ShellTab.Settings || selected == ShellTab.Diagnostics) &&
            tab == readOnlyReturn) && operationLocked

/** Four primary destinations shown in the adaptive navigation suite. */
internal val PrimaryShellTabs = listOf(
    ShellTab.Files,
    ShellTab.Ventoy,
    ShellTab.Partitions,
    ShellTab.Diagnostics,
)

internal data class ShellTabEntry(val tab: ShellTab, val enabled: Boolean)

internal data class ShellTabsModel(val entries: List<ShellTabEntry>)
