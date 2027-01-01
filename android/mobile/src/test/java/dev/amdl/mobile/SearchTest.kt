package dev.amdl.mobile

import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SearchTest {
    private val song = Song("1", "Ｍoon River", "林海", null, null, 7, null, false,
        tags = mapOf("album" to "夜色"))

    @Test fun filtersLocalTagsAndKeepsPlaybackOrder() {
        val other = song.copy(id = "2", title = "Stars", tags = emptyMap())
        val index = LocalSearch(listOf(song, other))
        assertEquals(listOf(song, other), index.find("  "))
        assertEquals(listOf(song), index.find(" 林海  MOON　夜 "))
        assertTrue(index.find("stars 夜色").isEmpty())
        assertEquals(listOf(other), index.find("ＳＴＡＲＳ"))
    }

    @Test fun recentTermsAreBoundedAndKeepCategory() {
        var rows = emptyList<SearchEntry>()
        repeat(20) { rows = RecentSearches.add(rows, "term $it", SearchKind.ALL) }
        rows = RecentSearches.add(rows, " TERM 18 ", SearchKind.ALL)
        assertEquals(12, rows.size)
        assertEquals(1, rows.count { it.term.equals("term 18", true) })
        assertEquals("TERM 18", rows.first().term)
        rows = RecentSearches.add(rows, "term 18", SearchKind.LOCAL)
        assertEquals(SearchKind.LOCAL, rows.first().kind)
        assertEquals(rows, RecentSearches.decode(RecentSearches.encode(rows)))
    }

    @Test fun ignoresLinksOversizeAndMalformedHistory() {
        listOf("music.apple.com/us/song/1", "https://example.org", "a@b.com", "a\nb",
            "a=b", " ", "x".repeat(81)).forEach {
            assertTrue(RecentSearches.add(emptyList(), it, SearchKind.ALL).isEmpty())
        }
        assertTrue(RecentSearches.decode("broken").isEmpty())
        val json = """[{},null,{"term":"a","kind":"OLD"},{"term":"b","kind":"SONG"}]"""
        assertEquals(listOf(SearchEntry("b", SearchKind.SONG)), RecentSearches.decode(json))
    }

    @Test fun overviewStartsTogetherAndKeepsPartialResults() = runBlocking {
        val started = mutableListOf<SearchKind>()
        val ready = CompletableDeferred<Unit>()
        val engine = CatalogSearch(false, { 0L }) { _, _, kind, _ ->
            started += kind
            if (started.size == 3) ready.complete(Unit)
            ready.await()
            if (kind == SearchKind.ALBUM) throw Catalog.Failure("offline")
            if (kind == SearchKind.SONG) Results(listOf(song)) else Results()
        }
        val overview = withTimeout(5000) { engine.overview("moon", "cn") }
        assertEquals(listOf(SearchKind.SONG, SearchKind.ARTIST, SearchKind.ALBUM), overview.groups.keys.toList())
        assertEquals(listOf(song), overview.groups.getValue(SearchKind.SONG).songs)
        assertEquals("专辑暂时不可用", overview.message)
        engine.overview("moon", "cn")
        assertEquals(2, started.count { it == SearchKind.ALBUM })
        assertEquals(1, started.count { it == SearchKind.SONG })
        val empty = CatalogSearch(true) { _, _, _, _ -> Results() }.overview("moon", "us")
        assertTrue(empty.groups.containsKey(SearchKind.PLAYLIST))
        assertEquals("当前地区没有匹配的结果", empty.message)
    }

    @Test fun firstPageCacheIsLimitedByTimeRegionCategoryAndSize() = runBlocking {
        var now = 100L
        var requests = 0
        val engine = CatalogSearch(false, { now }) { _, _, _, _ -> requests++; Results(listOf(song)) }
        suspend fun lookup(term: String = "m") = engine.page(term, "us", SearchKind.SONG)
        lookup()
        now += 299999
        lookup()
        assertEquals(1, requests)
        now++
        lookup()
        engine.page("m", "cn", SearchKind.SONG)
        engine.page("m", "us", SearchKind.ARTIST)
        repeat(2) { engine.page("m", "us", SearchKind.SONG, 20) }
        assertEquals(6, requests)
        repeat(16) { lookup("item $it") }
        lookup()
        assertEquals(23, requests)
        engine.clear()
        lookup()
        assertEquals(24, requests)
    }

    @Test fun cancelledResultsNeverReachCache() = runBlocking {
        var calls = 0
        val engine = CatalogSearch(false, { 0L }) { _, _, _, _ ->
            if (++calls == 1) currentCoroutineContext().cancel()
            Results(listOf(song))
        }
        val first = launch { engine.page("m", "us", SearchKind.SONG) }
        first.join()
        assertTrue(first.isCancelled)
        engine.page("m", "us", SearchKind.SONG)
        assertEquals(2, calls)
    }

    @Test fun retriesUseRawOffsetEvenAfterDeduplication() {
        val row = JSONObject().put("trackId", "12").put("kind", "song")
            .put("trackName", "Track").put("artistName", "Artist")
        val raw = JSONArray().apply { repeat(19) { put(row) }; put(JSONObject()) }
        fun page(offset: Int) = Catalog.searchPage(raw, "cn", SearchKind.SONG, offset)
        val first = page(0)
        assertEquals(1, first.songs.size)
        val retry = first.copy(busy = true).appendPage(Results(message = "offline"))
        assertTrue(retry.more && !retry.busy)
        assertEquals(20, retry.nextOffset)
        val next = retry.appendPage(page(20))
        assertEquals(40, next.nextOffset)
        assertNull(next.message)
        assertEquals(first.songs, next.songs)
        assertFalse(page(180).more)
    }
}
