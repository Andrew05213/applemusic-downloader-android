package dev.amdl.mobile

import android.app.*
import android.content.Intent
import android.net.*
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collectLatest

internal class NetworkGate(private val app: Application, private val queue: DownloadQueue) {
    private val cm = requireNotNull(app.getSystemService(ConnectivityManager::class.java))
    private val main = android.os.Handler(app.mainLooper)
    private var starting = false

    init {
        cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) = update()
            override fun onLost(network: Network) = update()
            private fun update() { main.post { queue.recheck() } }
        })
    }

    fun allowed(wifi: Boolean): Boolean {
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            (!wifi || caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI))
    }

    fun stopped() { starting = false }

    fun keepAlive(pending: Boolean) {
        if (!pending) starting = false
        if (!pending || starting) return
        try {
            app.startForegroundService(Intent(app, TransferService::class.java))
            starting = true
        } catch (_: IllegalStateException) {
            queue.serviceWarning = "系统限制后台服务，返回应用后重试"
        }
    }
}

class TransferService : Service() {
    private val scope = MainScope()
    private val queue by lazy { DownloadQueue.get(application) }
    private val channel = "transfers"
    private val id = 1200

    override fun onBind(intent: Intent?) = null

    override fun onCreate() {
        super.onCreate()
        val manager = requireNotNull(getSystemService(NotificationManager::class.java))
        manager.createNotificationChannel(NotificationChannel(channel, "音乐下载", NotificationManager.IMPORTANCE_LOW))
        startForeground(id, notice("正在准备下载", -1))
        queue.serviceWarning = ""
        scope.launch {
            snapshotFlow {
                val pending = queue.tasks.filter { !it.paused && it.failure == null }
                val first = pending.firstNotNullOfOrNull { queue.progress(it.id) }
                val percent = if (first != null && first.total > 0)
                    (first.received * 100 / first.total).toInt() else -1
                Triple(queue.ready && !queue.hasPending, queue.waiting.ifBlank {
                    if (pending.isEmpty() && queue.finishing > 0) "正在转换或导出 ${queue.finishing} 首" else
                    "正在传输 ${queue.runningCount} 首 · 待完成 ${pending.size} 首"
                }, percent)
            }.collectLatest { (done, text, percent) ->
                if (done) {
                    if (queue.tasks.any { it.paused }) {
                        manager.notify(id, notice("已暂停 · 可继续下载", -1))
                        delay(30000)
                    }
                    if (!queue.hasPending) stopSelf()
                } else manager.notify(id, notice(text, percent))
            }
        }
    }

    private fun notice(summary: String, percent: Int): Notification {
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val builder = Notification.Builder(this, channel)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("AMDL · 下载队列").setContentText(summary)
            .setOnlyAlertOnce(true).setOngoing(true)
            .setProgress(100, percent.coerceAtLeast(0), percent < 0)
            .setContentIntent(PendingIntent.getActivity(this, id, Intent(this, MusicActivity::class.java), flags))
        for ((index, action) in listOf(QueueAction.PAUSE, QueueAction.RESUME, QueueAction.REMOVE).withIndex()) {
            val intent = Intent(this, TransferService::class.java).setAction(action.name)
            builder.addAction(Notification.Action.Builder(null, if (index == 2) "取消进行中" else action.label,
                PendingIntent.getService(this, index, intent, flags)).build())
        }
        return builder.build()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        QueueAction.entries.firstOrNull { it.name == intent?.action }?.let { action ->
            val ids = queue.tasks.filter { it.failure == null && (action != QueueAction.REMOVE || !it.paused) }
            queue.manage(ids.map { it.id }.toSet(), action)
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        queue.manage(queue.tasks.map { it.id }.toSet(), QueueAction.PAUSE)
        stopSelf()
    }

    override fun onDestroy() {
        queue.serviceStopped()
        scope.cancel()
        super.onDestroy()
    }
}
