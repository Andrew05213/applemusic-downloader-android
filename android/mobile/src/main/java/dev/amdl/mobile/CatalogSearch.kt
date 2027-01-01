package dev.amdl.mobile

import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import java.text.Normalizer

internal data class SearchEntry(val term: String, val kind: SearchKind)

internal object RecentSearches {
    private const val LIMIT = 12
    private val excluded = Regex("""(?i)[:/\\@?=#&]|\p{Cc}|(?:^|\s)(?:www\.|music\.apple\.com)|\.[a-z]{2,}(?:$|\s)""")
    private fun valid(term: String) = term.length in 1..80 && term.isNotBlank() && !excluded.containsMatchIn(term)

    fun add(old: List<SearchEntry>, term: String, kind: SearchKind): List<SearchEntry> {
        val clean = term.trim()
        if (!valid(clean)) return old
        return (listOf(SearchEntry(clean, kind)) + old.filterNot {
            it.kind == kind && it.term.equals(clean, ignoreCase = true)
        }).take(LIMIT)
    }

    fun encode(rows: List<SearchEntry>) = JSONArray().apply {
        rows.take(LIMIT).filter { valid(it.term) }.forEach {
            put(JSONObject().put("term", it.term).put("kind", it.kind.name))
        }
    }.toString()

    fun decode(text: String?): List<SearchEntry> {
        if (text == null || text.length > 8192) return emptyList()
        val data = runCatching { JSONArray(text) }.getOrNull() ?: return emptyList()
        return (0 until minOf(LIMIT, data.length())).mapNotNull { i ->
            val row = data.optJSONObject(i) ?: return@mapNotNull null
            val term = (row.opt("term") as? String)?.trim() ?: return@mapNotNull null
            val kind = SearchKind.entries.find { it.name == row.optString("kind") } ?: return@mapNotNull null
            if (valid(term)) SearchEntry(term, kind) else null
        }.distinctBy { it.kind to it.term.lowercase() }
    }
}

internal class LocalSearch(songs: List<Song>) {
    private fun fold(value: String) = Normalizer.normalize(value, Normalizer.Form.NFKC).lowercase()
    private val index = songs.map { song ->
        song to fold(song.title + " " + song.artist + " " + song.tags["album"].orEmpty())
    }
    fun find(term: String): List<Song> {
        val tokens = fold(term.trim()).split(Regex("""\s+""")).filter { it.isNotEmpty() }
        return index.mapNotNull { (song, text) -> song.takeIf { tokens.all { token -> text.contains(token) } } }
    }
}

internal fun isCatalogLink(term: String) =
    term.contains("://") || term.startsWith("music.apple.com/", true)

// Owner is the main-thread Directory. Only public first pages stay in memory.
internal class CatalogSearch(
    private val playlists: Boolean,
    private val now: () -> Long = { android.os.SystemClock.elapsedRealtime() },
    private val request: suspend (String, String, SearchKind, Int) -> Results = Catalog::categories
) {
    private data class Key(val store: String, val term: String, val kind: SearchKind)
    private val pages = object : LinkedHashMap<Key, Pair<Long, Results>>(16, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Key, Pair<Long, Results>>?) = size > 16
    }
    fun clear() = pages.clear()

    suspend fun page(term: String, store: String, kind: SearchKind, offset: Int = 0): Results {
        require(kind != SearchKind.ALL && kind != SearchKind.LOCAL && !isCatalogLink(term))
        val key = Key(store, term, kind)
        if (offset == 0) pages[key]?.let { (time, result) ->
            if (now() - time in 0L until 300000L) return result
        }
        val result = try {
            request(term, store, kind, offset)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Catalog.Failure) {
            Results(message = error.message)
        } catch (_: Exception) {
            Results(message = "暂时无法获取目录，请检查网络后重试")
        }
        currentCoroutineContext().ensureActive()
        val page = result.copy(origin = term)
        if (offset == 0) rememberFirstPage(term, store, kind, page)
        return page
    }

    internal fun rememberFirstPage(term: String, store: String, kind: SearchKind, page: Results) {
        require(kind != SearchKind.ALL && kind != SearchKind.LOCAL && !isCatalogLink(term))
        if (page.message == null && (page.songs.isNotEmpty() || page.cards.isNotEmpty())) {
            pages[Key(store, term, kind)] = now() to page.copy(origin = term)
        }
    }

    suspend fun overview(term: String, store: String): Results = coroutineScope {
        val kinds = buildList {
            add(SearchKind.SONG)
            add(SearchKind.ARTIST)
            add(SearchKind.ALBUM)
            if (playlists) add(SearchKind.PLAYLIST)
        }
        val groups = kinds.map { kind -> async { kind to page(term, store, kind) } }.awaitAll().toMap()
        val failed = groups.filterValues { it.message != null }.keys
        val message = when {
            failed.size == kinds.size -> "暂时无法获取目录，请检查网络后重试"
            failed.isNotEmpty() -> failed.joinToString("、") { it.title } + "暂时不可用"
            groups.values.all { it.songs.isEmpty() && it.cards.isEmpty() } -> "当前地区没有匹配的结果"
            else -> null
        }
        val best = withContext(Dispatchers.Default) { BestMatches.rank(term, store, groups) }
        Results(origin = term, groups = groups, message = message, best = best)
    }
}

internal fun Results.appendPage(next: Results): Results {
    if (next.message != null) return copy(busy = false, message = next.message)
    return copy(
        songs = (songs + next.songs).distinctBy { it.id },
        profiles = next.profiles + profiles,
        cards = (cards + next.cards).distinctBy { it.id },
        busy = false, message = null, more = next.more && next.nextOffset > nextOffset,
        nextOffset = next.nextOffset
    )
}
