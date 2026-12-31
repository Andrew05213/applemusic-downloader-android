package dev.amdl.mobile

import android.content.SharedPreferences
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.compose.runtime.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File

internal class DownloadFiles(val root: File, val prefs: SharedPreferences, resolver: android.content.ContentResolver,
                             private val index: SharedPreferences = prefs) {
    var stats by mutableStateOf(ScanStats())
        private set
    val exports = AudioExports(root, prefs, resolver)
    var completed by mutableStateOf(emptyList<Song>())
        private set
    var sizes by mutableStateOf(emptyMap<String, Long>())
        private set
    var available by mutableLongStateOf(0L)
        private set

    var records by mutableStateOf(emptyList<DownloadRecord>())
        private set

    fun record(song: Song, time: Long): DownloadRecord {
        val id = song.id.removePrefix("download:")
        val batch = prefs.getString("$id:collection", null).orEmpty()
        val album = TrackTags.saved(prefs, id)["album"] ?: prefs.getString("$id:album", null)
            ?: batch.takeUnless { it.startsWith("单曲 · ") }.orEmpty()
        return DownloadRecord(song.id, song.title, song.artist, album, batch,
            prefs.getString("$id:group", null).orEmpty(), time, sizes[song.id] ?: 0)
    }

    private fun saveRecords(next: List<DownloadRecord>) {
        records = next.take(500)
        prefs.edit().putString("records", DownloadRecord.encode(records)).apply()
    }

    fun clearRecords() = saveRecords(emptyList())

    private fun cache(edit: SharedPreferences.Editor, song: Song, size: Long, time: Long) {
        val id = song.id.removePrefix("download:")
        edit.putString("audio:$id", IndexedAudio(size, time, song.title, song.artist, song.length, song.suffix).encode())
    }

    private fun fromIndex(file: File, cached: IndexedAudio) = Song("download:" + file.name, cached.title, cached.artist,
        prefs.getString(file.name + ":artwork", null)?.takeIf { it.startsWith("https://") },
        Uri.fromFile(file).toString(), cached.seconds,
        prefs.getString(file.name + ":link", null)?.takeIf { it.startsWith("https://music.apple.com/") },
        false, cached.suffix)

    suspend fun load() {
        val (tracks, scan) = withContext(Dispatchers.IO) {
            val start = android.os.SystemClock.elapsedRealtime()
            check(root.isDirectory || root.mkdirs())
            val files = checkNotNull(root.listFiles())
            val edit = index.edit()
            val live = hashSetOf<String>()
            var hits = 0
            var probes = 0
            var skipped = 0
            val found = files.mapNotNull { file ->
                ensureActive()
                val id = file.name
                if (id.endsWith(".part") && uuid(id.removeSuffix(".part")) &&
                    !File(root, "$id.etag").exists()) file.delete()
                if (!uuid(id) || !file.isFile) return@mapNotNull null
                val size = file.length()
                val modified = file.lastModified()
                val key = "audio:$id"
                val saved = runCatching { index.getString(key, null) }.getOrNull()
                val cached = IndexedAudio.read(saved, size, modified)
                val song = if (cached != null) {
                    hits++
                    fromIndex(file, cached)
                } else {
                    probes++
                    val track = try { inspect(file, file) } catch (_: Exception) {
                        skipped++
                        return@mapNotNull null
                    }
                    cache(edit, track, size, modified)
                    track
                }
                live.add(key)
                Triple(song, size, modified)
            }.sortedByDescending { it.third }
            index.all.keys.filter { it.startsWith("audio:") && it !in live }.forEach { edit.remove(it) }
            edit.apply()
            found to ScanStats(hits, probes, skipped, android.os.SystemClock.elapsedRealtime() - start)
        }
        stats = scan
        completed = tracks.map { it.first }
        exports.restore(completed)
        sizes = tracks.associate { it.first.id to it.second }
        val saved = withContext(Dispatchers.IO) {
            prefs.getString("records", null)?.let { DownloadRecord.decode(it) }
        }
        if (saved != null) records = saved
        else saveRecords(withContext(Dispatchers.IO) {
            tracks.take(500).map { record(it.first, it.third) }
        })
        refreshSpace()
    }

    suspend fun refreshSpace() {
        available = withContext(Dispatchers.IO) { root.usableSpace }
    }

    suspend fun added(song: Song) {
        val size = withContext(Dispatchers.IO) {
            val file = File(root, song.id.removePrefix("download:"))
            val bytes = file.length()
            val edit = index.edit()
            cache(edit, song, bytes, file.lastModified())
            edit.apply()
            bytes
        }
        sizes = sizes + (song.id to size)
        completed = listOf(song) + completed
        saveRecords(listOf(record(song, System.currentTimeMillis())) + records.filterNot { it.id == song.id })
        refreshSpace()
    }

    fun updateTags(song: Song, fields: Map<String, String>) {
        val id = song.id.removePrefix("download:")
        prefs.edit().putString("$id:tags", org.json.JSONObject(fields).toString())
            .putString("$id:artwork", fields["art"]).remove("format:$id").remove("output:$id").apply()
        index.edit().remove("audio:$id").apply()
        exports.results.remove(song.id)
        completed = completed.map { if (it.id != song.id) it else song.copy(title = fields["title"] ?: song.title,
            artist = fields["artist"] ?: song.artist, artwork = fields["art"] ?: song.artwork) }
        val updated = completed.firstOrNull { it.id == song.id } ?: return
        saveRecords(records.map { if (it.id == song.id) record(updated, it.time) else it })
    }

    suspend fun removed(song: Song) {
        index.edit().remove("audio:" + song.id.removePrefix("download:")).apply()
        exports.forget(song)
        sizes = sizes - song.id
        completed = completed.filterNot { it.id == song.id }
        refreshSpace()
    }

    fun inspect(file: File, destination: File, fallbackTitle: String? = null,
                        fallbackArtist: String? = null, fallbackArtwork: String? = null,
                        fallbackLink: String? = null): Song {
        val reader = MediaMetadataRetriever()
        try {
            reader.setDataSource(file.path)
            val ms = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            require(ms > 0 && reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) == "yes"
                && reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO) != "yes")
            val title = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)?.takeIf { it.isNotBlank() }
                ?: fallbackTitle ?: prefs.getString(destination.name, null) ?: "下载的音乐"
            val artist = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)?.takeIf { it.isNotBlank() }
                ?: fallbackArtist ?: prefs.getString(destination.name + ":artist", null) ?: "未知艺人"
            val artwork = fallbackArtwork ?: prefs.getString(destination.name + ":artwork", null)
                ?.takeIf { it.startsWith("https://") }
            val link = fallbackLink ?: prefs.getString(destination.name + ":link", null)
                ?.takeIf { it.startsWith("https://music.apple.com/") }
            val suffix = when (val mime = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE)) {
                "audio/mp4", "audio/x-m4a" -> "m4a"
                "audio/mpeg" -> "mp3"
                "audio/wav", "audio/x-wav" -> "wav"
                else -> android.webkit.MimeTypeMap.getSingleton().getExtensionFromMimeType(mime)
            }
            reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM)?.takeIf { it.isNotBlank() }?.let {
                if (prefs.getString(destination.name + ":album", null) != it)
                    prefs.edit().putString(destination.name + ":album", it).apply()
            }
            val edits = TrackTags.saved(prefs, destination.name)
            return Song("download:" + destination.name, edits["title"] ?: title.take(150), edits["artist"] ?: artist.take(150), artwork,
                Uri.fromFile(destination).toString(), (ms / 1000).toInt(), link, false, suffix)
        } catch (_: Exception) {
            throw TransferError("无法识别有效的音频文件，未保存")
        } finally {
            reader.release()
        }
    }
}
