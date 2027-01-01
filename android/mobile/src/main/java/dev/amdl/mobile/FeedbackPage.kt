package dev.amdl.mobile

import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

@Composable
private fun <T> FeedbackChoice(title: String, selected: T, options: List<T>, label: (T) -> String, pick: (T) -> Unit) {
    var opened by remember { mutableStateOf(false) }
    Box {
        Row(Modifier.fillMaxWidth().clickable { opened = true }.heightIn(min = 50.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f))
            Text(label(selected), Modifier.weight(1.3f, fill = false), color = MaterialTheme.colorScheme.primary)
            Icon(Icons.Rounded.ExpandMore, null)
        }
        DropdownMenu(opened, { opened = false }) {
            options.forEach { option ->
                DropdownMenuItem({ Text(label(option)) }, { pick(option); opened = false })
            }
        }
    }
}

@Composable
internal fun FeedbackEntry(downloads: Downloads, checks: DeviceChecklist, issue: () -> Unit) {
    var shown by rememberSaveable { mutableStateOf(false) }
    SettingRow(Icons.Rounded.BugReport, "反馈问题", click = { shown = true })
    if (!shown) return
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var area by rememberSaveable { mutableStateOf(FeedbackArea.HOME) }
    var symptom by rememberSaveable { mutableStateOf(Symptom.ERROR) }
    var frequency by rememberSaveable { mutableStateOf(Frequency.ONCE) }
    var attach by rememberSaveable { mutableStateOf(false) }
    var preview by rememberSaveable { mutableStateOf(false) }
    var report by rememberSaveable { mutableStateOf("") }
    var facts by remember { mutableStateOf<DeviceFacts?>(null) }
    var failed by remember { mutableStateOf(false) }
    fun toast(text: String) = Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
    LaunchedEffect(attach, preview) {
        if (!attach || preview) return@LaunchedEffect
        failed = false
        val files = downloads.direct.files
        facts = tryCheck { DeviceChecks.scan(context, files.root, files.exports.settings.tree, downloads.shares.document) }
        failed = facts == null
    }
    fun back() {
        if (preview) { preview = false; report = "" } else shown = false
    }
    AlertDialog(onDismissRequest = ::back, title = { Text(if (preview) "反馈预览" else "问题反馈") },
        text = {
            key(preview) {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    if (!preview) {
                        FeedbackChoice("位置", area, FeedbackArea.entries, { it.label }) { area = it }
                        FeedbackChoice("现象", symptom, Symptom.entries, { it.label }) { symptom = it }
                        FeedbackChoice("频率", frequency, Frequency.entries, { it.label }) { frequency = it }
                        HorizontalDivider()
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text("附设备摘要", Modifier.weight(1f))
                            Switch(attach, { attach = it; facts = null; failed = false },
                                Modifier.semantics { contentDescription = "切换设备摘要" })
                        }
                        Text("摘要含系统、运行状态和手测结果，不含账号、链接、文件名或日志。", style = MaterialTheme.typography.bodySmall)
                        if (attach && facts == null) {
                            if (failed) Text("读取失败，请关闭摘要或重新开启重试。", color = MaterialTheme.colorScheme.error)
                            else LinearProgressIndicator(Modifier.fillMaxWidth())
                        }
                        TextButton(issue) { Text("打开 GitHub Issues") }
                    } else {
                        Text(report, Modifier.fillMaxWidth().background(rose.copy(.07f), RoundedCornerShape(14.dp))
                            .padding(12.dp), style = MaterialTheme.typography.bodyMedium)
                    }
                    Text("请在发送前补充复现步骤，删去私人信息。应用不会自动提交。", Modifier.padding(top = 8.dp),
                        style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium)
                }
            }
        }, dismissButton = { TextButton(::back) { Text(if (preview) "修改" else "取消") } },
        confirmButton = {
            if (!preview) TextButton({
                report = feedbackText(area, symptom, frequency, if (attach) facts else null, checks.results)
                preview = true
            }, enabled = !attach || facts != null) { Text("预览反馈") }
            else Row {
                TextButton({
                    runCatching { clipboard.setText(AnnotatedString(report)) }
                        .onSuccess { toast("已复制反馈模板") }.onFailure { toast("复制失败，请尝试分享") }
                }) { Text("复制") }
                TextButton({
                    val intent = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, report)
                    runCatching { context.startActivity(Intent.createChooser(intent, "分享反馈模板")) }
                        .onFailure { toast("无法分享，请复制模板") }
                }) { Text("分享") }
            }
        })
}
