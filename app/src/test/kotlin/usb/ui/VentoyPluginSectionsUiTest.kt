package usb.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import usb.fs.FilesystemId

/** Read-back of `/ventoy/ventoy.json` plugin sections feeding the plugin editor. */
class VentoyPluginSectionsUiTest {
    private fun state(epoch: Long = 0L) = AppUiState(
        presence = DevicePresence.Ready,
        device = DeviceIdentity(
            label = "Test Stick",
            capacityBytes = 8_000_000_000uL,
            attachGeneration = 1L,
        ),
        partitions = listOf(
            PartitionTab(
                id = "1",
                name = "Ventoy",
                readOnly = false,
                startLba = 2048uL,
                sectorCount = 4096uL,
                filesystemId = FilesystemId.FAT,
            ),
        ),
        selectedPartitionId = "1",
        diskSectorSize = 512,
        ventoyCacheEpoch = epoch,
    )

    private fun loaded() = VentoyPluginSectionsUi(
        hasTheme = true,
        themeFile = "/ventoy/theme/alt.txt",
        menuAlias = listOf(VentoyPluginAliasUi("/ISO/a.iso", "Alpha")),
        autoMemdisk = listOf("/ISO/mem.iso"),
        injection = listOf(VentoyPluginInjectionUi("/ISO/i.iso", "/ventoy/inject.zip")),
    )

    @Test
    fun loadRequestsAReadWithCurrentEpoch() {
        val result = UiReducer.reduce(state(epoch = 7L), UiIntent.LoadVentoyPluginSections)
        assertEquals(1L, result.state.ventoyPluginSectionsRequest)
        assertTrue(result.state.ventoyPluginSectionsLoading)
        assertNull(result.state.ventoyPluginSectionsError)
        val effect = result.effects.single() as UiEffect.ReadVentoyPluginSections
        assertEquals(1L, effect.requestToken)
        assertEquals(7L, effect.epoch)
    }

    @Test
    fun secondLoadWhileInFlightIsIgnored() {
        val first = UiReducer.reduce(state(), UiIntent.LoadVentoyPluginSections)
        val second = UiReducer.reduce(first.state, UiIntent.LoadVentoyPluginSections)
        assertEquals(first.state.ventoyPluginSectionsRequest, second.state.ventoyPluginSectionsRequest)
        assertTrue(second.effects.isEmpty())
    }

    @Test
    fun currentAnswerPopulatesSections() {
        val requested = UiReducer.reduce(state(), UiIntent.LoadVentoyPluginSections).state
        val token = requested.ventoyPluginSectionsRequest
        val loaded = UiReducer.reduce(
            requested,
            UiIntent.SetVentoyPluginSections(requestToken = token, sections = loaded()),
        ).state
        assertFalse(loaded.ventoyPluginSectionsLoading)
        assertEquals(loaded(), loaded.ventoyPluginSections)
        assertEquals(1L, loaded.ventoyPluginSectionsRevision)
    }

    @Test
    fun staleTokenOrEpochIsIgnored() {
        val requested = UiReducer.reduce(state(), UiIntent.LoadVentoyPluginSections).state
        val token = requested.ventoyPluginSectionsRequest

        val staleToken = UiReducer.reduce(
            requested,
            UiIntent.SetVentoyPluginSections(requestToken = token - 1, sections = loaded()),
        ).state
        assertNull(staleToken.ventoyPluginSections)
        assertTrue(staleToken.ventoyPluginSectionsLoading)

        val staleEpoch = UiReducer.reduce(
            state(epoch = 3L).copy(
                ventoyPluginSectionsRequest = token,
                ventoyPluginSectionsLoading = true,
            ),
            UiIntent.SetVentoyPluginSections(
                requestToken = token,
                epoch = 2L,
                sections = loaded(),
            ),
        ).state
        assertNull(staleEpoch.ventoyPluginSections)
        assertTrue(staleEpoch.ventoyPluginSectionsLoading)
    }

    @Test
    fun readErrorClearsAnyPreviousSnapshot() {
        val requested = UiReducer.reduce(state(), UiIntent.LoadVentoyPluginSections).state
        val token = requested.ventoyPluginSectionsRequest
        val applied = UiReducer.reduce(
            requested,
            UiIntent.SetVentoyPluginSections(requestToken = token, sections = loaded()),
        ).state
        val failed = UiReducer.reduce(
            applied,
            UiIntent.SetVentoyPluginSections(requestToken = token, error = "disk read failed"),
        ).state
        assertNull(failed.ventoyPluginSections)
        assertEquals("disk read failed", failed.ventoyPluginSectionsError)
        assertFalse(failed.ventoyPluginSectionsLoading)
        // A failure must not convince the prefill effect that a file was read.
        assertEquals(1L, failed.ventoyPluginSectionsRevision)
    }

    @Test
    fun invalidatingStickCachesDropsSections() {
        val requested = UiReducer.reduce(state(), UiIntent.LoadVentoyPluginSections).state
        val token = requested.ventoyPluginSectionsRequest
        val applied = UiReducer.reduce(
            requested,
            UiIntent.SetVentoyPluginSections(requestToken = token, sections = loaded()),
        ).state
        val invalidated = UiReducer.reduce(
            applied,
            UiIntent.InvalidateVentoyStickCaches,
        ).state
        assertNull(invalidated.ventoyPluginSections)
        assertFalse(invalidated.ventoyPluginSectionsLoading)
    }

    @Test
    fun removalOnlySaveIsNotAnEmptySubmission() {
        assertTrue(VentoyPluginSettings().isEmpty)
        assertFalse(VentoyPluginSettings(removeTheme = true).isEmpty)
        assertFalse(VentoyPluginSettings(removeMenuAlias = true).isEmpty)
        assertFalse(VentoyPluginSettings(removeAutoMemdisk = true).isEmpty)
        assertFalse(VentoyPluginSettings(removeInjection = true).isEmpty)
    }

    @Test
    fun savedRemovalBlanksTheDraftButKeepsFlagsForTheHost() {
        val payload = VentoyPluginSettings(
            themeFile = "/ventoy/theme/a.txt",
            menuAliasImage = "/ISO/a.iso",
            menuAliasLabel = "A",
            removeTheme = true,
            removeMenuAlias = true,
        )
        val result = UiReducer.reduce(state(), UiIntent.SaveVentoyPlugins(payload))
        assertEquals("", result.state.ventoyPlugins.themeFile)
        assertEquals("", result.state.ventoyPlugins.menuAliasImage)
        assertEquals("", result.state.ventoyPlugins.menuAliasLabel)
        val effect = result.effects.filterIsInstance<UiEffect.SaveVentoyPlugins>().single()
        assertEquals("/ventoy/theme/a.txt", effect.plugins.themeFile)
        assertTrue(effect.plugins.removeTheme)
        assertTrue(effect.plugins.removeMenuAlias)
    }
}
