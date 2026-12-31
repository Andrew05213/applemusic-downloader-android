package dev.amdl.mobile

import android.content.ContentResolver
import android.content.Intent
import android.content.SharedPreferences
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.webkit.MimeTypeMap
import androidx.compose.runtime.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.io.IOException

internal data class ExportFile(val file: File, val name: String, val mime: String, val folder: String = "")
internal data class ExportResult(val text: String, val failed: Boolean = false)

internal class AudioExports(private val root: File, private val prefs: SharedPreferences,
                            private val resolver: ContentResolver) {
    private val folder = File(root, "output")
    private val serial = Mutex()
    private val grant = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
    var settings by mutableStateOf(OutputSettings(AudioQuality.from(prefs.getString("quality", null)),
        prefs.getString("pattern", null)?.takeIf(OutputNaming::valid) ?: DEFAULT_PATTERN,
        prefs.getString("tree", null), prefs.getString("folderPattern", null)?.takeIf(OutputNaming::validFolder).orEmpty(),
        ConflictPolicy.from(prefs.getString("conflict", null))))
        private set
    var directoryName by mutableStateOf(prefs.getString("directory", null) ?: "应用内")
        private set
    val pending = mutableStateMapOf<String, Boolean>()
    val results = mutableStateMapOf<String, ExportResult>()
    val sizes = mutableStateMapOf<String, Long>()

    suspend fun configure(next: OutputSettings) {
        require(OutputNaming.valid(next.pattern) && OutputNaming.validFolder(next.folder))
        serial.withLock {
            val old = settings.tree
            val name = withContext(Dispatchers.IO) {
                val tree = next.tree?.let(Uri::parse)
                val label = if (tree == null) "应用内" else {
                    require(tree.scheme == "content" && DocumentsContract.isTreeUri(tree))
                    val directory = parent(tree)
                    val columns = arrayOf(Document.COLUMN_DISPLAY_NAME, Document.COLUMN_FLAGS)
                    val title = resolver.query(directory, columns, null, null, null)?.use {
                        check(it.moveToFirst() && it.getInt(1) and Document.FLAG_DIR_SUPPORTS_CREATE != 0)
                        it.getString(0)
                    } ?: error("Unreadable directory")
                    resolver.takePersistableUriPermission(tree, grant)
                    title
                }
                check(prefs.edit().putString("quality", next.quality.name).putString("pattern", next.pattern)
                    .putString("folderPattern", next.folder).putString("conflict", next.conflict.name)
                    .putString("tree", next.tree).putString("directory", label).commit())
                if (old != null && old != next.tree) runCatching {
                    resolver.releasePersistableUriPermission(Uri.parse(old), grant)
                }
                label
            }
            directoryName = name
            settings = next
        }
    }

    private fun parent(tree: Uri) = DocumentsContract.buildDocumentUriUsingTree(tree,
        DocumentsContract.getTreeDocumentId(tree))

    private fun fileFor(id: String): File {
        require(uuid(id))
        return File(folder, id)
    }

    suspend fun restore(songs: List<Song>) {
        val entries = withContext(Dispatchers.IO) {
            folder.listFiles().orEmpty().filter { it.isFile && it.name.endsWith(".part") &&
                uuid(it.name.removeSuffix(".part")) }.forEach { it.delete() }
            songs.mapNotNull { song ->
                val id = song.id.removePrefix("download:")
                val cached = fileFor(id)
                val name = prefs.getString("output:$id", null)
                if (cached.isFile && name != null) Triple(song.id, name, cached.length()) else null
            }
        }
        entries.forEach { (key, name, length) ->
            sizes[key] = length
            results[key] = ExportResult(name)
        }
    }

    suspend fun forget(song: Song) {
        val id = song.id.removePrefix("download:")
        withContext(Dispatchers.IO) {
            fileFor(id).delete()
            prefs.edit().remove("output:$id").remove("format:$id").apply()
        }
        sizes.remove(song.id)
        results.remove(song.id)
    }

    private fun tags(source: File, song: Song, codec: String): Map<String, String> {
        val tags = mutableMapOf("title" to song.title, "artist" to song.artist, "codec" to codec.uppercase())
        val reader = MediaMetadataRetriever()
        try {
            reader.setDataSource(source.path)
            val keys = mapOf("album" to MediaMetadataRetriever.METADATA_KEY_ALBUM,
                "album_artist" to MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST,
                "composer" to MediaMetadataRetriever.METADATA_KEY_COMPOSER,
                "genre" to MediaMetadataRetriever.METADATA_KEY_GENRE,
                "tracknum" to MediaMetadataRetriever.METADATA_KEY_CD_TRACK_NUMBER,
                "disk" to MediaMetadataRetriever.METADATA_KEY_DISC_NUMBER,
                "year" to MediaMetadataRetriever.METADATA_KEY_YEAR)
            keys.forEach { (name, key) ->
                reader.extractMetadata(key)?.let { tags[name] = if (name == "tracknum" || name == "disk")
                    it.substringBefore('/') else it }
            }
        } finally { reader.release() }
        return tags
    }

    private fun prepare(song: Song, choice: OutputSettings): ExportFile {
        val id = song.id.removePrefix("download:")
        val cached = fileFor(id)
        val source = File(root, id)
        val quality = choice.quality
        val ext = quality.extension.ifEmpty { song.suffix ?: "audio" }
        // Android's metadata retriever omits RIFF INFO tags on some releases.
        val info = if (quality == AudioQuality.SOURCE) {
            try { AudioConverter.probe(source) } catch (_: TransferError) { null } catch (_: LinkageError) { null }
        } else AudioConverter.probe(source)
        val codec = quality.codec.ifEmpty { info?.codec ?: ext }
        val fallback = buildMap {
            prefs.getString("$id:collection", null)?.let { put("album", it) }
            prefs.getInt("$id:number", 0).takeIf { it > 0 }?.let { put("tracknum", it.toString()) }
        }
        val fields = fallback + tags(source, song, codec) + info?.tags.orEmpty().filterKeys { it != "codec" } +
            TrackTags.saved(prefs, id)
        val name = OutputNaming.render(choice.pattern, fields, ext)
        val subfolder = OutputNaming.folder(choice.folder, fields + ("id" to id))
        val mime = when (ext) {
            "m4a" -> "audio/mp4"
            "flac" -> "audio/flac"
            "mp3" -> "audio/mpeg"
            else -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "audio/*"
        }
        if (quality == AudioQuality.SOURCE) return ExportFile(source, name, mime, subfolder)
        if (!cached.exists() || prefs.getString("format:$id", null) != quality.name) {
            check(folder.isDirectory || folder.mkdirs())
            val temp = File(folder, "$id.part")
            try {
                temp.delete()
                val cover = fields["art"]?.let { url ->
                    runCatching { File(folder, "$id.jpg").apply { writeBytes(TrackTags.cover(url)) } }.getOrNull()
                }
                try {
                    AudioConverter.convert(source, temp, quality, requireNotNull(info), fields, cover)
                } finally { cover?.delete() }
                if (!temp.renameTo(cached)) throw IOException()
            } finally { temp.delete() }
        }
        prefs.edit().putString("format:$id", quality.name).putString("output:$id", name).apply()
        return ExportFile(cached, name, mime, subfolder)
    }

    private fun copy(output: ExportFile, uri: Uri) {
        require(uri.scheme == "content")
        output.file.inputStream().use { input ->
            checkNotNull(resolver.openOutputStream(uri, "wt")).use { stream ->
                check(input.copyTo(stream) == output.file.length())
            }
        }
    }

    // Serialize encoders to bound peak memory even when eight downloads finish at once.
    suspend fun process(song: Song, manual: Boolean, picker: (ExportFile) -> Unit = {}) {
        val choice = settings
        if (!manual && choice.quality == AudioQuality.SOURCE && choice.tree == null) return
        if (song.id in pending) return
        pending[song.id] = true
        results.remove(song.id)
        try {
            serial.withLock {
                val output = withContext(Dispatchers.IO) { prepare(song, choice) }
                if (choice.quality != AudioQuality.SOURCE) {
                    sizes[song.id] = withContext(Dispatchers.IO) { output.file.length() }
                    results[song.id] = ExportResult(output.name)
                }
                if (choice.tree != null) {
                    results[song.id] = withContext(Dispatchers.IO) {
                        ExportTree(resolver, Uri.parse(choice.tree)).save(output, choice.conflict, ::copy)
                    }
                } else if (manual) picker(output)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: LinkageError) {
            results[song.id] = ExportResult("当前设备无法加载转换器，请选择原格式", true)
        } catch (e: Exception) {
            results[song.id] = ExportResult((e as? TransferError)?.message
                ?: "输出失败，原文件已保留。请检查空间、目录授权后重新导出", true)
        } finally {
            pending.remove(song.id)
        }
    }

    suspend fun <T> useOutput(song: Song, block: (ExportFile) -> T): T {
        check(song.id !in pending)
        pending[song.id] = true
        try {
            return serial.withLock {
                val choice = settings
                val output = withContext(Dispatchers.IO) { prepare(song, choice) }
                if (choice.quality != AudioQuality.SOURCE) {
                    sizes[song.id] = withContext(Dispatchers.IO) { output.file.length() }
                    results[song.id] = ExportResult(output.name)
                }
                withContext(Dispatchers.IO) { block(output) }
            }
        } catch (_: LinkageError) {
            throw TransferError("无法加载转换器")
        } finally { pending.remove(song.id) }
    }

    suspend fun writePicked(output: ExportFile, uri: Uri) {
        withContext(Dispatchers.IO) { copy(output, uri) }
    }
}
