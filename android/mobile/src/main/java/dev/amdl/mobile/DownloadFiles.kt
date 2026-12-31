package dev.amdl.mobile

import android.content.SharedPreferences
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.compose.runtime.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

internal class DownloadFiles(val root: File, val prefs: SharedPreferences, resolver: android.content.ContentResolver) {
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

    suspend fun load() {
        val tracks = withContext(Dispatchers.IO) {
            check(root.isDirectory || root.mkdirs())
            val files = checkNotNull(root.listFiles())
            files.filter { it.name.endsWith(".part") && uuid(it.name.removeSuffix(".part")) &&
                !File(root, it.name + ".etag").exists() }.forEach { it.delete() }
            files.filter { it.isFile && uuid(it.name) }.sortedByDescending { it.lastModified() }
                .mapNotNull { file -> runCatching { inspect(file, file) to file.length() }.getOrNull() }
        }
        completed = tracks.map { it.first }
        exports.restore(completed)
        sizes = tracks.associate { it.first.id to it.second }
        val saved = prefs.getString("records", null)
        if (saved != null) records = DownloadRecord.decode(saved)
        else saveRecords(withContext(Dispatchers.IO) {
            completed.take(500).map { record(it, File(root, it.id.removePrefix("download:")).lastModified()) }
        })
        refreshSpace()
    }

    suspend fun refreshSpace() {
        available = withContext(Dispatchers.IO) { root.usableSpace }
    }

    suspend fun added(song: Song) {
        val size = withContext(Dispatchers.IO) { File(root, song.id.removePrefix("download:")).length() }
        sizes = sizes + (song.id to size)
        completed = listOf(song) + completed
        saveRecords(listOf(record(song, System.currentTimeMillis())) + records.filterNot { it.id == song.id })
        refreshSpace()
    }

    fun updateTags(song: Song, fields: Map<String, String>) {
        val id = song.id.removePrefix("download:")
        prefs.edit().putString("$id:tags", org.json.JSONObject(fields).toString())
            .putString("$id:artwork", fields["art"]).remove("format:$id").remove("output:$id").apply()
        exports.results.remove(song.id)
        completed = completed.map { if (it.id != song.id) it else song.copy(title = fields["title"] ?: song.title,
            artist = fields["artist"] ?: song.artist, artwork = fields["art"] ?: song.artwork) }
        val updated = completed.firstOrNull { it.id == song.id } ?: return
        saveRecords(records.map { if (it.id == song.id) record(updated, it.time) else it })
    }

    suspend fun removed(song: Song) {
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
