package dev.amdl.mobile

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.io.InterruptedIOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Public store metadata only. Never dereference a pasted URL or cache sample audio. */
object Catalog {
    /** Only this exception's message may be shown to users. */
    class Failure(message: String) : IOException(message)

    private const val STORE = "https://itunes.apple.com"
    private const val MAX_BYTES = 2L * 1024 * 1024
    private val countryCode = Regex("[a-zA-Z]{2}")
    private val numericId = Regex("[1-9][0-9]{0,17}")
    private val previewHosts = setOf("audio-ssl.itunes.apple.com", "audio.itunes.apple.com", "audio-ssl.mzstatic.com")
    private val client by lazy {
        OkHttpClient.Builder().followRedirects(false).retryOnConnectionFailure(false)
            .connectTimeout(6, TimeUnit.SECONDS).readTimeout(8, TimeUnit.SECONDS)
            .callTimeout(12, TimeUnit.SECONDS).build()
    }

    internal data class Query(val region: String, val url: String, val track: String? = null, val album: String? = null)

    private fun region(country: String): String {
        if (!countryCode.matches(country)) throw Failure("地区代码无效")
        return country.lowercase()
    }

    private fun lookup(country: String, ids: String) = "$STORE/lookup?country=$country&id=$ids"

    internal fun query(input: String, country: String): Query {
        val text = input.trim()
        val invalid = "请粘贴 Apple Music 的歌曲或专辑链接"
        if (text.length !in 1..2048) throw Failure("请检查搜索内容长度")
        if (!text.contains("://") && !text.startsWith("music.apple.com/", true)) {
            if (text.length > 200) throw Failure("请输入不超过 200 字的关键词")
            val store = region(country)
            val term = URLEncoder.encode(text, "UTF-8")
            return Query(store, "$STORE/search?media=music&entity=song&country=$store&limit=40&term=$term")
        }
        val link = (if (text.contains("://")) text else "https://$text").toHttpUrlOrNull()
        if (link == null || !link.isHttps || link.host != "music.apple.com" || link.port != 443 ||
            link.username.isNotEmpty() || link.password.isNotEmpty()) throw Failure(invalid)
        val path = link.pathSegments.dropLastWhile { it.isEmpty() }
        if (path.size !in 3..4 || path[1] !in setOf("album", "song")) throw Failure(invalid)
        val store = region(path[0])
        val item = path.last()
        val tracks = link.queryParameterValues("i")
        if (!numericId.matches(item) || tracks.size > 1 ||
            tracks.any { it == null || !numericId.matches(it) }) throw Failure(invalid)
        val track = if (path[1] == "song") item else tracks.firstOrNull()
        return if (track != null) Query(store, lookup(store, track), track = track)
        else Query(store, lookup(store, item) + "&entity=song&limit=200", album = item)
    }

    suspend fun search(text: String, country: String): List<Song> = withContext(Dispatchers.IO) {
        val request = query(text, country)
        val matches = parse(request, get(request.url))
        if (matches.isEmpty() && request.album != null) {
            throw Failure("该地区的公开目录未返回专辑曲目，请粘贴单曲链接")
        }
        if (matches.isEmpty() && request.region == "cn") {
            throw Failure("中国大陆公开目录未返回歌曲，请粘贴单曲链接或手动切换地区")
        }
        matches
    }

    suspend fun discover(country: String): List<Song> = withContext(Dispatchers.IO) {
        val store = region(country)
        val chart = parseChart(store, get("https://rss.marketingtools.apple.com/api/v2/$store/music/most-played/25/songs.json"))
        if (chart.isEmpty()) throw Failure("该地区暂无热门歌曲")
        // The feed has ranking, but no samples. Enrich it with one ID lookup in the same region.
        val request = Query(store, lookup(store, chart.joinToString(",") { it.id.substringAfterLast(':') }))
        val details = try {
            parse(request, get(request.url)).associateBy { it.id }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: IOException) {
            emptyMap()
        }
        chart.map { row -> details[row.id] ?: row }
    }

    private fun allowed(url: String, validHost: (String) -> Boolean): Boolean {
        if (url.length !in 1..4096) return false
        val parsed = url.toHttpUrlOrNull() ?: return false
        return parsed.isHttps && parsed.port == 443 && parsed.username.isEmpty() &&
            parsed.password.isEmpty() && validHost(parsed.host)
    }

    fun isPreview(url: String): Boolean = allowed(url) { it in previewHosts }

    private fun row(item: JSONObject, store: String, chart: Boolean): Song? {
        val id = item.optString(if (chart) "id" else "trackId")
        val title = item.optString(if (chart) "name" else "trackName").trim()
        val artist = item.optString("artistName").trim()
        if (!numericId.matches(id) || title.isBlank() || title == "null" || artist.isBlank() || artist == "null") return null
        val art = item.optString("artworkUrl100").takeIf { allowed(it) { host -> host.endsWith(".mzstatic.com") } }
            ?.replace("/100x100bb.", "/600x600bb.")
        val sample = if (chart) null else item.optString("previewUrl").takeIf(::isPreview)
        val link = item.optString(if (chart) "url" else "trackViewUrl")
            .takeIf { allowed(it) { host -> host == "music.apple.com" } }
            ?: "https://music.apple.com/$store/song/$id"
        val seconds = (item.optLong("trackTimeMillis", 0L) / 1000L).coerceIn(0L, 86400L).toInt()
        return Song("apple:$store:$id", title, artist, art, sample, seconds, link, true)
    }

    private fun rows(array: JSONArray?, limit: Int, convert: (JSONObject) -> Song?): List<Song> {
        if (array == null) throw Failure("无法识别 Apple 目录响应")
        return (0 until minOf(array.length(), limit)).mapNotNull { array.optJSONObject(it)?.let(convert) }
            .distinctBy { it.id }
    }

    internal fun parse(request: Query, json: JSONObject) = rows(json.optJSONArray("results"), 201) { item ->
        if (item.optString("kind") != "song" ||
            (request.track != null && request.track != item.optString("trackId")) ||
            (request.album != null && request.album != item.optString("collectionId"))) null
        else row(item, request.region, false)
    }

    internal fun parseChart(store: String, json: JSONObject): List<Song> {
        val feed = json.optJSONObject("feed")
        if (feed == null || !store.equals(feed.optString("country"), true)) throw Failure("热门歌曲地区不符")
        return rows(feed.optJSONArray("results"), 25) { row(it, store, true) }
    }

    private suspend fun get(url: String): JSONObject {
        val raw = suspendCancellableCoroutine<String> { result ->
            val call = client.newCall(Request.Builder().url(url).header("Accept", "application/json").build())
            result.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    val message = if (e is InterruptedIOException) "Apple 目录连接超时，请重试" else "无法连接 Apple 目录，请检查网络"
                    result.resumeWithException(Failure(message))
                }

                override fun onResponse(call: Call, response: Response) {
                    val body = try {
                        response.use {
                            if (it.code == 429) throw Failure("查询过于频繁，请稍后重试")
                            if (!it.isSuccessful) throw Failure("Apple 目录暂不可用（HTTP ${it.code}）")
                            val source = it.body?.source() ?: throw Failure("Apple 目录响应为空")
                            if (source.request(MAX_BYTES + 1)) throw Failure("Apple 目录响应过大")
                            source.readUtf8()
                        }
                    } catch (e: IOException) {
                        result.resumeWithException(e as? Failure ?: Failure("Apple 目录读取中断，请重试"))
                        return
                    }
                    result.resume(body)
                }
            })
        }
        return try {
            JSONObject(raw)
        } catch (_: JSONException) {
            throw Failure("无法识别 Apple 目录响应")
        }
    }
}
