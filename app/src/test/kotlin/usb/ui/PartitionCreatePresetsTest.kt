package usb.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PartitionCreatePresetsTest {
    @Test
    fun presetsLeadWithMaxAndRespectTheRemainingRoom() {
        val presets = createSizePresets(availableMib = 10_000UL, maxSizeMib = 4_000UL)
        assertEquals(
            listOf(4_000UL, 2_000UL, 1_000UL, 1_024UL),
            presets.map { it.sizeMib },
        )
        assertEquals(CreateSizePresetKind.Max, presets.first().kind)
        assertEquals("GiB shortcut above the room must be dropped", 4, presets.size)
    }

    @Test
    fun gibShortcutsOnlyAppearWhenTheyFitTheRegion() {
        val presets = createSizePresets(availableMib = 10_000UL, maxSizeMib = 10_000UL)
        assertEquals(
            listOf(10_000UL, 5_000UL, 2_500UL, 1_024UL, 4_096UL),
            presets.map { it.sizeMib },
        )
        assertTrue(createSizePresets(availableMib = 1_000UL, maxSizeMib = 1_000UL)
            .none { it.kind == CreateSizePresetKind.Gib })
    }

    @Test
    fun presetApplicationClampsAndFallsBackToTheRegionBase() {
        assertEquals(
            CreateRangeMib(9_000UL, 10_000UL),
            applyCreateSizePreset(10_000UL, currentStartMib = 9_000UL, requestedSizeMib = 10_000UL),
        )
        assertEquals(
            CreateRangeMib(0UL, 512UL),
            applyCreateSizePreset(10_000UL, currentStartMib = 20_000UL, requestedSizeMib = 512UL),
        )
        assertEquals(
            CreateRangeMib(0UL, 1UL),
            applyCreateSizePreset(10_000UL, currentStartMib = 0UL, requestedSizeMib = 0UL),
        )
    }

    @Test
    fun subMibRegionsOfferNoPresetsOrRanges() {
        assertTrue(createSizePresets(availableMib = 0UL, maxSizeMib = 0UL).isEmpty())
        assertEquals(
            listOf(CreateSizePreset(CreateSizePresetKind.Max, 1UL)),
            createSizePresets(availableMib = 1UL, maxSizeMib = 1UL),
        )
        assertNull(applyCreateSizePreset(0UL, currentStartMib = 0UL, requestedSizeMib = 1UL))
    }
}
