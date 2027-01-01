package usb.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import usb.diagnostics.RescueMap
import usb.image.ImageFormat

/**
 * P1.6: the Diagnostics backup/restore card is reachable without a stick so SAF
 * files can be picked and inspected offline. The reducer must accept those
 * pick/inspect intents with no device attached, while every destructive or
 * disk-writing request stays refused with the presence reason.
 */
class DiagnosticsNoDeviceRestoreTest {
    private fun noDevice(): AppUiState = AppUiState()

    private val imageUri = "content://docs/stick.img"
    private val mapUri = "content://docs/stick.map"
    private val gptUri = "content://docs/gpt.bin"

    private fun imageInspection() =
        RescueImageInspection(imageUri, "stick.img", 1_048_576L, ImageFormat.IMG)

    private fun mapInspection() =
        RescueMapInspection(
            mapUri,
            "stick.map",
            null,
            RescueMap.forRestore(2048UL, sectorSize = 512).summary(),
        )

    private fun gptInspection() =
        GptBackupInspection(
            uri = gptUri,
            name = "gpt.bin",
            sizeBytes = 34304L,
            summary =
                GptBackupSummary(
                    sectorSize = 512,
                    primarySectors = 34,
                    backupSectors = 33,
                    blobBytes = 34304,
                    partitions = 2,
                    firstUsable = 34UL,
                    lastUsable = 2014UL,
                    originalSectorCount = 2048UL,
                ),
        )

    /** A fully picked restore pair plus GPT file, assembled with no device attached. */
    private fun pickedWithoutDevice(): AppUiState {
        var state = noDevice()
        state = UiReducer.reduce(state, UiIntent.SetRescueImage(imageUri, imageInspection(), 1L)).state
        state = UiReducer.reduce(state, UiIntent.SetRescueMap(mapUri, mapInspection(), 1L)).state
        state = UiReducer.reduce(state, UiIntent.SetBackupFile(gptUri, gptInspection(), 1L)).state
        return state
    }

    @Test
    fun backupRestoreCardIsEmittedWithoutDevice() {
        // Old gating hid every card behind usbPresent except export; the SAF picks
        // need no stick, so export and backup/restore are the offline item keys.
        assertEquals(listOf("export", "backup-restore"), diagnosticsItemKeys(false))
    }

    @Test
    fun dangerZoneStaysLastWithDeviceAndAbsentWithout() {
        val keys = diagnosticsItemKeys(true)
        assertEquals(
            listOf("export", "checks", "exfat", "f3", "backup-restore", "gpt-repair", "danger"),
            keys,
        )
        assertEquals(keys.lastIndex, keys.indexOf("danger"))
        assertEquals(-1, diagnosticsItemKeys(false).indexOf("danger"))
    }

    @Test
    fun rescueImageAndMapPicksAreAcceptedWithoutDevice() {
        val absent = noDevice()
        assertNull(absent.device)
        assertFalse(absent.actionsEnabled)

        val image = UiReducer.reduce(
            absent,
            UiIntent.SetRescueImage(imageUri, imageInspection(), requestId = 1L),
        )
        assertEquals(imageUri, image.state.rescueImageUri)
        assertEquals(imageInspection(), image.state.rescueImageInspection)
        assertTrue(image.effects.isEmpty())
        assertEquals(
            UiMessage.Key(UiMessageKey.RescueImageReady, listOf("stick.img")),
            image.state.statusMessage,
        )

        val map = UiReducer.reduce(
            image.state,
            UiIntent.SetRescueMap(mapUri, mapInspection(), requestId = 1L),
        )
        assertEquals(mapUri, map.state.rescueMapUri)
        assertEquals(mapInspection(), map.state.rescueMapInspection)
        // Picking the map after the image keeps the pair intact.
        assertEquals(imageUri, map.state.rescueImageUri)
        assertTrue(map.effects.isEmpty())
        assertEquals(
            UiMessage.Key(UiMessageKey.RescueMapReady, listOf("stick.map")),
            map.state.statusMessage,
        )
    }

    @Test
    fun gptBackupPickIsAcceptedWithoutDevice() {
        val picked = UiReducer.reduce(
            noDevice(),
            UiIntent.SetBackupFile(gptUri, gptInspection(), requestId = 1L),
        )
        assertEquals(gptUri, picked.state.backupUri)
        assertEquals(gptInspection(), picked.state.backupInspection)
        assertTrue(picked.effects.isEmpty())
        assertEquals(
            UiMessage.Key(UiMessageKey.BackupReady, listOf("gpt.bin")),
            picked.state.statusMessage,
        )
    }

    @Test
    fun archiveTreeAndSelectionResetsWorkWithoutDevice() {
        var state = pickedWithoutDevice()
        state = UiReducer.reduce(
            state,
            UiIntent.SetRescueArchiveTree("content://docs/tree"),
        ).state
        assertEquals("content://docs/tree", state.rescueArchiveTreeUri)

        val rescueCleared = UiReducer.reduce(state, UiIntent.ResetRescueSelection).state
        assertNull(rescueCleared.rescueArchiveTreeUri)
        assertNull(rescueCleared.rescueImageUri)
        assertNull(rescueCleared.rescueImageInspection)
        assertNull(rescueCleared.rescueMapUri)
        assertNull(rescueCleared.rescueMapInspection)
        // The GPT selection is independent of the rescue pair.
        assertEquals(gptUri, rescueCleared.backupUri)

        val gptCleared = UiReducer.reduce(rescueCleared, UiIntent.ResetGptSelection).state
        assertNull(gptCleared.backupUri)
        assertNull(gptCleared.backupInspection)
    }

    @Test
    fun backupFolderPickIsAcceptedWithoutDevice() {
        val picked = UiReducer.reduce(
            noDevice(),
            UiIntent.SetBackupFolder("content://docs/backups", "backups", usable = true),
        )
        assertEquals("content://docs/backups", picked.state.backupFolderUri)
        assertEquals("backups", picked.state.backupFolderName)
        assertTrue(picked.state.backupFolderUsable)
        assertTrue(picked.effects.isEmpty())
        assertEquals(
            UiMessage.Key(UiMessageKey.BackupFolderReady, listOf("backups")),
            picked.state.statusMessage,
        )
    }

    @Test
    fun stalePickIsStillDroppedWithoutDevice() {
        val picked = UiReducer.reduce(
            noDevice(),
            UiIntent.SetRescueImage(imageUri, imageInspection(), requestId = 2L),
        ).state
        val stale = UiReducer.reduce(
            picked,
            UiIntent.SetRescueImage("content://docs/other.img", requestId = 1L),
        )
        assertEquals(imageUri, stale.state.rescueImageUri)
        assertTrue(stale.effects.isEmpty())
    }

    @Test
    fun restoreRequestsStayBlockedWithoutDeviceAfterPicking() {
        val picked = pickedWithoutDevice()

        val rescue = UiReducer.reduce(
            picked,
            UiIntent.RequestDestructive(DestructiveAction.RESCUE_RESTORE),
        )
        assertNull(rescue.state.pendingDecision)
        assertNull(rescue.state.confirmation())
        assertTrue(rescue.effects.isEmpty())
        assertEquals(
            UiMessage.Key(UiMessageKey.NoDevice),
            rescue.state.statusMessage,
        )

        val gpt = UiReducer.reduce(
            picked,
            UiIntent.RequestDestructive(DestructiveAction.GPT_RESTORE),
        )
        assertNull(gpt.state.pendingDecision)
        assertNull(gpt.state.confirmation())
        assertTrue(gpt.effects.isEmpty())
        assertEquals(
            UiMessage.Key(UiMessageKey.NoDevice),
            gpt.state.statusMessage,
        )
    }

    @Test
    fun backupCreationStaysBlockedWithoutDeviceEvenWithFolder() {
        val withFolder = UiReducer.reduce(
            noDevice(),
            UiIntent.SetBackupFolder("content://docs/backups", "backups", usable = true),
        ).state
        assertTrue(withFolder.backupFolderUsable)

        val rescue = UiReducer.reduce(withFolder, UiIntent.StartRescueBackup)
        assertTrue(rescue.effects.isEmpty())
        assertEquals(
            UiMessage.Key(UiMessageKey.NoDevice),
            rescue.state.statusMessage,
        )

        val gpt = UiReducer.reduce(withFolder, UiIntent.CaptureGptBackup)
        assertTrue(gpt.effects.isEmpty())
        assertEquals(
            UiMessage.Key(UiMessageKey.NoDevice),
            gpt.state.statusMessage,
        )
    }
}
