package dev.amdl.mobile

import android.app.Application
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.*

enum class SearchKind(val title: String, val entity: String) {
    SONG("歌曲", "song"), ALBUM("专辑", "album"), ARTIST("艺人", "musicArtist"), PLAYLIST("歌单", "playlist")
}

data class CatalogCard(val kind: SearchKind, val id: String, val title: String, val subtitle: String,
                       val art: String?, val region: String) {
    val link get() = "https://music.apple.com/$region/${kind.entity}/$id"
}

data class Results(val songs: List<Song> = emptyList(), val busy: Boolean = false, val message: String? = null,
                   val collection: String? = null, val playlist: Boolean = false, val incomplete: Boolean = false,
                   val origin: String? = null, val cards: List<CatalogCard> = emptyList(),
                   val detail: CatalogCard? = null, val more: Boolean = false)

class Directory(app: Application) : AndroidViewModel(app) {
    private val prefs = app.getSharedPreferences("catalog", 0)
    var country by mutableStateOf(prefs.getString("country", "cn") ?: "cn")
        private set
    var query by mutableStateOf("")
    var charts by mutableStateOf(Results())
        private set
    var matches by mutableStateOf(Results())
        private set
    private var searchJob: Job? = null
    private var chartJob: Job? = null

    init { refresh() }

    fun region(value: String) {
        if (country == value) return
        country = value
        prefs.edit().putString("country", value).apply()
        refresh()
        search()
    }

    fun refresh() {
        chartJob?.cancel()
        val region = country
        charts = Results(busy = true)
        chartJob = viewModelScope.launch { charts = fetch { Results(Catalog.discover(region)) } }
    }

    var kind by mutableStateOf(SearchKind.SONG)
        private set
    private val stack = ArrayDeque<Results>()
    val nested get() = stack.isNotEmpty()
    private val cache = object : LinkedHashMap<String, Results>(16, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Results>?) = size > 16
    }

    fun choose(value: SearchKind) {
        kind = value
        search()
    }

    fun back() {
        searchJob?.cancel()
        if (nested) matches = stack.removeLast()
    }

    fun open(card: CatalogCard) {
        searchJob?.cancel()
        stack.addLast(matches)
        matches = Results(busy = true, detail = card)
        searchJob = viewModelScope.launch {
            val result = cache[card.link] ?: fetch {
                if (card.kind == SearchKind.ARTIST) Catalog.artist(card)
                else Catalog.search(card.link, card.region).copy(origin = card.link)
            }
            if (result.message == null) cache[card.link] = result
            matches = result.copy(detail = card)
        }
    }

    fun nextPage() {
        val old = matches
        if (old.busy || !old.more || old.origin != query.trim()) return
        matches = old.copy(busy = true)
        searchJob = viewModelScope.launch {
            val next = fetch { Catalog.categories(query.trim(), country, kind, old.cards.size) }
            val cards = (old.cards + next.cards).distinctBy { it.id }
            matches = old.copy(cards = cards, busy = false, more = next.more && cards.size > old.cards.size,
                message = next.message)
        }
    }

    fun search() {
        stack.clear()
        searchJob?.cancel()
        val term = query.trim()
        val region = country
        matches = Results(busy = term.isNotBlank())
        if (term.isNotBlank()) searchJob = viewModelScope.launch {
            matches = fetch {
                val result = if (term.contains("://") || term.startsWith("music.apple.com/", true) ||
                    kind == SearchKind.SONG) Catalog.search(term, region)
                else Catalog.categories(term, region, kind)
                result.copy(origin = term)
            }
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
