package dev.amdl.mobile

import org.json.JSONArray
import org.json.JSONObject

internal enum class HomeReason(val label: String) {
    FAVORITE("喜爱的歌曲"), ARTIST("常听艺人"), GENRE("相似风格"), CHART("本区热门"), LOCAL("本地音乐")
}

internal data class HomePick(val song: Song, val reason: HomeReason)

internal object HomeMix {
    private fun key(value: String) = value.trim().lowercase()
    private fun genre(song: Song) = key(song.tags["genre"].orEmpty())

    fun select(feed: DiscoveryFeed?, local: List<Song>, favorites: List<Song>, history: List<Song>): List<HomePick> {
        val seeds = favorites.take(60) + history.take(30)
        val artists = seeds.map { key(it.artist) }.filter(String::isNotEmpty).toSet()
        val genres = seeds.map(::genre).filter(String::isNotEmpty).toSet()
        val recent = history.take(5).map { it.id }.toSet()
        val liked = favorites.map { it.id }.toSet()
        val chart = feed?.entries.orEmpty().map { it.song to key(it.genre) }
        val candidates = local.asSequence().filter { !it.preview }.map { it to genre(it) } + chart.asSequence()
        val ranked = candidates.distinctBy { key(it.first.title) to key(it.first.artist) }.map { (song, style) ->
            val (score, reason) = when {
                song.id in liked -> 4 to HomeReason.FAVORITE
                key(song.artist) in artists -> 3 to HomeReason.ARTIST
                style in genres -> 2 to HomeReason.GENRE
                song.preview -> 1 to HomeReason.CHART
                else -> 0 to HomeReason.LOCAL
            }
            (if (song.id in recent) score - 6 else score) to HomePick(song, reason)
        }.sortedByDescending { it.first }.map { it.second }.toList()
        val diverse = ranked.distinctBy { key(it.song.artist) }
        return (diverse + ranked).distinctBy { it.song.id }.take(12)
    }
}

data class PlaylistInfo(val card: CatalogCard, val description: String?, val updated: String?) {
    companion object {
        internal fun read(store: String, row: JSONObject): PlaylistInfo? {
            val attrs = row.optJSONObject("attributes") ?: return null
            val card = Catalog.cards(JSONArray().put(row), store, SearchKind.PLAYLIST).singleOrNull() ?: return null
            fun clean(value: String) = value.trim().takeUnless { it.isEmpty() || it == "null" }
            val about = attrs.optJSONObject("description")
            val description = about?.let { clean(it.optString("standard")) ?: clean(it.optString("short")) }
            return PlaylistInfo(card.copy(subtitle = clean(attrs.optString("curatorName")).orEmpty().take(160)),
                description?.take(2000), releaseDate(attrs.optString("lastModifiedDate"))?.label())
        }
    }
}
