package usb.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure persistence wizard facts: label limit, image filter, paths. */
class VentoyPersistenceUiTest {
    @Test
    fun labelFitsFifteenUtf8Bytes() {
        assertFalse(persistenceLabelFits(""))
        assertTrue(persistenceLabelFits("casper-rw"))
        assertTrue(persistenceLabelFits("a".repeat(15)))
        assertFalse(persistenceLabelFits("a".repeat(16)))
        // Multibyte characters count by UTF-8 bytes, not chars: 7 x 2-byte = 14 fits, 8 x 2-byte = 16 does not.
        assertTrue(persistenceLabelFits("é".repeat(7)))
        assertFalse(persistenceLabelFits("é".repeat(8)))
        // Cyrillic preset-style label: 6 letters x 2 bytes + "-rw" = 15 bytes.
        assertTrue(persistenceLabelFits("каспер-rw"))
        assertFalse(persistenceLabelFits("каспер-rwx"))
    }

    @Test
    fun imageFilterMatchesBootImageExtensionsOnly() {
        assertTrue(isPersistenceImage("/ISO/ubuntu.iso"))
        assertTrue(isPersistenceImage("Ubuntu.ISO"))
        assertTrue(isPersistenceImage("/images/rescue.img"))
        assertFalse(isPersistenceImage("/ISO/win.wim"))
        assertFalse(isPersistenceImage("/ISO/ubuntu.iso.txt"))
        assertFalse(isPersistenceImage("iso"))
        assertFalse(isPersistenceImage(""))
    }

    @Test
    fun candidateFilterKeepsImagesInScanOrder() {
        val candidates = listOf(
            RawSourceCandidate("/ventoy/ventoy.json", "ventoy.json", 10L, "1"),
            RawSourceCandidate("/ISO/debian.iso", "debian.iso", 20L, "1"),
            RawSourceCandidate("/README.txt", "README.txt", 30L, "1"),
            RawSourceCandidate("/ISO/arch.img", "arch.img", 40L, "1"),
        )

        assertEquals(
            listOf("/ISO/debian.iso", "/ISO/arch.img"),
            filterPersistenceImages(candidates).map { it.path },
        )
        assertEquals(emptyList<RawSourceCandidate>(), filterPersistenceImages(emptyList()))
    }

    @Test
    fun relativePathStripsStickRootSlash() {
        assertEquals("ISO/ubuntu.iso", persistenceRelativePath("/ISO/ubuntu.iso"))
        assertEquals("ubuntu.iso", persistenceRelativePath("/ubuntu.iso"))
        assertEquals("", persistenceRelativePath("/"))
        assertEquals("ISO/ubuntu.iso", persistenceRelativePath("ISO/ubuntu.iso"))
    }

    @Test
    fun derivedDatPathMirrorsImageName() {
        assertEquals("/ventoy/ubuntu.dat", persistenceDatPath("/ISO/ubuntu.iso"))
        assertEquals("/ventoy/arch.dat", persistenceDatPath("/ISO/arch.img"))
        assertEquals("/ventoy/README.dat", persistenceDatPath("/ISO/README"))
        assertEquals("", persistenceDatPath(""))
    }
}
