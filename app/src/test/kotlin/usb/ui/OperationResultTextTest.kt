package usb.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import usb.multitool.R

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class OperationResultTextTest {
    private val resources = RuntimeEnvironment.getApplication().resources

    @Test
    fun createdPartitionFormattedIsLocalized() {
        val input = "Created partition at LBA 2048 (100 sectors), formatted as FAT32"
        val localized = localizedOperationResult(input, resources)
        assertNotEquals(input, localized)
        assertEquals(
            resources.getString(R.string.op_result_partition_created_formatted, 2048L, 100L, "FAT32"),
            localized,
        )
    }

    @Test
    fun createdPartitionUnformattedIsLocalized() {
        val input = "Created partition at LBA 2048 (100 sectors), unformatted"
        assertEquals(
            resources.getString(R.string.op_result_partition_created_unformatted, 2048L, 100L),
            localizedOperationResult(input, resources),
        )
    }

    @Test
    fun renamedPartitionAndLabelChangeAreLocalized() {
        assertEquals(
            resources.getString(R.string.op_result_partition_renamed, 2048L, "DATA"),
            localizedOperationResult("Renamed partition at LBA 2048 to 'DATA'", resources),
        )
        assertEquals(
            resources.getString(R.string.op_result_volume_label_changed, "DATA", "USB", "FAT32"),
            localizedOperationResult("Volume label of DATA changed to 'USB' (FAT32)", resources),
        )
    }

    @Test
    fun gptRestoreAndRelocateAreLocalized() {
        assertEquals(
            resources.getString(R.string.op_result_gpt_restored, 34L, "backup.img", 3L, 999L),
            localizedOperationResult(
                "Restored 34 GPT critical sectors from backup.img: 3 partitions, backup at LBA 999 verified",
                resources,
            ),
        )
        assertEquals(
            resources.getString(R.string.op_result_gpt_relocated, 999L, 3L),
            localizedOperationResult("GPT backup relocated to LBA 999: 3 partitions kept", resources),
        )
    }

    @Test
    fun unknownTextPassesThroughUnchanged() {
        assertEquals(
            "some provider detail",
            localizedOperationResult("some provider detail", resources),
        )
    }
}
