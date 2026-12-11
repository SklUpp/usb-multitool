package usb.ui

import androidx.lifecycle.SavedStateHandle

/**
 * Persists only the selected work [ShellTab] across Activity/process recreation.
 * Settings is a Navigation 3 route and is never restored into [AppUiState.tab];
 * an older handle holding it reads as absent. Device, partitions, files, and
 * operations stay session-scoped and are never restored.
 */
object ShellTabPersistence {
    const val KEY = "usb.ui.shell_tab"

    fun read(handle: SavedStateHandle): ShellTab? =
        decode(handle.get<Any?>(KEY) as? String)?.takeIf { it.isWorkTab }

    fun write(handle: SavedStateHandle, tab: ShellTab) {
        if (tab.isWorkTab) handle[KEY] = encode(tab)
    }

    fun encode(tab: ShellTab): String = tab.name

    fun decode(raw: String?): ShellTab? =
        raw?.let { name -> ShellTab.entries.firstOrNull { it.name == name } }
}
