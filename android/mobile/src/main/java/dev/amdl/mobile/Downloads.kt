package dev.amdl.mobile

import android.app.Application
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

internal const val AUDIO_LIMIT = 512L * 1024 * 1024
internal fun audioLink(text: String): HttpUrl? {
    if (text.length !in 1..4096) return null
    val url = text.trim().toHttpUrlOrNull() ?: return null
    val host = url.host.trimEnd('.')
    if (!url.isHttps || url.username.isNotEmpty() || url.password.isNotEmpty() ||
        listOf("apple.com", "mzstatic.com", "apple.co").any { host == it || host.endsWith(".$it") }) return null
    return url.newBuilder().fragment(null).build().takeIf { it.toString().length <= 4096 }
}

internal class TransferError(message: String, val retryable: Boolean = false, val resetPartial: Boolean = false) : IOException(message)
internal fun Song.appleTrackId(): String? {
    if (!id.startsWith("apple:")) return null
    val value = id.substringAfterLast(':')
    return value.takeIf { it.length in 1..20 && it[0] in '1'..'9' && it.all { c -> c in '0'..'9' } }
}

internal fun saveAudio(response: Response, temp: File, offset: Long = 0, progress: (Long, Long) -> Unit) {
    val append = response.code == 206 && offset > 0
    if (!append && response.code != 200) throw TransferError(if (response.isRedirect)
        "链接需要重定向，请提供最终的 HTTPS 音频地址" else "服务器返回 HTTP ${response.code}", response.code in setOf(408, 500, 502, 503, 504))
    val body = response.body ?: throw TransferError("返回内容为空")
    val type = body.contentType()
    if (type?.type != "audio" && type?.toString()?.substringBefore(';') != "application/octet-stream")
        throw TransferError("此链接未返回音频文件")
    val start = if (append) offset else 0L
    val remaining = body.contentLength()
    val length = start + remaining
    if (append && (remaining <= 0 || start != temp.length() ||
            response.header("Content-Range") != "bytes $start-${length - 1}/$length" ||
            response.header("ETag") != response.request.header("If-Range") || response.header("ETag") == null))
        throw TransferError("文件版本已变更，重新下载", true, resetPartial = true)
    if (length > AUDIO_LIMIT) throw TransferError("音频超过 512 MiB")
    val directory = requireNotNull(temp.absoluteFile.parentFile)
    checkSpace(directory.usableSpace, remaining)
    var count = start
    var lastUpdate = 0L
    body.byteStream().use { input ->
        java.io.FileOutputStream(temp, append).buffered().use { output ->
            val buffer = ByteArray(65536)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                count += n
                if (count > AUDIO_LIMIT) throw TransferError("音频超过 512 MiB")
                if (count / 1048576 != (count - n) / 1048576)
                    checkSpace(directory.usableSpace, n.toLong())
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

internal fun checkSpace(available: Long, length: Long) {
    if (available < length.coerceAtLeast(0) + 8L * 1024 * 1024)
        throw TransferError("存储空间不足，请清理后重试")
}

class Downloads(private val app: Application) : AndroidViewModel(app) {
    internal val direct = DownloadQueue.get(app)
    private val files get() = direct.files
    private val root get() = files.root
    private val prefs get() = files.prefs
    val completed get() = files.completed
    val ready get() = direct.ready
    val busy get() = wrapperBusy || direct.hasPending
    var received by mutableLongStateOf(0L)
        private set
    var wrapperBusy by mutableStateOf(false)
        private set
    var message by mutableStateOf("")
        private set
    internal val shares = ShareDownloads(app, direct, viewModelScope, { wrapperBusy })
    internal var incoming by mutableStateOf<SharedCollection?>(null)
    var address by mutableStateOf("")
    internal var batch by mutableStateOf<BatchDraft?>(null)

    internal fun readBatch(draft: BatchDraft, uri: Uri? = null) = with(draft) {
        if (busy || batch !== draft) return@with
        busy = true
        error = ""
        val indices = chosen.sorted()
        val text = input
        viewModelScope.launch {
            try {
                val list = withContext(Dispatchers.IO) {
                    val source = if (uri == null) text else requireNotNull(app.contentResolver.openInputStream(uri))
                        .use(BatchSources::read)
                    BatchSources.parse(source, indices.map { catalog[it] })
                }
                if (name.isBlank()) name = list.name
                preview = if (indices.isEmpty()) list.tracks else list.tracks.mapIndexed { index, track ->
                    track.copy(number = indices[index] + 1)
                }
                included = preview.indices.toSet()
                step = BatchStep.PREVIEW
            } catch (e: CancellationException) {
                throw e
            } catch (e: BatchError) {
                error = e.message.orEmpty()
            } catch (_: Exception) {
                error = "无法读取清单，请检查文件权限和 UTF-8 编码"
            } finally {
                busy = false
            }
        }
        Unit
    }

    internal fun submitBatch(draft: BatchDraft) = with(draft) {
        if (busy || batch !== draft || !ready || wrapperBusy || included.isEmpty()) return@with
        busy = true
        val selected = preview.filterIndexed { index, _ -> index in included }
        viewModelScope.launch {
            try {
                val items = withContext(Dispatchers.Default) { BatchSources.tasks(kind, name, selected, paused) }
                if (direct.enqueueBatch(items, skipCompleted)) {
                    if (address.trim() == initial) address = ""
                    done = true
                } else error = direct.message
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                error = "无法加入队列，请检查选曲数量和音源"
            } finally {
                busy = false
            }
        }
        Unit
    }
    var wrapperId by mutableStateOf("")
    private var exportFile: ExportFile? = null
    private var exportSong by mutableStateOf<String?>(null)
    internal fun isExporting(song: Song) = song.id == exportSong || song.id in files.exports.pending
    internal fun requestExport(song: Song, pick: (ExportFile) -> Unit) {
        if (exportSong != null || isExporting(song) || song !in completed) return
        message = ""
        exportSong = song.id
        viewModelScope.launch {
            try {
                files.exports.process(song, manual = true) {
                    pick(it)
                    exportFile = it
                }
                files.refreshSpace()
            } finally {
                if (exportFile == null) exportSong = null
            }
        }
    }

    private var cancelled = false

    fun start() {
        if (wrapperBusy || !ready) return
        val input = address
        message = ""
        direct.enqueue(input) { if (address == input) address = "" }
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
        wrapperBusy = true
        cancelled = false
        message = ""
        received = 0L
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
                    files.inspect(part, target, title, artist, artwork, link)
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
                files.added(song)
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
            }
        }
    }

    fun cancel() {
        if (!wrapperBusy) return
        cancelled = true
        WrapperLiteRuntime.cancelDownload()
    }

    fun remove(song: Song, done: () -> Unit) {
        val id = song.id.removePrefix("download:")
        if (isExporting(song) || song !in completed || !uuid(id)) return
        viewModelScope.launch {
            val removed = withContext(Dispatchers.IO) {
                val file = File(root, id)
                (!file.exists() || file.delete()).also {
                    if (it) MotionArtwork.file(app, song.id).delete()
                    if (it) prefs.edit().remove(id).remove(id + ":artist").remove(id + ":artwork")
                        .remove(id + ":link").remove(id + ":collection").remove(id + ":number")
                        .remove(id + ":album").remove(id + ":tags").remove(id + ":catalogId").remove(id + ":group").remove(id + ":sourceHash").apply()
                }
            }
            if (removed) {
                files.removed(song)
                done()
            } else message = "文件未能删除"
        }
    }

    fun export(uri: Uri?) {
        val file = exportFile ?: return
        exportFile = null
        if (uri == null) {
            exportSong = null
            return
        }
        viewModelScope.launch {
            try {
                files.exports.writePicked(file, uri)
                message = "音频已导出"
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                message = "导出失败，请检查目标目录"
            } finally {
                exportSong = null
            }
        }
    }

    override fun onCleared() { cancel() }
}
