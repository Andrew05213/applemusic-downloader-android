package dev.amdl.mobile

import java.io.IOException
import java.net.URI
import java.util.concurrent.TimeUnit
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request

/** Blocking, anonymous request to the build-configured service. Never share the account client. */
internal class DeveloperTokenService(private val endpoint: String, testExchange: Interceptor? = null) {
    private val client = if (testExchange == null) transport
        else transport.newBuilder().addInterceptor(testExchange).build()

    @Throws(IOException::class)
    fun fetch(): String = try {
        val uri = URI(endpoint)
        require(uri.scheme.equals("https", ignoreCase = true) && !uri.host.isNullOrBlank() &&
            uri.rawUserInfo == null && uri.rawAuthority?.contains('@') == false &&
            uri.rawQuery == null && uri.rawFragment == null)
        val request = Request.Builder().url(endpoint).get()
            .header("Accept", "application/json")
            .header("Cache-Control", "no-store")
            .build()
        client.newCall(request).execute().use { response ->
            require(response.code == 200 && response.cacheControl.noStore)
            val body = requireNotNull(response.body)
            require(body.contentLength() <= MAX_BYTES)
            val source = body.source()
            // Enforce the decoded limit even for gzip, chunked or misreported lengths.
            require(!source.request(MAX_BYTES + 1))
            val bytes = source.readByteArray()
            try {
                val json = bytes.decodeToString(throwOnInvalidSequence = true)
                val token = requireNotNull(envelope.matchEntire(json)).groupValues[1]
                require(token.length <= 16384)
                token
            } finally { bytes.fill(0) }
        }
    } catch (_: Exception) {
        // URI, transport and parser exceptions may include the request address or response body.
        throw IOException("无法获取开发者令牌")
    }

    private companion object {
        const val MAX_BYTES = 32L * 1024
        // Only the single documented JSON member and literal bearer-token characters are allowed.
        const val WS = """[ \r\n\t]*"""
        val envelope = Regex("""$WS\{$WS"token"$WS:$WS"([A-Za-z0-9._~+/-]+=*)"$WS\}$WS""")
        val transport by lazy {
            OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
                .retryOnConnectionFailure(false)
                .connectTimeout(5, TimeUnit.SECONDS).readTimeout(5, TimeUnit.SECONDS)
                .callTimeout(10, TimeUnit.SECONDS).build()
        }
    }
}
