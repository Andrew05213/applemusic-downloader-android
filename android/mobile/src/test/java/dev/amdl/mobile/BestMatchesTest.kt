package dev.amdl.mobile

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class BestMatchesTest {
    private val artist = CatalogCard(SearchKind.ARTIST, "5", "North", "Rock", null, "us")
    private val album = CatalogCard(SearchKind.ALBUM, "5", "North Shore", "Sea · 2024", null, "us")
    private fun track(id: Int = 42, title: String = "Morning") = JSONObject().put("kind", "song")
        .put("trackId", id).put("trackName", title).put("artistId", 5).put("artistName", "North")
        .put("collectionId", 11).put("collectionName", "Blue").put("trackTimeMillis", 185999)

    private fun page(vararg tracks: JSONObject) = Catalog.searchPage(
        JSONArray().apply { tracks.forEach { put(it) } }, "us", SearchKind.SONG, 0)

    @Test fun ranksMixedKindsWithoutAnotherRequest() = runBlocking {
        val calls = mutableListOf<SearchKind>()
        val search = CatalogSearch(true, { 0L }) { _, _, kind, _ ->
            calls.add(kind)
            when (kind) {
                SearchKind.SONG -> page(track(), track(43, "Go North"))
                SearchKind.ARTIST -> Results(cards = listOf(artist))
                SearchKind.ALBUM -> Results(cards = listOf(album))
                else -> Results(cards = listOf(album.copy(kind = kind, id = "pl.123456", title = "North Wind")))
            }
        }
        val first = search.overview(" ＮＯＲＴＨ ", "us")
        assertEquals(listOf("North", "North Shore", "North Wind", "Go North", "Morning"), first.best.map { it.title })
        assertEquals(SearchKind.ARTIST, BestMatches.sections(first.best).first())
        assertEquals(first.best, search.overview(" ＮＯＲＴＨ ", "us").best)
        assertEquals(4, calls.size)
    }

    @Test fun multiWordTitleAndArtistMatchButNotGenreOrYear() {
        val groups = mapOf(SearchKind.SONG to page(track()), SearchKind.ALBUM to Results(cards = listOf(album)),
            SearchKind.ARTIST to Results(cards = listOf(artist)))
        fun rank(term: String) = BestMatches.rank(term, "us", groups)
        assertEquals("Morning", rank("north   Morning").single().title)
        assertEquals(SearchKind.ALBUM, BestMatches.sections(rank("Morning")).first())
        for (term in listOf("Rock", "2024", " ", "music.apple.com/us/song/42", "north south"))
            assertTrue(rank(term).isEmpty())
    }

    @Test fun failedAndForeignResultsExcludedAndFirstEightDistinctRetained() {
        val cards = (1..12).map { album.copy(id = it.toString()) }
        val groups = mapOf(SearchKind.ARTIST to Results(cards = listOf(artist), message = "offline"),
            SearchKind.ALBUM to Results(cards = listOf(album.copy(region = "cn"), cards.first()) + cards))
        assertEquals(cards.take(8), BestMatches.rank("north", "us", groups))
    }

    @Test fun songInfoAndRegionFromLinkArePreserved() {
        val row = track().put("releaseDate", "2025-05-18T00:00:00Z").put("primaryGenreName", "Folk")
            .put("composerName", "Ocean").put("trackNumber", 4).put("discNumber", 2)
        val result = Catalog.fromLookup(Catalog.query("music.apple.com/us/album/11?i=42", "cn"),
            JSONObject().put("results", JSONArray().put(track(41)).put(row)))
        val profile = result.profiles.getValue(result.songs.single().id)
        assertEquals("https://music.apple.com/us/song/42", profile.card.link)
        assertEquals("us", profile.artist?.region)
        assertEquals("11", profile.album?.id)
        assertEquals(listOf("3:05", "2025年5月18日", "Folk", "第 2 碟 · 第 4 首", "Ocean"),
            profile.facts().map { it.second })
        assertEquals("1:01:05", durationLabel(3665))
    }

    @Test fun invalidRelationsProduceNoActionsOrInventedFacts() {
        val item = track().put("artistId", 0).put("collectionId", "oops").put("trackTimeMillis", -1)
            .put("releaseDate", "2024-02-31").put("trackNumber", 0)
        val profile = page(item, track(1).put("kind", "video")).profiles.values.single()
        assertNull(profile.artist)
        assertNull(profile.album)
        assertTrue(profile.facts().isEmpty())
    }

    @Test fun duplicatesAndFailedPagesKeepOriginalProfiles() {
        val old = page(track(), track(42, "Duplicate"))
        val combined = old.appendPage(page(track(42, "Changed"), track(43, "Second")))
        assertEquals(listOf("Morning", "Second"), combined.songs.map { combined.profiles.getValue(it.id).card.title })
        assertEquals(combined.profiles, combined.appendPage(Results(message = "offline")).profiles)
    }
}
