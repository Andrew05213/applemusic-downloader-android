package dev.amdl.mobile

import okhttp3.HttpUrl
import org.json.JSONObject
import java.io.InputStream
import java.security.MessageDigest
import java.util.UUID

internal enum class BatchKind(val label: String) { ALBUM("专辑"), PLAYLIST("歌单") }

internal data class TrackLabel(val title: String, val artist: String = "", val catalogId: String? = null,
                               val tags: Map<String, String> = emptyMap())
internal data class SourceTrack(val url: HttpUrl, val label: TrackLabel, val number: Int)
internal data class SourceList(val name: String, val tracks: List<SourceTrack>)

// Metadata travels with the task across retries and restarts. Never turn a
// display label or a catalog preview into a download URL.
internal data class BatchTrack(val id: String, val kind: BatchKind, val name: String,
    val number: Int, val label: TrackLabel) {
    fun encode(): JSONObject = JSONObject().put("id", id).put("kind", kind.name)
        .put("name", name).put("number", number).put("title", label.title).put("artist", label.artist)
        .put("catalogId", label.catalogId).put("tags", JSONObject(label.tags))

    companion object {
        fun decode(row: JSONObject) = BatchTrack(row.getString("id"), BatchKind.valueOf(row.getString("kind")),
            row.getString("name"), row.getInt("number"), TrackLabel(row.getString("title"), row.getString("artist"),
                row.optString("catalogId").takeIf { it.matches(Regex("[1-9][0-9]{0,19}")) },
                TrackTags.read(row.optJSONObject("tags"))))
            .also { require(uuid(it.id) && it.number > 0 && it.name.length in 1..120) }
    }
}

internal class BatchError(message: String) : IllegalArgumentException(message)

internal object BatchSources {
    private inline fun validate(valid: Boolean, reason: () -> String) {
        if (!valid) throw BatchError(reason())
    }

    const val MAX_BYTES = 2 * 1024 * 1024

    fun read(input: InputStream): String {
        val buffer = ByteArray(MAX_BYTES + 1)
        var offset = 0
        while (offset < buffer.size) {
            val n = input.read(buffer, offset, buffer.size - offset)
            if (n < 0) break
            offset += n
        }
        validate(offset <= MAX_BYTES) { "清单不能超过 2 MiB" }
        return buffer.decodeToString(0, offset, throwOnInvalidSequence = true)
    }

    fun parse(text: String, catalog: List<TrackLabel> = emptyList(), library: Boolean = false): SourceList {
        validate(text.length <= MAX_BYTES && text.toByteArray().size <= MAX_BYTES) { "清单不能超过 2 MiB" }
        val tracks = mutableListOf<SourceTrack>()
        var name = ""
        var label: TrackLabel? = null
        text.removePrefix("\uFEFF").lineSequence().forEachIndexed { index, raw ->
            val line = raw.trim()
            when {
                line.isEmpty() -> Unit
                line.startsWith("#EXT-X-", true) -> throw BatchError("不支持 HLS 分片，请选择整曲音频清单")
                line.startsWith("#PLAYLIST:", true) || line.startsWith("#EXTALB:", true) ->
                    if (name.isEmpty()) name = line.substringAfter(':').trim().take(120)
                line.startsWith("#EXTINF:", true) -> {
                    val info = line.substringAfter(',', "").trim()
                    label = TrackLabel(info.substringAfter(" - ").trim().take(150),
                        info.substringBefore(" - ", "").trim().take(150))
                }
                line.startsWith("#") -> Unit
                else -> {
                    if (library) validate(tracks.size < 10000) { "音源库最多 10000 条" }
                    else validate(tracks.size < QUEUE_LIMIT) { "每批最多 $QUEUE_LIMIT 首，请拆分清单" }
                    val url = audioLink(line)
                    validate(url != null && !line.any { it.isWhitespace() } &&
                        url.pathSegments.last().substringAfterLast('.').lowercase() !in setOf("m3u", "m3u8", "mpd", "pls")) {
                        "第 ${index + 1} 行需要有权保存的 HTTPS 音频直链"
                    }
                    requireNotNull(url)
                    val meta = catalog.getOrNull(tracks.size) ?: label ?: TrackLabel("")
                    val title = meta.title.take(150).ifBlank {
                        url.pathSegments.last().substringBeforeLast('.').take(100).ifBlank { "曲目 ${tracks.size + 1}" }
                    }
                    tracks += SourceTrack(url, meta.copy(title = title, artist = meta.artist.take(150)), tracks.size + 1)
                    label = null
                }
            }
        }
        validate(tracks.isNotEmpty()) { "请导入 M3U 或粘贴音频直链" }
        validate(catalog.isEmpty() || catalog.size == tracks.size) {
            "已选 ${catalog.size} 首，清单有 ${tracks.size} 条链接，请按选曲顺序一一对应"
        }
        return SourceList(name, tracks)
    }

    fun tasks(kind: BatchKind, name: String, tracks: List<SourceTrack>, paused: Boolean): List<DirectTask> {
        require(tracks.size in 1..QUEUE_LIMIT)
        val group = UUID.randomUUID().toString()
        val title = name.trim().take(120).ifBlank { "未命名${kind.label}" }
        return tracks.map {
            require(it.number > 0 && audioLink(it.url.toString()) == it.url)
            DirectTask(UUID.randomUUID().toString(), it.url, paused = paused,
                batch = BatchTrack(group, kind, title, it.number, it.label))
        }
    }

    fun fingerprint(url: HttpUrl): String = java.util.Base64.getEncoder().encodeToString(
        MessageDigest.getInstance("SHA-256").digest(url.toString().toByteArray()))
}
