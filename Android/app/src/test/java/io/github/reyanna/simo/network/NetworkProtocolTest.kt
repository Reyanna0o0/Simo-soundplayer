package io.github.reyanna.simo.network

import io.github.reyanna.simo.data.NetworkSource
import io.github.reyanna.simo.data.ResourceRevision
import io.github.reyanna.simo.data.SourceKind
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import okio.buffer
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class NetworkProtocolTest {
    private val anonymous = CredentialProvider { null }
    private fun source(server: MockWebServer, kind: SourceKind = SourceKind.HTTP) = NetworkSource(
        name = "Test server", kind = kind, endpoint = server.url("/music/").toString(), allowsInsecureHttp = true, directHttpPath = "song.mp3")
    private fun failure(expected: NetworkFailure, block: () -> Unit) {
        try { block(); fail("Expected $expected") }
        catch (error: NetworkAccessException) { assertEquals(expected, error.reason) }
    }

    @Test fun rangeReadMatchesOffsetLengthRevisionAndCredentials() {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse().setResponseCode(206).setHeader("Content-Range", "bytes 2-5/10").setHeader("ETag", "\"original\"").setBody("2345"))
            val source = source(server).copy(credentialReference = "opaque-test-reference")
            val adapter = HttpResourceAccess(source, CredentialProvider { NetworkCredential("reader", "secret".toCharArray()) }, NetworkCancellation())
            assertArrayEquals("2345".toByteArray(), adapter.readRange("song.mp3", 2, 4, ResourceRevision(10, "\"original\"")))
            val request = server.takeRequest()
            assertEquals("bytes=2-5", request.getHeader("Range"))
            assertEquals("\"original\"", request.getHeader("If-Range"))
            assertEquals("identity", request.getHeader("Accept-Encoding"))
            assertTrue(request.getHeader("Authorization")!!.startsWith("Basic "))
        }
    }

    @Test fun serverIgnoringRangeIsRejected() {
        MockWebServer().use { server ->
            server.start(); server.enqueue(MockResponse().setBody("0123456789"))
            failure(NetworkFailure.RANGE_UNSUPPORTED) { HttpResourceAccess(source(server), anonymous, NetworkCancellation()).readRange("song.mp3", 2, 4, ResourceRevision(10)) }
        }
    }

    @Test fun changedLengthOrEtagNeverSplicesNewResource() {
        for (response in listOf(
            MockResponse().setResponseCode(206).setHeader("Content-Range", "bytes 0-3/11").setHeader("ETag", "\"old\"").setBody("0123"),
            MockResponse().setResponseCode(206).setHeader("Content-Range", "bytes 0-3/10").setHeader("ETag", "\"new\"").setBody("0123"))) {
            MockWebServer().use { server ->
                server.start(); server.enqueue(response)
                failure(NetworkFailure.CHANGED) { HttpResourceAccess(source(server), anonymous, NetworkCancellation()).readRange("song.mp3", 0, 4, ResourceRevision(10, "\"old\"")) }
            }
        }
    }

    @Test fun incorrectRangeAndCompressedContentAreRejected() {
        for (response in listOf(
            MockResponse().setResponseCode(206).setHeader("Content-Range", "bytes 1-4/10").setBody("1234"),
            MockResponse().setResponseCode(206).setHeader("Content-Range", "bytes 0-3/10").setHeader("Content-Encoding", "gzip").setBody("0123"))) {
            MockWebServer().use { server ->
                server.start(); server.enqueue(response)
                failure(NetworkFailure.INVALID_RESPONSE) { HttpResourceAccess(source(server), anonymous, NetworkCancellation()).readRange("song.mp3", 0, 4, ResourceRevision(10)) }
            }
        }
    }

    @Test fun crossOriginRedirectDoesNotForwardCredentialsOrMakeRequest() {
        MockWebServer().use { origin -> MockWebServer().use { target ->
            origin.start(); target.start()
            origin.enqueue(MockResponse().setResponseCode(302).setHeader("Location", target.url("/music/song.mp3")))
            val source = source(origin).copy(credentialReference = "opaque")
            failure(NetworkFailure.INVALID_RESPONSE) {
                HttpResourceAccess(source, CredentialProvider { NetworkCredential("reader", "secret".toCharArray()) }, NetworkCancellation()).inspect("song.mp3")
            }
            assertEquals(0, target.requestCount)
        } }
    }

    @Test fun plainHttpRequiresExplicitSourceConsent() {
        MockWebServer().use { server ->
            server.start()
            failure(NetworkFailure.INVALID_ADDRESS) { HttpResourceAccess(source(server).copy(allowsInsecureHttp = false), anonymous, NetworkCancellation()) }
            assertEquals(0, server.requestCount)
        }
    }

    @Test fun cancellationInterruptsPendingHttpBody() {
        MockWebServer().use { server ->
            server.start()
            // Keep the body delay below MockWebServer's five-second shutdown wait.
            server.enqueue(MockResponse().setResponseCode(206).setHeader("Content-Range", "bytes 0-3/4").setBody("0123").setBodyDelay(4, TimeUnit.SECONDS))
            val token = NetworkCancellation()
            val bodyStarted = java.util.concurrent.CountDownLatch(1)
            val client = okhttp3.OkHttpClient.Builder().addInterceptor { chain ->
                val response = chain.proceed(chain.request())
                val body = response.body!!
                response.newBuilder().body(object : okhttp3.ResponseBody() {
                    private val monitored = object : okio.ForwardingSource(body.source()) {
                        override fun read(sink: okio.Buffer, byteCount: Long): Long {
                            bodyStarted.countDown()
                            return super.read(sink, byteCount)
                        }
                    }.buffer()
                    override fun contentType() = body.contentType()
                    override fun contentLength() = body.contentLength()
                    override fun source() = monitored
                }).build()
            }.build()
            val executor = Executors.newSingleThreadExecutor()
            try {
                val future = executor.submit<NetworkFailure?> {
                    try { HttpResourceAccess(source(server), anonymous, token, client).readRange("song.mp3", 0, 4, ResourceRevision(4)); null }
                    catch (error: NetworkAccessException) { error.reason }
                }
                assertNotNull(server.takeRequest(2, TimeUnit.SECONDS))
                assertTrue(bodyStarted.await(2, TimeUnit.SECONDS))
                token.cancel()
                assertEquals(NetworkFailure.CANCELLED, future.get(1, TimeUnit.SECONDS))
            } finally { executor.shutdownNow() }
        }
    }

    @Test fun webDavParsesNamespaceAndOnlyDirectChildren() {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse().setResponseCode(207).setBody("""
                <d:multistatus xmlns:d="DAV:">
                  <d:response><d:href>/music/</d:href><d:propstat><d:prop><d:resourcetype><d:collection/></d:resourcetype></d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>
                  <d:response><d:href>/music/a%20b.mp3</d:href><d:propstat><d:prop><d:resourcetype/><d:getcontentlength>123</d:getcontentlength><d:getetag>"v1"</d:getetag></d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>
                </d:multistatus>
            """.trimIndent()))
            val list = HttpResourceAccess(source(server, SourceKind.WEBDAV), anonymous, NetworkCancellation()).list("")
            assertEquals(1, list.size); assertEquals("a b.mp3", list.single().relativePath)
            assertEquals(123L, list.single().revision.size); assertFalse(list.single().isDirectory)
            val request = server.takeRequest(); assertEquals("PROPFIND", request.method); assertEquals("1", request.getHeader("Depth"))
        }
    }

    @Test fun webDavNeverParsesHtmlOrEntityDeclarations() {
        for (xml in listOf("<html><a href='song.mp3'>song</a></html>", "<!DOCTYPE d [<!ENTITY x SYSTEM 'file:///etc/passwd'>]><d:multistatus xmlns:d='DAV:'/>")) {
            failure(NetworkFailure.INVALID_RESPONSE) { DavMultistatus.parse(xml.toByteArray()) }
        }
    }

    @Test fun scopeRejectsTraversalAndEscapedSeparators() {
        val scope = HttpPathScope("https://example.test/music/")
        for (path in listOf("../private.mp3", "/private.mp3", "a\\b.mp3", "a//b.mp3", "%2e%2e/private.mp3", "a%2fb.mp3")) {
            failure(NetworkFailure.INVALID_PATH) { scope.url(path) }
        }
        for (href in listOf("/other/file.mp3", "/music/sub/file.mp3", "https://other.test/music/a.mp3", "/music/%252e%252e/a.mp3")) {
            failure(NetworkFailure.INVALID_PATH) { scope.directChild(href, "") }
        }
        assertEquals("日本語 + 50%.mp3", scope.directChild("/music/%E6%97%A5%E6%9C%AC%E8%AA%9E%20%2B%2050%25.mp3", ""))
    }

    @Test fun revisionComparisonRejectsChangesWithoutClaimingHashEquality() {
        requireUnchanged(ResourceRevision(size = 10), ResourceRevision(size = 10))
        failure(NetworkFailure.CHANGED) { requireUnchanged(ResourceRevision(size = 10), ResourceRevision(size = 11)) }
        failure(NetworkFailure.CHANGED) { requireUnchanged(ResourceRevision(modifiedAtMs = 100), ResourceRevision(modifiedAtMs = 200)) }
        assertEquals("NetworkCredential(<redacted>)", NetworkCredential("private-user", "private-password".toCharArray()).toString())
    }
}
