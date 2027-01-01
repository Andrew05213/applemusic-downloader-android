package dev.amdl.mobile

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun OutputPreferences(exports: AudioExports) {
    var open by rememberSaveable { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().clickable { open = true }.heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Rounded.Tune, null, Modifier.size(26.dp), tint = rose)
        Text("下载偏好", Modifier.padding(horizontal = 12.dp), fontWeight = FontWeight.Medium)
        Text(exports.settings.quality.label, Modifier.weight(1f),
            style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
            color = LocalContentColor.current.copy(.7f))
        Icon(Icons.Rounded.ChevronRight, null)
    }
    if (!open) return
    val current = exports.settings
    var quality by rememberSaveable { mutableStateOf(current.quality) }
    var pattern by rememberSaveable { mutableStateOf(current.pattern) }
    var folder by rememberSaveable { mutableStateOf(current.folder) }
    var conflict by rememberSaveable { mutableStateOf(current.conflict) }
    var advanced by rememberSaveable { mutableStateOf(false) }
    var tree by rememberSaveable { mutableStateOf(current.tree) }
    var error by remember { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) {
        if (it != null) { tree = it.toString(); error = "" }
    }
    val draft = OutputSettings(quality, pattern.trim(), tree, folder.trim(), conflict)
    val valid = OutputNaming.valid(draft.pattern)
    val folderValid = OutputNaming.validFolder(folder)
    AlertDialog(onDismissRequest = { if (!saving) open = false }, title = { Text("下载偏好") },
        containerColor = MaterialTheme.colorScheme.background,
        text = {
            Column(Modifier.fillMaxWidth()) {
                Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = rose.copy(.14f), selectedLabelColor = rose)
                    FilterChip(!advanced, { advanced = false }, { Text("导出格式") }, colors = colors)
                    FilterChip(advanced, { advanced = true }, { Text("文件夹与重名") }, colors = colors)
                }
                key(advanced) {
                    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (advanced) {
                            var policies by remember { mutableStateOf(false) }
                            Box {
                                Row(Modifier.fillMaxWidth().clickable { policies = true }.heightIn(min = 48.dp),
                                    verticalAlignment = Alignment.CenterVertically) {
                                    Text("已有文件", Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
                                    Text(conflict.label, color = rose)
                                    Icon(Icons.Rounded.ExpandMore, null)
                                }
                                DropdownMenu(policies, { policies = false }) {
                                    for (policy in ConflictPolicy.entries) DropdownMenuItem(text = { Text(policy.label) },
                                        trailingIcon = { if (policy == conflict) Icon(Icons.Rounded.Check, null, tint = rose) },
                                        onClick = { conflict = policy; policies = false })
                                }
                            }
                            Text(when (conflict) {
                                ConflictPolicy.NUMBER -> "重名时追加 (2)、(3)…"
                                ConflictPolicy.SKIP -> "重名时保留原文件，跳过导出。"
                                ConflictPolicy.REPORT -> "保留原文件，在已下载列表提示冲突。"
                                ConflictPolicy.REPLACE -> "将替换同名音频。目录不支持安全替换时停止导出。"
                            }, color = if (conflict == ConflictPolicy.REPLACE) MaterialTheme.colorScheme.error
                                else LocalContentColor.current, style = MaterialTheme.typography.bodyMedium)
                            HorizontalDivider()
                            OutlinedTextField(folder, { folder = it }, Modifier.fillMaxWidth(),
                                label = { Text("文件夹名称模板") }, placeholder = { Text("留空直接保存到所选目录") },
                                singleLine = true, isError = !folderValid, shape = RoundedCornerShape(14.dp))
                            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                for (field in OutputNaming.folderFields) AssistChip({ folder += "{$field}" }, { Text("{$field}") })
                            }
                            Text(when {
                                !folderValid -> "仅支持单层名称，最多 256 字节。请检查字段和路径符号。"
                                !valid -> "请先检查文件名模板"
                                else -> "示例  " + OutputNaming.preview(draft)
                            }, style = MaterialTheme.typography.bodySmall, color = if (folderValid && valid)
                                LocalContentColor.current else MaterialTheme.colorScheme.error)
                            Disclosure("模板说明") {
                                Text("仅在授权目录中创建子文件夹。留空则直接保存，已有文件不移动。")
                                Text("{id} 代表本机下载编号。")
                            }
                            if (tree == null) TextButton({ advanced = false }) { Text("前往选择保存目录") }
                        } else {
                            var menu by remember { mutableStateOf(false) }
                            Box {
                                Row(Modifier.fillMaxWidth().clickable { menu = true }.heightIn(min = 48.dp),
                                    verticalAlignment = Alignment.CenterVertically) {
                                    Text("默认导出格式", Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
                                    Text(quality.label, color = rose)
                                    Icon(Icons.Rounded.ExpandMore, null)
                                }
                                DropdownMenu(menu, { menu = false }) {
                                    for (q in AudioQuality.entries) DropdownMenuItem(text = { Text(q.label) },
                                        trailingIcon = { if (quality == q) Icon(Icons.Rounded.Check, null, tint = rose) },
                                        onClick = { quality = q; menu = false })
                                }
                            }
                            if (quality != AudioQuality.SOURCE) Text(when (quality) {
                                AudioQuality.ALAC, AudioQuality.FLAC -> "需要 16 或 24 位无损音源，保留原采样率和声道。"
                                else -> "有损转换不会提升原始音质。"
                            }, style = MaterialTheme.typography.bodySmall)
                            HorizontalDivider()
                            OutlinedTextField(pattern, { pattern = it }, Modifier.fillMaxWidth(),
                                label = { Text("文件名模板") }, singleLine = true, isError = !valid, shape = RoundedCornerShape(14.dp))
                            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                for (field in OutputNaming.fields) AssistChip({ pattern += "{$field}" }, { Text("{$field}") })
                            }
                            Text(if (valid) "示例  " + OutputNaming.preview(draft.copy(folder = ""))
                                else "请检查字段和长度，不要填写路径或扩展名。", style = MaterialTheme.typography.bodySmall,
                                color = if (valid) LocalContentColor.current else MaterialTheme.colorScheme.error)
                            HorizontalDivider()
                            Text("保存目录", fontWeight = FontWeight.SemiBold)
                            Text(when (tree) {
                                null -> "应用内，导出时选择位置"
                                current.tree -> exports.directoryName
                                else -> Uri.parse(tree).lastPathSegment?.substringAfter(':') ?: "已选择文件夹"
                            }, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Row {
                                TextButton({ picker.launch(tree?.let(Uri::parse) ?: android.provider.DocumentsContract.buildDocumentUri(
                                    "com.android.externalstorage.documents", "primary:Download")) }) { Text("选择文件夹") }
                                if (tree != null) TextButton({ tree = null }) { Text("改为应用内") }
                            }
                            Disclosure("导出说明") {
                                Text("适用于新完成的直链任务和手动导出，不改变整曲下载或在线播放的源音质。")
                                Text("选择文件夹后自动另存副本，原文件保留。")
                            }
                        }
                        TextButton({
                            folder = ""
                            conflict = ConflictPolicy.NUMBER
                            quality = AudioQuality.SOURCE
                            pattern = DEFAULT_PATTERN
                            tree = null
                            error = ""
                        }, enabled = !saving) { Text("恢复默认") }
                        if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        },
        dismissButton = { TextButton({ open = false }, enabled = !saving) { Text("取消") } },
        confirmButton = {
            TextButton({
                saving = true
                scope.launch {
                    try {
                        exports.configure(draft)
                        open = false
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        error = "保存失败，请重新选择可写的文件夹"
                    } finally { saving = false }
                }
            }, enabled = valid && folderValid && !saving) { Text(if (saving) "正在保存…" else "保存设置") }
        })
}
