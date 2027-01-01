package dev.amdl.mobile

import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate

internal fun releaseDate(value: String): LocalDate? {
    if (value.length < 10 || value.length > 10 && value[10] != 'T') return null
    return runCatching { LocalDate.parse(value.take(10)) }.getOrNull()?.takeIf { it.year > 0 }
}

internal fun LocalDate.label() = "${year}年${monthValue}月${dayOfMonth}日"

private fun JSONObject.label(field: String): String? = optString(field).trim()
    .takeIf { it.isNotEmpty() && it != "null" }?.take(512)

data class AlbumInfo(
    val card: CatalogCard,
    val artist: CatalogCard?,
    val artistName: String?,
    val genre: String?,
    val declared: Int,
    val copyright: String?,
    val label: String?
) {
    companion object {
        internal fun read(store: String, id: String, rows: JSONArray?): AlbumInfo? {
            if (rows == null) return null
            val item = (0 until minOf(201, rows.length())).mapNotNull { rows.optJSONObject(it) }
                .firstOrNull { it.optString("collectionId") == id && it.optString("wrapperType") == "collection" }
                ?: return null
            val source = JSONArray().put(item)
            val card = Catalog.cards(source, store, SearchKind.ALBUM).firstOrNull() ?: return null
            val artist = Catalog.cards(source, store, SearchKind.ARTIST).firstOrNull()
                ?.copy(art = null, subtitle = item.label("primaryGenreName").orEmpty())
            val rights = item.label("copyright")
            return AlbumInfo(card, artist, item.label("artistName"), item.label("primaryGenreName"),
                item.optInt("trackCount").coerceAtLeast(0), rights,
                item.label("recordLabel")?.takeUnless { rights?.contains(it, ignoreCase = true) == true })
        }
    }
}

internal fun Results.trackSummary(): String {
    val count = songs.size
    val total = albumInfo?.declared ?: 0
    if (rankedOnly) return "上榜 $count 首"
    if (total > count) return "已载入 $count / $total 首"
    if (incomplete || total in 1 until count) return "已载入 $count 首"
    if (songs.isEmpty() || songs.any { it.length <= 0 }) return "$count 首"
    val seconds = songs.sumOf { it.length.toLong() }
    val hours = seconds / 3600
    val minutes = seconds / 60 % 60
    val duration = buildString {
        if (hours > 0) append("$hours 小时 ")
        if (minutes > 0) append("$minutes 分 ")
        if (seconds % 60 != 0L) append("${seconds % 60} 秒")
    }.trim()
    return "$count 首 · $duration"
}

internal fun artistWorks(rows: JSONArray, artist: CatalogCard): List<CatalogCard> {
    val albums = JSONArray()
    for (i in 0 until minOf(rows.length(), 201)) {
        val raw = rows.optJSONObject(i) ?: continue
        if (raw.optString("artistId") == artist.id && raw.optString("wrapperType") == "collection") albums.put(raw)
    }
    val counts = (0 until albums.length()).map { albums.getJSONObject(it) }.asReversed()
        .associate { it.optString("collectionId") to it.optInt("trackCount") }
    return Catalog.cards(albums, artist.region, SearchKind.ALBUM).sortedByDescending { it.released }.map { card ->
        val facts = listOfNotNull(card.released?.let { "${it.year}年" },
            counts[card.id]?.takeIf { it > 0 }?.let { "$it 首" })
        card.copy(subtitle = facts.joinToString(" · "))
    }
}

internal fun DiscoveryFeed.partialDetails(card: CatalogCard, failure: Results): Results {
    if (failure.message == null || failure.songs.isNotEmpty() || failure.cards.isNotEmpty()) return failure
    val ranked = rankedSongs(card)
    if (ranked.isEmpty()) return failure
    val included = entries.filter { it.song in ranked }
    val albums = if (card.kind == SearchKind.ARTIST) included.mapNotNull { it.album }.distinctBy { it.id }
        else emptyList()
    val artist = included.map { it.artist }.distinctBy { it?.id }.singleOrNull()
    val info = if (card.kind == SearchKind.ALBUM)
        AlbumInfo(card, artist, artist?.title, included.map { it.genre }.distinct().singleOrNull()?.ifBlank { null },
            0, null, null) else null
    return failure.copy(songs = ranked, cards = albums, albumInfo = info, rankedOnly = true,
        message = "完整资料暂不可用，仅显示本区上榜歌曲")
}

// Main-thread LRU shared by search and discovery. Failed sections must stay retryable.
internal class TimedPages<T>(private val limit: Int, private val now: () -> Long = { System.nanoTime() / 1_000_000 }) {
    private val items = object : LinkedHashMap<String, Pair<Long, T>>(limit, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<Long, T>>?) = size > limit
    }
    operator fun get(key: String): T? {
        val (time, page) = items[key] ?: return null
        if (now() - time in 0L until 300_000L) return page
        items.remove(key)
        return null
    }
    operator fun set(key: String, page: T) { items[key] = now() to page }
}

internal class DetailCache {
    private val entries = TimedPages<Results>(16)

    operator fun get(card: CatalogCard) = entries[card.link]
    fun remember(card: CatalogCard, result: Results) {
        if (result.message == null && !result.busy && !result.rankedOnly && !result.incomplete &&
            (result.songs.isNotEmpty() || result.cards.isNotEmpty())) entries[card.link] = result
    }
}
