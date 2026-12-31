package dev.amdl.mobile

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.*
import kotlinx.coroutines.*

internal class ShareDownloads(
    context: Context,
    private val queue: DownloadQueue,
    private val scope: CoroutineScope,
    private val blocked: () -> Boolean,
    private val lookup: suspend (Catalog.Query) -> Results = Catalog::lookupCollection
) {
    private val resolver = context.contentResolver
    private val prefs = context.getSharedPreferences("source-library", Context.MODE_PRIVATE)
    private val read = Intent.FLAG_GRANT_READ_URI_PERMISSION
    internal var document by mutableStateOf(prefs.getString("document", null)?.let(Uri::parse))
        private set
    val linked get() = document != null
    var busy by mutableStateOf(false)
        private set
    var message by mutableStateOf("")
        private set
    var showLibrary by mutableStateOf(false)
    private var job: Job? = null
    var resolving by mutableStateOf(false)
        private set

    private fun load(uri: Uri): SourceIndex {
        try {
            val text = requireNotNull(resolver.openInputStream(uri)).use(BatchSources::read)
            return SourceIndex.read(text)
        } catch (e: BatchError) {
            throw e
        } catch (_: Exception) {
            throw BatchError("无法读取音源库，请检查 UTF-8 编码或重新选择 M3U 文件")
        }
    }

    private fun release(uri: Uri) {
        runCatching { resolver.releasePersistableUriPermission(uri, read) }
    }

    fun link(uri: Uri?) {
        if (busy || uri == null) return
        busy = true
        message = "正在检查音源库…"
        val old = document
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    require(uri.scheme == "content")
                    load(uri)
                    ensureActive()
                    resolver.takePersistableUriPermission(uri, read)
                    if (!prefs.edit().putString("document", uri.toString()).commit()) {
                        if (old != uri) release(uri)
                        throw BatchError("未能保存音源库设置")
                    }
                    if (old != null && old != uri) release(old)
                }
                document = uri
                message = "音源库已关联，分享链接可直接下载全部曲目"
            } catch (e: CancellationException) {
                throw e
            } catch (e: BatchError) {
                message = e.message.orEmpty()
            } catch (_: Exception) {
                message = "无法保留读取权限，请在系统文件选择器中重新选择清单"
            } finally {
                busy = false
            }
        }
    }

    fun forget() {
        if (busy) return
        val old = document ?: return
        busy = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    check(prefs.edit().remove("document").commit())
                    release(old)
                }
                document = null
                message = "已解除关联，保留原清单和已有任务"
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                message = "无法解除关联，请稍后重试"
            } finally {
                busy = false
            }
        }
    }

    fun clearMessage() {
        if (!busy) message = ""
    }

    fun cancel() {
        if (resolving) job?.cancel()
    }

    fun single(song: Song) {
        if (song.appleTrackId() == null) return
        resolve { Results(listOf(song), collection = "单曲 · " + song.title, playlist = true) }
    }

    fun download(share: SharedCollection, known: Results? = null, accepted: () -> Unit = {}) {
        resolve(accepted, share.kind.label) { known ?: lookup(share.request) }
    }

    private fun resolve(accepted: () -> Unit = {}, label: String = "单曲", fetch: suspend () -> Results) {
        if (busy || !queue.ready || blocked()) return
        val uri = document
        if (uri == null) {
            showLibrary = true
            return
        }
        busy = true
        resolving = true
        message = "正在读取${label}曲目…"
        job = scope.launch {
            try {
                val result = fetch()
                message = "正在匹配 ${result.songs.size} 首曲目…"
                val items = withContext(Dispatchers.IO) { load(uri).tasks(result) }
                ensureActive()
                if (blocked()) throw BatchError("当前正在下载单曲，请稍后再试")
                resolving = false
                message = "正在保存下载任务…"
                if (queue.enqueueBatch(items, skipCompleted = true)) accepted()
                message = ""
            } catch (e: CancellationException) {
                message = "已取消匹配"
                throw e
            } catch (e: Catalog.Failure) {
                message = e.message.orEmpty()
            } catch (e: BatchError) {
                message = e.message.orEmpty()
            } catch (_: Exception) {
                message = "无法读取曲目或保存队列，请检查网络、目录服务和可用空间"
            } finally {
                resolving = false
                busy = false
            }
        }
    }
}
