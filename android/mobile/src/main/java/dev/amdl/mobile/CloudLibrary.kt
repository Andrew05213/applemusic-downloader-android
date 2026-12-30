package dev.amdl.mobile

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

data class CloudPlaylist(val id: String, val name: String)

data class CloudSong(
    val id: String, val title: String, val artist: String, val album: String?,
    val catalogId: String?, val artwork: String?, val durationMs: Long?
)

/** Read-only Apple Music metadata for one authorized session. Do not persist this object. */
class CloudLibrary internal constructor(
    private val developerToken: String,
    private val userToken: String,
    private val calls: Call.Factory
) {
    constructor(developerToken: String, userToken: String) : this(developerToken, userToken, client)

    /** Only static, localized messages reach the UI. No requests, transport errors or response bodies. */
    class Failure(val status: Int, message: String) : IOException(message)

    // A successful storefront lookup identifies a territory, not an active subscription.
    suspend fun storefront(): String = withContext(Dispatchers.IO) {
        val data = get("$API/storefront".toHttpUrl()).optJSONArray("data") ?: invalid()
        val item = data.optJSONObject(0) ?: invalid()
        val code = item.optString("id")
        if (data.length() != 1 || item.optString("type") != "storefronts" || !country.matches(code)) invalid()
        code.lowercase()
    }

    suspend fun playlists(): List<CloudPlaylist> = pages("playlists") { row ->
        if (row.optString("type") != "library-playlists") return@pages null
        val id = row.id()
        CloudPlaylist(id, row.optJSONObject("attributes")?.text("name") ?: "未命名歌单")
    }

    suspend fun songs(): List<CloudSong> = pages("songs", ::song)

    suspend fun tracks(playlistId: String): List<CloudSong> {
        if (!resourceId.matches(playlistId)) throw Failure(0, "歌单标识无效")
        // Keep order and duplicates: the same song can occur more than once in a playlist.
        return pages("playlists/$playlistId/tracks", ::song)
    }

    private suspend fun <T> pages(collection: String, convert: (JSONObject) -> T?): List<T> =
        withContext(Dispatchers.IO) {
            val base = "$API/library/$collection".toHttpUrl()
            val seen = mutableSetOf<String>()
            val rows = mutableListOf<T>()
            var page = base.newBuilder().addQueryParameter("limit", "100").build()
            var count = 0
            while (true) {
                currentCoroutineContext().ensureActive()
                if (seen.size >= MAX_PAGES) tooLarge()
                if (!seen.add(page.queryParameter("offset") ?: "")) throw Failure(0, "云端资料库分页重复")
                val json = get(page)
                val data = json.optJSONArray("data") ?: invalid()
                count += data.length()
                if (count > MAX_ITEMS) tooLarge()
                for (i in 0 until data.length()) {
                    convert(data.optJSONObject(i) ?: invalid())?.let(rows::add)
                }
                if (json.isNull("next")) break
                val next = json.opt("next") as? String ?: invalid()
                if (next.length !in 1..4096) invalid()
                val url = base.resolve(next) ?: invalid()
                // Attach both headers only after validating the exact origin AND resource path.
                if (url.scheme != base.scheme || url.host != base.host || url.port != base.port ||
                    url.username.isNotEmpty() || url.password.isNotEmpty() || url.fragment != null ||
                    url.encodedPath != base.encodedPath ||
                    url.queryParameterValues("offset").singleOrNull().isNullOrBlank()) invalid()
                page = url
            }
            rows
        }

    private fun song(row: JSONObject): CloudSong? {
        val type = row.optString("type")
        if (type != "library-songs" && type != "songs") return null
        val id = row.id()
        val attrs = row.optJSONObject("attributes")
        // Imported songs may have no catalog counterpart. Never treat their library IDs as catalog IDs.
        val catalogId = if (type == "songs") id else attrs?.optJSONObject("playParams")?.optString("catalogId")
        val artwork = attrs?.optJSONObject("artwork")?.optString("url")
            ?.takeIf { it.length in 1..2048 }
            ?.replace("{w}", "300")?.replace("{h}", "300")?.toHttpUrlOrNull()
            ?.takeIf { it.isHttps && it.host.endsWith(".mzstatic.com") && it.port == 443 &&
                it.username.isEmpty() && it.password.isEmpty() }?.toString()
        return CloudSong(id, attrs?.text("name") ?: "未命名歌曲", attrs?.text("artistName") ?: "未知艺人",
            attrs?.text("albumName"), catalogId?.takeIf(numericId::matches), artwork,
            attrs?.optLong("durationInMillis", 0L)?.takeIf { it > 0 })
    }

    private fun JSONObject.id() = (opt("id") as? String)?.takeIf(resourceId::matches) ?: invalid()

    private fun JSONObject.text(field: String) =
        (opt(field) as? String)?.trim()?.takeIf { it.isNotEmpty() }?.take(400)

    private suspend fun get(url: HttpUrl): JSONObject {
        if (!validToken(developerToken) || !validToken(userToken)) throw Failure(0, "缺少有效的资料库授权")
        val request = Request.Builder().url(url).header("Accept", "application/json")
            .header("Cache-Control", "no-store")
            .header("Authorization", "Bearer $developerToken")
            .header("Music-User-Token", userToken).build()
        val body = suspendCancellableCoroutine<String> { result ->
            val call = calls.newCall(request)
            result.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    result.resumeWithException(transportError(e))
                }

                override fun onResponse(call: Call, response: Response) {
                    val text = try {
                        response.use {
                            if (it.code != 200) throw Failure(it.code, when (it.code) {
                                401 -> "云端资料库认证失败"
                                403 -> "云端资料库访问被拒绝，请检查账号授权"
                                404 -> "云端资料库中找不到该项目"
                                429 -> "请求过于频繁，请稍后再试"
                                else -> "云端资料库请求失败（HTTP ${it.code}）"
                            })
                            val source = it.body?.source() ?: invalid()
                            if (source.request(MAX_BYTES + 1)) tooLarge()
                            source.readUtf8()
                        }
                    } catch (e: IOException) {
                        result.resumeWithException(e as? Failure ?: transportError(e))
                        return
                    }
                    result.resume(text)
                }
            })
        }
        return try { JSONObject(body) } catch (_: JSONException) { invalid() }
    }

    private companion object {
        const val API = "https://api.music.apple.com/v1/me"
        const val MAX_BYTES = 2L * 1024 * 1024
        const val MAX_PAGES = 200
        const val MAX_ITEMS = 20000
        val resourceId = Regex("[A-Za-z0-9_-][A-Za-z0-9._-]{0,199}")
        val numericId = Regex("[1-9][0-9]{0,17}")
        val country = Regex("[A-Za-z]{2}")
        val client by lazy {
            OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
                .retryOnConnectionFailure(false).connectTimeout(6, TimeUnit.SECONDS)
                .readTimeout(10, TimeUnit.SECONDS).callTimeout(15, TimeUnit.SECONDS).build()
        }

        fun validToken(value: String) = value.length in 1..16384 && value.all { it.code in 33..126 }
        fun invalid(): Nothing = throw Failure(0, "无法识别云端资料库响应")
        fun tooLarge(): Nothing = throw Failure(0, "云端资料库响应超出读取上限")
        fun transportError(e: IOException) = Failure(0,
            if (e is InterruptedIOException) "云端资料库请求超时" else "无法连接云端资料库，请检查网络")
    }
}
