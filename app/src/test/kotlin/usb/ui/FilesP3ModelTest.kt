package usb.ui

import org.junit.Assert.assertEquals
import org.junit.Test
import usb.fs.FilesystemId
import java.util.Locale

/** P3 Files checklist: Collator sorting, whole-disk display name, write badge classes. */
class FilesP3ModelTest {
    private fun file(name: String, sizeBytes: ULong = 1uL) = FileEntry(name, false, sizeBytes)
    private fun folder(name: String) = FileEntry(name, true, 0uL)

    @Test
    fun collatorSortsYoNextToYeInsteadOfByCodepoint() {
        val entries = listOf(
            file("Ёлка"),
            file("Жук"),
            file("Аист"),
            file("Ёж"),
            file("Яша"),
            file("Ель"),
        )
        val sorted = sortFileEntries(entries, FilesSortOrder.NameAsc, Locale.forLanguageTag("ru"))
        assertEquals(listOf("Аист", "Ёж", "Ёлка", "Ель", "Жук", "Яша"), sorted.map { it.name })
    }

    @Test
    fun collatorIgnoresCaseWithDeterministicTieBreak() {
        val entries = listOf(file("banana"), file("apple"), file("Apple"), file("Cherry"))
        val sorted = sortFileEntries(entries, FilesSortOrder.NameAsc, Locale.US)
        assertEquals(listOf("Apple", "apple", "banana", "Cherry"), sorted.map { it.name })
    }

    @Test
    fun foldersStayFirstAndOrdersApplyWithinGroups() {
        val entries = listOf(
            file("a.bin", 1uL),
            folder("Я"),
            file("z.bin", 100uL),
            folder("А"),
        )
        val byNameDesc = sortFileEntries(
            entries,
            FilesSortOrder.NameDesc,
            Locale.forLanguageTag("ru"),
        )
        assertEquals(listOf("Я", "А", "z.bin", "a.bin"), byNameDesc.map { it.name })

        val bySize = sortFileEntries(
            entries,
            FilesSortOrder.SizeDesc,
            Locale.forLanguageTag("ru"),
        )
        assertEquals(listOf("А", "Я", "z.bin", "a.bin"), bySize.map { it.name })
    }

    @Test
    fun typeSortGroupsByExtensionThenCollatorName() {
        val entries = listOf(file("c.txt"), folder("docs"), file("a.md"), file("b.txt"))
        val sorted = sortFileEntries(entries, FilesSortOrder.Type, Locale.US)
        assertEquals(listOf("docs", "a.md", "b.txt", "c.txt"), sorted.map { it.name })
    }

    @Test
    fun partitionDisplayNameDoesNotRepeatWholeDiskLabel() {
        val wholeDisk = PartitionTab(
            id = "whole",
            name = "Ubuntu",
            readOnly = true,
            volumeLabel = "Ubuntu",
            wholeDisk = true,
        )
        assertEquals("Ubuntu", partitionDisplayName(wholeDisk))
        assertEquals(
            "Ubuntu",
            partitionDisplayName(wholeDisk.copy(volumeLabel = "  ubuntu ")),
        )
        assertEquals(
            "Ventoy (DATA)",
            partitionDisplayName(
                PartitionTab(id = "1", name = "Ventoy", readOnly = false, volumeLabel = "DATA"),
            ),
        )
    }

    @Test
    fun writeBadgeKindSeparatesImageReadOnlyFromUnverified() {
        assertEquals(
            WriteAccessBadgeKind.ImageReadOnly,
            writeAccessBadgeKind(PartitionWriteAccess.Unknown, FilesystemId.ISO),
        )
        assertEquals(
            WriteAccessBadgeKind.ReadWrite,
            writeAccessBadgeKind(PartitionWriteAccess.ReadWrite, FilesystemId.ISO),
        )
        assertEquals(
            WriteAccessBadgeKind.ReadOnly,
            writeAccessBadgeKind(PartitionWriteAccess.DriverReadOnly, FilesystemId.FAT),
        )
        assertEquals(
            WriteAccessBadgeKind.NotVerified,
            writeAccessBadgeKind(PartitionWriteAccess.Unknown, FilesystemId.FAT),
        )
        assertEquals(
            WriteAccessBadgeKind.ReadWrite,
            writeAccessBadgeKind(PartitionWriteAccess.ReadWrite, FilesystemId.FAT),
        )
    }
}
