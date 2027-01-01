package dev.amdl.mobile

import org.json.JSONArray
import org.json.JSONObject

internal data class DiscoveryEntry(
    val song: Song, val album: CatalogCard?, val artist: CatalogCard?, val genre: String
)

internal data class DiscoveryFeed(
    val store: String,
    val entries: List<DiscoveryEntry>,
    val updated: Long,
    val partial: Boolean = false
) {
    val songs = entries.map { it.song }
    val albums = entries.mapNotNull { it.album }.distinctBy { it.id }
    val artists = entries.mapNotNull { it.artist }.groupBy { it.id }.values.map { group ->
        group.first().copy(subtitle = "上榜 ${group.size} 首")
    }
    val genres = entries.map { it.genre }.filter { it.isNotBlank() }.distinct()
    val highlights = entries.distinctBy { it.artist?.id ?: it.song.artist }.take(5)
    fun filtered(genre: String?) = if (genre == null || genre !in genres) this
        else copy(entries = entries.filter { it.genre == genre })

    fun rankedSongs(card: CatalogCard): List<Song> {
        if (card.region != store) return emptyList()
        return entries.filter {
            when (card.kind) {
                SearchKind.ARTIST -> it.artist?.id == card.id
                SearchKind.ALBUM -> it.album?.id == card.id
                else -> false
            }
        }.map { it.song }
    }

    companion object {
        // A lookup may be unordered and incomplete. Keep the feed's ranks and ignore unrelated IDs.
        fun build(store: String, ranked: List<Song>, lookup: JSONArray, updated: Long,
                  partial: Boolean = false): DiscoveryFeed {
            val rows = (0 until minOf(lookup.length(), 200)).mapNotNull { lookup.optJSONObject(it) }
                .filter { it.optString("kind") == "song" }
                .asReversed().associateBy { it.optString("trackId") }
            val entries = ranked.take(25).distinctBy { it.id }.map { song ->
                val raw = rows[song.id.substringAfterLast(':')]
                val record = JSONArray().apply { if (raw != null) put(raw) }
                fun card(kind: SearchKind) = Catalog.cards(record, store, kind).firstOrNull()
                    ?.takeIf { it.title.isNotBlank() && it.title != "null" }
                val genre = raw?.optString("primaryGenreName").orEmpty().trim().take(64)
                DiscoveryEntry(song, card(SearchKind.ALBUM), card(SearchKind.ARTIST),
                    genre.takeUnless { it == "null" }.orEmpty())
            }
            return DiscoveryFeed(store, entries, updated, partial)
        }
    }
}

// Persist only bounded public labels and artwork. Preview URLs and playback state are never stored.
internal object DiscoverySnapshot {
    const val MAX_BYTES = 256 * 1024
    const val MAX_AGE = 7L * 24 * 60 * 60 * 1000

    fun encode(feed: DiscoveryFeed): String {
        val rows = JSONArray()
        for ((song, album, artist, genre) in feed.entries.take(25)) {
            val id = song.id.substringAfterLast(':')
            val art = song.artwork?.substringBefore('?')?.substringBefore('#')
            rows.put(JSONObject().put("id", id).put("kind", "song").put("trackId", id)
                .put("name", song.title.take(256)).put("artistName", song.artist.take(256))
                .put("artworkUrl100", art).put("primaryGenreName", genre.take(64))
                .put("artistId", artist?.id).put("collectionId", album?.id)
                .put("collectionName", album?.title?.take(256)))
        }
        return JSONObject().put("updated", feed.updated).put("feed",
            JSONObject().put("country", feed.store).put("results", rows)).toString()
    }

    fun decode(store: String, text: String, now: Long): DiscoveryFeed? = runCatching {
        require(text.length <= MAX_BYTES && store.matches(Regex("[a-z]{2}")))
        val json = JSONObject(text)
        val updated = json.getLong("updated")
        require(updated in (now - MAX_AGE)..now)
        val rows = json.getJSONObject("feed").getJSONArray("results")
        require(rows.length() in 1..25)
        val ranked = Catalog.parseChart(store, json)
        require(ranked.isNotEmpty())
        DiscoveryFeed.build(store, ranked, rows, updated)
    }.getOrNull()
}
