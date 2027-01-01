package dev.amdl.mobile

import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class HomeMixTest {
    private fun song(id: String, artist: String, style: String = "") =
        Song(id, id, artist, null, null, 123, null, false, tags = mapOf("genre" to style))
    private val album = CatalogCard(SearchKind.ALBUM, "42", "Island", "Sea", null, "us")
    private val page = Results(songs = listOf(song("A", "Sea")))

    @Test fun recommendationsUseLocalTasteAndAvoidRecentRepeats() {
        val played = song("Yesterday", "Sea", "Jazz")
        val local = listOf(played, song("Evening", "Sky", "Jazz"), song("Day", "Sea"), song("Like", "Sun"))
        val picks = HomeMix.select(null, local, listOf(local.last()), listOf(played))
        assertEquals(listOf("Like", "Day", "Evening", "Yesterday"), picks.map { it.song.id })
        assertEquals(listOf("喜爱的歌曲", "常听艺人", "相似风格"), picks.take(3).map { it.reason.label })
    }

    @Test fun localCopyWinsAndArtistsAreVaried() {
        val song = song("Stars", "Sea")
        val feed = DiscoveryFeed("us", listOf(DiscoveryEntry(song.copy(id = "x", preview = true), null, null, ""),
            DiscoveryEntry(song("Cloud", "New").copy(preview = true), null, null, "")), 0)
        val picks = HomeMix.select(feed, listOf(song) + (1..16).map { song("X$it", "Sea") },
            emptyList(), emptyList())
        assertEquals(12, picks.size)
        assertEquals("Cloud", picks.first().song.title)
        assertEquals(HomeReason.CHART, picks.first().reason)
        assertEquals(song, picks[1].song)
        assertEquals(HomeReason.LOCAL, picks[1].reason)
        assertFalse(picks.any { it.song.id == "x" })
        assertTrue(HomeMix.select(null, emptyList(), listOf(song), emptyList()).isEmpty())
    }

    @Test fun playlistMetadataIsScopedAndOrderAndRepeatedTracksSurvive() = runBlocking {
        val query = Catalog.query("music.apple.com/us/playlist/pl.abcdef", "cn")
        val info = JSONObject().put("id", query.playlist).put("attributes", JSONObject()
            .put("name", "Road").put("curatorName", "Echo")
            .put("description", JSONObject().put("short", " Mix ")).put("lastModifiedDate", "2026-05-12T00:00:00Z"))
        val row = JSONObject().put("type", "songs").put("id", "42").put("attributes",
            JSONObject().put("name", "A").put("artistName", "Sea").put("durationInMillis", 92000))
        val result = Catalog.playlist(query) { url ->
            JSONObject().put("data", if (url == query.url) JSONArray().put(info) else JSONArray().put(row).put(row))
        }
        val meta = requireNotNull(result.playlistInfo)
        assertEquals("Echo", meta.card.subtitle)
        assertEquals("us", meta.card.region)
        assertEquals("Mix", meta.description)
        assertEquals("2026年5月12日", meta.updated)
        assertEquals("2 首 · 3 分 4 秒", result.trackSummary())
    }

    @Test fun staleOrPartialPagesStayRetryable() {
        var now = 0L
        val entries = TimedPages<Results>(2) { now }
        entries["a"] = page
        now = 299999L
        assertEquals(page, entries["a"])
        now++
        assertNull(entries["a"])
        val cache = DetailCache()
        cache.remember(album, page.copy(incomplete = true))
        assertNull(cache[album])
    }

    @Test fun tapUsesRunningPrefetchAndSubsequentCache() = runBlocking {
        var calls = 0
        val gate = CompletableDeferred<Unit>()
        val pages = CatalogPages(this, DetailCache()) { calls++; gate.await(); page }
        pages.preload(album)
        pages.preload(album)
        yield()
        assertEquals(1, calls)
        val opened = async(start = CoroutineStart.UNDISPATCHED) { pages.open(album) }
        gate.complete(Unit)
        assertEquals(page, opened.await())
        assertEquals(page, pages.open(album))
        assertEquals(1, calls)
    }

    @Test fun cancelledPreloadIsNeverCachedAndPlaylistsAreNotSpeculative() = runBlocking {
        var calls = 0
        val cache = DetailCache()
        val pages = CatalogPages(this, cache) { calls++; awaitCancellation() }
        pages.preload(album.copy(kind = SearchKind.PLAYLIST))
        yield()
        assertEquals(0, calls)
        pages.preload(album)
        yield()
        pages.cancelPreload()
        yield()
        assertEquals(1, calls)
        assertNull(cache[album])
    }
}
