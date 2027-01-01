package dev.amdl.mobile

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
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

    internal data class Query(val region: String, val url: String, val track: String? = null, val album: String? = null,
                              val playlist: String? = null)

    private fun region(country: String): String {
        if (!countryCode.matches(country)) throw Failure("地区代码无效")
        return country.lowercase()
    }

    private fun lookup(country: String, ids: String) = "$STORE/lookup?country=$country&id=$ids"

    internal fun query(input: String, country: String): Query {
        val text = input.trim()
        val invalid = "请粘贴 Apple Music 单曲、专辑或歌单链接"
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
        if (path.size !in 3..4 || path[1] !in setOf("album", "song", "playlist")) throw Failure(invalid)
        val store = region(path[0])
        val item = path.last()
        if (path[1] == "playlist") {
            if (link.queryParameterValues("i").isNotEmpty()) throw Failure(invalid)
            if (!Regex("""pl\.[A-Za-z0-9_-]{6,100}""").matches(item)) throw Failure(invalid)
            return Query(store, "https://api.music.apple.com/v1/catalog/$store/playlists/$item", playlist = item)
        }
        val tracks = link.queryParameterValues("i")
        if (!numericId.matches(item) || tracks.size > 1 ||
            tracks.any { it == null || !numericId.matches(it) }) throw Failure(invalid)
        val track = if (path[1] == "song") item else tracks.firstOrNull()
        return if (track != null) Query(store, lookup(store, track), track = track)
        else Query(store, lookup(store, item) + "&entity=song&limit=200", album = item)
    }

    suspend fun search(text: String, country: String): Results = withContext(Dispatchers.IO) {
        lookupCollection(query(text, country))
    }

    internal suspend fun lookupCollection(request: Query): Results = withContext(Dispatchers.IO) {
        if (request.playlist != null) {
            if (BuildConfig.TOKEN_SERVICE_URL.isBlank() || BuildConfig.M3_FIXTURE)
                throw Failure("此版本未配置歌单目录服务，可在下载页导入 M3U 歌单")
            val token = DeveloperTokenService(BuildConfig.TOKEN_SERVICE_URL).fetch()
            ensureActive()
            return@withContext playlist(request) { url -> get(url, token) }
        }
        fromLookup(request, get(request.url))
    }

    internal fun fromLookup(request: Query, json: JSONObject): Results {
        val single = request.track?.let {
            songPage(json.optJSONArray("results"), request.region, 201, it)
        }
        val matches = single?.songs ?: parse(request, json)
        if (matches.isEmpty() && request.album != null) {
            throw Failure("该地区的公开目录未返回专辑曲目，请粘贴单曲链接")
        }
        if (matches.isEmpty() && request.region == "cn") {
            throw Failure("中国大陆公开目录未返回歌曲，请粘贴单曲链接或手动切换地区")
        }
        if (single != null) return single
        val rows = json.optJSONArray("results")
        val meta = rows?.optJSONObject(0)
        val album = request.album?.let { meta?.optString("collectionName").orEmpty().ifBlank { "专辑 $it" } }
        val declared = meta?.optInt("trackCount", 0) ?: 0
        val incomplete = album != null && (declared > matches.size ||
            (declared <= 0 && (rows?.length() ?: 0) >= 200))
        return Results(matches, collection = album, incomplete = incomplete,
            albumInfo = request.album?.let { AlbumInfo.read(request.region, it, rows) })
    }

    internal suspend fun playlist(request: Query, load: suspend (String) -> JSONObject): Results {
        require(request.playlist != null)
        val info = load(request.url).optJSONArray("data")?.optJSONObject(0)
        if (info == null || info.optString("id") != request.playlist) throw Failure("未找到此歌单")
        val title = info.optJSONObject("attributes")?.optString("name").orEmpty()
        val songs = mutableListOf<Song>()
        var offset = 0
        var incomplete = false
        do {
            val page = load(request.url + "/tracks?limit=100&offset=$offset")
            val rows = page.optJSONArray("data") ?: throw Failure("无法识别歌单曲目")
            if (rows.length() > 100 || rows.length() + offset > QUEUE_LIMIT)
                throw Failure("歌单过长或分页异常，请分批导入 M3U")
            val tracks = playlistRows(request.region, rows)
            val expected = (0 until rows.length()).count { rows.optJSONObject(it)?.optString("type") != "music-videos" }
            if (tracks.size != expected) incomplete = true
            songs.addAll(tracks)
            offset += rows.length()
            if (page.isNull("next") || page.optString("next").isBlank()) {
                if ((page.optJSONObject("meta")?.optInt("total") ?: 0) > offset) incomplete = true
                break
            }
            if (rows.length() == 0 || offset >= QUEUE_LIMIT) throw Failure("歌单过长或分页异常，请分批导入 M3U")
        } while (true)
        if (songs.isEmpty()) throw Failure("歌单未返回可用歌曲")
        return Results(songs, collection = title.ifBlank { "Apple Music 歌单" }, playlist = true, incomplete = incomplete,
            playlistInfo = PlaylistInfo.read(request.region, info))
    }

    // Preserve playlist order and repeated songs. Only the preview player receives sample URLs.
    internal fun playlistRows(country: String, rows: JSONArray): List<Song> = buildList {
        for (i in 0 until rows.length()) {
            val item = rows.optJSONObject(i) ?: continue
            if (item.optString("type") != "songs") continue
            val attrs = item.optJSONObject("attributes") ?: continue
            val art = attrs.optJSONObject("artwork")?.optString("url")?.replace("{w}", "600")?.replace("{h}", "600")
            val preview = attrs.optJSONArray("previews")?.optJSONObject(0)?.optString("url")
            val data = JSONObject().put("trackId", item.optString("id")).put("trackName", attrs.optString("name"))
                .put("artistName", attrs.optString("artistName")).put("trackViewUrl", attrs.optString("url"))
                .put("trackTimeMillis", attrs.optLong("durationInMillis")).put("previewUrl", preview)
                .put("artworkUrl100", art).put("collectionName", attrs.optString("albumName"))
                .put("composerName", attrs.optString("composerName")).put("isrc", attrs.optString("isrc"))
                .put("trackNumber", attrs.optString("trackNumber")).put("discNumber", attrs.optString("discNumber"))
                .put("releaseDate", attrs.optString("releaseDate")).put("primaryGenreName", attrs.optJSONArray("genreNames")?.optString(0))
            row(data, country, false)?.let { add(it) }
        }
    }

    internal fun cards(rows: JSONArray, region: String, kind: SearchKind): List<CatalogCard> =
        (0 until minOf(200, rows.length())).mapNotNull { index ->
            val raw = rows.optJSONObject(index) ?: return@mapNotNull null
            val playlist = kind == SearchKind.PLAYLIST
            val artist = kind == SearchKind.ARTIST
            val item = if (playlist) raw.optJSONObject("attributes") ?: return@mapNotNull null else raw
            val id = raw.optString(if (playlist) "id" else if (artist) "artistId" else "collectionId")
            if (playlist) {
                if (!Regex("""pl\.[A-Za-z0-9_-]{6,100}""").matches(id)) return@mapNotNull null
            } else if (!numericId.matches(id)) return@mapNotNull null
            val title = item.optString(if (playlist) "name" else if (artist) "artistName" else "collectionName")
            if (title.isBlank() || title == "null") return@mapNotNull null
            val info = listOfNotNull(
                item.optString(if (playlist) "curatorName" else "artistName").takeUnless { artist || it.isBlank() },
                item.optString("primaryGenreName").takeIf { it.isNotBlank() },
                item.optString("releaseDate").take(4).takeIf { it.isNotBlank() },
                item.optInt("trackCount").takeIf { it > 0 }?.let { "$it 首" }
            ).joinToString(" · ")
            val image = if (!playlist) item.optString("artworkUrl100").replace("/100x100bb.", "/600x600bb.")
                else item.optJSONObject("artwork")?.optString("url")?.replace("{w}", "600")?.replace("{h}", "600")
            CatalogCard(kind, id, title, info, image?.takeIf { allowed(it) { h -> h.endsWith(".mzstatic.com") } }, region,
                if (kind == SearchKind.ALBUM) releaseDate(item.optString("releaseDate")) else null)
        }.distinctBy { it.id }

    internal suspend fun categories(text: String, country: String, kind: SearchKind, offset: Int = 0) =
        withContext(Dispatchers.IO) {
            require(kind != SearchKind.ALL && kind != SearchKind.LOCAL)
            require(offset in 0..180 && offset % 20 == 0)
            val store = region(country)
            if (text.length !in 1..200) throw Failure("请输入 1 至 200 字的关键词")
            val term = URLEncoder.encode(text, "UTF-8")
            val rows = if (kind == SearchKind.PLAYLIST) {
                if (BuildConfig.M3_FIXTURE || BuildConfig.TOKEN_SERVICE_URL.isBlank())
                    throw Failure("此版本未配置歌单目录服务，可在下载页导入 M3U 歌单")
                val token = DeveloperTokenService(BuildConfig.TOKEN_SERVICE_URL).fetch()
                val url = "https://api.music.apple.com/v1/catalog/$store/search?types=playlists&limit=20&offset=$offset&term=$term"
                get(url, token).optJSONObject("results")?.optJSONObject("playlists")?.optJSONArray("data")
            } else {
                val url = "$STORE/search?media=music&entity=${kind.entity}&country=$store&limit=20&offset=$offset&term=$term"
                get(url).optJSONArray("results")
            } ?: JSONArray()
            searchPage(rows, store, kind, offset)
        }

    private fun songPage(raw: JSONArray?, store: String, limit: Int, track: String? = null): Results {
        val profiles = mutableMapOf<String, SongProfile>()
        val songs = rows(raw, limit) { item ->
            if (item.optString("kind") != "song" || (track != null && item.optString("trackId") != track))
                return@rows null
            val song = row(item, store, false) ?: return@rows null
            profiles.getOrPut(song.id) { SongProfile.fromRow(store, song, item) }.song
        }
        return Results(songs, profiles = profiles)
    }

    // The server offset counts raw rows, including duplicates and discarded items.
    internal fun searchPage(raw: JSONArray, store: String, kind: SearchKind, offset: Int): Results {
        val more = raw.length() == 20 && offset < 180
        val page = if (kind == SearchKind.SONG) {
            songPage(raw, store, 20)
        } else Results(cards = cards(raw, store, kind))
        return page.copy(more = more, nextOffset = offset + raw.length())
    }

    internal suspend fun artistAlbums(card: CatalogCard): List<CatalogCard> = withContext(Dispatchers.IO) {
        require(card.kind == SearchKind.ARTIST && numericId.matches(card.id))
        val url = lookup(region(card.region), card.id)
        val albums = get("$url&entity=album&limit=200").optJSONArray("results")
            ?: throw Failure("无法识别专辑目录")
        artistWorks(albums, card)
    }

    internal suspend fun artist(card: CatalogCard, albums: suspend (CatalogCard) -> List<CatalogCard> = ::artistAlbums,
                                tracks: suspend (String) -> JSONObject = { get(it) }): Results = coroutineScope {
        val store = region(card.region)
        require(card.kind == SearchKind.ARTIST && numericId.matches(card.id))
        val url = lookup(store, card.id)
        suspend fun <T> section(load: suspend () -> T): T? = try {
            load()
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: IOException) { null }
        val works = async { section { albums(card) } }
        val top = async(Dispatchers.IO) {
            section {
                rows(tracks("$url&entity=song&limit=20").optJSONArray("results"), 21) {
                    if (it.optString("kind") == "song" && it.optString("artistId") == card.id) row(it, store, false) else null
                }.take(20)
            }
        }
        val releases = works.await()
        val songs = top.await()
        val warning = when {
            releases == null && songs.isNullOrEmpty() || songs == null && releases.isNullOrEmpty() ->
                throw Failure("艺人资料暂不可用，请稍后重试")
            releases == null -> "专辑暂不可用，已保留热门歌曲"
            songs == null -> "热门歌曲暂不可用，已保留专辑"
            else -> null
        }
        Results(songs = songs.orEmpty(), cards = releases.orEmpty(), message = warning)
    }

    internal suspend fun discover(country: String): DiscoveryFeed = withContext(Dispatchers.IO) {
        val store = region(country)
        val chart = parseChart(store, get("https://rss.marketingtools.apple.com/api/v2/$store/music/most-played/25/songs.json"))
        if (chart.isEmpty()) throw Failure("该地区暂无热门歌曲")
        // The feed has ranking, but no samples. Enrich it with one ID lookup in the same region.
        val request = Query(store, lookup(store, chart.joinToString(",") { it.id.substringAfterLast(':') }))
        val response = try {
            get(request.url)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: IOException) {
            null
        }
        val rows = response?.optJSONArray("results")
        val details = if (response != null && rows != null) parse(request, response).associateBy { it.id }
            else emptyMap()
        val ranked = chart.map { row -> details[row.id] ?: row }
        DiscoveryFeed.build(store, ranked, rows ?: JSONArray(), System.currentTimeMillis(),
            partial = chart.none { it.id in details })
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
        return Song("apple:$store:$id", title, artist, art, sample, seconds, link, true, tags = TrackTags.catalog(item, art))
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

    private suspend fun get(url: String, developerToken: String? = null): JSONObject {
        val raw = suspendCancellableCoroutine<String> { result ->
            val builder = Request.Builder().url(url).header("Accept", "application/json")
            if (developerToken != null) {
                require(url.startsWith("https://api.music.apple.com/v1/catalog/"))
                builder.header("Authorization", "Bearer $developerToken")
            }
            val call = client.newCall(builder.build())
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
