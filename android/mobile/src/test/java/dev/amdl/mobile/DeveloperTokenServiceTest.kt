package dev.amdl.mobile

import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.asResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test

class DeveloperTokenServiceTest {
    private val endpoint = "https://issuer.invalid/v1/developer"
    private val envelope = """{"token":"fixture.example.signature"}"""
    private val requests = mutableListOf<Request>()

    // Terminate every exchange inside the application interceptor, before DNS.
    private fun service(
        url: String = endpoint,
        body: ResponseBody = envelope.toResponseBody(),
        cache: String? = "private, no-store",
        status: Int = 200
    ) = DeveloperTokenService(url) { chain ->
        requests.add(chain.request())
        assertEquals(5000, chain.connectTimeoutMillis())
        assertEquals(5000, chain.readTimeoutMillis())
        assertEquals(TimeUnit.SECONDS.toNanos(10), chain.call().timeout().timeoutNanos())
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
            .code(status).message("sensitive response")
            .apply {
                if (cache != null) header("Cache-Control", cache)
                if (status in 300..399) header("Location", "https://other.invalid/")
            }.body(body).build()
    }

    private fun rejected(service: DeveloperTokenService) {
        val e = assertThrows(IOException::class.java) { service.fetch() }
        assertEquals("无法获取开发者令牌", e.message)
        assertNull(e.cause)
        assertTrue(e.suppressed.isEmpty())
    }

    @Test fun anonymousGetDoesNotCacheOrAttachSessionData() {
        val client = DeveloperTokenService(endpoint) { chain ->
            requests.add(chain.request())
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").header("Cache-Control", "no-store")
                .body("""{ "token": "fixture.token.${requests.size}" }""".toResponseBody()).build()
        }
        assertEquals("fixture.token.1", client.fetch())
        assertEquals("fixture.token.2", client.fetch())
        for (request in requests) {
            assertEquals("GET", request.method)
            assertNull(request.body)
            assertEquals(endpoint, request.url.toString())
            assertEquals(setOf("Accept", "Cache-Control"), request.headers.names())
            assertEquals("application/json", request.header("Accept"))
            assertEquals("no-store", request.header("Cache-Control"))
        }
    }

    @Test fun badConfigurationNeverReachesTransport() {
        for (url in listOf("", "/relative", "//issuer.invalid/path", "https:/no-host",
            "http://issuer.invalid/", "https://user:secret@issuer.invalid/", "https://@issuer.invalid/",
            "$endpoint?secret", "$endpoint?", "$endpoint#secret", "$endpoint#", "https://private invalid/")) {
            rejected(service(url))
        }
        assertTrue(requests.isEmpty())
    }

    @Test fun rejectsRedirectsFailuresAndCacheableResponses() {
        for (status in listOf(201, 302, 307, 401, 429, 503)) {
            val before = requests.size
            rejected(service(status = status))
            assertEquals(before + 1, requests.size)
        }
        for (cache in listOf(null, "private", "no-cache", "max-age=60")) rejected(service(cache = cache))
    }

    @Test fun rejectsMalformedEnvelopesAndUnsafeHeaders() {
        for (text in listOf("not json", "{}", """{"token":null}""", """{"token":12}""",
            """{"token":""}""", """{"token":"a b"}""", """{"token":"a\nb"}""",
            """{"token":"a","token":"b"}""", "$envelope trailing", """{"token":"${"a".repeat(16385)}"}""")) {
            rejected(service(body = text.toResponseBody()))
        }
    }

    @Test fun limitsDecodedInputEvenWithoutAnAccurateContentLength() {
        val boundary = envelope.padEnd(32 * 1024)
        assertEquals("fixture.example.signature", service(body = boundary.toResponseBody()).fetch())
        for (size in listOf(-1L, 1L, boundary.length + 1L)) {
            rejected(service(body = Buffer().writeUtf8("$boundary ").asResponseBody(contentLength = size)))
        }
    }

    @Test fun transportErrorsCannotExposeTheEndpointOrPayload() {
        rejected(DeveloperTokenService(endpoint) { throw SocketTimeoutException("$endpoint $envelope") })
    }
}
