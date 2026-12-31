package dev.amdl.mobile

import okhttp3.HttpUrl
import java.text.Normalizer

// A system share may include a title and a tracking query. Only pass a single
// validated storefront/ID to the catalog. Never request the pasted URL itself.
internal data class SharedCollection(val link: String, val request: Catalog.Query, val kind: BatchKind) {
    companion object {
        private val urls = Regex("""(?:https?://|(?<![\w./@-])music\.apple\.com/)[^\s<>"，。！？、」』]+""",
            RegexOption.IGNORE_CASE)

        fun parse(text: String): SharedCollection? {
            if (text.length !in 1..4096) return null
            val link = urls.findAll(text).singleOrNull()?.value?.trimEnd(')', ']', '）', '.', ',') ?: return null
            if ('\\' in link) return null
            val query = try { Catalog.query(link, "us") } catch (_: Catalog.Failure) { return null }
            val kind = when {
                query.album != null -> BatchKind.ALBUM
                query.playlist != null -> BatchKind.PLAYLIST
                else -> return null
            }
            return SharedCollection(link, query, kind)
        }
    }
}

internal class SourceIndex private constructor(
    private val ids: Map<String, Set<HttpUrl>>, private val names: Map<TrackLabel, Set<HttpUrl>>
) {
    companion object {
        private val idPattern = Regex("""(?:apple-)?([1-9][0-9]{0,17})""")
        private val spaces = Regex("""\s+""")
        private fun normalize(s: String) =
            Normalizer.normalize(s, Normalizer.Form.NFC).trim().replace(spaces, " ").lowercase()

        private fun key(title: String, artist: String) = TrackLabel(normalize(title), normalize(artist))

        fun read(text: String): SourceIndex {
            val ids = mutableMapOf<String, MutableSet<HttpUrl>>()
            val names = mutableMapOf<TrackLabel, MutableSet<HttpUrl>>()
            for (entry in BatchSources.parse(text, library = true).tracks) {
                val file = entry.url.pathSegments.last().substringBeforeLast('.')
                val id = idPattern.matchEntire(file)?.groupValues?.get(1)
                val label = entry.label
                when {
                    id != null && (file.startsWith("apple-") || label.artist.isBlank()) ->
                        ids.getOrPut(id) { mutableSetOf() }.add(entry.url)
                    label.artist.isNotBlank() && label.title.isNotBlank() ->
                        names.getOrPut(key(label.title, label.artist)) { mutableSetOf() }.add(entry.url)
                    else -> throw BatchError("音源库第 ${entry.number} 首缺少歌曲 ID 或「艺人 - 歌名」信息")
                }
            }
            return SourceIndex(ids, names)
        }
    }

    fun tasks(result: Results): List<DirectTask> {
        val title = result.collection ?: throw BatchError("请提供专辑或歌单链接")
        if (result.incomplete || result.songs.size !in 1..QUEUE_LIMIT)
            throw BatchError("目录曲目不完整或超出上限，请查看曲目并手动选曲")
        val tracks = mutableListOf<SourceTrack>()
        val owners = mutableMapOf<HttpUrl, String>()
        val conflicts = mutableListOf<String>()
        for ((index, song) in result.songs.withIndex()) {
            val id = song.appleTrackId() ?: throw BatchError("缺少歌曲 ID，请查看曲目并手动选曲")
            val options = ids[id] ?: names[key(song.title, song.artist)]
            val url = options?.singleOrNull()
            val reason = when {
                options.isNullOrEmpty() -> "未匹配"
                url == null -> "多个音源"
                owners.getOrPut(url) { id } != id -> "音源重复"
                else -> null
            }
            if (reason != null) {
                conflicts += "第 ${index + 1} 首「${song.title.take(32)}」$reason"
            } else {
                tracks += SourceTrack(requireNotNull(url), TrackLabel(song.title.take(150), song.artist.take(150), id, song.tags), index + 1)
            }
        }
        if (conflicts.isNotEmpty())
            throw BatchError("${conflicts.first()}，共 ${conflicts.size} 首需核对。整批未入队，请更新音源库或手动选曲。")
        val kind = if (result.playlist) BatchKind.PLAYLIST else BatchKind.ALBUM
        return BatchSources.tasks(kind, title, tracks, paused = false)
    }
}
