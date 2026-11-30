package io.github.reyanna.simo.importing

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.InputStream

class ImportBoundaryTest {
    @Test fun sharedDirectLinksDropTrackingAndPreserveEscapedNames() {
        assertEquals("https://soundgasm.net/u/One%20Two/A+Title", DirectLinkValidator.canonical(" HTTP://WWW.SOUNDGASM.NET/u/One%20Two/A+Title?tracking=1#top ", "soundgasm.net"))
        assertEquals("https://scriptbin.works/u/name/%E5%8F%B0%E6%9C%AC", DirectLinkValidator.canonical("https://scriptbin.works/u/name/%E5%8F%B0%E6%9C%AC", "scriptbin.works"))
    }
    @Test fun directLinkRejectsWrongOriginsCredentialsTraversalAndAccountPages() {
        listOf("https://soundgasm.net.evil.test/u/a/b", "https://x@soundgasm.net/u/a/b", "https://soundgasm.net:443/u/a/b",
            "https://soundgasm.net/u/a", "https://soundgasm.net/u/a/b/", "https://soundgasm.net/u/a/%2Fetc", "https://soundgasm.net/u/a/%5cetc",
            "https://soundgasm.net/u/a/%2e%2e", "https://soundgasm.net/u/a/%7f", "file://soundgasm.net/u/a/b").forEach { raw ->
            assertThrows("$raw must be rejected", IllegalArgumentException::class.java) { DirectLinkValidator.canonical(raw, "soundgasm.net") }
        }
    }
    @Test fun boundedInputAcceptsExactBoundaryAndRejectsOneExtraByte() {
        assertArrayEquals(byteArrayOf(1, 2), ByteArrayInputStream(byteArrayOf(1, 2)).readBounded(2))
        assertThrows(IllegalArgumentException::class.java) { ByteArrayInputStream(byteArrayOf(1, 2, 3)).readBounded(2) }
        assertArrayEquals(byteArrayOf(), ByteArrayInputStream(byteArrayOf()).readBounded(0))
        assertThrows(IllegalArgumentException::class.java) { ByteArrayInputStream(byteArrayOf(1)).readBounded(0) }
    }
    @Test fun zeroLengthReadDoesNotSilentlyTruncateContent() {
        val source = object : InputStream() {
            var next = 1; var firstBulk = true
            override fun read(): Int = if (next <= 3) next++ else -1
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                if (firstBulk) { firstBulk = false; return 0 }
                return super.read(buffer, offset, length)
            }
        }
        assertArrayEquals(byteArrayOf(1, 2, 3), source.readBounded(3))
    }
}
