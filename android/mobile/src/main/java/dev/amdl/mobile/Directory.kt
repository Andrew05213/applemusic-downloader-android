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
                       val art: String?, val region: String) {
    val link get() = "https://music.apple.com/$region/${kind.entity}/$id"
}

data class Results(val songs: List<Song> = emptyList(), val busy: Boolean = false, val message: String? = null,
                   val collection: String? = null, val playlist: Boolean = false, val incomplete: Boolean = false,
                   val origin: String? = null, val cards: List<CatalogCard> = emptyList(),
                   val detail: CatalogCard? = null, val more: Boolean = false, val nextOffset: Int = 0,
                   val groups: Map<SearchKind, Results> = emptyMap())

class Directory(app: Application) : AndroidViewModel(app) {
    private val prefs = app.getSharedPreferences("catalog", 0)
    var country by mutableStateOf(prefs.getString("country", "cn") ?: "cn")
        private set
    var query by mutableStateOf("")
        private set
    private val engine = CatalogSearch(!BuildConfig.M3_FIXTURE && BuildConfig.TOKEN_SERVICE_URL.isNotBlank())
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
    private val cache = object : LinkedHashMap<String, Results>(16, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Results>?) = size > 16
    }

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
        searchJob?.cancel()
        stack.addLast(matches.copy(busy = false))
        matches = Results(busy = true, detail = card)
        searchJob = viewModelScope.launch { matches = loadCard(card) }
    }

    private suspend fun loadCard(card: CatalogCard): Results {
        val result = cache[card.link] ?: fetch {
            if (card.kind == SearchKind.ARTIST) Catalog.artist(card)
            else Catalog.search(card.link, card.region).copy(origin = card.link)
        }
        currentCoroutineContext().ensureActive()
        if (result.message == null) cache[card.link] = result
        return result.copy(detail = card)
    }

    internal fun explore(card: CatalogCard) {
        if (card.region != country) return
        detailJob?.cancel()
        if (discoveryDetail.detail != card) discoveryStack.addLast(discoveryDetail.copy(busy = false))
        discoveryDetail = Results(busy = true, detail = card)
        detailJob = viewModelScope.launch {
            val result = loadCard(card)
            val fallback = if (result.message != null) discovery?.rankedSongs(card).orEmpty() else emptyList()
            discoveryDetail = if (fallback.isEmpty()) result else result.copy(
                songs = fallback, message = "完整资料暂不可用，仅显示本区上榜歌曲")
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
                link -> fetch { Catalog.search(term, region) }.copy(origin = term)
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
            if (tracks.songs.isEmpty() && tracks.cards.isEmpty()) Results(message = "当前地区没有匹配的结果") else tracks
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
