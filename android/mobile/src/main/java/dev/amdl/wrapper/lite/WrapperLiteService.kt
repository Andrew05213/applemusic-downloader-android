package dev.amdl.wrapper.lite

import android.app.Service
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Message
import android.os.Messenger
import android.os.Process
import java.io.File
import java.util.concurrent.Executors

/** Dedicated :engine process. A native failure here must not take down the UI process. */
class WrapperLiteService : Service() {
    private val worker = Executors.newSingleThreadExecutor { task ->
        Thread(task, "wrapper-lite-worker").apply { isDaemon = true }
    }
    private lateinit var thread: HandlerThread
    private lateinit var handler: Handler
    private lateinit var messenger: Messenger
    private val ready: Boolean get() = WrapperLiteNative.ready
    private var loginRunning = false
    private var owner = 0L
    private var reply: Messenger? = null

    override fun onCreate() {
        super.onCreate()
        thread = HandlerThread("wrapper-lite-control").also { it.start() }
        handler = Handler(thread.looper)
        messenger = Messenger(Handler(thread.looper, object : Handler.Callback {
            override fun handleMessage(msg: Message): Boolean {
                dispatch(msg)
                return true
            }
        }))
    }

    override fun onBind(intent: Intent?): IBinder = messenger.binder

    override fun onDestroy() {
        loginRunning = false
        handler.removeCallbacksAndMessages(null)
        if (ready) {
            runCatching { WrapperLiteNative.cancelDownload() }
            // Never join the native service thread on the main thread.
            Thread({
                if (ready) runCatching { WrapperLiteNative.stop() }
            }, "wrapper-lite-native-stop").apply {
                isDaemon = true
                start()
            }
        }
        worker.shutdownNow()
        thread.quitSafely()
        super.onDestroy()
    }

    private fun send(what: Int, reqId: Long = -1L, arg1: Int = 0, configure: (Bundle.() -> Unit)? = null) {
        val target = reply ?: return
        val message = Message.obtain(null, what)
        message.arg1 = arg1
        message.data = Bundle().apply {
            if (reqId >= 0) putLong("reqId", reqId)
            configure?.invoke(this)
        }
        runCatching { target.send(message) }
    }

    private fun dispatch(msg: Message) {
        if (msg.replyTo != null) reply = msg.replyTo
        val reqId = msg.data?.getLong("reqId", -1L) ?: -1L
        when (msg.what) {
            WrapperLiteIpc.CMD_HELLO -> send(WrapperLiteIpc.RSP_HELLO, reqId, arg1 = if (ready) 1 else 0)
            WrapperLiteIpc.CMD_LOGIN -> startLogin(msg, reqId)
            WrapperLiteIpc.CMD_ANSWER -> answer(msg, reqId)
            WrapperLiteIpc.CMD_CANCEL -> if (ready) WrapperLiteNative.cancel(msg.data?.getLong("owner") ?: 0L)
            WrapperLiteIpc.CMD_START -> startEngine(msg, reqId)
            WrapperLiteIpc.CMD_STOP -> stopEngine(msg, reqId)
            WrapperLiteIpc.CMD_WIPE -> wipe(msg, reqId)
            WrapperLiteIpc.CMD_DOWNLOAD -> download(msg, reqId)
            WrapperLiteIpc.CMD_CANCEL_DOWNLOAD -> if (ready) WrapperLiteNative.cancelDownload()
        }
    }

    private fun startLogin(msg: Message, reqId: Long) {
        val data = msg.data
        val incoming = msg.replyTo
        val loginOwner = data?.getLong("owner") ?: 0L
        val baseDir = data?.getString("baseDir")
        val caBundle = data?.getString("caBundle")
        val dns = data?.getString("dns") ?: ""
        if (incoming == null || loginOwner <= 0 || baseDir.isNullOrEmpty() || caBundle.isNullOrEmpty() ||
            !ready || loginRunning) {
            reply = incoming ?: reply
            send(WrapperLiteIpc.RSP_LOGIN_DONE, reqId) { putInt("status", 0) }
            return
        }
        reply = incoming
        owner = loginOwner
        loginRunning = true
        val poll = object : Runnable {
            override fun run() {
                if (!loginRunning) return
                val frame = runCatching { WrapperLiteNative.poll(owner) }.getOrNull()
                if (frame != null) {
                    send(WrapperLiteIpc.RSP_PROMPT, reqId) { putByteArray("frame", frame) }
                }
                if (loginRunning) handler.postDelayed(this, 50)
            }
        }
        handler.post(poll)
        worker.execute {
            val result = runCatching {
                WrapperLiteNative.nativeLogin(loginOwner, baseDir, caBundle, dns)
            }.getOrElse { ByteArray(4).also { it[3] = 4.toByte() } }
            val status = WrapperLiteFrames.firstStatus(result)
            handler.post {
                loginRunning = false
                handler.removeCallbacks(poll)
                send(WrapperLiteIpc.RSP_LOGIN_DONE, reqId) { putInt("status", status) }
            }
        }
    }

    private fun answer(msg: Message, reqId: Long) {
        val data = msg.data
        val ids = data?.getLongArray("ids") ?: LongArray(0)
        val lengths = data?.getIntArray("lengths") ?: IntArray(0)
        val payload = data?.getByteArray("payload") ?: ByteArray(0)
        var values: Array<ByteArray>? = null
        var code = 3
        try {
            if (ready && ids.size == lengths.size && ids.size <= 16 &&
                lengths.all { it in 0..4096 } && lengths.sum() == payload.size) {
                var offset = 0
                val entries = Array(ids.size) { i ->
                    val size = lengths[i]
                    payload.copyOfRange(offset, offset + size).also { offset += size }
                }
                values = entries
                code = WrapperLiteNative.answer(
                    data?.getLong("owner") ?: 0L,
                    data?.getLong("attempt") ?: 0L,
                    data?.getLong("request") ?: 0L,
                    data?.getLong("button") ?: 0L,
                    ids, entries
                )
            }
        } catch (_: Throwable) {
            code = 3
        } finally {
            values?.forEach { it.fill(0) }
            payload.fill(0)
        }
        send(WrapperLiteIpc.RSP_ANSWER, reqId, arg1 = code)
    }

    private fun startEngine(msg: Message, reqId: Long) {
        val data = msg.data
        val port = data?.getInt("port") ?: 0
        val capability = data?.getString("capability") ?: ""
        val baseDir = data?.getString("baseDir") ?: ""
        val caBundle = data?.getString("caBundle") ?: ""
        val dns = data?.getString("dns") ?: ""
        reply = msg.replyTo ?: reply
        if (!ready) {
            send(WrapperLiteIpc.RSP_START_DONE, reqId, arg1 = 4)
            return
        }
        worker.execute {
            val code = runCatching {
                WrapperLiteNative.start(baseDir, caBundle, dns, port, capability)
            }.getOrDefault(4)
            send(WrapperLiteIpc.RSP_START_DONE, reqId, arg1 = code)
        }
    }

    private fun stopEngine(msg: Message, reqId: Long) {
        reply = msg.replyTo ?: reply
        worker.execute {
            if (ready) runCatching { WrapperLiteNative.stop() }
            send(WrapperLiteIpc.RSP_STOP_DONE, reqId)
        }
    }

    private fun wipe(msg: Message, reqId: Long) {
        reply = msg.replyTo ?: reply
        val requested = File(msg.data?.getString("baseDir") ?: "")
        worker.execute {
            val root = noBackupFilesDir.canonicalFile
            val target = runCatching { requested.canonicalFile }.getOrNull()
            val ok = target != null && target.parentFile == root && target.name == "wrapper-lite" &&
                (!target.exists() || target.deleteRecursively())
            send(WrapperLiteIpc.RSP_WIPE_DONE, reqId, arg1 = if (ok) 1 else 0)
            if (!ok) return@execute
            // This thread is independent of Service/Handler lifecycle. Unbinding the
            // service must not cancel the process exit that clears native memory.
            Thread({
                runCatching { Thread.sleep(350) }
                Process.killProcess(Process.myPid())
            }, "wrapper-lite-exit").apply {
                isDaemon = false
                start()
            }
        }
    }

    private fun download(msg: Message, reqId: Long) {
        val data = msg.data
        val baseUrl = data?.getString("baseUrl") ?: ""
        val capability = data?.getString("capability") ?: ""
        val adamId = data?.getString("adamId") ?: ""
        val outPath = data?.getString("outPath") ?: ""
        reply = msg.replyTo ?: reply
        if (!ready) {
            send(WrapperLiteIpc.RSP_DOWNLOAD_DONE, reqId) { putString("error", "engine_unavailable") }
            return
        }
        worker.execute {
            val error = runCatching { WrapperLiteNative.download(baseUrl, capability, adamId, outPath) }
                .getOrElse { "download_bridge_failed" }
            send(WrapperLiteIpc.RSP_DOWNLOAD_DONE, reqId) { putString("error", error) }
        }
    }
}
