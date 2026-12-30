package dev.amdl.wrapper.lite

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.amdl.mobile.Prompt
import java.io.File
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

/** App-process IPC facade for the isolated Wrapper Lite engine process. */
internal object WrapperLiteRuntime {
    private data class DownloadResult(val error: String?)
    private class Pending<T>(val id: Long) {
        val deferred = CompletableDeferred<T>()
    }

    internal val lock = Any()
    private val requestIds = AtomicLong(1)
    internal var app: Application? = null
    @Volatile internal var service: Messenger? = null
    internal var binding: Binding? = null
    internal var connecting: CompletableDeferred<Boolean>? = null
    private var probed = false

    var supported by mutableStateOf(false)
        private set
    var ready by mutableStateOf(false)
        private set
    var message by mutableStateOf<String?>(null)
        private set
    var baseUrl by mutableStateOf<String?>(null)
        private set
    private var capability: String? = null

    private var helloPending: Pending<Boolean>? = null
    private var loginPending: Pending<Int>? = null
    private var startPending: Pending<Int>? = null
    private var stopPending: Pending<Boolean>? = null
    private var wipePending: Pending<Boolean>? = null
    private var downloadPending: Pending<DownloadResult>? = null
    private var onPrompt: ((Prompt) -> Unit)? = null
    private var loginOwner = 0L
    private var activeAnswerRequestId = 0L
    var onAnswerRejected: (() -> Unit)? = null

    // Service callbacks and account observers run on the main thread.
    private val lossObservers = mutableSetOf<() -> Unit>()
    fun observeLoss(observer: () -> Unit): () -> Unit {
        lossObservers.add(observer)
        return { lossObservers.remove(observer) }
    }

    private val replies by lazy { Messenger(ReplyHandler()) }

    private class ReplyHandler : Handler(Looper.getMainLooper()) {
        override fun handleMessage(msg: Message) {
            val reqId = msg.data?.getLong("reqId", -1L) ?: -1L
            when (msg.what) {
                WrapperLiteIpc.RSP_HELLO -> {
                    val pending = helloPending
                    if (pending != null && pending.id == reqId) {
                        helloPending = null
                        val ok = msg.arg1 == 1
                        supported = ok
                        probed = true
                        if (!ok) message = "Wrapper Lite 运行时不可用：需要带合法 Apple 原生库的本机引擎构建"
                        pending.deferred.complete(ok)
                    }
                }
                WrapperLiteIpc.RSP_PROMPT -> {
                    val frame = msg.data?.getByteArray("frame") ?: return
                    val pending = loginPending
                    if (pending == null || pending.id != reqId) {
                        frame.fill(0)
                        return
                    }
                    val prompt = WrapperLiteFrames.decodePrompt(frame)
                    if (prompt == null) {
                        send(WrapperLiteIpc.CMD_CANCEL) { putLong("owner", loginOwner) }
                    } else {
                        val handler = onPrompt
                        if (handler == null) {
                            send(WrapperLiteIpc.CMD_CANCEL) { putLong("owner", loginOwner) }
                        } else {
                            handler(prompt)
                        }
                    }
                }
                WrapperLiteIpc.RSP_LOGIN_DONE -> {
                    val pending = loginPending
                    if (pending != null && pending.id == reqId) {
                        loginPending = null
                        pending.deferred.complete(msg.data?.getInt("status") ?: 4)
                    }
                }
                WrapperLiteIpc.RSP_ANSWER -> {
                    if (activeAnswerRequestId == reqId) {
                        activeAnswerRequestId = 0
                        if (msg.arg1 != 0) runCatching { onAnswerRejected?.invoke() }
                    }
                }
                WrapperLiteIpc.RSP_START_DONE -> {
                    val pending = startPending
                    if (pending != null && pending.id == reqId) {
                        startPending = null
                        pending.deferred.complete(msg.arg1)
                    }
                }
                WrapperLiteIpc.RSP_STOP_DONE -> {
                    val pending = stopPending
                    if (pending != null && pending.id == reqId) {
                        stopPending = null
                        pending.deferred.complete(true)
                    }
                }
                WrapperLiteIpc.RSP_WIPE_DONE -> {
                    val pending = wipePending
                    if (pending != null && pending.id == reqId) {
                        wipePending = null
                        pending.deferred.complete(msg.arg1 == 1)
                    }
                }
                WrapperLiteIpc.RSP_DOWNLOAD_DONE -> {
                    val pending = downloadPending
                    if (pending != null && pending.id == reqId) {
                        downloadPending = null
                        pending.deferred.complete(DownloadResult(msg.data?.getString("error")))
                    }
                }
            }
        }
    }

    private fun failPendingLocked() {
        helloPending?.let { pending ->
            helloPending = null
            pending.deferred.complete(false)
        }
        loginPending?.let { pending ->
            loginPending = null
            pending.deferred.complete(4)
        }
        startPending?.let { pending ->
            startPending = null
            pending.deferred.complete(4)
        }
        stopPending?.let { pending ->
            stopPending = null
            pending.deferred.complete(false)
        }
        wipePending?.let { pending ->
            wipePending = null
            pending.deferred.complete(false)
        }
        downloadPending?.let { pending ->
            downloadPending = null
            pending.deferred.complete(DownloadResult("engine_disconnected"))
        }
        activeAnswerRequestId = 0
    }

    internal fun lost(connection: Binding) {
        synchronized(lock) {
            if (binding !== connection) return
            binding = null
            service = null
            connecting?.let { pending ->
                connecting = null
                pending.complete(false)
            }
            probed = false
            supported = false
            markAuthenticated(false)
            failPendingLocked()
        }
        lossObservers.toList().forEach { it() }
    }

    internal class Binding(val deferred: CompletableDeferred<Boolean>) : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            var accepted = false
            synchronized(WrapperLiteRuntime.lock) {
                if (WrapperLiteRuntime.binding === this && binder != null) {
                    WrapperLiteRuntime.service = Messenger(binder)
                    WrapperLiteRuntime.connecting = null
                    accepted = true
                }
            }
            if (accepted) {
                deferred.complete(true)
            } else if (binder == null) {
                deferred.complete(false)
                WrapperLiteRuntime.lost(this)
            } else {
                // This bind attempt already timed out or was replaced.
                deferred.complete(false)
                runCatching { WrapperLiteRuntime.app?.unbindService(this) }
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) = WrapperLiteRuntime.lost(this)
        override fun onBindingDied(name: ComponentName?) = WrapperLiteRuntime.lost(this)
        override fun onNullBinding(name: ComponentName?) {
            deferred.complete(false)
            WrapperLiteRuntime.lost(this)
        }
    }

    fun initialize(application: Application) {
        app = application
    }

    private suspend fun connect(): Boolean {
        val application = app ?: return false
        var wait: CompletableDeferred<Boolean>? = null
        var created: Binding? = null
        synchronized(lock) {
            if (service != null) return true
            val existing = connecting
            if (existing != null) {
                wait = existing
            } else {
                val fresh = CompletableDeferred<Boolean>()
                val candidate = Binding(fresh)
                connecting = fresh
                binding = candidate
                wait = fresh
                created = candidate
            }
        }
        val pending = wait ?: return false
        val freshBinding = created
        if (freshBinding != null) {
            val bound = runCatching {
                application.bindService(
                    Intent(application, WrapperLiteService::class.java), freshBinding, Context.BIND_AUTO_CREATE
                )
            }.getOrDefault(false)
            if (!bound) {
                synchronized(lock) {
                    if (connecting === pending) connecting = null
                    if (binding === freshBinding) binding = null
                }
                pending.complete(false)
                return false
            }
        }
        val ok = withTimeoutOrNull(5_000) { pending.await() } ?: false
        if (!ok) {
            synchronized(lock) {
                if (connecting === pending) {
                    connecting = null
                    binding?.let { old -> runCatching { app?.unbindService(old) } }
                    binding = null
                }
            }
        }
        return ok
    }

    private fun send(what: Int, requestId: Long = -1L, build: Bundle.() -> Unit = {}): Boolean {
        val target = service ?: return false
        val message = Message.obtain(null, what)
        message.replyTo = replies
        message.data = Bundle().apply {
            if (requestId >= 0) putLong("reqId", requestId)
            build()
        }
        return runCatching { target.send(message) }.isSuccess
    }

    suspend fun probe(): Boolean {
        if (!connect()) {
            supported = false
            message = "无法连接 Wrapper Lite 引擎进程"
            return false
        }
        if (probed) return supported
        val pending = Pending<Boolean>(requestIds.getAndIncrement())
        helloPending = pending
        if (!send(WrapperLiteIpc.CMD_HELLO, pending.id)) {
            if (helloPending === pending) helloPending = null
            return false
        }
        val result = withTimeoutOrNull(3_000) { pending.deferred.await() }
        if (result == null && helloPending === pending) helloPending = null
        return result ?: false
    }

    suspend fun login(baseDir: String, caBundle: String, dns: String, owner: Long,
                      prompt: (Prompt) -> Unit): Int {
        if (!probe()) return 0
        if (ready) stopEngine()
        message = null
        onPrompt = prompt
        loginOwner = owner
        activeAnswerRequestId = 0
        val pending = Pending<Int>(requestIds.getAndIncrement())
        loginPending = pending
        val sent = send(WrapperLiteIpc.CMD_LOGIN, pending.id) {
            putLong("owner", owner)
            putString("baseDir", baseDir)
            putString("caBundle", caBundle)
            putString("dns", dns)
        }
        if (!sent) {
            if (loginPending === pending) loginPending = null
            onPrompt = null
            loginOwner = 0
            activeAnswerRequestId = 0
            return 0
        }
        val status = withTimeoutOrNull(240_000) { pending.deferred.await() } ?: 6
        if (status == 6 && loginPending === pending) {
            loginPending = null
            send(WrapperLiteIpc.CMD_CANCEL) { putLong("owner", owner) }
        }
        if (loginPending === pending) loginPending = null
        onPrompt = null
        loginOwner = 0
        activeAnswerRequestId = 0
        return status
    }

    fun respond(owner: Long, prompt: Prompt, button: Long, values: Map<Long, String>): Int {
        val entries = values.entries.toList()
        if (entries.size > 16) return 3
        val ids = LongArray(entries.size) { entries[it].key }
        val raw = Array(entries.size) { entries[it].value.encodeToByteArray() }
        var payload: ByteArray? = null
        try {
            val lengths = IntArray(entries.size) { raw[it].size }
            if (lengths.any { it > 4096 }) return 3
            val bytes = ByteArray(lengths.sum())
            payload = bytes
            var offset = 0
            raw.forEachIndexed { index, value ->
                value.copyInto(bytes, offset)
                offset += value.size
            }
            val answerId = requestIds.getAndIncrement()
            activeAnswerRequestId = answerId
            val sent = send(WrapperLiteIpc.CMD_ANSWER, answerId) {
                putLong("owner", owner)
                putLong("attempt", prompt.attempt)
                putLong("request", prompt.request)
                putLong("button", button)
                putLongArray("ids", ids)
                putIntArray("lengths", lengths)
                putByteArray("payload", bytes)
            }
            if (!sent) {
                if (activeAnswerRequestId == answerId) activeAnswerRequestId = 0
                return 1
            }
            return 0
        } finally {
            raw.forEach { it.fill(0) }
            payload?.fill(0)
        }
    }

    fun cancel(owner: Long) {
        send(WrapperLiteIpc.CMD_CANCEL) { putLong("owner", owner) }
    }

    suspend fun startEngine(port: Int, capability: String, baseDir: String, caBundle: String,
                            dns: String): Int {
        if (!connect()) return 4
        val pending = Pending<Int>(requestIds.getAndIncrement())
        startPending = pending
        val sent = send(WrapperLiteIpc.CMD_START, pending.id) {
            putInt("port", port)
            putString("capability", capability)
            putString("baseDir", baseDir)
            putString("caBundle", caBundle)
            putString("dns", dns)
        }
        if (!sent) {
            if (startPending === pending) startPending = null
            return 4
        }
        val code = withTimeoutOrNull(15_000) { pending.deferred.await() } ?: 4
        if (startPending === pending) startPending = null
        if (code == 0) {
            baseUrl = "http://127.0.0.1:$port"
            this.capability = capability
        } else {
            message = "Wrapper Lite 引擎启动失败（$code）"
        }
        return code
    }

    suspend fun stopEngine(): Boolean {
        markAuthenticated(false)
        if (service == null) return true
        val pending = Pending<Boolean>(requestIds.getAndIncrement())
        stopPending = pending
        val sent = send(WrapperLiteIpc.CMD_STOP, pending.id)
        val ok = if (!sent) {
            if (stopPending === pending) stopPending = null
            false
        } else {
            val result = withTimeoutOrNull(10_000) { pending.deferred.await() } ?: false
            if (stopPending === pending) stopPending = null
            result
        }
        return ok
    }

    suspend fun wipe(baseDir: String): Boolean {
        if (!connect()) {
            val cleaned = wipeLocalEngineData(baseDir)
            disconnect()
            return cleaned
        }
        val pending = Pending<Boolean>(requestIds.getAndIncrement())
        wipePending = pending
        val sent = send(WrapperLiteIpc.CMD_WIPE, pending.id) { putString("baseDir", baseDir) }
        val ok = if (!sent) {
            if (wipePending === pending) wipePending = null
            false
        } else {
            val result = withTimeoutOrNull(5_000) { pending.deferred.await() } ?: false
            if (wipePending === pending) wipePending = null
            result
        }
        disconnect()
        return ok
    }

    private fun wipeLocalEngineData(baseDir: String): Boolean {
        val application = app ?: return false
        val root = runCatching { application.noBackupFilesDir.canonicalFile }.getOrNull() ?: return false
        val target = runCatching { File(baseDir).canonicalFile }.getOrNull() ?: return false
        if (target.parentFile != root || target.name != "wrapper-lite") return false
        return !target.exists() || target.deleteRecursively()
    }

    suspend fun download(adamId: String, outPath: String): String? {
        val base = baseUrl
        val cap = capability
        if (!ready || base == null || cap == null || !connect()) return "engine_unavailable"
        val pending = Pending<DownloadResult>(requestIds.getAndIncrement())
        downloadPending = pending
        val sent = send(WrapperLiteIpc.CMD_DOWNLOAD, pending.id) {
            putString("baseUrl", base)
            putString("capability", cap)
            putString("adamId", adamId)
            putString("outPath", outPath)
        }
        if (!sent) {
            if (downloadPending === pending) downloadPending = null
            return "engine_unavailable"
        }
        val result = withTimeoutOrNull(30 * 60 * 1000L) { pending.deferred.await() }
        if (downloadPending === pending) downloadPending = null
        if (result == null) {
            send(WrapperLiteIpc.CMD_CANCEL_DOWNLOAD)
            return "download_timeout"
        }
        return result.error
    }

    fun cancelDownload() {
        send(WrapperLiteIpc.CMD_CANCEL_DOWNLOAD)
    }

    fun markAuthenticated(value: Boolean) {
        ready = value
        if (!value) {
            baseUrl = null
            capability = null
        }
    }

    fun disconnect() {
        val connection: ServiceConnection?
        synchronized(lock) {
            connection = binding
            binding = null
            service = null
            connecting?.let { pending ->
                connecting = null
                pending.complete(false)
            }
            failPendingLocked()
            probed = false
            supported = false
            markAuthenticated(false)
        }
        if (connection != null) runCatching { app?.unbindService(connection) }
    }
}
