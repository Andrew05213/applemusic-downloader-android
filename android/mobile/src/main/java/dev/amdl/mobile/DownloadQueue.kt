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

internal enum class QueueAction(val label: String) {
    PAUSE("全部暂停"), RESUME("继续暂停项"), RETRY("重试失败项"),
    FIRST("优先下载"), REMOVE("移除任务")
}

internal fun uniqueTasks(existing: List<DirectTask>, items: List<DirectTask>): List<DirectTask> {
    val links = existing.mapTo(hashSetOf()) { it.url }
    val ids = existing.mapNotNullTo(hashSetOf()) { it.batch?.label?.catalogId }
    return items.filter {
        val id = it.batch?.label?.catalogId
        if (it.url in links || (id != null && id in ids)) false
        else {
            links.add(it.url)
            if (id != null) ids.add(id)
            true
        }
    }
}

internal class TransferProgress {
    var received by mutableLongStateOf(0L)
    var total by mutableLongStateOf(-1L)
    var speed by mutableLongStateOf(0L)
    var retryIn by mutableIntStateOf(0)
    var call: Call? = null
    var job: Job? = null

    fun stop() {
        call?.cancel()
        job?.cancel()
    }
}

// One queue per app process. All transitions run on Main, and disk changes precede UI acknowledgement.
internal class DownloadQueue(
    val files: DownloadFiles,
    private val store: QueueStore,
    private val client: OkHttpClient,
    private val scope: CoroutineScope = MainScope(),
    app: Application? = null
) {
    companion object {
        private var instance: DownloadQueue? = null
        fun get(app: Application): DownloadQueue = instance ?: DownloadQueue(
            DownloadFiles(File(app.filesDir, "music"), app.getSharedPreferences("download-names", 0), app.contentResolver,
                app.getSharedPreferences("audio-index-v1", 0)),
            QueueStore(File(app.noBackupFilesDir, "direct-queue")),
            OkHttpClient.Builder().followRedirects(false).retryOnConnectionFailure(false)
                .callTimeout(15, TimeUnit.MINUTES).connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS).build(), app = app
        ).also { instance = it }
    }

    var tasks by mutableStateOf(emptyList<DirectTask>())
        private set
    var ready by mutableStateOf(false)
        private set
    var message by mutableStateOf("")
        private set
    var concurrency by mutableIntStateOf(files.prefs.getInt("parallelism", 3).coerceIn(1, 8))
        private set
    private val running = mutableStateMapOf<String, TransferProgress>()
    var finishing by mutableIntStateOf(0)
        private set
    val runningCount get() = running.size
    val hasPending get() = finishing > 0 || running.isNotEmpty() || tasks.any { it.failure == null && !it.paused }
    fun progress(id: String) = running[id]
    private val serial = Mutex()

    var wifiOnly by mutableStateOf(files.prefs.getBoolean("wifi", false))
        private set
    var waiting by mutableStateOf("")
        private set
    var serviceWarning by mutableStateOf("")
    private val gate = app?.let { NetworkGate(it, this) }

    fun serviceStopped() { gate?.stopped() }

    fun toggleWifi() {
        wifiOnly = !wifiOnly
        files.prefs.edit().putBoolean("wifi", wifiOnly).apply()
        recheck()
    }

    fun recheck() {
        scope.launch { serial.withLock { if (ready) pump() } }
    }

    private fun discard(id: String) {
        File(files.root, "$id.part").delete()
        File(files.root, "$id.part.etag").delete()
    }

    fun changeConcurrency(value: Int) {
        require(value in 1..8)
        scope.launch {
            serial.withLock {
                concurrency = value
                files.prefs.edit().putInt("parallelism", value).apply()
                pump()
            }
        }
    }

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
                    val live = pending.map { it.id }.toSet()
                    files.root.listFiles()?.filter { it.name.endsWith(".part.etag") }?.forEach {
                        val id = it.name.removeSuffix(".part.etag")
                        if (uuid(id) && id !in live) discard(id)
                    }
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
        val lines = input.lineSequence().map(String::trim).filter { it.isNotEmpty() }.toList()
        if (lines.size !in 1..QUEUE_LIMIT) {
            message = "每次可添加 1 至 $QUEUE_LIMIT 条链接"
            return
        }
        val links = lines.mapIndexed { index, line ->
            audioLink(line) ?: run {
                message = "第 ${index + 1} 行不是可保存的 HTTPS 音频直链，请检查后重新提交"
                return
            }
        }.distinct()
        scope.launch {
            val items = links.map { DirectTask(UUID.randomUUID().toString(), it) }
            if (enqueueBatch(items, skipCompleted = false)) accepted()
        }
    }

    // Make the entire selection durable before any worker sees it.
    suspend fun enqueueBatch(items: List<DirectTask>, skipCompleted: Boolean): Boolean {
        if (!ready || items.isEmpty()) return false
        return serial.withLock {
            val completed = if (skipCompleted) files.completed.map { it.id.removePrefix("download:") } else emptyList()
            val candidates = withContext(Dispatchers.IO) {
                val saved = completed.mapNotNullTo(hashSetOf()) { files.prefs.getString("$it:sourceHash", null) }
                val ids = completed.mapNotNullTo(hashSetOf()) { files.prefs.getString("$it:catalogId", null) }
                items.filterNot { BatchSources.fingerprint(it.url) in saved ||
                    it.batch?.label?.catalogId?.let(ids::contains) == true }
            }
            val fresh = uniqueTasks(tasks, candidates)
            when {
                fresh.isEmpty() -> message = "所选曲目均已下载或已在队列中"
                tasks.size + fresh.size > QUEUE_LIMIT -> message = "队列还可添加 ${QUEUE_LIMIT - tasks.size} 首，请减少选择"
                else -> return@withLock withContext(NonCancellable) {
                    // The draft owner can close while the shared queue is writing its snapshot.
                    if (!save(tasks + fresh)) return@withContext false
                    val skipped = items.size - fresh.size
                    message = "已加入 ${fresh.size} 首" + if (skipped > 0) " · 跳过 $skipped 首重复曲目" else ""
                    pump()
                    true
                }
            }
            false
        }
    }

    fun pause(id: String) = manage(setOf(id), QueueAction.PAUSE)
    fun retry(id: String) = manage(setOf(id),
        if (tasks.any { it.id == id && it.paused }) QueueAction.RESUME else QueueAction.RETRY)
    fun remove(id: String) = manage(setOf(id), QueueAction.REMOVE)

    fun manage(ids: Set<String>, action: QueueAction) {
        scope.launch {
            serial.withLock {
                val selected = tasks.filter { task ->
                    task.id in ids && when (action) {
                        QueueAction.PAUSE -> !task.paused && task.failure == null
                        QueueAction.RESUME -> task.paused
                        QueueAction.RETRY -> task.failure != null
                        QueueAction.FIRST, QueueAction.REMOVE -> true
                    }
                }
                if (selected.isEmpty()) return@withLock
                val targets = selected.toHashSet()
                val next = when (action) {
                    QueueAction.PAUSE -> tasks.map { if (it in targets) it.withStatus(paused = true) else it }
                    QueueAction.RETRY, QueueAction.RESUME -> tasks.filterNot { it in targets } + selected.map { it.withStatus() }
                    QueueAction.FIRST -> selected + tasks.filterNot { it in targets }
                    QueueAction.REMOVE -> tasks.filterNot { it in targets }
                }
                if (!save(next)) return@withLock
                if (action == QueueAction.PAUSE || action == QueueAction.REMOVE)
                    selected.forEach { running[it.id]?.stop() }
                if (action == QueueAction.REMOVE) {
                    val stopped = selected.filterNot { it.id in running }
                    withContext(Dispatchers.IO) { stopped.forEach { discard(it.id) } }
                }
                message = ""
                pump()
            }
        }
    }

    private fun pump() {
        gate?.keepAlive(hasPending)
        waiting = if (!hasPending || gate?.allowed(wifiOnly) != false) ""
            else if (wifiOnly) "等待 Wi-Fi 连接" else "等待网络恢复"
        if (waiting.isNotEmpty()) {
            running.values.forEach { it.stop() }
            return
        }
        for (task in tasks) {
            if (running.size >= concurrency) break
            if (task.paused || task.failure != null || task.id in running) continue
            start(task)
        }
    }

    private fun start(task: DirectTask) {
        val state = TransferProgress()
        running[task.id] = state
        state.job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            val target = File(files.root, task.id)
            val part = File(files.root, task.id + ".part")
            var canResume = false
            try {
                val song = transfer(task, part, target, state)
                serial.withLock {
                    if (task !in tasks) return@launch
                    withContext(Dispatchers.IO) {
                        if (target.exists() || !part.renameTo(target)) throw TransferError("文件保存失败，请检查存储空间")
                        val editor = files.prefs.edit().putString(task.id, song.title)
                            .putString(task.id + ":artist", song.artist)
                            .putString(task.id + ":sourceHash", BatchSources.fingerprint(task.url))
                        task.batch?.let { group ->
                            editor.putString(task.id + ":collection", group.name)
                                .putString(task.id + ":group", group.id)
                                .putString(task.id + ":tags", org.json.JSONObject(group.label.tags).toString())
                                .putString(task.id + ":artwork", group.label.tags["art"])
                                .putString(task.id + ":catalogId", group.label.catalogId)
                                .putInt(task.id + ":number", group.number)
                        }
                        editor.apply()
                    }
                    files.added(song)
                    val remaining = tasks - task
                    if (!save(remaining)) tasks = remaining
                }
                scope.launch(start = CoroutineStart.UNDISPATCHED) {
                    finishing++
                    try {
                        files.exports.process(song, manual = false)
                        files.refreshSpace()
                    } finally {
                        finishing--
                        recheck()
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                serial.withLock {
                    if (task !in tasks) return@withLock
                    val error = (e as? TransferError)?.message ?: "下载中断，请检查网络或可用空间"
                    canResume = e is IOException && e !is SSLException && (e !is TransferError || e.retryable)
                    val low = error.startsWith("存储空间不足")
                    if (low) message = error
                    val failed = tasks.map { if (it != task) it else if (low) task.withStatus(paused = true)
                        else task.withStatus(failure = error) }
                    if (!save(failed)) tasks = failed
                }
            } finally {
                state.call = null
                withContext(NonCancellable) {
                    val keep = tasks.any { it.id == task.id && (it.failure == null || canResume) }
                    withContext(Dispatchers.IO) {
                        if (!keep || !File(files.root, part.name + ".etag").exists()) discard(task.id)
                    }
                    files.refreshSpace()
                }
                running.remove(task.id)
                if (scope.isActive) scope.launch { serial.withLock { pump() } }
            }
        }
    }

    private suspend fun transfer(task: DirectTask, part: File, target: File, state: TransferProgress): Song {
        val tag = File(files.root, part.name + ".etag")
        for (attempt in 0..2) {
            state.received = 0
            state.total = -1
            state.speed = 0
            val (offset, etag) = withContext(Dispatchers.IO) {
                part.length() to tag.takeIf { it.isFile }?.readText()
            }
            val request = Request.Builder().url(task.url).header("Accept-Encoding", "identity")
            if (offset > 0 && etag != null) request.header("Range", "bytes=$offset-").header("If-Range", etag)
            val current = client.newCall(request.build())
            state.call = current
            try {
                return withContext(Dispatchers.IO) {
                    var sampleTime = System.nanoTime()
                    var sampleBytes = offset
                    current.execute().use { response ->
                        if (response.code == 416 && offset > 0) {
                            discard(task.id)
                            throw TransferError("重新开始下载", true)
                        }
                        if (response.code == 200) {
                            discard(task.id)
                            sampleBytes = 0
                            response.header("ETag")?.takeIf { it.length in 2..512 &&
                                it.startsWith('"') && it.endsWith('"') }?.let { tag.writeText(it) }
                        }
                        saveAudio(response, part, if (etag == null) 0 else offset) { n, length ->
                            if (current.isCanceled()) throw IOException()
                            val now = System.nanoTime()
                            val elapsed = now - sampleTime
                            val rate = if (elapsed >= 400_000_000L) {
                                val bytesPerSecond = ((n - sampleBytes) * 1_000_000_000L) / elapsed
                                sampleTime = now
                                sampleBytes = n
                                bytesPerSecond
                            } else null
                            scope.launch {
                                if (state.call === current) {
                                    state.received = n
                                    state.total = length
                                    if (rate != null) state.speed = rate
                                }
                            }
                        }
                    }
                    files.inspect(part, target, task.title, task.batch?.label?.artist?.ifBlank { null }, task.batch?.label?.tags?.get("art"))
                }
            } catch (e: IOException) {
                currentCoroutineContext().ensureActive()
                if (attempt == 2 || e is SSLException || (e is TransferError && !e.retryable)) throw e
                state.call = null
                if (e is TransferError && e.resetPartial) withContext(Dispatchers.IO) { discard(task.id) }
                state.retryIn = if (attempt == 0) 2 else 5
                while (state.retryIn > 0) {
                    delay(1000)
                    state.retryIn--
                }
            }
        }
        error("No attempts")
    }
}
