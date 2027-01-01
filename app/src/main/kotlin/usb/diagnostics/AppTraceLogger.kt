package usb.diagnostics

import java.io.File
import java.io.FileOutputStream
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

/** Query strings carry tokens, filenames and ids; only scheme/host/path stay readable. */
private val URI_QUERY = Regex("""(?i)\b([a-z][a-z0-9+.\-]*://[^\s?#]*\?)[^\s#]*""")

/** Credential-shaped `key=value` / `key: value` pairs, optionally quoted. */
private val CREDENTIAL = Regex(
    """(?i)((?:admin|local|user)?[_.-]?password|passwd|pwd|token|access[_.-]?token|""" +
        """refresh[_.-]?token|api[_.-]?key|secret|authorization|auth)["']?\s*[=:]\s*""" +
        """("[^"]*"|'[^']*'|[^\s&,;]+)""",
)

private val BEARER = Regex("""(?i)\bBearer\s+[A-Za-z0-9._~+/=-]+""")

/** Autounattend local-account password element, any child order; `s` lets `.` cross newlines. */
private val XML_PASSWORD = Regex(
    """(?is)(<(?:password|adminpassword)\b[^>]*>(?:(?!</(?:password|adminpassword)>).)*?<value>)[^<]*""",
)

/** Attribute form: <Password Value="..."/> */
private val XML_PASSWORD_ATTR = Regex(
    """(?i)(<(?:password|adminpassword)\b[^>]*?\bvalue\s*=\s*)("[^"]*"|'[^']*')""",
)

/**
 * Removes secrets from a trace before it is written or exported: password/adminPassword
 * values, tokens and every raw URI query parameter. Pure and allocation-light; safe to
 * apply twice.
 */
fun redactTrace(text: String): String =
    text
        .replace(URI_QUERY, "$1<redacted>")
        // Before the generic key rule, which would otherwise eat the "Bearer" marker first.
        .replace(BEARER, "Bearer <redacted>")
        .replace(CREDENTIAL, "$1=<redacted>")
        .replace(XML_PASSWORD, "$1<redacted>")
        .replace(XML_PASSWORD_ATTR, "$1<redacted>")

/**
 * Structured on-device trace of app/lifecycle decisions: one redacted line per event,
 * two files of at most [maxBytes] (`trace.log` live, `trace.log.1` previous). The screen
 * journal stays short; this file keeps the detail needed to diagnose a failure.
 *
 * Writes and [snapshot] serialize on a process-wide lock, so a concurrent export never
 * reads a half-written line. Every failure (no directory, full disk) is swallowed:
 * tracing must never break an operation.
 */
class AppTraceLogger(
    private val root: File,
    private val maxBytes: Long = MAX_BYTES,
) {
    /** Resolved on the first successful write; retried only while it is unset. */
    private var resolvedDir: File? = null

    // Single-thread IO actor: callers (often Dispatchers.Main tickers) never do
    // file I/O or regex redaction inline; launch order preserves line order.
    private val actorScope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))

    /**
     * Enqueues one event; always returns true (write success is unobservable by
     * design — tracing must never break an operation; use [flush]/[snapshot]
     * when durability matters, e.g. before export).
     */
    fun log(event: String, vararg fields: Pair<String, Any?>): Boolean {
        val copy = fields.copyOf()
        actorScope.launch { logSync(event, copy) }
        return true
    }

    /** Waits until every event enqueued so far has been written. */
    fun flush() {
        runBlocking { actorScope.launch {}.join() }
    }

    private fun logSync(event: String, fields: Array<out Pair<String, Any?>>): Boolean =
        synchronized(LOCK) {
            val dir = resolvedDir ?: run {
                val candidate = File(root, DIR_NAME)
                if (!candidate.isDirectory && !candidate.mkdirs() && !candidate.isDirectory) {
                    return@synchronized false
                }
                candidate.also { resolvedDir = it }
            }
            val bytes = (redactTrace(buildLine(event, fields)).take(MAX_LINE_CHARS) + "\n")
                .toByteArray(Charsets.UTF_8)
            val live = File(dir, LIVE_NAME)
            runCatching {
                if (live.length() + bytes.size > maxBytes) rotate(dir, live)
                FileOutputStream(live, true).use { it.write(bytes) }
            }.isSuccess
        }

    /** Previous + live trace as one redacted document; "" when nothing was logged yet. */
    fun snapshot(): String {
        flush()
        return synchronized(LOCK) {
            val dir = File(root, DIR_NAME)
            listOf(PREVIOUS_NAME, LIVE_NAME)
                .map { File(dir, it) }
                .filter { it.isFile }
                .joinToString("") { file ->
                    runCatching { file.readText(Charsets.UTF_8) }.getOrDefault("")
                }
                .let(::redactTrace)
        }
    }

    private fun buildLine(event: String, fields: Array<out Pair<String, Any?>>): String =
        buildString {
            append(STAMP.format(LocalDateTime.now()))
            append(" event=").append(event)
            fields.forEach { (key, value) ->
                append(' ').append(key).append('=').append(scalar(value))
            }
        }

    /** One line stays one line: newlines would forge entries. */
    private fun scalar(value: Any?): String =
        (value?.toString() ?: "null")
            .replace('\n', ' ')
            .replace('\r', ' ')
            .replace('\t', ' ')

    /** `trace.log` -> `trace.log.1`; the newest bytes always land in `trace.log`. */
    private fun rotate(dir: File, live: File) {
        val previous = File(dir, PREVIOUS_NAME)
        if (previous.exists()) previous.delete()
        if (live.exists() && !live.renameTo(previous)) live.delete()
    }

    companion object {
        const val DIR_NAME = "trace"
        const val LIVE_NAME = "trace.log"
        const val PREVIOUS_NAME = "trace.log.1"
        const val MAX_BYTES = 512L * 1024L
        const val MAX_LINE_CHARS = 8 * 1024

        private val LOCK = Any()

        // DateTimeFormatter is immutable and thread-safe (unlike SimpleDateFormat,
        // which corrupted output when log/buildLine ran on several threads).
        // Pattern and locale are unchanged from the SimpleDateFormat version.
        private val STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS", Locale.US)
    }
}
