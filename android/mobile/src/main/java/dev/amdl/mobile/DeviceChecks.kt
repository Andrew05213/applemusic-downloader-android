package dev.amdl.mobile

import android.app.ActivityManager
import android.app.NotificationManager
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.os.Process
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File

internal enum class NetworkState(val label: String) {
    OFFLINE("未连接网络"), PORTAL("需完成网络认证"), UNVERIFIED("互联网未验证"),
    METERED("已联网 · 计费网络"), ONLINE("已联网 · 非计费网络"), UNKNOWN("无法读取网络状态")
}

internal enum class StorageState(val label: String) {
    READY("读写正常"), LOW("空间不足"), FAILED("读写失败"), CLEANUP("测试文件清理失败")
}

internal enum class GrantState(val label: String) {
    DEFAULT("应用内"), UNLINKED("未关联"), MISSING("需重新授权"),
    GRANTED("授权有效"), UNKNOWN("无法核对授权")
}

internal enum class TransferAlerts(val label: String) {
    UNKNOWN("无法读取"), DISABLED("应用通知已关闭"), BLOCKED("下载通知渠道已关闭"),
    NOT_CREATED("首次下载时创建渠道"), ENABLED("已允许")
}

internal fun transferAlerts(enabled: Boolean, importance: Int?): TransferAlerts = when {
    !enabled -> TransferAlerts.DISABLED
    importance == null -> TransferAlerts.NOT_CREATED
    importance == 0 -> TransferAlerts.BLOCKED
    else -> TransferAlerts.ENABLED
}

internal data class DeviceFacts(
    val api: Int,
    val abi: String,
    val is64Bit: Boolean,
    val fixture: Boolean,
    val catalogConfigured: Boolean,
    val network: NetworkState,
    val powerSave: Boolean?,
    val restricted: Boolean?,
    val available: Long,
    val storage: StorageState,
    val output: GrantState,
    val library: GrantState,
    val pageBytes: Long = 0,
    val lowRam: Boolean? = null,
    val memoryClass: Int = 0,
    val alerts: TransferAlerts = TransferAlerts.UNKNOWN,
    val exit: ExitSummary = ExitSummary.UNSUPPORTED
) {
    val pageSize get() = if (pageBytes in 1024L..65536L && pageBytes % 1024L == 0L)
        "${pageBytes / 1024} KiB" else "未知"
    val memory get() = (if (memoryClass > 0) "$memoryClass MiB" else "未知") +
        when (lowRam) { true -> " · 低内存设备"; false -> " · 标准设备"; null -> "" }
    val architecture get() = when (abi) {
        "arm64-v8a", "armeabi-v7a", "x86_64", "x86", "riscv64" -> abi
        else -> "未知架构"
    } + if (is64Bit) " · 64 位进程" else " · 32 位进程"
    val build get() = if (fixture) "离线测试版" else "开发预览版"
    val catalog get() = if (catalogConfigured && !fixture) "已配置 · 未联网验证" else "未配置目录服务"
    val background get() = when {
        api < 28 -> "系统未提供此检查"
        restricted == null -> "无法读取"
        restricted -> "系统已限制后台活动"
        else -> "未检测到系统限制"
    }
    val battery get() = when (powerSave) { true -> "已开启"; false -> "未开启"; null -> "无法读取" }
    val space get() = if (available < 0) "无法读取" else bytesLabel(available)
}

internal data class QueueSummary(val ready: Boolean, val running: Int, val parallel: Int,
    val pending: Int, val paused: Int, val failed: Int, val quality: AudioQuality,
    val scan: ScanStats = ScanStats()) {
    val label get() = if (!ready) "未就绪" else "运行 $running / $parallel · 未完成 $pending"
    companion object {
        fun from(queue: DownloadQueue) = QueueSummary(queue.ready, queue.runningCount, queue.concurrency,
            queue.tasks.size, queue.tasks.count { it.paused }, queue.tasks.count { it.failure != null },
            queue.files.exports.settings.quality, queue.files.stats)
    }
}

// Only render fixed labels, build constants and counters. Never serialize the underlying models.
internal fun diagnosticText(device: DeviceFacts, account: AccountStatus, queue: QueueSummary,
    manual: Map<DeviceTrial, TrialResult>): String = listOf(
    "AMDL Android ${BuildConfig.VERSION_NAME} · ${device.build}",
    "系统 API ${device.api} · ${device.architecture}",
    "最近一次主进程退出  ${device.exit.label}",
    "内存页  ${device.pageSize} · 应用堆上限  ${device.memory}",
    "下载通知  ${device.alerts.label}",
    "音频索引  命中 ${queue.scan.cached} · 检查 ${queue.scan.inspected} · 跳过 ${queue.scan.skipped} · ${queue.scan.elapsedMs} ms",
    "网络  ${device.network.label}",
    "省电模式  ${device.battery}",
    "后台限制  ${device.background}",
    "账号状态  ${account.phase.label}",
    "订阅  ${account.subscription}",
    "公开歌单  ${device.catalog}",
    "应用目录  ${device.storage.label}",
    "可用空间  ${device.space}",
    "导出目录  ${device.output.label}",
    "音源库  ${device.library.label}",
    "下载队列  ${queue.label}",
    "暂停 ${queue.paused} · 失败 ${queue.failed} · 输出 ${queue.quality.label}",
    "真机手测（手动记录）  ${manualSummary(manual)}",
    manual.entries.joinToString(" · ") { (trial, result) -> "${trial.label} ${result.label}" }
).plus(device.suggestions()).joinToString("\n")

internal object DeviceChecks {
    private fun network(context: Context): NetworkState {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return NetworkState.UNKNOWN
        val network = manager.activeNetwork ?: return NetworkState.OFFLINE
        val caps = manager.getNetworkCapabilities(network) ?: return NetworkState.UNKNOWN
        return when {
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL) -> NetworkState.PORTAL
            !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) -> NetworkState.UNVERIFIED
            manager.isActiveNetworkMetered -> NetworkState.METERED
            else -> NetworkState.ONLINE
        }
    }

    internal fun storage(root: File, available: Long): StorageState {
        if (!root.isDirectory || available < 0) return StorageState.FAILED
        if (available < 8L * 1024 * 1024 + 1) return StorageState.LOW
        val probe = try { File.createTempFile("amdl-check-", ".tmp", root) }
                    catch (_: Exception) { return StorageState.FAILED }
        val cleaned: Boolean
        val result = try {
            probe.outputStream().use { it.write(42) }
            if (probe.inputStream().use { it.read() } == 42) StorageState.READY else StorageState.FAILED
        } catch (_: Exception) {
            StorageState.FAILED
        } finally {
            cleaned = runCatching { probe.delete() }.getOrDefault(false)
        }
        return if (cleaned) result else StorageState.CLEANUP
    }

    // A persisted grant does not prove the document still exists. Do not open a cloud
    // provider or create test files in a user's chosen export directory during a local check.
    internal fun grant(selected: Boolean, tree: Boolean, read: Boolean, write: Boolean): GrantState = when {
        !selected -> if (tree) GrantState.DEFAULT else GrantState.UNLINKED
        !read || (tree && !write) -> GrantState.MISSING
        else -> GrantState.GRANTED
    }

    suspend fun scan(context: Context, root: File, tree: String?, library: Uri?): DeviceFacts = withContext(Dispatchers.IO) {
        val grants = runCatching { context.contentResolver.persistedUriPermissions }.getOrNull()
        fun access(uri: Uri?, directory: Boolean): GrantState {
            if (uri != null && grants == null) return GrantState.UNKNOWN
            val match = grants?.firstOrNull { it.uri == uri }
            return grant(uri != null, directory, match?.isReadPermission == true, match?.isWritePermission == true)
        }
        val available = runCatching { root.usableSpace }.getOrDefault(-1L)
        val manager = runCatching { context.getSystemService(ActivityManager::class.java) }.getOrNull()
        val alerts = runCatching {
            val notifications = requireNotNull(context.getSystemService(NotificationManager::class.java))
            transferAlerts(notifications.areNotificationsEnabled(),
                notifications.getNotificationChannel(TRANSFER_CHANNEL)?.importance)
        }.getOrDefault(TransferAlerts.UNKNOWN)
        ensureActive()
        DeviceFacts(Build.VERSION.SDK_INT, Build.SUPPORTED_ABIS.firstOrNull().orEmpty(), Process.is64Bit(),
            BuildConfig.M3_FIXTURE, BuildConfig.TOKEN_SERVICE_URL.isNotBlank(),
            runCatching { network(context) }.getOrDefault(NetworkState.UNKNOWN),
            runCatching { context.getSystemService(PowerManager::class.java)?.isPowerSaveMode }.getOrNull(),
            if (Build.VERSION.SDK_INT >= 28) runCatching {
                context.getSystemService(ActivityManager::class.java)?.isBackgroundRestricted
            }.getOrNull() else null, available, storage(root, available),
            access(tree?.let(Uri::parse), true), access(library, false),
            runCatching { android.system.Os.sysconf(android.system.OsConstants._SC_PAGESIZE) }.getOrDefault(0L),
            runCatching { manager?.isLowRamDevice }.getOrNull(),
            runCatching { manager?.memoryClass ?: 0 }.getOrDefault(0), alerts, previousExit(context, manager))
    }
}
