package dev.amdl.wrapper.lite

import okhttp3.Call
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

internal class WrapperLiteFailure(message: String) : IOException(message)

/** Strict client for the capability-protected loopback Wrapper Lite service. */
internal class WrapperLiteClient(
    baseUrl: String,
    private val capability: String,
    private val calls: Call.Factory = defaultClient
) {
    private val base = baseUrl.toHttpUrlOrNull()?.takeIf {
        it.scheme == "http" && it.host == "127.0.0.1" && it.port in 1..65535 &&
            it.username.isEmpty() && it.password.isEmpty() && it.encodedPath == "/" &&
            it.query == null && it.fragment == null
    } ?: throw WrapperLiteFailure("本机引擎地址无效")

    init {
        require(capability.length in 32..128 && capability.all { it in "0123456789abcdef" })
    }

    /** Returns the normalized storefront region, or null when no session is authenticated. */
    fun status(): String? {
        val request = Request.Builder().url(base.newBuilder().addPathSegment("status").build())
            .header("X-AMDL-Capability", capability)
            .header("Accept", "application/json")
            .header("Cache-Control", "no-store")
            .build()
        val raw = try {
            calls.newCall(request).execute().use { response ->
                if (response.code != 200) throw WrapperLiteFailure("本机引擎返回 HTTP ${response.code}")
                val source = response.body?.source() ?: throw WrapperLiteFailure("本机引擎响应为空")
                if (source.request(MAX_BYTES + 1)) throw WrapperLiteFailure("本机引擎响应过大")
                source.readUtf8()
            }
        } catch (e: WrapperLiteFailure) {
            throw e
        } catch (_: IOException) {
            throw WrapperLiteFailure("无法连接本机 Wrapper 引擎")
        }
        val json = try {
            JSONObject(raw)
        } catch (_: Exception) {
            throw WrapperLiteFailure("无法识别本机引擎状态")
        }
        if (json.optInt("code", -1) != 0) throw WrapperLiteFailure("本机引擎尚未就绪")
        val regions = json.optJSONObject("data")?.optJSONArray("regions")
            ?: throw WrapperLiteFailure("无法识别本机引擎状态")
        if (regions.length() > 1) throw WrapperLiteFailure("无法识别本机引擎状态")
        if (regions.length() == 0) return null
        val region = (regions.opt(0) as? String)?.lowercase()
            ?.takeIf { it.matches(Regex("[a-z]{2}")) }
            ?: throw WrapperLiteFailure("无法识别账号地区")
        return region
    }

    private companion object {
        const val MAX_BYTES = 64L * 1024
        val defaultClient: OkHttpClient = OkHttpClient.Builder()
            .proxy(java.net.Proxy.NO_PROXY)
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .connectTimeout(2, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .callTimeout(6, TimeUnit.SECONDS)
            .build()
    }
}
