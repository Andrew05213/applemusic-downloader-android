package dev.amdl.mobile

import android.app.Application
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.*

enum class SearchKind(val title: String, val entity: String) {
    ALL("全部", ""), LOCAL("本地", ""), SONG("歌曲", "song"), ALBUM("专辑", "album"), ARTIST("艺人", "musicArtist"), PLAYLIST("歌单", "playlist")
}

data class CatalogCard(val kind: SearchKind, val id: String, val title: String, val subtitle: String,
                       val art: String?, val region: String, val released: java.time.LocalDate? = null) {
    val link get() = "https://music.apple.com/$region/${kind.entity}/$id"
}

data class Results(val songs: List<Song> = emptyList(), val busy: Boolean = false, val message: String? = null,
                   val collection: String? = null, val playlist: Boolean = false, val incomplete: Boolean = false,
                   val origin: String? = null, val cards: List<CatalogCard> = emptyList(),
                   val detail: CatalogCard? = null, val more: Boolean = false, val nextOffset: Int = 0,
                   val groups: Map<SearchKind, Results> = emptyMap(), val albumInfo: AlbumInfo? = null,
                   val rankedOnly: Boolean = false, val profiles: Map<String, SongProfile> = emptyMap(),
                   val best: List<CatalogCard> = emptyList(), val playlistInfo: PlaylistInfo? = null)

class Directory(app: Application) : AndroidViewModel(app) {
    private val prefs = app.getSharedPreferences("catalog", 0)
    var country by mutableStateOf((prefs.all["country"] as? String)?.takeIf { it in regions } ?: "cn")
        private set
    var query by mutableStateOf("")
        private set
    internal val engine = CatalogSearch(!BuildConfig.M3_FIXTURE && BuildConfig.TOKEN_SERVICE_URL.isNotBlank())
    internal var recent by mutableStateOf(readRecent())
        private set
    private fun readRecent() = RecentSearches.decode(runCatching {
        prefs.getString("recent:$country", null)
    }.getOrNull())

    private fun saveRecent(rows: List<SearchEntry>) {
        if (recent == rows) return
        recent = rows
        val editor = prefs.edit()
        if (rows.isEmpty()) editor.remove("recent:$country")
        else editor.putString("recent:$country", RecentSearches.encode(rows))
        editor.apply()
    }

    internal fun forget(entry: SearchEntry? = null) {
        engine.clear()
        saveRecent(if (entry == null) emptyList() else recent - entry)
    }

    internal fun repeatSearch(entry: SearchEntry) {
        query = entry.term
        kind = entry.kind
        search()
    }

    fun editQuery(value: String) {
        query = value.take(2048)
        stack.clear()
        searchJob?.cancel()
        matches = Results()
    }

    fun openLink(link: String) {
        query = link
        kind = SearchKind.ALL
        search()
    }
    private val snapshots = DiscoveryStore(app.cacheDir)
    internal var discovery by mutableStateOf<DiscoveryFeed?>(null)
        private set
    internal var savedChart by mutableStateOf(false)
        private set
    internal var discoveryDetail by mutableStateOf(Results())
        private set
    private val discoveryStack = ArrayDeque<Results>()
    private var detailJob: Job? = null
    var charts by mutableStateOf(Results())
        private set
    var matches by mutableStateOf(Results())
        private set
    private var searchJob: Job? = null
    private var chartJob: Job? = null

    init { refresh() }

    fun region(value: String) {
        if (country == value) return
        pages.cancelPreload()
        detailJob?.cancel()
        discoveryStack.clear()
        discoveryDetail = Results()
        country = value
        prefs.edit().putString("country", value).apply()
        recent = readRecent()
        refresh()
        if (matches.origin != null || nested || matches.busy) search(record = false)
    }

    fun refresh() {
        chartJob?.cancel()
        val region = country
        discovery = discovery?.takeIf { it.store == region }
        if (discovery == null) savedChart = false
        charts = Results(discovery?.songs.orEmpty(), busy = true)
        chartJob = viewModelScope.launch {
            if (discovery == null) snapshots.read(region)?.let { cached ->
                ensureActive()
                discovery = cached
                savedChart = true
                charts = Results(cached.songs, busy = true)
            }
            val result = fetch {
                val fresh = Catalog.discover(region)
                ensureActive()
                discovery = fresh
                savedChart = false
                Results(fresh.songs)
            }
            ensureActive()
            val feed = discovery
            charts = when {
                feed == null -> result
                result.message != null -> Results(feed.songs, message = "刷新失败，仍显示上次的榜单")
                feed.partial -> result.copy(message = "已载入歌曲榜，专辑和艺人资料暂不可用")
                else -> result
            }
            if (feed != null && result.message == null && !feed.partial) snapshots.save(feed)
        }
    }

    var kind by mutableStateOf(SearchKind.ALL)
        private set
    private val stack = ArrayDeque<Results>()
    val nested get() = stack.isNotEmpty()
    internal val detailCache = DetailCache()

    fun choose(value: SearchKind) {
        if (kind == value && !nested) return
        // A draft or local-only query must not be sent on a tab change.
        val submitted = kind != SearchKind.LOCAL && (matches.origin != null || matches.busy || nested)
        kind = value
        if (submitted && value != SearchKind.LOCAL) search(record = false) else editQuery(query)
    }

    fun back() {
        searchJob?.cancel()
        if (nested) matches = stack.removeLast()
    }

    fun open(card: CatalogCard) {
        val song = if (card.kind == SearchKind.SONG) {
            val section = matches.groups[SearchKind.SONG] ?: matches
            section.profiles["apple:${card.region}:${card.id}"] ?: return
        } else null
        searchJob?.cancel()
        if (stack.lastOrNull()?.detail?.link == card.link) {
            back()
            return
        }
        if (stack.size >= 16) stack.removeAt(1)
        stack.addLast(matches.copy(busy = false))
        if (song != null) {
            matches = Results(songs = listOf(song.song), detail = song.card, profiles = mapOf(song.song.id to song))
            return
        }
        matches = Results(busy = true, detail = card)
        searchJob = viewModelScope.launch { matches = loadCard(card) }
    }

    private val releases = TimedPages<List<CatalogCard>>(8)

    private suspend fun works(artist: CatalogCard): List<CatalogCard> {
        detailCache[artist]?.let { return it.cards }
        releases[artist.link]?.let { return it }
        val cards = Catalog.artistAlbums(artist)
        currentCoroutineContext().ensureActive()
        if (cards.isNotEmpty()) releases[artist.link] = cards
        return cards
    }

    internal suspend fun related(info: AlbumInfo, rankedOnly: Boolean): List<CatalogCard> {
        val artist = info.artist ?: return emptyList()
        val cards = if (rankedOnly) discovery?.takeIf { it.store == artist.region }?.entries.orEmpty()
            .filter { it.artist?.id == artist.id }.mapNotNull { it.album }
        else works(artist)
        return cards.filter { it.id != info.card.id && it.region == info.card.region }.distinctBy { it.id }.take(12)
    }

    private suspend fun requestPage(card: CatalogCard) = fetch {
        if (card.kind == SearchKind.ARTIST) Catalog.artist(card, ::works)
        else Catalog.search(card.link, card.region).copy(origin = card.link)
    }

    private val pages = CatalogPages(viewModelScope, detailCache, ::requestPage)

    internal fun preload(card: CatalogCard) {
        if (!BuildConfig.M3_FIXTURE && country == card.region) pages.preload(card)
    }

    private suspend fun loadCard(card: CatalogCard) = pages.open(card).copy(detail = card)

    private suspend fun loadLink(term: String, region: String): Results {
        val query = Catalog.query(term, region)
        val id = query.album ?: query.playlist ?: return Catalog.lookupCollection(query)
        val kind = if (query.album != null) SearchKind.ALBUM else SearchKind.PLAYLIST
        return pages.open(CatalogCard(kind, id, "", "", null, query.region))
    }

    internal fun explore(card: CatalogCard) {
        if (card.region != country) return
        detailJob?.cancel()
        if (discoveryStack.lastOrNull()?.detail?.link == card.link) {
            leaveDiscoveryDetail()
            return
        }
        if (discoveryDetail.detail != card) {
            if (discoveryStack.size >= 16) discoveryStack.removeAt(1)
            discoveryStack.addLast(discoveryDetail.copy(busy = false))
        }
        discoveryDetail = Results(busy = true, detail = card)
        detailJob = viewModelScope.launch {
            val result = loadCard(card)
            discoveryDetail = discovery?.partialDetails(card, result) ?: result
        }
    }

    internal fun leaveDiscoveryDetail() {
        detailJob?.cancel()
        discoveryDetail = discoveryStack.removeLastOrNull() ?: Results()
    }

    fun nextPage() {
        val old = matches
        val term = query.trim()
        if (old.busy || !old.more || old.origin != term) return
        val region = country
        val category = kind
        matches = old.copy(busy = true, message = null)
        searchJob = viewModelScope.launch {
            val next = engine.page(term, region, category, old.nextOffset)
            ensureActive()
            matches = old.appendPage(next)
        }
    }

    fun search(record: Boolean = true) {
        stack.clear()
        searchJob?.cancel()
        val term = query.trim()
        val region = country
        val category = kind
        if (term.isEmpty()) {
            matches = Results()
            return
        }
        if (record) saveRecent(RecentSearches.add(recent, term, category))
        if (category == SearchKind.LOCAL) {
            matches = Results()
            return
        }
        val link = isCatalogLink(term)
        if (!link && term.length > 200) {
            matches = Results(message = "请输入不超过 200 字的关键词")
            return
        }
        matches = Results(busy = true, origin = term)
        searchJob = viewModelScope.launch {
            val result = when {
                link -> fetch { loadLink(term, region) }.copy(origin = term)
                category == SearchKind.ALL -> engine.overview(term, region)
                else -> engine.page(term, region, category).let {
                    if (it.message == null && !it.more && it.cards.isEmpty() && it.songs.isEmpty())
                        it.copy(message = "当前地区没有匹配的结果") else it
                }
            }
            ensureActive()
            matches = result
        }
    }

    private suspend fun fetch(request: suspend () -> Results): Results {
        val result = try {
            val tracks = request()
            if (tracks.message == null && tracks.songs.isEmpty() && tracks.cards.isEmpty()) Results(message = "当前地区没有匹配的结果") else tracks
        } catch (e: CancellationException) {
            throw e
        } catch (e: Catalog.Failure) {
            Results(message = e.message)
        } catch (e: Exception) {
            Results(message = "暂时无法获取目录，请检查网络后重试")
        }
        currentCoroutineContext().ensureActive()
        return result
    }
}
