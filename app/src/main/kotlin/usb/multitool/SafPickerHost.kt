package usb.multitool

import android.content.ContentResolver
import android.net.Uri
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import usb.files.AttachmentPin
import usb.files.FilesOperationPolicy
import usb.files.FilesVolumeSession
import usb.saf.SafMetadata
import usb.ui.FilePreviewTarget
import usb.ui.UiEffect
import usb.ui.UiIntent

/**
 * Host-side SAF picker glue: image picks, picker cancellation, document metadata and the
 * bounded file preview read. Owns no state; every result returns as a [UiIntent] so the
 * reducer stays the only writer of [usb.ui.AppUiState].
 */
internal class SafPickerHost(
    private val scope: CoroutineScope,
    private val resolver: ContentResolver,
    private val filesSession: FilesVolumeSession,
    private val currentAttachmentPin: () -> AttachmentPin?,
    private val selectedPartitionId: () -> String?,
    private val onIntent: (UiIntent) -> Unit,
    private val onIntentDeferred: (UiIntent) -> Unit,
    private val trace: (event: String, fields: Array<out Pair<String, Any?>>) -> Unit,
    private val logLine: (String) -> String,
) {
    /**
     * One-off image pick. The ActivityResult callback is main-thread; a provider query and
     * the trace append must not block it, so both run off-main and return as intents.
     */
    fun onSafImagePicked(uri: Uri) {
        scope.launch(Dispatchers.IO) {
            trace("picker.image", arrayOf("uri" to uri.toString()))
            val (name, size) = contentInfo(resolver, uri)
            onIntentDeferred(UiIntent.AppendLog(logLine("Image picked: ${name ?: "unnamed"}")))
            onIntentDeferred(UiIntent.SetImage(uri.toString(), name, size))
        }
    }

    /** Picker cancel is silent by contract: nothing was chosen, so nothing is claimed. */
    fun onSafImagePickCancelled() = Unit

    /**
     * Reads at most [FilePreviewTarget.PREVIEW_MAX_BYTES] under the files lock. The answer
     * is dropped when the attachment changed or the sheet moved to another request.
     */
    fun readFilePreview(effect: UiEffect.ReadFilePreview) {
        val pin = currentAttachmentPin() ?: return
        val partitionId = selectedPartitionId() ?: return
        val path = FilesOperationPolicy.resolveInsideTree(effect.path, effect.name)
        scope.launch(Dispatchers.IO) {
            val bytes = runCatching {
                filesSession.withLock {
                    filesSession.read(pin, partitionId)
                        .read(path, 0L, FilePreviewTarget.PREVIEW_MAX_BYTES)
                }
            }.getOrNull() ?: return@launch
            if (currentAttachmentPin() != pin) return@launch
            onIntent(
                UiIntent.SetFilePreviewBytes(
                    generation = effect.generation,
                    path = effect.path,
                    name = effect.name,
                    bytes = bytes,
                )
            )
        }
    }

    fun contentInfo(resolver: ContentResolver, uri: Uri): Pair<String?, Long?> =
        SafMetadata.contentInfo(resolver, uri)

    fun contentLastModified(resolver: ContentResolver, uri: Uri): Long? =
        runCatching {
            resolver.query(
                uri,
                arrayOf(android.provider.DocumentsContract.Document.COLUMN_LAST_MODIFIED),
                null,
                null,
                null,
            )?.use { query ->
                if (!query.moveToFirst()) {
                    null
                } else {
                    val index = query.getColumnIndex(
                        android.provider.DocumentsContract.Document.COLUMN_LAST_MODIFIED,
                    )
                    if (index >= 0 && !query.isNull(index)) query.getLong(index) else null
                }
            }
        }.getOrNull()
}
