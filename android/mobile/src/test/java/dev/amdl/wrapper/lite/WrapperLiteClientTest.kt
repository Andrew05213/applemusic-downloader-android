package dev.amdl.wrapper.lite

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException

class WrapperLiteClientTest {
    private val capability = "0123456789abcdef0123456789abcdef"
    private val base = "http://127.0.0.1:12345"

    private data class Reply(val code: Int, val body: String = "")

    private fun client(vararg replies: Reply, transport: IOException? = null): Pair<WrapperLiteClient, MutableList<Request>> {
        val requests = mutableListOf<Request>()
        var index = 0
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests += request
            transport?.let { throw it }
            val reply = replies.getOrNull(index++) ?: throw AssertionError("unexpected request")
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(reply.code).message("test")
                .body(reply.body.toResponseBody("application/json".toMediaType())).build()
        }.build()
        return WrapperLiteClient(base, capability, http) to requests
    }

    @Test fun statusAcceptsRegionAndEmptySession() {
        val (api, requests) = client(
            Reply(200, """{"code":0,"msg":"SUCCESS","data":{"regions":["JP"]}}"""),
            Reply(200, """{"code":0,"msg":"SUCCESS","data":{"regions":[]}}""")
        )
        assertEquals("jp", api.status())
        assertNull(api.status())
        assertEquals(2, requests.size)
        for (request in requests) {
            assertEquals("GET", request.method)
            assertEquals("http://127.0.0.1:12345/status", request.url.toString())
            assertEquals(capability, request.header("X-AMDL-Capability"))
            assertEquals("application/json", request.header("Accept"))
            assertEquals("no-store", request.header("Cache-Control"))
            assertNull(request.url.query)
        }
    }

    @Test fun statusRejectsInvalidPayloads() {
        val badBodies = listOf(
            "not json",
            """{"code":1,"data":{"regions":["jp"]}}""",
            """{"code":0,"data":{}}""",
            """{"code":0,"data":{"regions":["jp","us"]}}""",
            """{"code":0,"data":{"regions":["USA"]}}""",
            """{"code":0,"data":{"regions":["12"]}}""",
            """{"code":0,"data":{"regions":[7]}}""",
            " ".repeat(64 * 1024 + 1)
        )
        for (body in badBodies) {
            val (api, _) = client(Reply(200, body))
            assertThrows(WrapperLiteFailure::class.java) { api.status() }
        }
    }

    @Test fun statusRejectsHttpAndTransportFailuresWithoutLeakingCapability() {
        for (code in listOf(400, 401, 404, 500, 503)) {
            val (api, _) = client(Reply(code, "secret-body"))
            val error = assertThrows(WrapperLiteFailure::class.java) { api.status() }
            assertFalse(error.message.orEmpty().contains(capability))
            assertFalse(error.message.orEmpty().contains("secret-body"))
        }
        val (api, _) = client(transport = IOException("test-secret $capability"))
        val error = assertThrows(WrapperLiteFailure::class.java) { api.status() }
        assertEquals("无法连接本机 Wrapper 引擎", error.message)
        assertFalse(error.message.orEmpty().contains(capability))
    }

    @Test fun constructorRejectsUnsafeBaseUrlsAndCapabilities() {
        val invalidBases = listOf(
            "https://127.0.0.1:12345",
            "http://localhost:12345",
            "http://127.0.0.1:0",
            "http://127.0.0.1:12345/path",
            "http://127.0.0.1:12345?x=1",
            "http://127.0.0.1:12345#fragment",
            "http://user:pass@127.0.0.1:12345",
            "not a url"
        )
        for (url in invalidBases) {
            assertThrows(WrapperLiteFailure::class.java) {
                WrapperLiteClient(url, capability, OkHttpClient())
            }
        }
        for (bad in listOf("", "short", "A".repeat(32), "g".repeat(32), "a".repeat(129))) {
            assertThrows(IllegalArgumentException::class.java) {
                WrapperLiteClient(base, bad, OkHttpClient())
            }
        }
        // Boundary values are accepted.
        WrapperLiteClient(base, "a".repeat(32), OkHttpClient())
        WrapperLiteClient(base, "f".repeat(128), OkHttpClient())
    }
}
