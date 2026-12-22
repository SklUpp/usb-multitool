package usb.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Behaviour of the adaptive navigation suite gates: Settings and Diagnostics stay
 * reachable while a disk operation runs, while disk-mutating work tabs lock.
 */
class ShellPanelBehaviorTest {
    @Test
    fun settingsAndDiagnosticsOpenWhileLocked() {
        for (target in listOf(ShellTab.Settings, ShellTab.Diagnostics)) {
            assertFalse(
                "read-only $target must open during an operation",
                shellTabSwitchBlocked(
                    tab = target,
                    selected = ShellTab.Files,
                    operationLocked = true,
                    readOnlyReturn = null,
                ),
            )
        }
    }

    @Test
    fun lockedWorkTabsStayBlocked() {
        for (target in listOf(ShellTab.Ventoy, ShellTab.Partitions)) {
            assertTrue(
                shellTabSwitchBlocked(
                    tab = target,
                    selected = ShellTab.Files,
                    operationLocked = true,
                    readOnlyReturn = ShellTab.Files,
                ),
            )
        }
    }

    @Test
    fun readOnlyReturnIsAlwaysAllowed() {
        assertFalse(
            shellTabSwitchBlocked(
                tab = ShellTab.Files,
                selected = ShellTab.Settings,
                operationLocked = true,
                readOnlyReturn = ShellTab.Files,
            ),
        )
        assertFalse(
            shellTabSwitchBlocked(
                tab = ShellTab.Diagnostics,
                selected = ShellTab.Settings,
                operationLocked = true,
                readOnlyReturn = null,
            ),
        )
    }

    @Test
    fun idleAllowsEveryPrimaryTab() {
        for (tab in PrimaryShellTabs) {
            assertFalse(
                shellTabSwitchBlocked(
                    tab = tab,
                    selected = ShellTab.Files,
                    operationLocked = false,
                    readOnlyReturn = null,
                ),
            )
        }
    }

    @Test
    fun filesContentVisibilityFollowsPresenceAndPickerOwnership() {
        assertTrue(shellTabContentVisible(ShellTab.Files, DevicePresence.Ready, pickOpen = false))
        assertFalse(shellTabContentVisible(ShellTab.Files, DevicePresence.Absent, pickOpen = false))
        assertTrue(
            "an open pick session stays mounted while the stick is gone",
            shellTabContentVisible(ShellTab.Files, DevicePresence.Absent, pickOpen = true),
        )
        assertTrue(shellTabContentVisible(ShellTab.Ventoy, DevicePresence.Absent, pickOpen = false))
    }
}

class NavigationStateBehaviorTest {
    private fun ready() = AppUiState(
        presence = DevicePresence.Ready,
        device = DeviceIdentity.of(
            label = "Stick",
            capacityBytes = 8_000_000_000uL,
            serialNumber = "S1",
            attachGeneration = 1L,
        ),
    )

    @Test
    fun themeModesCycleThroughExplicitSelections() {
        val dark = ready()
        assertTrue(dark.darkTheme)
        val light = UiReducer.reduce(dark, UiIntent.SetThemeMode(AppThemeMode.Light)).state
        assertFalse(light.darkTheme)
        val amoled = UiReducer.reduce(light, UiIntent.SetThemeMode(AppThemeMode.Amoled)).state
        assertTrue(amoled.darkTheme)
    }

    @Test
    fun filesSortKeepsFoldersFirstAndOrdersWithinGroups() {
        val files = listOf(
            FileEntry("z.iso", false, 10uL),
            FileEntry("B", true, 0uL),
            FileEntry("a.bin", false, 30uL),
            FileEntry("a", true, 0uL),
        )
        val base = ready().copy(
            filesScreen = ready().filesScreen.copy(
                files = files,
            )
        )
        val byName = base.copy(
            filesScreen = base.filesScreen.copy(
                filesSortOrder = FilesSortOrder.NameAsc,
            )
        ).sortedFiles()
        assertEquals(listOf("a", "B", "a.bin", "z.iso"), byName.map { it.name })
        val bySize = base.copy(
            filesScreen = base.filesScreen.copy(
                filesSortOrder = FilesSortOrder.SizeDesc,
            )
        ).sortedFiles()
        assertEquals(listOf("a", "B", "a.bin", "z.iso"), bySize.map { it.name })
        val byType = base.copy(
            filesScreen = base.filesScreen.copy(
                filesSortOrder = FilesSortOrder.Type,
            )
        ).sortedFiles()
        assertEquals(listOf("a", "B", "a.bin", "z.iso"), byType.map { it.name })
    }

    @Test
    fun selectionTracksFilesAndFolders() {
        val state = ready().copy(
            selectedPartitionId = "1",
            partitions = listOf(
                PartitionTab("1", "VENTOY", readOnly = false, startLba = 0uL, sectorCount = 2048uL),
            ),
            filesScreen = ready().filesScreen.copy(
                files = listOf(
                    FileEntry("dir", true, 0uL),
                    FileEntry("one.iso", false, 1uL),
                    FileEntry("two.iso", false, 2uL),
                ),
            ),
        )
        val selected = UiReducer.reduce(state, UiIntent.ToggleFileSelection("one.iso")).state
        assertEquals(setOf("one.iso"), selected.filesScreen.selection.names)
        assertEquals("/", selected.filesScreen.selection.directory)
        val folderSelected =
            UiReducer.reduce(selected, UiIntent.ToggleFileSelection("dir")).state
        assertEquals(setOf("one.iso", "dir"), folderSelected.filesScreen.selection.names)
        val all = UiReducer.reduce(folderSelected, UiIntent.SelectAllFiles).state
        assertEquals(setOf("one.iso", "two.iso", "dir"), all.filesScreen.selection.names)
        val cleared = UiReducer.reduce(all, UiIntent.ClearFilesSelection).state
        assertTrue(cleared.filesScreen.selection.names.isEmpty())
    }

    @Test
    fun pickModeKeepsExactlyOneRegularFile() {
        val base = ready()
        val identity = requireNotNull(base.device).identity
        val state = base.copy(
            filesScreen = base.filesScreen.copy(
                filesListingState = FilesListingState.Loaded,
                files = listOf(
                    FileEntry("dir", true, 0uL),
                    FileEntry("one.iso", false, 1uL),
                    FileEntry("two.iso", false, 2uL),
                ),
                selection = FilesSelection(
                    directory = "/",
                    identity = identity,
                    attachGeneration = 1L,
                    partitionId = "1",
                ),
            ),
            filesPickMode = FilesPickMode(
                sessionId = "s1",
                purpose = FilesPickPurpose.WindowsImage,
                returnTab = ShellTab.Ventoy,
                target = FilesPickTarget.File,
                identity = identity,
                attachGeneration = 1L,
                partitionId = "1",
                startLba = null,
                sectorCount = null,
            ),
        )
        val first = UiReducer.reduce(state, UiIntent.ToggleFileSelection("one.iso")).state
        assertEquals(setOf("one.iso"), first.filesScreen.selection.names)
        val second = UiReducer.reduce(first, UiIntent.ToggleFileSelection("two.iso")).state
        assertEquals(setOf("two.iso"), second.filesScreen.selection.names)
        val folder = UiReducer.reduce(second, UiIntent.ToggleFileSelection("dir")).state
        assertEquals(setOf("two.iso"), folder.filesScreen.selection.names)
        val all = UiReducer.reduce(folder, UiIntent.SelectAllFiles).state
        assertEquals(setOf("two.iso"), all.filesScreen.selection.names)
    }

    @Test
    fun rawVerifyModeKeepsBooleanCoherentAndValidatesHash() {
        val state = ready()
        val quick = UiReducer.reduce(state, UiIntent.SetRawVerifyMode(RawVerifyMode.Quick)).state
        assertEquals(RawVerifyMode.Quick, quick.rawVerifyMode)
        assertTrue(quick.rawVerifyReadback)
        val none = UiReducer.reduce(quick, UiIntent.SetRawVerifyMode(RawVerifyMode.None)).state
        assertEquals(RawVerifyMode.None, none.rawVerifyMode)
        assertFalse(none.rawVerifyReadback)
        val typed = UiReducer.reduce(
            none,
            UiIntent.SetRawExpectedSha256("ABC"),
        ).state
        assertEquals("abc", typed.rawExpectedSha256)
        assertFalse(typed.rawExpectedSha256Valid)
        val full = UiReducer.reduce(
            typed,
            UiIntent.SetRawExpectedSha256("a".repeat(64)),
        ).state
        assertTrue(full.rawExpectedSha256Valid)
    }

    @Test
    fun smartRowsAndExporterCoverSummaryFacts() {
        val smart = SmartOutcome(
            availability = usb.device.SmartAvailability.Available,
            model = "Drive",
            serial = "SER",
            attributeCount = 3,
            reallocatedRaw = 0L,
            checksumOk = true,
        )
        val rows = smart.attributeRows()
        assertTrue(rows.any { it.name == "Model" && it.value == "Drive" })
        assertTrue(rows.any { it.id == "reallocated" })
        val txt = DiagnosticsReportExporter.render(
            DiagnosticsExportFormat.Txt,
            smart,
            ready().device,
        )
        assertTrue(txt.contains("Model: Drive"))
        val json = DiagnosticsReportExporter.render(
            DiagnosticsExportFormat.Json,
            smart,
            null,
        )
        assertTrue(json.contains("\"model\""))
        val csv = DiagnosticsReportExporter.render(
            DiagnosticsExportFormat.Csv,
            smart,
            null,
        )
        assertTrue(csv.startsWith("device,capacity_bytes,serial"))

        // Non-SMART facts (F3/exFAT/Ventoy) belong in every format, not only TXT.
        val facts = listOf(ReportFact("F3 fake-capacity probe", "type=GOOD", "restored"))
        val txtWithFacts = DiagnosticsReportExporter.render(
            DiagnosticsExportFormat.Txt,
            smart,
            null,
            facts = facts,
        )
        assertTrue(txtWithFacts.contains("Diagnostics:\nF3 fake-capacity probe: type=GOOD (restored)"))
        val jsonWithFacts = DiagnosticsReportExporter.render(
            DiagnosticsExportFormat.Json,
            smart,
            null,
            facts = facts,
        )
        assertTrue(jsonWithFacts.contains("\"diagnostics\": ["))
        assertTrue(jsonWithFacts.contains("\"status\": \"restored\""))
        val csvWithFacts = DiagnosticsReportExporter.render(
            DiagnosticsExportFormat.Csv,
            smart,
            null,
            facts = facts,
        )
        assertTrue(csvWithFacts.contains("fact,F3 fake-capacity probe,type=GOOD,,restored"))
    }
}
