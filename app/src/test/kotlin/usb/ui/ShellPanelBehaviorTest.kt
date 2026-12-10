package usb.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
    private fun ready(deviceKey: String = "1:usb1") = AppUiState(
        presence = DevicePresence.Ready,
        device = DeviceIdentity.of(
            label = "Stick",
            capacityBytes = 8_000_000_000uL,
            serialNumber = "S1",
            attachGeneration = 1L,
            deviceKey = deviceKey,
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
        val toggled = UiReducer.reduce(amoled, UiIntent.ToggleTheme).state
        assertFalse(toggled.themeMode == AppThemeMode.Amoled)
        assertFalse(toggled.darkTheme)
    }

    @Test
    fun filesSortKeepsFoldersFirstAndOrdersWithinGroups() {
        val files = listOf(
            FileEntry("z.iso", false, 10uL),
            FileEntry("B", true, 0uL),
            FileEntry("a.bin", false, 30uL),
            FileEntry("a", true, 0uL),
        )
        val base = ready().copy(files = files)
        val byName = base.copy(filesSortOrder = FilesSortOrder.NameAsc).sortedFiles()
        assertEquals(listOf("a", "B", "a.bin", "z.iso"), byName.map { it.name })
        val bySize = base.copy(filesSortOrder = FilesSortOrder.SizeDesc).sortedFiles()
        assertEquals(listOf("a", "B", "a.bin", "z.iso"), bySize.map { it.name })
        val byType = base.copy(filesSortOrder = FilesSortOrder.Type).sortedFiles()
        assertEquals(listOf("a", "B", "a.bin", "z.iso"), byType.map { it.name })
    }

    @Test
    fun selectionTracksRegularFilesOnly() {
        val state = ready().copy(
            files = listOf(
                FileEntry("dir", true, 0uL),
                FileEntry("one.iso", false, 1uL),
                FileEntry("two.iso", false, 2uL),
            ),
        )
        val selected = UiReducer.reduce(state, UiIntent.ToggleFileSelection("one.iso")).state
        assertEquals(setOf("one.iso"), selected.selectedFileNames)
        val folderIgnored =
            UiReducer.reduce(selected, UiIntent.ToggleFileSelection("dir")).state
        assertEquals(setOf("one.iso"), folderIgnored.selectedFileNames)
        val all = UiReducer.reduce(folderIgnored, UiIntent.SelectAllFiles).state
        assertEquals(setOf("one.iso", "two.iso"), all.selectedFileNames)
        val cleared = UiReducer.reduce(all, UiIntent.ClearFilesSelection).state
        assertTrue(cleared.selectedFileNames.isEmpty())
    }

    @Test
    fun secondDriveIsListedWithoutDisturbingTheActiveOperation() {
        val active = ready()
        val running = active.copy(
            operation = OperationProgress(
                state = OperationState.Running,
                token = usb.service.OperationTokenGenerator.next(),
                title = OperationTitle.Destructive(DestructiveAction.RAW_WRITE),
            ),
        )
        val second = DeviceIdentity.of(
            label = "Other",
            capacityBytes = 4_000uL,
            serialNumber = "S2",
            attachGeneration = 2L,
            deviceKey = "2:usb2",
        )
        val updated = UiReducer.reduce(
            running,
            UiIntent.AttachedDevicesChanged(
                listOf(
                    AttachedUsbDrive(active.device!!.deviceKey!!, active.device!!),
                    AttachedUsbDrive("2:usb2", second),
                ),
            ),
        ).state
        assertEquals(second, updated.secondDriveNotice)
        assertEquals(running.operation, updated.operation)
        assertEquals(active.device, updated.device)
        val switched = UiReducer.reduce(updated, UiIntent.SelectUsbDevice("2:usb2")).state
        assertEquals(active.device, switched.device)
        val dismissed = UiReducer.reduce(updated, UiIntent.DismissSecondDriveNotice).state
        assertNull(dismissed.secondDriveNotice)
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
    }
}
