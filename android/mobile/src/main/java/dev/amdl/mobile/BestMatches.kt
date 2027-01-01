package dev.amdl.mobile

import org.json.JSONArray
import org.json.JSONObject
import java.text.Normalizer

data class SongProfile(
    val song: Song, val card: CatalogCard, val artist: CatalogCard?, val album: CatalogCard?
) {
    companion object {
        internal fun fromRow(store: String, song: Song, row: JSONObject): SongProfile {
            val id = row.optString("trackId")
            require(song.id == "apple:$store:$id")
            val raw = JSONArray().put(row)
            val card = CatalogCard(SearchKind.SONG, id, song.title, song.artist, song.artwork, store,
                releaseDate(row.optString("releaseDate")))
            val artist = Catalog.cards(raw, store, SearchKind.ARTIST).firstOrNull()
                ?.copy(art = null, subtitle = song.tags["genre"].orEmpty())
            val album = Catalog.cards(raw, store, SearchKind.ALBUM).firstOrNull()
                ?.copy(subtitle = song.artist, released = null)
            return SongProfile(song, card, artist, album)
        }
    }

    fun facts(): List<Pair<String, String>> = buildList {
        fun tag(name: String) = song.tags[name]?.trim()?.takeUnless { it.isEmpty() || it == "null" }
        if (song.length > 0) add("时长" to durationLabel(song.length))
        card.released?.let { add("发行日期" to it.label()) }
        tag("genre")?.let { add("风格" to it) }
        val disc = tag("disk")?.toIntOrNull()?.takeIf { it > 0 }
        val number = tag("tracknum")?.toIntOrNull()?.takeIf { it > 0 }
        if (number != null) add("曲序" to if (disc != null) "第 $disc 碟 · 第 $number 首" else "第 $number 首")
        tag("composer")?.let { add("作曲" to it) }
    }
}

internal fun durationLabel(seconds: Int): String {
    fun pad(n: Int) = n.toString().padStart(2, '0')
    val hours = seconds / 3600
    val minutes = seconds / 60 % 60
    return (if (hours > 0) "$hours:${pad(minutes)}" else "$minutes") + ":" + pad(seconds % 60)
}

internal object BestMatches {
    private val spaces = Regex("""[\p{Z}\s]+""")
    private fun fold(value: String) =
        Normalizer.normalize(value, Normalizer.Form.NFKC).lowercase().replace(spaces, " ").trim()

    private data class Match(val card: CatalogCard, val score: Int, val position: Int)

    fun rank(term: String, store: String, groups: Map<SearchKind, Results>): List<CatalogCard> {
        val query = fold(term)
        if (query.isEmpty() || isCatalogLink(query)) return emptyList()
        val words = query.split(' ').distinct()
        val matches = mutableListOf<Match>()
        // Equal scores preserve the original position within each category.
        for (kind in listOf(SearchKind.ARTIST, SearchKind.SONG, SearchKind.ALBUM, SearchKind.PLAYLIST)) {
            val section = groups[kind]?.takeIf { it.message == null } ?: continue
            val cards = if (kind == SearchKind.SONG)
                section.songs.mapNotNull { section.profiles[it.id]?.card } else section.cards
            cards.forEachIndexed { index, card ->
                if (card.region != store || card.kind != kind || card.title.isBlank()) return@forEachIndexed
                val name = fold(card.title)
                val byline = if (kind == SearchKind.ARTIST) "" else fold(card.subtitle.substringBefore(" · "))
                val score = when {
                    name == query -> 6
                    name.startsWith(query) -> 5
                    name.contains(query) -> 4
                    words.all { name.contains(it) } -> 3
                    words.any { name.contains(it) } && words.all { name.contains(it) || byline.contains(it) } -> 2
                    byline == query -> 1
                    else -> 0
                }
                if (score > 0) matches.add(Match(card, score, index))
            }
        }
        return matches.sortedWith(compareByDescending<Match> { it.score }.thenBy { it.position })
            .map { it.card }.distinctBy { it.kind to it.id }.take(8)
    }

    fun sections(best: List<CatalogCard>): List<SearchKind> {
        val order = listOf(SearchKind.ALBUM, SearchKind.SONG, SearchKind.ARTIST, SearchKind.PLAYLIST)
        return if (best.firstOrNull()?.kind == SearchKind.ARTIST)
            listOf(SearchKind.ARTIST) + (order - SearchKind.ARTIST) else order
    }
}
