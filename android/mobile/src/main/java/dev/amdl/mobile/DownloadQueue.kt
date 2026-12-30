package dev.amdl.mobile

import android.app.Application
import androidx.compose.runtime.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException

// One queue per app process. All transitions run on Main, and disk changes precede UI acknowledgement.
internal class DownloadQueue(
    val files: DownloadFiles,
    private val store: QueueStore,
    private val client: OkHttpClient,
    private val scope: CoroutineScope = MainScope()
) {
    companion object {
        private var instance: DownloadQueue? = null
        fun get(app: Application): DownloadQueue = instance ?: DownloadQueue(
            DownloadFiles(File(app.filesDir, "music"), app.getSharedPreferences("download-names", 0)),
            QueueStore(File(app.noBackupFilesDir, "direct-queue")),
            OkHttpClient.Builder().followRedirects(false).retryOnConnectionFailure(false)
                .callTimeout(15, TimeUnit.MINUTES).connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS).build()
        ).also { instance = it }
    }

    var tasks by mutableStateOf(emptyList<DirectTask>())
        private set
    var ready by mutableStateOf(false)
        private set
    var message by mutableStateOf("")
        private set
    var activeId by mutableStateOf<String?>(null)
        private set
    var received by mutableLongStateOf(0L)
        private set
    var total by mutableLongStateOf(-1L)
        private set
    var retryIn by mutableIntStateOf(0)
        private set
    val hasPending get() = tasks.any { it.failure == null }

    private val serial = Mutex()
    private var worker: Job? = null
    private var call: Call? = null

    init {
        scope.launch {
            try {
                files.load()
            } catch (_: IOException) {
                message = "无法读取下载目录，请检查可用空间后重新打开应用"
                return@launch
            } catch (_: IllegalStateException) {
                message = "无法访问下载目录"
                return@launch
            }
            try {
                tasks = withContext(Dispatchers.IO) {
                    val saved = store.read()
                    // A process can die after rename but before the final queue snapshot.
                    val pending = saved.filterNot { File(files.root, it.id).isFile }
                    if (pending.size != saved.size) store.write(pending)
                    pending
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                message = "未能恢复下载队列，请重新添加直链。已下载的文件不受影响。"
            }
            ready = true
            pump()
        }
    }

    private suspend fun save(next: List<DirectTask>): Boolean {
        try {
            withContext(Dispatchers.IO) { store.write(next) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            message = "无法保存下载队列，请检查存储空间后重试"
            return false
        }
        tasks = next
        return true
    }

    fun enqueue(input: String, accepted: () -> Unit = {}) {
        if (!ready) return
        val url = audioLink(input)
        if (url == null) {
            message = "请输入有效的 HTTPS 音频直链，不支持网页、Apple Music 或带账号密码的链接"
            return
        }
        scope.launch {
            serial.withLock {
                when {
                    tasks.any { it.url == url } -> message = "链接已在队列中，失败的任务可直接重试"
                    tasks.size >= QUEUE_LIMIT -> message = "队列已满，最多 $QUEUE_LIMIT 个任务"
                    save(tasks + DirectTask(UUID.randomUUID().toString(), url)) -> {
                        message = ""
                        accepted()
                        pump()
                    }
                }
            }
        }
    }

    fun retry(id: String) {
        scope.launch {
            serial.withLock {
                val task = tasks.find { it.id == id && it.failure != null } ?: return@withLock
                if (save(tasks - task + DirectTask(id, task.url))) {
                    message = ""
                    pump()
                }
            }
        }
    }

    fun remove(id: String) {
        scope.launch {
            serial.withLock {
                if (tasks.none { it.id == id } || !save(tasks.filterNot { it.id == id })) return@withLock
                if (activeId == id) {
                    call?.cancel()
                    worker?.cancel()
                }
                message = ""
            }
        }
    }

    private fun pump() {
        if (worker != null) return
        val task = tasks.firstOrNull { it.failure == null } ?: return
        activeId = task.id
        received = 0L
        total = -1L
        retryIn = 0
        worker = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            val target = File(files.root, task.id)
            val part = File(files.root, task.id + ".part")
            try {
                val song = transfer(task, part, target)
                serial.withLock {
                    if (task !in tasks) return@withLock
                    withContext(Dispatchers.IO) {
                        if (target.exists() || !part.renameTo(target)) throw TransferError("文件保存失败，请检查存储空间")
                        files.prefs.edit().putString(task.id, song.title)
                            .putString(task.id + ":artist", song.artist).apply()
                    }
                    files.added(song)
                    val remaining = tasks - task
                    if (!save(remaining)) tasks = remaining
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                serial.withLock {
                    if (task !in tasks) return@withLock
                    val error = (e as? TransferError)?.message ?: "下载中断，请检查网络或可用空间"
                    val failed = tasks.map { if (it == task) DirectTask(task.id, task.url, error) else it }
                    if (!save(failed)) tasks = failed
                }
            } finally {
                call = null
                withContext(NonCancellable) {
                    withContext(Dispatchers.IO) { part.delete() }
                    files.refreshSpace()
                }
                worker = null
                activeId = null
                if (scope.isActive) pump()
            }
        }
    }

    private suspend fun transfer(task: DirectTask, part: File, target: File): Song {
        val request = Request.Builder().url(task.url).build()
        for (attempt in 0..2) {
            received = 0
            total = -1
            val current = client.newCall(request)
            call = current
            try {
                return withContext(Dispatchers.IO) {
                    current.execute().use { response ->
                        saveAudio(response, part) { n, length ->
                            if (current.isCanceled()) throw IOException()
                            scope.launch {
                                if (call === current) { received = n; total = length }
                            }
                        }
                    }
                    files.inspect(part, target, task.title)
                }
            } catch (e: IOException) {
                currentCoroutineContext().ensureActive()
                if (attempt == 2 || e is SSLException || (e is TransferError && !e.retryable)) throw e
                call = null
                withContext(Dispatchers.IO) { part.delete() }
                retryIn = if (attempt == 0) 2 else 5
                while (retryIn > 0) {
                    delay(1000)
                    retryIn--
                }
            }
        }
        error("No attempts")
    }
}
