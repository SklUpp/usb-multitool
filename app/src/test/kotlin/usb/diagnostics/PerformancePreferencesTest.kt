package usb.diagnostics

import android.content.Context
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import usb.device.TransferTuning

/**
 * PerformancePreferences persistence: save stores the raw slider values and applies
 * them clamped through [TransferTuning]; load replays stored values (or the defaults
 * when nothing was ever saved) through the same clamping. TransferTuning is a
 * process-wide singleton, so every test restores the defaults afterwards.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class PerformancePreferencesTest {
    private val context: Context = RuntimeEnvironment.getApplication()

    @After
    fun restoreDefaults() {
        TransferTuning.apply(
            scsiChunkKib = TransferTuning.DEFAULT_SCSI_CHUNK_KIB,
            jniCapKib = TransferTuning.DEFAULT_JNI_CAP_KIB,
            rescueCheckpointMib = TransferTuning.DEFAULT_RESCUE_CHECKPOINT_MIB,
        )
    }

    @Test
    fun loadWithNoSavedValuesAppliesDefaults() {
        PerformancePreferences.prefs(context).edit().clear().commit()
        // Poison the in-memory tuning first so load must actively reset it.
        TransferTuning.apply(scsiChunkKib = 512, jniCapKib = 8192, rescueCheckpointMib = 512)

        PerformancePreferences.load(context)

        assertEquals(TransferTuning.DEFAULT_SCSI_CHUNK_KIB * 1024, TransferTuning.scsiChunkBytes)
        assertEquals(TransferTuning.DEFAULT_JNI_CAP_KIB * 1024, TransferTuning.jniCapBytes)
        assertEquals(
            TransferTuning.DEFAULT_RESCUE_CHECKPOINT_MIB.toLong() * 1024 * 1024,
            TransferTuning.rescueCheckpointBytes,
        )
    }

    @Test
    fun saveStoresRawValuesAndAppliesThem() {
        PerformancePreferences.save(
            context,
            scsiChunkKib = 128,
            jniCapKib = 2048,
            rescueCheckpointMib = 128,
        )

        val prefs = PerformancePreferences.prefs(context)
        assertEquals(128, prefs.getInt(PerformancePreferences.KEY_SCSI_CHUNK_KIB, -1))
        assertEquals(2048, prefs.getInt(PerformancePreferences.KEY_JNI_CAP_KIB, -1))
        assertEquals(128, prefs.getInt(PerformancePreferences.KEY_RESCUE_CHECKPOINT_MIB, -1))

        assertEquals(128 * 1024, TransferTuning.scsiChunkBytes)
        assertEquals(2048 * 1024, TransferTuning.jniCapBytes)
        assertEquals(128L * 1024 * 1024, TransferTuning.rescueCheckpointBytes)

        // A fresh load from disk replays the saved values.
        TransferTuning.apply(
            scsiChunkKib = TransferTuning.DEFAULT_SCSI_CHUNK_KIB,
            jniCapKib = TransferTuning.DEFAULT_JNI_CAP_KIB,
            rescueCheckpointMib = TransferTuning.DEFAULT_RESCUE_CHECKPOINT_MIB,
        )
        PerformancePreferences.load(context)
        assertEquals(128 * 1024, TransferTuning.scsiChunkBytes)
        assertEquals(2048 * 1024, TransferTuning.jniCapBytes)
        assertEquals(128L * 1024 * 1024, TransferTuning.rescueCheckpointBytes)
    }

    @Test
    fun saveAndLoadClampOutOfRangeValuesThroughTransferTuning() {
        PerformancePreferences.save(
            context,
            scsiChunkKib = 1,
            jniCapKib = 999_999,
            rescueCheckpointMib = 1,
        )

        // Stored raw; applied clamped to the documented ranges.
        val prefs = PerformancePreferences.prefs(context)
        assertEquals(1, prefs.getInt(PerformancePreferences.KEY_SCSI_CHUNK_KIB, -1))
        assertEquals(TransferTuning.MIN_SCSI_CHUNK_KIB * 1024, TransferTuning.scsiChunkBytes)
        assertEquals(TransferTuning.MAX_JNI_CAP_KIB * 1024, TransferTuning.jniCapBytes)
        assertEquals(
            TransferTuning.MIN_RESCUE_CHECKPOINT_MIB.toLong() * 1024 * 1024,
            TransferTuning.rescueCheckpointBytes,
        )

        PerformancePreferences.load(context)
        assertEquals(TransferTuning.MIN_SCSI_CHUNK_KIB * 1024, TransferTuning.scsiChunkBytes)
        assertEquals(TransferTuning.MAX_JNI_CAP_KIB * 1024, TransferTuning.jniCapBytes)
        assertEquals(
            TransferTuning.MIN_RESCUE_CHECKPOINT_MIB.toLong() * 1024 * 1024,
            TransferTuning.rescueCheckpointBytes,
        )
    }

    @Test
    fun scsiChunkIsAlignedDownToWholeSectorsOnApply() {
        TransferTuning.apply(scsiChunkKib = 17, jniCapKib = 1024, rescueCheckpointMib = 256)

        assertEquals(17 * 1024, TransferTuning.scsiChunkBytes)
        TransferTuning.apply(
            scsiChunkKib = 17,
            jniCapKib = 1024,
            rescueCheckpointMib = 256,
            sectorSize = 4096,
        )
        assertEquals(16 * 1024, TransferTuning.scsiChunkBytes)
    }
}
