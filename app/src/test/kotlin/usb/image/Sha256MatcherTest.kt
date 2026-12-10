package usb.image

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Sha256MatcherTest {
    @Test
    fun bareDigestIsAcceptedRegardlessOfCase() {
        val digest = "0123456789abcdef".repeat(4)
        assertTrue(Sha256Matcher.isDigest(digest.uppercase()))
        assertEquals(digest, Sha256Matcher.parseExpected(digest.uppercase()))
        assertEquals(digest, Sha256Matcher.parseExpected("  $digest  "))
    }

    @Test
    fun sha256sumLinesMatchTheSelectedFileName() {
        val digest = "abcdef01".repeat(8)
        assertEquals(
            digest,
            Sha256Matcher.parseExpected("$digest  ubuntu.iso", "ubuntu.iso"),
        )
        assertEquals(
            digest,
            Sha256Matcher.parseExpected("$digest *ubuntu.iso", "/tmp/ubuntu.iso"),
        )
        assertEquals(
            digest,
            Sha256Matcher.parseExpected("$digest  ./release/Ubuntu.ISO", "ubuntu.iso"),
        )
    }

    @Test
    fun bsdStyleDigestLineIsAccepted() {
        val digest = "1234abcd".repeat(8)
        assertEquals(
            digest,
            Sha256Matcher.parseExpected("SHA256 (ubuntu.iso) = $digest", "ubuntu.iso"),
        )
    }

    @Test
    fun digestForAnotherFileIsRejected() {
        val digest = "fedcba98".repeat(8)
        assertNull(Sha256Matcher.parseExpected("$digest  other.iso", "ubuntu.iso"))
    }

    @Test
    fun ambiguousChecksumFileWithoutNameMatchIsRejected() {
        val first = "1111aaaa".repeat(8)
        val second = "2222bbbb".repeat(8)
        val content = "$first  one.iso\n$second  two.iso\n"
        assertNull(Sha256Matcher.parseExpected(content, "three.iso"))
        assertEquals(first, Sha256Matcher.parseExpected(content, "one.iso"))
        assertNull(Sha256Matcher.parseExpected(content))
    }

    @Test
    fun singleUnnamedDigestIsUsedWithoutFileNameContext() {
        val digest = "3333cccc".repeat(8)
        assertEquals(digest, Sha256Matcher.parseExpected("$digest  only.iso"))
        assertEquals(digest, Sha256Matcher.parseExpected("# comment\n\n$digest\n"))
    }

    @Test
    fun malformedInputParsesToNull() {
        assertNull(Sha256Matcher.parseExpected(""))
        assertNull(Sha256Matcher.parseExpected("not-a-checksum"))
        assertNull(Sha256Matcher.parseExpected("abc123  file.iso"))
    }

    @Test
    fun comparisonReportsMatchMismatchAndPending() {
        val digest = "4444dddd".repeat(8)
        val other = "5555eeee".repeat(8)

        assertEquals(Sha256CompareResult.Match(digest), Sha256Matcher.compare(digest, digest))
        assertEquals(
            Sha256CompareResult.Match(digest),
            Sha256Matcher.compare(digest.uppercase(), digest),
        )
        assertEquals(
            Sha256CompareResult.Mismatch(digest, other),
            Sha256Matcher.compare(digest, other),
        )
        assertEquals(Sha256CompareResult.Pending, Sha256Matcher.compare(null, digest))
        assertEquals(Sha256CompareResult.Pending, Sha256Matcher.compare("  ", digest))
        assertEquals(Sha256CompareResult.Pending, Sha256Matcher.compare(digest, null))
        assertEquals(Sha256CompareResult.Pending, Sha256Matcher.compare(digest, " "))
        assertEquals(
            Sha256CompareResult.InvalidInput,
            Sha256Matcher.compare("not-a-digest", digest),
        )
        assertEquals(
            Sha256CompareResult.InvalidInput,
            Sha256Matcher.compare(digest, "not-a-digest"),
        )
    }

    @Test
    fun checksumFileNameRestrictsComparison() {
        val digest = "6666ffff".repeat(8)
        val line = "$digest  ubuntu.iso"
        assertEquals(
            Sha256CompareResult.Match(digest),
            Sha256Matcher.compare(line, digest, fileName = "ubuntu.iso"),
        )
        assertEquals(
            Sha256CompareResult.InvalidInput,
            Sha256Matcher.compare(line, digest, fileName = "other.iso"),
        )
        assertFalse(Sha256Matcher.isDigest("$digest  ubuntu.iso"))
    }
}
