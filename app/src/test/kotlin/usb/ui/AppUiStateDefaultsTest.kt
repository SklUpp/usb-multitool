package usb.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import usb.ventoy.VentoyBundledControlKeyCatalog

/**
 * AppUiState defaults that must hold before any host load lands: the offline
 * bundled control-key catalog (moved here from the pure-Ventoy host suite, which
 * compiles without usb.ui sources) and the Settings theme behaviour.
 */
class AppUiStateDefaultsTest {
    @Test
    fun bundledControlKeyCatalogIsTheDefault() {
        val state = AppUiState()
        assertEquals(VentoyBundledControlKeyCatalog.catalog, state.ventoyControlKeyCatalog)
        assertFalse(state.ventoyControlKeyCatalogLoading)
        assertEquals(null, state.ventoyControlKeyCatalogError)
        assertEquals(0L, state.ventoyControlKeyCatalogRequest)
    }

    @Test
    fun themeDefaultsToSystemAndResolvesAgainstOs() {
        val state = AppUiState()
        assertEquals(AppThemeMode.System, state.themeMode)
        assertTrue(state.isDarkTheme(systemDark = true))
        assertFalse(state.isDarkTheme(systemDark = false))
        // Backward-compatible boolean defaults to dark for System.
        assertTrue(state.darkTheme)
    }

    @Test
    fun setThemeModeAppliesExplicitSelections() {
        val light =
            UiReducer.reduce(AppUiState(), UiIntent.SetThemeMode(AppThemeMode.Light)).state
        assertEquals(AppThemeMode.Light, light.themeMode)
        assertFalse(light.darkTheme)
        assertFalse(light.isDarkTheme(systemDark = true))

        val amoled = UiReducer.reduce(light, UiIntent.SetThemeMode(AppThemeMode.Amoled)).state
        assertEquals(AppThemeMode.Amoled, amoled.themeMode)
        assertTrue(amoled.darkTheme)
        assertTrue(amoled.isDarkTheme(systemDark = false))
        // Unrelated defaults survive a theme switch.
        assertEquals(AppThemeMode.System, AppUiState().themeMode)
        assertEquals(ShellTab.Files, amoled.tab)
    }
}
