package dev.amdl.mobile

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.saveable.rememberSaveable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

@Composable
internal fun AboutSettings(model: AppSettings, card: Color, queue: DownloadQueue, account: AccountController) {
    val context = LocalContext.current
    val browser = LocalUriHandler.current
    val clipboard = LocalClipboardManager.current
    fun notice(text: String) = Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
    fun open(path: String) {
        runCatching { browser.openUri(AndroidReleases.PROJECT + path) }
            .onFailure { notice("无法打开链接，请检查浏览器") }
    }
    Column(Modifier.fillMaxWidth().padding(vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(88.dp).background(Brush.linearGradient(listOf(Color(0xffff727b), rose, Color(0xffb5134b))),
            RoundedCornerShape(25.dp)), contentAlignment = Alignment.Center) {
            Icon(Icons.Rounded.MusicNote, null, Modifier.size(60.dp), tint = Color.White)
        }
        Spacer(Modifier.height(14.dp))
        Text("AMDL 音乐", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleLarge)
        Text("Android · ${BuildConfig.VERSION_NAME}" + if (BuildConfig.M3_FIXTURE) " · 离线测试版" else "",
            style = MaterialTheme.typography.bodyMedium, color = LocalContentColor.current.copy(.65f))
    }
    SettingsGroup("版本", card) {
        SettingRow(Icons.Rounded.SystemUpdate, "检查更新", when {
            model.checking -> "正在检查…"
            model.updateStatus.isNotEmpty() -> model.updateStatus
            else -> "仅检查 GitHub 正式版"
        }, if (model.checking) null else model::checkUpdates) {
            if (model.checking) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            else Icon(Icons.Rounded.Refresh, null, tint = rose)
        }
        SettingRow(Icons.AutoMirrored.Rounded.OpenInNew, "查看发布页", click = { open("/releases") })
    }
    SettingsGroup("项目与交流", card) {
        SettingRow(Icons.Rounded.Code, "GitHub 仓库", "Andrew05213 / applemusic-downloader-android", { open("") })
        SettingRow(Icons.Rounded.BugReport, "反馈问题", click = { open("/issues") })
        Diagnostics(queue, account)
        SettingRow(Icons.Rounded.Forum, "交流 QQ 群", "1131277036", {
            clipboard.setText(AnnotatedString("1131277036"))
            notice("已复制 QQ 群号")
        }) { Icon(Icons.Rounded.ContentCopy, "复制群号", Modifier.size(20.dp), tint = rose) }
    }
}

@Composable
private fun Diagnostics(queue: DownloadQueue, account: AccountController) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var report by rememberSaveable { mutableStateOf("") }
    var message by rememberSaveable { mutableStateOf("") }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val text = report
        if (text.isEmpty()) return@rememberLauncherForActivityResult
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    check(uri.scheme == "content")
                    checkNotNull(context.contentResolver.openOutputStream(uri, "wt")).bufferedWriter().use { it.write(text) }
                }
                report = ""
                message = "诊断文件已保存"
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                message = "保存失败，请重新选择位置"
            }
        }
    }
    SettingRow(Icons.Rounded.Description, "导出诊断", if (report.isEmpty()) message else "", {
        message = ""
        // Only predefined build information and aggregate state. Never include logs,
        // account identifiers, track metadata, user-entered URLs or storage paths.
        report = listOf(
            "AMDL Android ${BuildConfig.VERSION_NAME}",
            "系统 API ${android.os.Build.VERSION.SDK_INT}",
            "离线测试版  ${if (BuildConfig.M3_FIXTURE) "是" else "否"}",
            "账号组件  ${if (account.supported) "可用" else "不可用"}",
            "下载队列  ${if (queue.ready) "就绪" else "未就绪"}",
            "正在下载  ${queue.runningCount} / ${queue.concurrency}",
            "输出格式  ${queue.files.exports.settings.quality.label}",
            "可用空间  ${bytesLabel(queue.files.available)}"
        ).joinToString("\n")
    })
    if (report.isNotEmpty()) AlertDialog(onDismissRequest = { report = "" },
        title = { Text("诊断预览") }, text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(report)
                if (message.isNotEmpty()) Text(message, color = MaterialTheme.colorScheme.error)
            }
        }, confirmButton = {
            TextButton({
                runCatching { picker.launch("AMDL-diagnostics.txt") }
                    .onFailure { message = "无法打开系统文件选择器" }
            }) { Text("另存为文本") }
        }, dismissButton = { TextButton({ report = "" }) { Text("取消") } })
}
