package usb.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import usb.partition.TableScheme

class DiagnosticsSettingsP3Test {

    @Test
    fun gptTableBlockMapsEveryScheme() {
        assertEquals(GptTableBlock.None, gptTableBlock(TableScheme.GPT))
        assertEquals(GptTableBlock.Mbr, gptTableBlock(TableScheme.MBR))
        assertEquals(GptTableBlock.NotGpt, gptTableBlock(TableScheme.HYBRID))
        assertEquals(GptTableBlock.NotGpt, gptTableBlock(null))
    }

    @Test
    fun middleEllipsizedPathLeavesShortPathsUnchanged() {
        assertEquals("/backup/disk.img", middleEllipsizedPath("/backup/disk.img"))
        assertEquals("", middleEllipsizedPath(""))
    }

    @Test
    fun middleEllipsizedPathKeepsBothEndsAtExactLength() {
        val path = "/storage/emulated/0/backup/usb-rescue-2027/disk.img"
        val result = middleEllipsizedPath(path, maxLength = 32)
        assertEquals(32, result.length)
        assertEquals(path.take(16), result.take(16))
        assertEquals(path.takeLast(15), result.takeLast(15))
        assertEquals('…', result[16])
    }

    @Test
    fun middleEllipsizedPathHandlesMinimumLength() {
        val result = middleEllipsizedPath("abcdef", maxLength = 2)
        assertEquals(2, result.length)
        assertEquals('…', result[1])
    }

    @Test
    fun middleEllipsizedPathRejectsTooSmallMaxLength() {
        assertThrows(IllegalArgumentException::class.java) {
            middleEllipsizedPath("abcdef", maxLength = 1)
        }
    }
}
