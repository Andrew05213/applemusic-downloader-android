package dev.amdl.mobile

import android.app.Application
import android.content.Context
import android.content.Intent
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

private const val LOCAL_LIMIT = 100
private const val FAVORITE_LIMIT = 300
private const val HISTORY_LIMIT = 50
private const val READ = Intent.FLAG_GRANT_READ_URI_PERMISSION

private data class Shelf(
    val local: List<Song> = emptyList(),
    val favorites: List<Song> = emptyList(),
    val history: List<Song> = emptyList()
)

class Library(private val app: Application) : AndroidViewModel(app) {
    private val prefs by lazy { app.getSharedPreferences("music-library", Context.MODE_PRIVATE) }
    private val serial = Mutex()
    private var shelf by mutableStateOf(Shelf())
    val favorites get() = shelf.favorites
    val history get() = shelf.history
    val local get() = shelf.local
    var importing by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set

    fun clearError() { error = null }

    init {
        // Order restoration before the first play or favorite event, including a cold start.
        viewModelScope.launch {
            serial.withLock {
                shelf = withContext(Dispatchers.IO) {
                    val local = read("local", LOCAL_LIMIT).filter { it.id.startsWith("local:") }
                    val ids = local.mapTo(hashSetOf()) { it.id }
                    fun available(song: Song) = !song.id.startsWith("local:") || song.id in ids
                    Shelf(local, read("favorites", FAVORITE_LIMIT).filter(::available),
                        read("history", HISTORY_LIMIT).filter(::available))
                }
            }
        }
    }

    private fun edit(change: suspend (Shelf) -> Shelf) {
        viewModelScope.launch {
            serial.withLock {
                val before = shelf
                val after = change(before)
                if (after == before) return@withLock
                val saved = withContext(Dispatchers.IO) {
                    runCatching {
                        val editor = prefs.edit()
                        if (before.local != after.local) editor.putString("local", encode(after.local))
                        if (before.favorites != after.favorites) editor.putString("favorites", encode(after.favorites))
                        if (before.history != after.history) editor.putString("history", encode(after.history))
                        editor.commit()
                    }.getOrDefault(false)
                }
                if (!saved) {
                    error = "无法保存资料库，请检查可用存储空间"
                    return@withLock
                }
                shelf = after
                // Release only references deliberately removed from our own list. Never delete a file.
                if (before.local.size > after.local.size) withContext(Dispatchers.IO) {
                    before.local.filterNot { old -> after.local.any { it.id == old.id } }.forEach {
                        MotionArtwork.file(app, it.id).delete()
                        runCatching { app.contentResolver.releasePersistableUriPermission(Uri.parse(it.source!!), READ) }
                    }
                }
            }
        }
    }

    fun toggle(song: Song) = edit { s ->
        if (song.online) return@edit s
        when {
            s.favorites.any { it.id == song.id } ->
                s.copy(favorites = s.favorites.filterNot { it.id == song.id })
            song.id.startsWith("local:") && s.local.none { it.id == song.id } -> s
            s.favorites.size >= FAVORITE_LIMIT -> {
                error = "最多收藏 ${FAVORITE_LIMIT} 首歌曲"
                s
            }
            else -> s.copy(favorites = listOf(song) + s.favorites)
        }
    }

    fun played(song: Song) = edit { s ->
        if (song.online) return@edit s
        if (song.id.startsWith("local:") && s.local.none { it.id == song.id }) s
        else s.copy(history = (listOf(song) + s.history.filterNot { it.id == song.id }).take(HISTORY_LIMIT))
    }

    fun clearHistory() = edit { it.copy(history = emptyList()) }

    fun forget(song: Song) = edit { s ->
        Shelf(s.local.filterNot { it.id == song.id }, s.favorites.filterNot { it.id == song.id },
            s.history.filterNot { it.id == song.id })
    }

    fun importAudio(uris: List<Uri>) {
        if (importing || uris.isEmpty()) return
        importing = true
        error = null
        edit { s ->
            try {
                val seen = s.local.mapTo(hashSetOf()) { it.id }
                val fresh = uris.distinct().filterNot { "local:$it" in seen }
                val candidates = fresh.take(LOCAL_LIMIT - s.local.size)
                val accepted = withContext(Dispatchers.IO) {
                    candidates.mapNotNull { uri ->
                        try {
                            importOne(uri)
                        } catch (cancel: CancellationException) {
                            throw cancel
                        } catch (_: Exception) {
                            null
                        }
                    }
                }
                val rejected = candidates.size - accepted.size
                if (rejected > 0 || fresh.size > candidates.size) {
                    error = listOfNotNull(
                        if (rejected > 0) "${rejected} 个文件无法读取或无法保留授权" else null,
                        if (fresh.size > candidates.size) "本地资料库最多 ${LOCAL_LIMIT} 首" else null
                    ).joinToString("；")
                }
                s.copy(local = accepted + s.local)
            } finally {
                importing = false
            }
        }
    }

    private fun importOne(uri: Uri): Song {
        require(uri.scheme == "content" && !uri.authority.isNullOrEmpty() && uri.toString().length <= 4096)
        val resolver = app.contentResolver
        val metadata = MediaMetadataRetriever()
        val song = try {
            metadata.setDataSource(app, uri)
            fun field(key: Int) = metadata.extractMetadata(key)?.trim()?.take(300)?.ifBlank { null }
            require(field(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) == "yes")
            val ms = field(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val name = field(MediaMetadataRetriever.METADATA_KEY_TITLE) ?: runCatching {
                resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                    if (it.moveToFirst()) it.getString(0)?.substringBeforeLast('.')?.take(300) else null
                }
            }.getOrNull()
            Song("local:$uri", name?.ifBlank { null } ?: "本地歌曲",
                field(MediaMetadataRetriever.METADATA_KEY_ARTIST) ?: "未知艺人",
                null, uri.toString(), (ms / 1000).coerceIn(0L, Int.MAX_VALUE.toLong()).toInt(), null, false)
        } finally {
            metadata.release()
        }
        resolver.takePersistableUriPermission(uri, READ)
        return song
    }

    private fun encode(items: List<Song>) = JSONArray().apply {
        items.forEach { song ->
            put(JSONObject().put("id", song.id).put("title", song.title).put("artist", song.artist)
                .put("artwork", song.artwork).put("source", song.source).put("length", song.length)
                .put("link", song.link).put("preview", song.preview))
        }
    }.toString()

    private fun read(key: String, limit: Int): List<Song> {
        val array = runCatching { JSONArray(prefs.getString(key, "[]") ?: "[]") }.getOrNull()
            ?: return emptyList()
        return (0 until minOf(limit, array.length())).mapNotNull { index ->
            runCatching {
                val row = array.getJSONObject(index)
                val id = row.getString("id")
                val source = row.opt("source") as? String
                val preview = row.getBoolean("preview")
                val uri = source?.let(Uri::parse)
                require(id.isNotBlank())
                when {
                    id.startsWith("local:") -> require(!preview && uri?.scheme == "content" && id == "local:$source")
                    id.startsWith("download:") -> {
                        require(!preview && uri?.scheme == "file")
                        val file = File(requireNotNull(uri?.path)).canonicalFile
                        require(file.parentFile == File(app.filesDir, "music").canonicalFile && file.isFile)
                    }
                    else -> require(preview && (source == null || uri?.scheme == "https"))
                }
                Song(id, row.getString("title"), row.getString("artist"),
                    (row.opt("artwork") as? String)?.takeIf { it.startsWith("https://") },
                    source, row.optInt("length").coerceAtLeast(0),
                    (row.opt("link") as? String)?.takeIf { it.startsWith("https://music.apple.com/") }, preview)
            }.getOrNull()
        }.distinctBy { it.id }
    }
}
