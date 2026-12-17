package usb.multitool

import android.net.Uri
import android.os.Bundle
import androidx.activity.result.ActivityResultCaller
import androidx.activity.result.contract.ActivityResultContracts

/**
 * What a SAF request is for. The name doubles as the saved-state key used to rebuild the
 * pending request after process death, so a re-delivered result is applied by purpose
 * instead of by whichever screen happens to be visible.
 */
internal enum class SafPickKind {
    Image,
    RescueFolder,
    RescueFile,
    RescueMap,
    GptBackup,
    VentoySettings,
    BackupFolder,
    WindowsImport,
    BatchDownload,
    BatchUploadDocuments,
    BatchUploadFolder,
    Download,
    TraceExport,
    DiagnosticsExport,
}

/** Contract channel; exactly one launch may be outstanding per channel. */
internal enum class SafPickChannel { Document, Tree, MultipleDocuments, CreateText, CreateBinary }

internal val SafPickKind.channel: SafPickChannel
    get() =
        when (this) {
            SafPickKind.Image,
            SafPickKind.RescueFile,
            SafPickKind.RescueMap,
            SafPickKind.GptBackup,
            SafPickKind.VentoySettings,
            SafPickKind.WindowsImport -> SafPickChannel.Document
            SafPickKind.RescueFolder,
            SafPickKind.BackupFolder,
            SafPickKind.BatchDownload,
            SafPickKind.BatchUploadFolder -> SafPickChannel.Tree
            SafPickKind.BatchUploadDocuments -> SafPickChannel.MultipleDocuments
            SafPickKind.Download,
            SafPickKind.DiagnosticsExport -> SafPickChannel.CreateBinary
            SafPickKind.TraceExport -> SafPickChannel.CreateText
        }

internal enum class SafDismissReason {
    /** The user backed out of the system picker. */
    Cancelled,

    /** The launch Intent never reached the system picker. */
    LaunchFailed,
}

/** Result delivered exactly once per launched request. */
internal sealed interface SafOutcome {
    val generation: Long
    val kind: SafPickKind

    data class Picked(
        override val generation: Long,
        override val kind: SafPickKind,
        val uri: Uri,
    ) : SafOutcome

    /** OpenMultipleDocuments result; an empty list means the user cancelled. */
    data class PickedMany(
        override val generation: Long,
        override val kind: SafPickKind,
        val uris: List<Uri>,
    ) : SafOutcome

    data class Dismissed(
        override val generation: Long,
        override val kind: SafPickKind,
        val reason: SafDismissReason,
    ) : SafOutcome
}

internal enum class SafLaunchResult { Launched, Busy, Failed }

internal enum class SafCreateMime(val value: String) {
    Text("text/plain"),
    Binary("application/octet-stream"),
}

/**
 * One typed SAF request. The channel is derived from the purpose so a request can never
 * be delivered to the wrong Activity Result contract.
 */
internal sealed class SafLaunchRequest(
    val kind: SafPickKind,
    val onOutcome: (SafOutcome) -> Unit,
) {
    val channel: SafPickChannel = kind.channel

    class OpenDocument(
        kind: SafPickKind,
        val mimeTypes: Array<String>,
        onOutcome: (SafOutcome) -> Unit,
    ) : SafLaunchRequest(kind, onOutcome) {
        init {
            require(kind.channel == SafPickChannel.Document) {
                "OpenDocument kind must use the document channel: $kind"
            }
        }
    }

    class OpenTree(
        kind: SafPickKind,
        onOutcome: (SafOutcome) -> Unit,
    ) : SafLaunchRequest(kind, onOutcome) {
        init {
            require(kind.channel == SafPickChannel.Tree) {
                "OpenTree kind must use the tree channel: $kind"
            }
        }
    }

    class OpenMultipleDocuments(
        kind: SafPickKind,
        val mimeTypes: Array<String>,
        onOutcome: (SafOutcome) -> Unit,
    ) : SafLaunchRequest(kind, onOutcome) {
        init {
            require(kind.channel == SafPickChannel.MultipleDocuments) {
                "OpenMultipleDocuments kind must use the multiple-documents channel: $kind"
            }
        }
    }

    class CreateDocument(
        kind: SafPickKind,
        val mime: SafCreateMime,
        val suggestedName: String,
        onOutcome: (SafOutcome) -> Unit,
    ) : SafLaunchRequest(kind, onOutcome) {
        init {
            require(kind.channel == SafPickChannel.CreateText ||
                kind.channel == SafPickChannel.CreateBinary) {
                "CreateDocument kind must be a create purpose: $kind"
            }
            require(
                (mime == SafCreateMime.Text) == (kind.channel == SafPickChannel.CreateText),
            ) {
                "CreateDocument MIME does not match purpose: $kind / $mime"
            }
        }
    }
}

/**
 * The single owner of every SAF launch and Activity Result callback in the Activity.
 *
 * - one launch per contract channel: a second request is [SafLaunchResult.Busy] rather than
 *   replacing the outstanding callback (the system result carries no request token, so a
 *   replacement could apply the first pick to the second request);
 * - a monotonic generation token is stored with each launch and saved across recreation;
 *   the callback consumes the slot once, so a duplicate or post-cancel result is inert;
 * - cancel (`null`) and launch failure both clear the request; a cancelled lane stays
 *   reserved until its system result arrives, so the late callback is inert rather than
 *   being applied to the next request on the same contract;
 * - the pending purpose is saved so a result re-delivered after process death is routed to
 *   its own handler instead of the visible screen.
 */
internal class SafPickerFunnel(caller: ActivityResultCaller) {
    private class Pending(val generation: Long, val request: SafLaunchRequest?)

    private val pending = HashMap<SafPickChannel, Pending>()
    private var nextGeneration = 0L

    private val documentLauncher = caller.registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? -> deliverSingle(SafPickChannel.Document, uri) }

    private val treeLauncher = caller.registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree(),
    ) { uri: Uri? -> deliverSingle(SafPickChannel.Tree, uri) }

    private val multipleDocumentsLauncher = caller.registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris: List<Uri> -> deliverMany(uris) }

    private val createTextLauncher = caller.registerForActivityResult(
        ActivityResultContracts.CreateDocument(SafCreateMime.Text.value),
    ) { uri: Uri? -> deliverSingle(SafPickChannel.CreateText, uri) }

    private val createBinaryLauncher = caller.registerForActivityResult(
        ActivityResultContracts.CreateDocument(SafCreateMime.Binary.value),
    ) { uri: Uri? -> deliverSingle(SafPickChannel.CreateBinary, uri) }

    fun launch(request: SafLaunchRequest): SafLaunchResult {
        if (pending[request.channel] != null) return SafLaunchResult.Busy
        val generation = ++nextGeneration
        val slot = Pending(generation, request)
        pending[request.channel] = slot
        return try {
            when (request) {
                is SafLaunchRequest.OpenDocument -> documentLauncher.launch(request.mimeTypes)
                is SafLaunchRequest.OpenTree -> treeLauncher.launch(null)
                is SafLaunchRequest.OpenMultipleDocuments ->
                    multipleDocumentsLauncher.launch(request.mimeTypes)
                is SafLaunchRequest.CreateDocument ->
                    when (request.mime) {
                        SafCreateMime.Text -> createTextLauncher.launch(request.suggestedName)
                        SafCreateMime.Binary -> createBinaryLauncher.launch(request.suggestedName)
                    }
            }
            SafLaunchResult.Launched
        } catch (_: RuntimeException) {
            if (pending[request.channel] === slot) pending.remove(request.channel)
            request.onOutcome(
                SafOutcome.Dismissed(generation, request.kind, SafDismissReason.LaunchFailed),
            )
            SafLaunchResult.Failed
        }
    }

    /**
     * Retire an outstanding request without publishing a result. The lane stays reserved
     * until the system delivers that picker's result, so a late callback can never be
     * attributed to the next request on the same contract.
     *
     * Call [releaseRetired] once the Activity is visible again: a timeout or invalidation
     * guarantees that no system result will arrive, and a permanently void lane would
     * report [SafLaunchResult.Busy] forever.
     */
    fun cancel(kind: SafPickKind): Boolean {
        val slot = pending[kind.channel] ?: return false
        val request = slot.request ?: return false
        if (request.kind != kind) return false
        pending[kind.channel] = Pending(slot.generation, null)
        return true
    }

    /** True while any SAF picker request/result lane is still outstanding. */
    fun hasPending(): Boolean = pending.isNotEmpty()

    /** Drop void lanes; only call when a pending system result can no longer arrive. */
    fun releaseRetired() {
        pending.entries.removeAll { it.value.request == null }
    }

    fun save(outState: Bundle) {
        for ((channel, slot) in pending) {
            outState.putString(
                stateKey(channel),
                "${slot.generation}:${slot.request?.kind?.name ?: VOID_KIND}",
            )
        }
    }

    /**
     * Rebuild pending purposes after recreation. A purpose whose response payload cannot be
     * recovered (create-export text) is restored as a void lane: its late result is inert
     * and cannot be attributed to the next request on the same contract.
     */
    fun restore(
        savedInstanceState: Bundle?,
        handlerFor: (SafPickKind) -> ((SafOutcome) -> Unit)?,
    ) {
        if (savedInstanceState == null) return
        for (channel in SafPickChannel.entries) {
            val saved = savedInstanceState.getString(stateKey(channel)) ?: continue
            val separator = saved.indexOf(':')
            if (separator <= 0) continue
            val generation = saved.substring(0, separator).toLongOrNull() ?: continue
            if (generation <= 0L) continue
            val savedKind = saved.substring(separator + 1)
            if (pending.containsKey(channel)) continue
            if (savedKind == VOID_KIND) {
                pending[channel] = Pending(generation, null)
                if (generation > nextGeneration) nextGeneration = generation
                continue
            }
            val kind =
                SafPickKind.entries.firstOrNull { it.name == savedKind } ?: continue
            if (kind.channel != channel) continue
            val handler = handlerFor(kind)
            pending[channel] =
                Pending(
                    generation,
                    handler?.let { restoredRequest(kind, it) },
                )
            if (generation > nextGeneration) nextGeneration = generation
        }
    }

    private fun restoredRequest(
        kind: SafPickKind,
        onOutcome: (SafOutcome) -> Unit,
    ): SafLaunchRequest =
        when (kind.channel) {
            SafPickChannel.Document ->
                SafLaunchRequest.OpenDocument(kind, arrayOf("*/*"), onOutcome)
            SafPickChannel.Tree -> SafLaunchRequest.OpenTree(kind, onOutcome)
            SafPickChannel.MultipleDocuments ->
                SafLaunchRequest.OpenMultipleDocuments(kind, arrayOf("*/*"), onOutcome)
            SafPickChannel.CreateText ->
                SafLaunchRequest.CreateDocument(
                    kind,
                    SafCreateMime.Text,
                    "",
                    onOutcome,
                )
            SafPickChannel.CreateBinary ->
                SafLaunchRequest.CreateDocument(
                    kind,
                    SafCreateMime.Binary,
                    "",
                    onOutcome,
                )
        }

    private fun deliverSingle(channel: SafPickChannel, uri: Uri?) {
        val slot = pending.remove(channel) ?: return
        val request = slot.request ?: return
        if (request.channel != channel) return
        request.onOutcome(
            if (uri == null) {
                SafOutcome.Dismissed(
                    slot.generation,
                    request.kind,
                    SafDismissReason.Cancelled,
                )
            } else {
                SafOutcome.Picked(slot.generation, request.kind, uri)
            },
        )
    }

    private fun deliverMany(uris: List<Uri>) {
        val slot = pending.remove(SafPickChannel.MultipleDocuments) ?: return
        val request = slot.request ?: return
        request.onOutcome(
            SafOutcome.PickedMany(slot.generation, request.kind, uris),
        )
    }

    private companion object {
        const val VOID_KIND = "void"

        fun stateKey(channel: SafPickChannel): String =
            "usb.multitool.SAF_PENDING_${channel.name}"
    }
}
