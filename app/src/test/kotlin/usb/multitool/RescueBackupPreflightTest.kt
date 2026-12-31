package usb.multitool

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import usb.diagnostics.BackupArchive
import usb.diagnostics.RescueRangePolicy
import usb.saf.SafBackupFolder
import usb.ui.DeviceIdentity

/**
 * P1.3 rescueBackup preflight: the stable-serial and free-space gates run before any
 * SAF artifact is created, with the historical refusal messages; the created archive
 * subfolder URI is the tree-scoped URI returned for the created folder name.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class RescueBackupPreflightTest {
    @Test
    fun missingDeviceIdentityIsRefused() {
        val failure = assertThrows(IllegalStateException::class.java) {
            requireRescueDeviceIdentity(null)
        }
        assertEquals("no device identity for rescue map", failure.message)
    }

    @Test
    fun blankSerialIsRefusedBeforeAnyBackupWork() {
        for (serial in listOf(null, "", "   ")) {
            val device = DeviceIdentity(
                label = "Stick",
                capacityBytes = 8UL * 1024UL * 1024UL,
                serialNumber = serial,
            )
            val failure = assertThrows(IllegalStateException::class.java) {
                requireRescueDeviceIdentity(device)
            }
            assertEquals(
                "USB serial unavailable; refuse rescue map without stable identity " +
                    "(resume and backup maps would be ambiguous across same-model sticks)",
                failure.message,
            )
        }
    }

    @Test
    fun stableSerialIsAccepted() {
        val device = DeviceIdentity(
            label = "Stick",
            capacityBytes = 8UL * 1024UL * 1024UL,
            serialNumber = "SERIAL-1",
        )
        assertSame(device, requireRescueDeviceIdentity(device))
        assertEquals("Stick#SERIAL-1", device.identity)
    }

    @Test
    fun unknownFreeSpaceEstimateDoesNotRefuse() {
        // Null (or the never-produced negative sentinel) means untrusted/unknown:
        // the historical check is skipped instead of guessed.
        requireRescueFreeSpace(null, 1_000L)
        requireRescueFreeSpace(-1L, 1_000L)
    }

    @Test
    fun enoughFreeSpacePasses() {
        val need = RescueRangePolicy.requireSignedBytes(4UL, 512)
        requireRescueFreeSpace(need, need)
        requireRescueFreeSpace(need + 1L, need)
    }

    @Test
    fun shortFreeSpaceIsRefusedWithExistingMessage() {
        val need = RescueRangePolicy.requireSignedBytes(4UL, 512)
        val failure = assertThrows(IOException::class.java) {
            requireRescueFreeSpace(need - 1L, need)
        }
        assertEquals(
            "not enough free space in the selected folder: " +
                "usable=${need - 1L}, need≈$need (provider estimate)",
            failure.message,
        )

        val zero = assertThrows(IOException::class.java) {
            requireRescueFreeSpace(0L, need)
        }
        assertTrue(zero.message!!.contains("usable=0"))
    }

    @Test
    fun createdArchiveSubfolderYieldsTreeScopedUriWithFolderName() {
        val folderName = BackupArchive.folderName("20270101-120000-123")
        assertEquals("usb-rescue-20270101-120000-123", folderName)

        val provider = Robolectric.setupContentProvider(ArchiveProvider::class.java, AUTHORITY)
        val tree = DocumentsContract.buildTreeDocumentUri(AUTHORITY, "root")
        val createdRaw = Uri.parse("content://$AUTHORITY/document/$folderName")
        provider.created = createdRaw
        provider.rows[DocumentsContract.buildDocumentUriUsingTree(tree, folderName)] =
            ArchiveProvider.Row(folderName, directory = true, size = null)

        val resolver = RuntimeEnvironment.getApplication().contentResolver
        val archive = SafBackupFolder(resolver, tree)
            .createExclusiveSubfolder(folderName)

        // The archive URI handed to file/checkpoint creation is re-scoped to the
        // picked tree, never the raw createDocument URI, and its document id is the
        // created folder name (the success message displays that name).
        assertEquals(
            DocumentsContract.buildDocumentUriUsingTree(tree, folderName),
            archive,
        )
        assertNotEquals(createdRaw, archive)
        assertEquals(AUTHORITY, archive.authority)
        assertEquals(folderName, DocumentsContract.getDocumentId(archive))
    }

    /** Minimal DocumentsProvider: createDocument returns a preset raw URI. */
    class ArchiveProvider : ContentProvider() {
        var created: Uri? = null
        val rows = mutableMapOf<Uri, Row>()

        data class Row(val name: String, val directory: Boolean, val size: Long?)

        override fun onCreate(): Boolean = true

        override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
            if (method != "android:createDocument") return null
            return Bundle().apply { putParcelable("uri", created) }
        }

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor? {
            val row = rows[uri] ?: return null
            val columns = projection?.toList()
                ?: listOf(
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_MIME_TYPE,
                    DocumentsContract.Document.COLUMN_SIZE,
                )
            return MatrixCursor(columns.toTypedArray()).apply {
                addRow(
                    columns.map { column ->
                        when (column) {
                            DocumentsContract.Document.COLUMN_DISPLAY_NAME -> row.name
                            DocumentsContract.Document.COLUMN_MIME_TYPE ->
                                if (row.directory) {
                                    DocumentsContract.Document.MIME_TYPE_DIR
                                } else {
                                    "application/octet-stream"
                                }
                            DocumentsContract.Document.COLUMN_SIZE -> row.size
                            else -> null
                        }
                    },
                )
            }
        }

        override fun getType(uri: Uri): String = "application/octet-stream"
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
    }

    companion object {
        private const val AUTHORITY = "usb.saf.rescue-preflight"
    }
}
