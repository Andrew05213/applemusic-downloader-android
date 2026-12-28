package dev.amdl.mobile

import android.app.Application
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.compose.runtime.*
import dev.amdl.wrapper.lite.WrapperLiteRuntime
import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit

internal const val AUDIO_LIMIT = 512L * 1024 * 1024
internal fun audioLink(text: String): HttpUrl? {
    if (text.length !in 1..4096) return null
    val url = text.trim().toHttpUrlOrNull() ?: return null
    val host = url.host.trimEnd('.')
    if (!url.isHttps || url.username.isNotEmpty() || url.password.isNotEmpty() ||
        listOf("apple.com", "mzstatic.com", "apple.co").any { host == it || host.endsWith(".$it") }) return null
    return url
}

internal class TransferError(message: String) : IOException(message)
internal fun Song.appleTrackId(): String? {
    if (!id.startsWith("apple:")) return null
    val value = id.substringAfterLast(':')
    return value.takeIf { it.length in 1..20 && it[0] in '1'..'9' && it.all { c -> c in '0'..'9' } }
}

internal fun saveAudio(response: Response, temp: File, progress: (Long, Long) -> Unit) {
    if (response.code != 200) throw TransferError(if (response.isRedirect)
        "链接需要重定向，请提供最终的 HTTPS 音频地址" else "服务器返回 HTTP ${response.code}")
    val body = response.body ?: throw TransferError("返回内容为空")
    val type = body.contentType()
    if (type?.type != "audio" && type?.toString()?.substringBefore(';') != "application/octet-stream")
        throw TransferError("此链接未返回音频文件")
    val length = body.contentLength()
    if (length > AUDIO_LIMIT) throw TransferError("音频超过 512 MiB")
    var count = 0L
    var lastUpdate = 0L
    body.byteStream().use { input ->
        temp.outputStream().buffered().use { output ->
            val buffer = ByteArray(65536)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                count += n
                if (count > AUDIO_LIMIT) throw TransferError("音频超过 512 MiB")
                output.write(buffer, 0, n)
                val now = System.nanoTime()
                if (now - lastUpdate > 200_000_000L) {
                    progress(count, length)
                    lastUpdate = now
                }
            }
        }
    }
    if (count == 0L || (length >= 0L && count != length)) throw TransferError("文件不完整")
}

// Only app-owned UUID files are published. Never persist download URLs or partial files as tracks.
class Downloads(private val app: Application) : AndroidViewModel(app) {
    private val root = File(app.filesDir, "music")
    private val prefs by lazy { app.getSharedPreferences("download-names", 0) }
    private val client by lazy {
        OkHttpClient.Builder().followRedirects(false).callTimeout(15, TimeUnit.MINUTES)
            .connectTimeout(10, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build()
    }
    var completed by mutableStateOf(emptyList<Song>())
        private set
    var ready by mutableStateOf(false)
        private set
    var busy by mutableStateOf(false)
        private set
    var received by mutableLongStateOf(0L)
        private set
    var total by mutableLongStateOf(-1L)
        private set
    var wrapperBusy by mutableStateOf(false)
        private set
    var message by mutableStateOf("")
        private set
    var address by mutableStateOf("")
    var wrapperId by mutableStateOf("")
    var exportId by mutableStateOf<String?>(null)
    private var call: Call? = null
    private var cancelled = false

    init {
        viewModelScope.launch {
            completed = withContext(Dispatchers.IO) {
                root.mkdirs()
                val files = root.listFiles().orEmpty()
                files.filter { it.name.endsWith(".part") }.forEach { it.delete() }
                files.filter { it.isFile && uuid(it.name) }.sortedByDescending { it.lastModified() }
                    .mapNotNull { file -> runCatching { inspect(file, file) }.getOrNull() }
            }
            ready = true
        }
    }

    private fun uuid(name: String) = runCatching { UUID.fromString(name).toString() == name }.getOrDefault(false)

    private fun inspect(file: File, destination: File, fallbackTitle: String? = null,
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
            return Song("download:" + destination.name, title.take(150), artist.take(150), artwork,
                Uri.fromFile(destination).toString(), (ms / 1000).toInt(), link, false, suffix)
        } catch (_: Exception) {
            throw TransferError("无法识别有效的音频文件，未保存")
        } finally {
            reader.release()
        }
    }

    fun start() {
        if (busy || !ready) return
        val url = audioLink(address)
        if (url == null) {
            message = "请输入 HTTPS 音频直链。Apple Music 歌曲或专辑链接请在搜索页查询。"
            return
        }
        busy = true
        wrapperBusy = false
        cancelled = false
        message = ""
        received = 0L
        total = -1L
        val task = client.newCall(Request.Builder().url(url).build())
        call = task
        val target = File(root, UUID.randomUUID().toString())
        val part = File(root, target.name + ".part")
        val name = url.pathSegments.last().substringBeforeLast('.').take(100).ifBlank { "下载的音乐" }
        viewModelScope.launch {
            try {
                val song = withContext(Dispatchers.IO) {
                    task.execute().use { response ->
                        saveAudio(response, part) { n, size ->
                            if (task.isCanceled()) throw IOException()
                            viewModelScope.launch {
                                if (call === task) { received = n; total = size }
                            }
                        }
                    }
                    inspect(part, target, name)
                }
                if (cancelled) throw IOException()
                call = null
                withContext(Dispatchers.IO) {
                    if (!part.renameTo(target)) throw TransferError("文件保存失败，请检查存储空间")
                    prefs.edit().putString(target.name, song.title)
                        .putString(target.name + ":artist", song.artist).apply()
                }
                completed = listOf(song) + completed
                address = ""
                message = "已保存到应用资料库"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message = if (cancelled) "已取消" else (e as? TransferError)?.message ?: "下载中断，请检查链接、网络和可用空间"
            } finally {
                call = null
                withContext(NonCancellable + Dispatchers.IO) { part.delete() }
                busy = false
            }
        }
    }

    fun startWrapper(song: Song) {
        if (busy || !ready) return
        val adamId = song.appleTrackId() ?: return
        if (!WrapperLiteRuntime.ready) {
            message = "请先在「资料库 → Apple Music 账号」登录 Wrapper Lite"
            return
        }
        launchWrapper(adamId, song.title, song.artist, song.artwork, song.link)
    }

    fun startWrapperById() {
        if (busy || !ready) return
        val adamId = wrapperId.trim()
        if (adamId.length !in 1..20 || adamId[0] !in '1'..'9' || adamId.any { it !in '0'..'9' }) {
            message = "请输入有效的 Apple Music 数字歌曲 ID"
            return
        }
        if (!WrapperLiteRuntime.ready) {
            message = "请先在「资料库 → Apple Music 账号」登录 Wrapper Lite"
            return
        }
        launchWrapper(adamId, null, null, null, null)
    }

    private fun wrapperError(code: String): String = when {
        code == "invalid_argument" -> "歌曲 ID 或下载参数无效"
        code == "download_busy" -> "已有整曲下载正在进行"
        code.startsWith("manifest_http_401") || code.startsWith("manifest_http_403") ||
            code.startsWith("decrypt_http_401") || code.startsWith("decrypt_http_403") -> "Apple Music 登录已失效，请重新登录账号"
        code.startsWith("manifest_http_404") || code == "manifest_rejected_or_invalid" ->
            "此歌曲暂不可下载，请检查账号地区与订阅"
        code.startsWith("decrypt_") -> "整曲解密失败，请确认 Wrapper 引擎和账号状态"
        code.startsWith("manifest_") -> "无法获取整曲媒体信息，请检查网络或账号状态"
        else -> "整曲下载失败，请检查网络、账号状态和可用空间"
    }

    private fun launchWrapper(adamId: String, title: String?, artist: String?, artwork: String?, link: String?) {
        busy = true
        wrapperBusy = true
        cancelled = false
        message = ""
        received = 0L
        total = -1L
        val target = File(root, UUID.randomUUID().toString())
        val part = File(root, target.name + ".part")
        viewModelScope.launch {
            val progress = launch {
                while (isActive && !cancelled) {
                    val size = withContext(Dispatchers.IO) { if (part.isFile) part.length() else 0L }
                    if (size > received) received = size
                    delay(250)
                }
            }
            try {
                val error = WrapperLiteRuntime.download(adamId, part.absolutePath)
                if (cancelled) {
                    message = "已取消"
                    return@launch
                }
                if (error != null) {
                    message = wrapperError(error)
                    return@launch
                }
                val song = withContext(Dispatchers.IO) {
                    inspect(part, target, title, artist, artwork, link)
                }
                if (cancelled) {
                    message = "已取消"
                    return@launch
                }
                withContext(Dispatchers.IO) {
                    if (!part.renameTo(target)) throw TransferError("文件保存失败，请检查存储空间")
                    val editor = prefs.edit().putString(target.name, song.title)
                        .putString(target.name + ":artist", song.artist)
                    if (song.artwork != null) editor.putString(target.name + ":artwork", song.artwork)
                    else editor.remove(target.name + ":artwork")
                    if (song.link != null) editor.putString(target.name + ":link", song.link)
                    else editor.remove(target.name + ":link")
                    editor.apply()
                }
                completed = listOf(song) + completed
                wrapperId = ""
                message = "整曲已保存到应用资料库"
            } catch (e: CancellationException) {
                WrapperLiteRuntime.cancelDownload()
                throw e
            } catch (e: Exception) {
                message = if (cancelled) "已取消" else (e as? TransferError)?.message
                    ?: "整曲下载失败，请检查网络、账号状态和可用空间"
            } finally {
                progress.cancel()
                withContext(NonCancellable + Dispatchers.IO) {
                    if (part.exists()) part.delete()
                }
                wrapperBusy = false
                busy = false
            }
        }
    }

    fun cancel() {
        if (!busy) return
        cancelled = true
        call?.cancel()
        if (wrapperBusy) WrapperLiteRuntime.cancelDownload()
    }

    fun remove(song: Song, done: () -> Unit) {
        val id = song.id.removePrefix("download:")
        if (song !in completed || !uuid(id)) return
        viewModelScope.launch {
            val removed = withContext(Dispatchers.IO) {
                val file = File(root, id)
                (!file.exists() || file.delete()).also {
                    if (it) prefs.edit().remove(id).remove(id + ":artist").remove(id + ":artwork")
                        .remove(id + ":link").apply()
                }
            }
            if (removed) {
                completed = completed.filterNot { it.id == song.id }
                done()
            } else message = "文件未能删除"
        }
    }

    fun export(uri: Uri) {
        val id = exportId?.removePrefix("download:") ?: return
        exportId = null
        if (!uuid(id) || uri.scheme != "content") return
        viewModelScope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    File(root, id).inputStream().use { input ->
                        requireNotNull(app.contentResolver.openOutputStream(uri, "wt")).use { input.copyTo(it) }
                    }
                }.isSuccess
            }
            message = if (ok) "音频已导出" else "导出失败，请检查目标目录"
        }
    }

    override fun onCleared() { cancel() }
}
