package dev.amdl.mobile

import androidx.compose.foundation.lazy.*
import androidx.compose.ui.text.style.TextOverflow
import java.util.Locale
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import dev.amdl.wrapper.lite.WrapperLiteRuntime

private fun bytesLabel(bytes: Long): String = when {
    bytes >= 1073741824 -> String.format(Locale.ROOT, "%.1f GiB", bytes / 1073741824.0)
    bytes >= 1048576 -> String.format(Locale.ROOT, "%.1f MiB", bytes / 1048576.0)
    else -> "${(bytes + 1023) / 1024} KiB"
}

internal fun LazyListScope.downloadPanel(model: Downloads, audio: Playback, lib: Library,
    play: (List<Song>, Int) -> Unit, navigate: (Int) -> Unit, export: (String) -> Unit) {
    val queue = model.direct
    val files = queue.files
    val completed = files.completed
    item("input") {
        val focus = LocalFocusManager.current
        LaunchedEffect(queue) { files.refreshSpace() }
        Column(Modifier.fillMaxWidth().padding(horizontal = Grid.current.margin)) {
            if (queue.ready) Text("已下载 ${completed.size} 首 · ${bytesLabel(files.sizes.values.sum())}　可用 ${bytesLabel(files.available)}",
                fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(bottom = 8.dp))
            Text("仅限有权保存的音频，每个文件最大 512 MiB。按顺序下载，卸载前请导出。", color = LocalContentColor.current.copy(.65f))
            OutlinedTextField(model.address, { model.address = it.take(4096) },
                Modifier.fillMaxWidth().padding(vertical = 10.dp), label = { Text("HTTPS 音频直链") }, singleLine = true)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Button({ focus.clearFocus(); model.start() },
                    enabled = model.ready && !model.wrapperBusy && model.address.isNotBlank()) { Text("加入队列") }
                TextButton({ navigate(4) }) { Text("搜索 Apple Music") }
            }
            if (queue.message.isNotBlank()) Text(queue.message, color = MaterialTheme.colorScheme.error)
            if (model.message.isNotBlank()) Text(model.message, Modifier.padding(vertical = 10.dp))
            if (queue.tasks.isNotEmpty()) Text("下载队列 · ${queue.tasks.size}", Modifier.padding(top = 12.dp),
                fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
        }
    }
    items(queue.tasks, key = { it.id }) { task ->
        val active = queue.activeId == task.id
        Row(Modifier.fillMaxWidth().padding(Grid.current.margin, 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(task.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium)
                val status = when {
                    task.failure != null -> task.failure
                    !active -> "等待下载"
                    queue.retryIn > 0 -> "下载中断，${queue.retryIn} 秒后重试"
                    queue.total > 0 -> "${bytesLabel(queue.received)} / ${bytesLabel(queue.total)}"
                    else -> "正在下载 · ${bytesLabel(queue.received)}"
                }
                Text(status, style = MaterialTheme.typography.bodySmall,
                    color = if (task.failure == null) LocalContentColor.current.copy(.65f) else MaterialTheme.colorScheme.error)
                if (active && task.failure == null && queue.retryIn == 0) {
                    if (queue.total > 0) LinearProgressIndicator(progress = {
                        (queue.received.toFloat() / queue.total).coerceIn(0f, 1f)
                    }, modifier = Modifier.fillMaxWidth())
                    else LinearProgressIndicator(Modifier.fillMaxWidth())
                }
            }
            if (task.failure != null) TextButton({ queue.retry(task.id) }, enabled = !model.wrapperBusy) { Text("重试") }
            TextButton({ queue.remove(task.id) }) { Text(if (active) "取消下载" else "移除") }
        }
    }
    item("other") {
        val focus = LocalFocusManager.current
        val wrapperReady = WrapperLiteRuntime.ready
        Column(Modifier.fillMaxWidth().padding(horizontal = Grid.current.margin)) {
            HorizontalDivider(Modifier.padding(vertical = 8.dp))
            if (model.wrapperBusy) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Text("已接收 ${bytesLabel(model.received)}")
                TextButton(model::cancel) { Text("取消下载") }
            }
            Text("Wrapper Lite 整曲", fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
            Text(if (wrapperReady) "可输入 Apple Music 数字歌曲 ID 下载整曲；也可在搜索或榜单的歌曲右侧点下载图标。"
                else "请先到「资料库 → Apple Music 账号」登录 Wrapper Lite。",
                Modifier.padding(vertical = 6.dp), color = LocalContentColor.current.copy(.65f))
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(model.wrapperId, { model.wrapperId = it.filter { c -> c in '0'..'9' }.take(20) },
                    Modifier.weight(1f), enabled = !model.busy && wrapperReady,
                    label = { Text("Apple Music 歌曲 ID") }, singleLine = true)
                Spacer(Modifier.width(8.dp))
                Button({ focus.clearFocus(); model.startWrapperById() },
                    enabled = model.ready && wrapperReady && !model.busy && model.wrapperId.isNotBlank()) { Text("下载整曲") }
            }
            if (completed.isNotEmpty()) Text("已下载", Modifier.padding(vertical = 14.dp), fontSize = 20.sp)
        }
    }
    itemsIndexed(completed, key = { _, song -> song.id }) { index, song ->
        Box(Modifier.padding(horizontal = Grid.current.margin)) {
            var confirm by remember { mutableStateOf(false) }
            Row(Modifier.fillMaxWidth().clickable { play(completed, index) }.padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Cover(song, Modifier.size(45.dp))
                Column(Modifier.weight(1f).padding(horizontal = 8.dp)) {
                    Title(song)
                    files.sizes[song.id]?.let { Text(bytesLabel(it), style = MaterialTheme.typography.bodySmall) }
                }
                Action(Icons.Rounded.SaveAlt, "导出文件") {
                    model.exportId = song.id
                    export(song.title.replace('/', '_') + (song.suffix?.let { ".$it" } ?: ""))
                }
                Action(Icons.Rounded.DeleteOutline, "删除文件") { confirm = true }
            }
            if (confirm) AlertDialog(onDismissRequest = { confirm = false },
                title = { Text("删除已下载的音频？") }, text = { Text(song.title + " 将从应用资料库中删除，已导出的副本不受影响。") },
                confirmButton = { TextButton({
                    model.remove(song) {
                        if (audio.queue.any { it.id == song.id }) audio.clear()
                        lib.forget(song)
                    }
                    confirm = false
                }) { Text("删除") } }, dismissButton = { TextButton({ confirm = false }) { Text("取消") } })
        }
    }
}
