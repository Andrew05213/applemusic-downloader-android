package dev.amdl.mobile

import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class CatalogDetailsTest {
    private val artist = CatalogCard(SearchKind.ARTIST, "5", "North", "", null, "us")
    private fun album(id: Int, date: String) = JSONObject().put("wrapperType", "collection")
        .put("collectionId", id).put("collectionName", "A$id").put("artistId", 5)
        .put("artistName", "North").put("releaseDate", date).put("trackCount", 1)
    private fun track() = JSONObject().put("kind", "song").put("trackId", 42)
        .put("trackName", "Morning").put("artistId", 5).put("artistName", "North")
        .put("collectionId", 11).put("trackTimeMillis", 185000)
    private fun lookup(meta: JSONObject) = Catalog.fromLookup(Catalog.query("music.apple.com/us/album/11", "cn"),
        JSONObject().put("results", JSONArray().put(meta).put(track())))

    @Test fun matchesOnlyRequestedCollectionAndCredits() {
        val meta = album(11, "2024-02-29T12:00:00Z").put("primaryGenreName", "Pop")
            .put("recordLabel", "Fox").put("copyright", "℗ 2024 Fox")
        val info = requireNotNull(lookup(meta).albumInfo)
        assertEquals("2024年2月29日", info.card.released?.label())
        assertEquals("5", info.artist?.id)
        assertEquals("us", info.artist?.region)
        assertEquals("Pop", info.genre)
        assertNull(info.label)
        assertEquals("Fox", lookup(meta.put("copyright", "© North")).albumInfo?.label)
        assertNull(lookup(album(12, "2024-02-29")).albumInfo)
        assertNull(lookup(meta.put("artistId", "../private")).albumInfo?.artist)
    }

    @Test fun datesAndRelatedIdsAreFilteredAndSorted() {
        val rows = JSONArray().put(album(11, "2024-02-30")).put(album(12, "2021-01-01"))
            .put(album(13, "2025-12-08")).put(album(14, "2026-02-01").put("artistId", 6))
            .put(album(12, "2022-11-01")).put(track())
        val works = artistWorks(rows, artist)
        assertEquals(listOf("13", "12", "11"), works.map { it.id })
        assertEquals("2025年 · 1 首", works.first().subtitle)
        assertNull(works.last().released)
        assertNull(releaseDate("2024-01-01x"))
        assertNull(releaseDate("unknown"))
    }

    @Test fun durationRequiresCompleteKnownLengths() {
        val full = lookup(album(11, "2026-03-12"))
        assertEquals("1 首 · 3 分 5 秒", full.trackSummary())
        assertEquals("1 首", full.copy(songs = listOf(full.songs.first().copy(length = 0))).trackSummary())
        assertEquals("已载入 1 / 4 首", lookup(album(11, "").put("trackCount", 4)).trackSummary())
        assertEquals("已载入 1 首", full.copy(incomplete = true).trackSummary())
        assertEquals("上榜 1 首", full.copy(rankedOnly = true).trackSummary())
    }

    @Test fun independentSectionsKeepSuccessfulResults() = runBlocking {
        val albums = artistWorks(JSONArray().put(album(11, "2026-03-12")), artist)
        val works = Catalog.artist(artist, { albums }) { throw IOException() }
        assertEquals(albums, works.cards)
        assertNotNull(works.message)
        val songs = Catalog.artist(artist, { throw IOException() }) {
            JSONObject().put("results", JSONArray().put(track()).put(track().put("artistId", 2).put("trackId", 55)))
        }
        assertEquals("Morning", songs.songs.single().title)
        assertNotNull(songs.message)
    }

    @Test fun simultaneousFailureAndCancellationAreNotEmptyResults() {
        assertThrows(Catalog.Failure::class.java) {
            runBlocking { Catalog.artist(artist, { throw IOException() }) { throw IOException() } }
        }
        assertThrows(CancellationException::class.java) {
            runBlocking { Catalog.artist(artist, { throw CancellationException() }) { JSONObject() } }
        }
    }

    @Test fun fallbackIsScopedAndCannotReplaceSuccessfulSection() {
        val full = lookup(album(11, "2026-03-12"))
        val feed = DiscoveryFeed.build("us", full.songs, JSONArray().put(track().put("collectionName", "Rain")), 0)
        val failure = Results(message = "offline")
        val album = requireNotNull(full.albumInfo).card
        val local = feed.partialDetails(album, failure)
        assertTrue(local.rankedOnly)
        assertEquals("5", local.albumInfo?.artist?.id)
        assertEquals("11", feed.partialDetails(artist, failure).cards.single().id)
        assertSame(failure, feed.partialDetails(artist.copy(region = "cn"), failure))
        val partial = full.copy(message = "retry")
        assertSame(partial, feed.partialDetails(album, partial))
    }

    @Test fun cacheIsBoundedAndExcludesPartialFailedOrForeignEntries() {
        val cache = DetailCache()
        val full = lookup(album(11, "2026-03-12"))
        val card = requireNotNull(full.albumInfo).card
        cache.remember(card, full.copy(message = "error"))
        cache.remember(card, full.copy(rankedOnly = true))
        assertNull(cache[card])
        cache.remember(card, full)
        assertNull(cache[card.copy(region = "cn")])
        assertEquals(full, cache[card])
        repeat(16) { cache.remember(card.copy(id = (100 + it).toString()), full) }
        assertNull(cache[card])
    }
}
