package dev.amdl.mobile

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class DiscoveryTest {
    private val time = 1700000000000L
    private fun song(id: Int) = Song("apple:us:$id", "T$id", "A$id",
        "https://is1.mzstatic.com/art.jpg?private=remove", "https://example.org/preview", 42,
        "https://music.apple.com/us/song/$id?private=remove", true, tags = mapOf("notes" to "secret"))
    private fun row(id: Int, artist: Int, album: Int, genre: String) = JSONObject()
        .put("kind", "song").put("trackId", id).put("artistId", artist).put("artistName", "A$artist")
        .put("collectionId", album).put("collectionName", "Album $album").put("primaryGenreName", genre)
    private val rows = JSONArray().put(row(7, 9, 9, "Extra")).put(row(2, 1, 11, "Rock"))
        .put(row(1, 1, 11, "Pop")).put(row(3, 2, 12, "Pop"))
    private fun feed() = DiscoveryFeed.build("us", listOf(song(1), song(2), song(3), song(1)), rows, time)

    @Test fun preservesChartOrderAndOnlyUsesRankedIds() {
        val feed = feed()
        assertEquals(listOf("T1", "T2", "T3"), feed.songs.map { it.title })
        assertEquals(listOf("11", "12"), feed.albums.map { it.id })
        assertEquals(listOf("1", "2"), feed.artists.map { it.id })
        assertEquals("上榜 2 首", feed.artists.first().subtitle)
        assertEquals(listOf("T1", "T3"), feed.highlights.map { it.song.title })
        assertEquals(listOf("Pop", "Rock"), feed.genres)
    }

    @Test fun filtersAllShelvesTogetherAndFallsBackOnUnknownGenre() {
        val feed = feed()
        val rock = feed.filtered("Rock")
        assertEquals(listOf(song(2)), rock.songs)
        assertEquals("11", rock.albums.single().id)
        assertEquals("上榜 1 首", rock.artists.single().subtitle)
        assertSame(feed, feed.filtered("Other"))
        assertSame(feed, feed.filtered(null))
    }

    @Test fun missingLookupKeepsSongsAndInvalidCardsAreDropped() {
        val bad = JSONArray().put(row(1, -1, 0, ""))
        val feed = DiscoveryFeed.build("us", listOf(song(1), song(2)), bad, time, partial = true)
        assertTrue(feed.partial)
        assertEquals(2, feed.songs.size)
        assertTrue(feed.artists.isEmpty() && feed.albums.isEmpty() && feed.genres.isEmpty())
    }

    @Test fun limitsRankingAndVariesHighlights() {
        val feed = DiscoveryFeed.build("us", (1..40).map { song(it) }, JSONArray(), time)
        assertEquals(25, feed.songs.size)
        assertEquals(5, feed.highlights.size)
    }

    @Test fun partialDetailsStayWithinRegionAndKind() {
        val feed = feed()
        val album = feed.albums.first()
        assertEquals(listOf(song(1), song(2)), feed.rankedSongs(album))
        assertEquals(listOf(song(3)), feed.rankedSongs(feed.artists.last()))
        assertTrue(feed.rankedSongs(album.copy(region = "cn")).isEmpty())
        assertTrue(feed.rankedSongs(album.copy(kind = SearchKind.PLAYLIST)).isEmpty())
    }

    @Test fun snapshotRestoresMetadataOnly() {
        val text = DiscoverySnapshot.encode(feed())
        listOf("private", "secret", "preview", "example.org", "music.apple.com").forEach {
            assertFalse(text.contains(it))
        }
        val cached = requireNotNull(DiscoverySnapshot.decode("us", text, time + 1000))
        assertEquals(feed().songs.map { it.id }, cached.songs.map { it.id })
        assertEquals(listOf("11", "12"), cached.albums.map { it.id })
        assertEquals("https://is1.mzstatic.com/art.jpg", cached.songs.first().artwork)
        assertTrue(cached.songs.all { it.source == null })
    }

    @Test fun rejectsWrongRegionFutureExpiredAndMalformedData() {
        val text = DiscoverySnapshot.encode(feed())
        assertNull(DiscoverySnapshot.decode("cn", text, time))
        assertNull(DiscoverySnapshot.decode("us", text, time - 1))
        assertNotNull(DiscoverySnapshot.decode("us", text, time + DiscoverySnapshot.MAX_AGE))
        assertNull(DiscoverySnapshot.decode("us", text, time + DiscoverySnapshot.MAX_AGE + 1))
        assertNull(DiscoverySnapshot.decode("us", "broken", time))
        assertNull(DiscoverySnapshot.decode("us", text + " ".repeat(DiscoverySnapshot.MAX_BYTES), time))
    }
}
