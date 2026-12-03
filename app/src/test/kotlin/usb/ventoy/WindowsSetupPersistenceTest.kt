package usb.ventoy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class WindowsSetupPersistenceTest {
    private fun root(json: String): Map<*, *> =
        MiniJson.parse(json) as Map<*, *>

    private fun entries(json: String): List<Map<*, *>> {
        val raw = root(json)["persistence"] as List<*>
        return raw.map { it as Map<*, *> }
    }

    @Test
    fun createsPersistenceEntryAndPreservesUnrelatedJson() {
        val existing =
            """
            {
              "control": [{"VTOY_DEFAULT_SEARCH_ROOT": "/ISO"}],
              "menu_alias": [{"image": "/ISO/other.iso", "alias": "Other"}]
            }
            """.trimIndent()
        val json =
            WindowsSetup.applyPersistence(
                existingJson = existing,
                isoPath = "/ISO/ubuntu.iso",
                backendPath = "/persistence/ubuntu.dat",
                autosel = 1,
            )
        val parsed = root(json)
        assertEquals(
            listOf(mapOf("VTOY_DEFAULT_SEARCH_ROOT" to "/ISO")),
            (parsed["control"] as List<*>).map { (it as Map<*, *>).entries.associate { e -> e.key.toString() to e.value } },
        )
        assertTrue(json.contains("menu_alias"))
        val entry = entries(json).single()
        assertEquals("/ISO/ubuntu.iso", entry["image"])
        assertEquals(listOf("/persistence/ubuntu.dat"), entry["backend"])
        assertEquals(1, (entry["autosel"] as Number).toInt())
    }

    @Test
    fun bareImageNameUsesLegacyIsoDirectory() {
        val json =
            WindowsSetup.applyPersistence(
                existingJson = "{}",
                isoPath = "ubuntu.iso",
                backendPath = "/persistence/ubuntu.dat",
            )
        assertEquals("/ISO/ubuntu.iso", entries(json).single()["image"])
        assertEquals(listOf("/persistence/ubuntu.dat"), entries(json).single()["backend"])
    }

    @Test
    fun duplicatePairIsCollapsedAndUpdated() {
        val existing =
            """
            {
              "persistence": [
                {"image": "/ISO/ubuntu.iso", "backend": ["/p/a.dat"], "autosel": 1, "note": "keep"},
                {"image": "/iso/UBUNTU.iso", "backend": "/p/a.dat"},
                {"image": "/ISO/ubuntu.iso", "backend": ["/p/b.dat"]}
              ]
            }
            """.trimIndent()
        val json =
            WindowsSetup.applyPersistence(
                existingJson = existing,
                isoPath = "/ISO/ubuntu.iso",
                backendPath = "/p/a.dat",
                autosel = 2,
            )
        val parsed = entries(json)
        assertEquals(1, parsed.size)
        assertEquals("/ISO/ubuntu.iso", parsed[0]["image"])
        assertEquals(listOf("/p/a.dat", "/p/b.dat"), parsed[0]["backend"])
        assertEquals(2, (parsed[0]["autosel"] as Number).toInt())
        assertEquals("keep", parsed[0]["note"])
    }

    @Test
    fun nonArrayPersistenceIsRefused() {
        assertThrows(IllegalStateException::class.java) {
            WindowsSetup.applyPersistence(
                existingJson = """{"persistence":{"image":"/ISO/x.iso"}}""",
                isoPath = "/ISO/x.iso",
                backendPath = "/p/x.dat",
            )
        }
    }

    @Test
    fun relativeBackendIsRefused() {
        assertThrows(IllegalArgumentException::class.java) {
            WindowsSetup.applyPersistence(
                existingJson = "{}",
                isoPath = "/ISO/x.iso",
                backendPath = "p/x.dat",
            )
        }
    }

    @Test
    fun traversalBackendIsRefused() {
        assertThrows(IllegalArgumentException::class.java) {
            WindowsSetup.applyPersistence(
                existingJson = "{}",
                isoPath = "/ISO/x.iso",
                backendPath = "/p/../x.dat",
            )
        }
    }

    @Test
    fun autoselZeroIsValidAndOutOfRangeIsRefused() {
        val json =
            WindowsSetup.applyPersistence(
                existingJson = "{}",
                isoPath = "/ISO/x.iso",
                backendPath = "/p/x.dat",
                autosel = 0,
            )
        assertEquals(0, (entries(json).single()["autosel"] as Number).toInt())
        assertThrows(IllegalArgumentException::class.java) {
            WindowsSetup.applyPersistence(
                existingJson = "{}",
                isoPath = "/ISO/x.iso",
                backendPath = "/p/x.dat",
                autosel = 2,
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            WindowsSetup.applyPersistence(
                existingJson = "{}",
                isoPath = "/ISO/x.iso",
                backendPath = "/p/x.dat",
                autosel = -1,
            )
        }
    }

    @Test
    fun secondBackendForSameImageIsMergedIntoExistingArray() {
        val existing =
            """{"persistence":[{"image":"/ISO/x.iso","backend":["/p/a.dat"],"autosel":1}]}"""
        val json =
            WindowsSetup.applyPersistence(
                existingJson = existing,
                isoPath = "/ISO/x.iso",
                backendPath = "/p/b.dat",
                autosel = 2,
            )
        val entry = entries(json).single()
        assertEquals(listOf("/p/a.dat", "/p/b.dat"), entry["backend"])
        assertEquals(2, (entry["autosel"] as Number).toInt())
    }

    @Test
    fun duplicateBackendInExistingEntriesIsDeduplicated() {
        val existing =
            """{"persistence":[{"image":"/ISO/x.iso","backend":["/p/a.dat","/p/a.dat"]}]}"""
        val json =
            WindowsSetup.applyPersistence(
                existingJson = existing,
                isoPath = "/ISO/x.iso",
                backendPath = "/p/a.dat",
            )
        assertEquals(listOf("/p/a.dat"), entries(json).single()["backend"])
    }
}
