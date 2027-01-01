package dev.amdl.mobile

import androidx.activity.compose.BackHandler
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.FactCheck
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

private fun Context.openDeviceSettings(alerts: TransferAlerts? = null) {
    val app = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))
    val target = when (alerts) {
        null -> app
        TransferAlerts.BLOCKED -> Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, packageName).putExtra(Settings.EXTRA_CHANNEL_ID, TRANSFER_CHANNEL)
        else -> Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
    }
    if (runCatching { startActivity(target) }.isFailure && runCatching { startActivity(app) }.isFailure) {
        android.widget.Toast.makeText(this, "请在系统设置中查看应用详情", android.widget.Toast.LENGTH_LONG).show()
    }
}

@Composable
internal fun DeviceCheckPage(downloads: Downloads, account: AccountController, checks: DeviceChecklist, card: Color, background: Color,
    close: () -> Unit, showAccount: () -> Unit, showDownloads: () -> Unit) {
    var manual by rememberSaveable { mutableStateOf(false) }
    BackHandler(onBack = close)
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val queue = downloads.direct
    val output = queue.files.exports.settings.tree
    val library = downloads.shares.document
    val status = account.status()
    var facts by remember { mutableStateOf<DeviceFacts?>(null) }
    var failed by remember { mutableStateOf(false) }
    var updated by remember { mutableStateOf("") }
    var refresh by remember { mutableIntStateOf(0) }
    val scroll = rememberScrollState()
    if (manual) {
        ManualChecks(checks, card, background) { manual = false }
        return
    }
    LifecycleResumeEffect(refresh, output, library, queue.ready) {
        val job = scope.launch {
            failed = false
            val current = tryCheck { DeviceChecks.scan(context, queue.files.root, output, library) }
            if (current == null) {
                failed = true
            } else {
                facts = current
                updated = DateFormat.getTimeInstance(DateFormat.MEDIUM).format(Date())
            }
        }
        onPauseOrDispose { job.cancel() }
    }

    Column(Modifier.fillMaxSize().background(background).background(Brush.verticalGradient(
        listOf(rose.copy(.14f), Color.Transparent), endY = 760f)).safeDrawingPadding(),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.widthIn(max = 660.dp).fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Action(Icons.Rounded.ChevronLeft, "返回设置", 30, rose, close)
            Text("设备自检", Modifier.weight(1f), fontWeight = FontWeight.Bold,
                style = MaterialTheme.typography.titleLarge)
            TextButton({ refresh++ }, enabled = facts != null || failed) {
                Icon(Icons.Rounded.Refresh, null, Modifier.size(18.dp))
                Text("重新检查", Modifier.padding(start = 5.dp))
            }
        }
        val info = facts
        if (failed) Text(if (info == null) "自检未完成，请点「重新检查」。" else "刷新失败，仍显示上次自检结果。",
            Modifier.padding(12.dp), color = MaterialTheme.colorScheme.error)
        if (info == null) {
            if (!failed) LinearProgressIndicator(Modifier.fillMaxWidth())
            return@Column
        }
        Column(Modifier.widthIn(max = 660.dp).fillMaxWidth().weight(1f).verticalScroll(scroll)
            .padding(horizontal = Grid.current.margin).padding(bottom = 28.dp)) {
            val summary = QueueSummary.from(queue)
            val local = info.storage == StorageState.READY && queue.ready
            Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(24.dp), color = card) {
                Row(Modifier.padding(18.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(if (local) Icons.Rounded.CheckCircle else Icons.Rounded.ErrorOutline, null,
                        Modifier.size(36.dp), tint = if (local) Color(0xff259c72) else rose)
                    Column(Modifier.weight(1f).padding(start = 12.dp)) {
                        Text(when {
                            info.storage != StorageState.READY -> "请检查应用存储"
                            !queue.ready -> "下载队列未就绪"
                            else -> "本机存储与队列就绪"
                        }, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
                        Text("${info.build} · API ${info.api} · $updated", style = MaterialTheme.typography.bodySmall)
                        Text(info.architecture, style = MaterialTheme.typography.bodySmall)
                        Text("内存页 ${info.pageSize} · 应用堆 ${info.memory}", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            SettingsGroup("真机验证", card) {
                SettingRow(Icons.AutoMirrored.Rounded.FactCheck, "真机手测", manualSummary(checks.results), { manual = true })
            }
            if (info.suggestions().isNotEmpty()) {
                SettingsGroup("排查建议", card) {
                    info.suggestions().forEach { Text(it, Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                        style = MaterialTheme.typography.bodyMedium) }
                }
            }
            SettingsGroup("账号与在线功能", card) {
                SettingRow(Icons.Rounded.AccountCircle, "Apple Music 账号", status.summary, showAccount)
                Text(status.hint, Modifier.padding(start = 52.dp, end = 16.dp, bottom = 10.dp),
                    color = LocalContentColor.current.copy(.65f), style = MaterialTheme.typography.bodySmall)
                SettingRow(Icons.Rounded.Public, "公开歌单与在线封面", info.catalog)
                SettingRow(Icons.Rounded.Wifi, "网络连接", info.network.label)
            }
            SettingsGroup("下载与文件", card) {
                SettingRow(Icons.Rounded.Storage, "应用目录", "${info.storage.label} · 可用 ${info.space}")
                SettingRow(Icons.Rounded.Folder, "导出目录", when (info.output) {
                    GrantState.MISSING -> "需重新授权 · 请在下载偏好中选择文件夹"
                    else -> info.output.label
                }, showDownloads)
                SettingRow(Icons.Rounded.LibraryMusic, "M3U 音源库", when (info.library) {
                    GrantState.MISSING -> "需重新授权 · 请在下载页更换清单"
                    else -> info.library.label
                }, showDownloads)
                SettingRow(Icons.Rounded.FileDownload, "下载队列", summary.label, showDownloads)
            }
            SettingsGroup("后台运行", card) {
                SettingRow(Icons.Rounded.BatterySaver, "省电模式", info.battery)
                SettingRow(Icons.Rounded.Settings, "后台活动", info.background, { context.openDeviceSettings() })
                SettingRow(Icons.Rounded.Notifications, "下载通知", info.alerts.label,
                    { context.openDeviceSettings(info.alerts) })
                val scan = summary.scan
                SettingRow(Icons.Rounded.LibraryMusic, "音频索引",
                    if (queue.ready) "复用 ${scan.cached} · 检查 ${scan.inspected} · 跳过 ${scan.skipped} · ${scan.elapsedMs} ms"
                    else "等待扫描完成")
            }
            SettingsGroup("问题反馈", card) {
                SettingRow(Icons.Rounded.History, "最近一次主进程退出", info.exit.label)
                Diagnostics(downloads, account, checks, if (failed) null else info)
            }
            Text("仅检查本机状态和已保存的文件权限，不访问在线服务或读取音乐。检查通过不代表已验证订阅、文件可用性或后台持续运行。",
                Modifier.padding(12.dp), style = MaterialTheme.typography.bodySmall, color = LocalContentColor.current.copy(.68f))
        }
    }
}
