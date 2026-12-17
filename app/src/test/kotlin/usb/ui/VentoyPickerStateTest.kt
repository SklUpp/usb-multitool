package usb.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VentoyPickerStateTest {
    @Test
    fun selectionIsIndependentFromRowExpansion() {
        val picker = OfficialPickerState()

        picker.toggleExpanded("VTOY_MENU_TIMEOUT")
        assertTrue(picker.isExpanded("VTOY_MENU_TIMEOUT"))
        assertFalse(picker.isSelected("VTOY_MENU_TIMEOUT"))
        assertEquals(0, picker.selectedCount)

        picker.setSelected("VTOY_MENU_TIMEOUT", true)
        picker.toggleExpanded("VTOY_MENU_TIMEOUT")
        assertFalse(picker.isExpanded("VTOY_MENU_TIMEOUT"))
        assertTrue(picker.isSelected("VTOY_MENU_TIMEOUT"))
        assertEquals(1, picker.selectedCount)
    }

    @Test
    fun typingValueAutoSelectsKeyAndClearsProblem() {
        val picker = OfficialPickerState()
        picker.setProblem("VTOY_DEFAULT_MENU_MODE", "required")
        assertEquals("required", picker.problemFor("VTOY_DEFAULT_MENU_MODE"))

        picker.setValue("VTOY_DEFAULT_MENU_MODE", "1")
        assertTrue(picker.isSelected("VTOY_DEFAULT_MENU_MODE"))
        assertEquals(1, picker.selectedCount)
        assertEquals("1", picker.valueFor("VTOY_DEFAULT_MENU_MODE"))
        assertNull(picker.problemFor("VTOY_DEFAULT_MENU_MODE"))

        // Clearing a typed value keeps the explicit batch selection.
        picker.setValue("VTOY_DEFAULT_MENU_MODE", "")
        assertTrue(picker.isSelected("VTOY_DEFAULT_MENU_MODE"))
    }

    @Test
    fun batchSelectionMarksMultipleKeysForAdd() {
        val picker = OfficialPickerState()
        picker.setSelected("VTOY_SECONDARY_MENU_MODE", true)
        picker.setSelected("VTOY_MENU_TIMEOUT", true)
        assertEquals(2, picker.selectedCount)

        picker.setSelected("VTOY_SECONDARY_MENU_MODE", false)
        assertEquals(1, picker.selectedCount)
        assertFalse(picker.isSelected("VTOY_SECONDARY_MENU_MODE"))
        assertTrue(picker.isSelected("VTOY_MENU_TIMEOUT"))
    }

    @Test
    fun pruneDropsStaleCatalogKeysAndRecomputesCount() {
        val picker = OfficialPickerState()
        picker.setSelected("KEEP", true)
        picker.setSelected("GONE", true)
        picker.setValue("KEEP", "value")
        picker.setProblem("GONE", "old error")
        picker.expand("GONE")

        picker.prune(setOf("KEEP"))

        assertEquals(1, picker.selectedCount)
        assertTrue(picker.isSelected("KEEP"))
        assertFalse(picker.isSelected("GONE"))
        assertEquals("value", picker.valueFor("KEEP"))
        assertNull(picker.problemFor("GONE"))
        assertFalse(picker.isExpanded("GONE"))
    }

    @Test
    fun clearQueryClearsProblemsButKeepsSelectedValues() {
        val picker = OfficialPickerState()
        picker.query = "VTOY"
        picker.setSelected("VTOY_MENU_TIMEOUT", true)
        picker.setValue("VTOY_MENU_TIMEOUT", "30")
        picker.setProblem("VTOY_MENU_TIMEOUT", "stale error")

        picker.clearQuery()

        assertEquals("", picker.query)
        assertNull(picker.problemFor("VTOY_MENU_TIMEOUT"))
        assertEquals("30", picker.valueFor("VTOY_MENU_TIMEOUT"))
        assertTrue(picker.isSelected("VTOY_MENU_TIMEOUT"))
    }
}
