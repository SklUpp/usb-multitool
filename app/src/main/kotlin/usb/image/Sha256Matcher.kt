package usb.image

/** Outcome of comparing a user-supplied SHA-256 with a measured digest. */
sealed interface Sha256CompareResult {
    /** No digest has been provided or measured yet. */
    data object Pending : Sha256CompareResult

    /** The supplied text had no unambiguous 64-hex SHA-256 for the selected file. */
    data object InvalidInput : Sha256CompareResult

    /** The measured digest equals the expected digest (both lower-case hex). */
    data class Match(val expected: String) : Sha256CompareResult

    /** The measured digest differs from the expected digest (both lower-case hex). */
    data class Mismatch(val expected: String, val actual: String) : Sha256CompareResult
}

/**
 * Pure pre-flash SHA-256 parsing and comparison. Accepts a bare 64-hex digest or the
 * content of a standard `.sha256` file (`<hex>  <filename>` lines, binary `*` markers
 * and BSD `SHA256 (file) = <hex>` lines). When any line names a file, only lines whose
 * basename matches the selected file are considered; a single unnamed digest is
 * accepted when no filename context is available.
 */
object Sha256Matcher {
    private const val DIGEST_LENGTH = 64

    private val HEX_DIGEST = Regex("^[0-9a-fA-F]{64}$")
    private val SUM_LINE = Regex("^([0-9a-fA-F]{64})\\s+[*]?(.+?)\\s*$")
    private val BSD_LINE = Regex(
        "^SHA256\\s*\\((.+)\\)\\s*=\\s*([0-9a-fA-F]{64})\\s*$",
        RegexOption.IGNORE_CASE,
    )

    private class DigestEntry(val digest: String, val fileName: String?)

    fun isDigest(input: String?): Boolean {
        val text = input?.trim() ?: return false
        return text.length == DIGEST_LENGTH && HEX_DIGEST.matches(text)
    }

    /** Normalized expected digest, or null when the input is absent or ambiguous. */
    fun parseExpected(input: String?, fileName: String? = null): String? {
        val text = input?.trim().orEmpty()
        if (text.isEmpty()) return null
        if (HEX_DIGEST.matches(text)) return text.lowercase()
        val entries = parseEntries(text)
        if (entries.isEmpty()) return null
        val named = entries.filter { it.fileName != null }
        if (named.isEmpty()) return singleDigest(entries)
        val target = fileName?.let(::basename)
        if (target == null) return singleDigest(named)
        val matching = named.filter {
            basename(it.fileName.orEmpty()).equals(target, ignoreCase = true)
        }
        if (matching.isEmpty()) return null
        return singleDigest(matching)
    }

    /**
     * Compare [expectedInput] with a measured digest. [actualSha256] is the lower-case
     * hex digest computed from the decoded image (or a whole ISO file).
     */
    fun compare(
        expectedInput: String?,
        actualSha256: String?,
        fileName: String? = null,
    ): Sha256CompareResult {
        if (expectedInput.isNullOrBlank()) return Sha256CompareResult.Pending
        val expected = parseExpected(expectedInput, fileName)
            ?: return Sha256CompareResult.InvalidInput
        val actual = actualSha256?.trim().orEmpty()
        if (actual.isEmpty()) return Sha256CompareResult.Pending
        if (!HEX_DIGEST.matches(actual)) return Sha256CompareResult.InvalidInput
        val normalizedActual = actual.lowercase()
        return if (expected == normalizedActual) {
            Sha256CompareResult.Match(expected)
        } else {
            Sha256CompareResult.Mismatch(expected, normalizedActual)
        }
    }

    private fun parseEntries(text: String): List<DigestEntry> {
        val entries = ArrayList<DigestEntry>()
        for (rawLine in text.lineSequence()) {
            val line = rawLine.trim().removePrefix("\\")
            if (line.isEmpty() || line.startsWith("#")) continue
            if (HEX_DIGEST.matches(line)) {
                entries += DigestEntry(line.lowercase(), null)
                continue
            }
            val sum = SUM_LINE.matchEntire(line)
            if (sum != null) {
                entries += DigestEntry(
                    digest = sum.groupValues[1].lowercase(),
                    fileName = sum.groupValues[2].trim().ifEmpty { null },
                )
                continue
            }
            val bsd = BSD_LINE.matchEntire(line)
            if (bsd != null) {
                entries += DigestEntry(
                    digest = bsd.groupValues[2].lowercase(),
                    fileName = bsd.groupValues[1].trim().ifEmpty { null },
                )
            }
        }
        return entries
    }

    private fun singleDigest(entries: List<DigestEntry>): String? =
        entries.map { it.digest }.distinct().singleOrNull()

    private fun basename(path: String): String =
        path.replace('\\', '/').substringAfterLast('/')
}
