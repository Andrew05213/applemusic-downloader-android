package dev.amdl.mobile

import androidx.compose.foundation.lazy.*
import androidx.compose.ui.text.style.TextOverflow
import java.util.Locale
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.graphics.*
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

internal fun bytesLabel(bytes: Long): String = when {
    bytes >= 1073741824 -> String.format(Locale.ROOT, "%.1f GiB", bytes / 1073741824.0)
    bytes >= 1048576 -> String.format(Locale.ROOT, "%.1f MiB", bytes / 1048576.0)
    else -> "${(bytes + 1023) / 1024} KiB"
}

internal fun LazyListScope.downloadPanel(model: Downloads, audio: Playback, lib: Library,
    play: (List<Song>, Int) -> Unit, catalog: (String) -> Unit, showAccount: () -> Unit, export: (ExportFile) -> Unit) {
    val queue = model.direct
    val files = queue.files
    val completed = files.completed
    item("input") {
        val focus = LocalFocusManager.current
        LaunchedEffect(queue) { files.refreshSpace() }
        DownloadGroup {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Rounded.Folder, null, tint = rose, modifier = Modifier.size(28.dp))
                Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                    Text("已下载 ${completed.size} 首", fontWeight = FontWeight.SemiBold)
                    Text("占用 ${bytesLabel(files.sizes.values.sum() + files.exports.sizes.values.sum())} · 可用 ${bytesLabel(files.available)}",
                        style = MaterialTheme.typography.bodySmall, color = LocalContentColor.current.copy(.62f))
                }
                DownloadHistory(files, play)
                ParallelMenu(queue)
            }
            OutputPreferences(files.exports)
            HorizontalDivider(Modifier.padding(vertical = 12.dp), color = LocalContentColor.current.copy(.08f))
            val input = model.address.trim()
            val shares = model.shares
            val collection = remember(input) { SharedCollection.parse(input) }
            val share = remember(input) {
                !input.contains('\n') && (input.startsWith("https://music.apple.com/", true) ||
                    input.startsWith("music.apple.com/", true))
            }
            OutlinedTextField(model.address, { model.address = it; shares.clearMessage() }, Modifier.fillMaxWidth(),
                enabled = !shares.busy,
                shape = RoundedCornerShape(16.dp), maxLines = 4,
                placeholder = { Text("粘贴分享链接或音频直链", style = MaterialTheme.typography.bodyMedium) },
                leadingIcon = { Icon(Icons.Rounded.Link, null) },
                colors = OutlinedTextFieldDefaults.colors(unfocusedBorderColor = LocalContentColor.current.copy(.12f)))
            if (collection != null) SharePanel(model, collection, catalog)
            else Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(if (share) "查看 Apple Music 曲目与试听" else "有权保存的 HTTPS 音频\n每行一条，单曲 ≤ 512 MiB",
                    Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = LocalContentColor.current.copy(.62f))
                Button({
                    focus.clearFocus()
                    when {
                        share -> catalog(input)
                        '\n' in input -> model.batch = BatchDraft(initial = input)
                        else -> model.start()
                    }
                }, enabled = share || (model.ready && !model.wrapperBusy && input.isNotEmpty()),
                    colors = ButtonDefaults.buttonColors(contentColor = Color.White)) {
                    Text(if (share) "查看曲目" else "加入队列")
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton({
                    focus.clearFocus()
                    model.batch = BatchDraft(initial = if (share || collection != null) "" else input)
                }, enabled = !shares.busy) {
                    Icon(Icons.Rounded.LibraryMusic, null, Modifier.size(19.dp))
                    Text("批量下载", Modifier.padding(start = 6.dp))
                }
                TextButton({ focus.clearFocus(); shares.showLibrary = true }, enabled = !shares.busy) {
                    Icon(if (shares.linked) Icons.Rounded.CheckCircle else Icons.Rounded.Folder, null, Modifier.size(18.dp))
                    Text(if (shares.linked) "已关联音源库" else "音源库", Modifier.padding(start = 6.dp))
                }
            }
            if (!share && input.isNotEmpty() && !shares.busy) {
                var invalid by remember(input) { mutableStateOf(false) }
                TextButton({
                    val tracks = runCatching { BatchSources.parse(input).tracks.map { it.stream() } }.getOrNull()
                    if (tracks == null) invalid = true
                    else {
                        focus.clearFocus()
                        model.address = ""
                        play(tracks, 0)
                    }
                }) { Text(if (invalid) "请检查音频直链或 M3U" else "在线播放 · 仅限允许缓存的音源") }
            }
            if (queue.waiting.isNotEmpty()) Text(queue.waiting, color = rose)
            if (queue.serviceWarning.isNotEmpty()) Text(queue.serviceWarning)
            if (shares.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (shares.message.isNotBlank()) Text(shares.message, style = MaterialTheme.typography.bodySmall)
            else if (queue.message.isNotBlank()) Text(queue.message, style = MaterialTheme.typography.bodySmall)
            if (model.message.isNotBlank()) Text(model.message, Modifier.padding(top = 8.dp))
        }
    }
    val pending = queue.tasks
    if (pending.isNotEmpty()) item("queue") { QueueControls(model, pending) }
    val groups = pending.filter { it.batch != null }.groupBy { it.batch!!.id }
    items(pending, key = { it.id }) { task ->
        task.batch?.let { group ->
            val members = groups.getValue(group.id)
            if (members.first() === task) QueueControls(model, members, group)
        }
        val state = queue.progress(task.id)
        DownloadGroup {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                val error = task.failure != null
                Icon(when {
                    error -> Icons.Rounded.ErrorOutline
                    task.paused -> Icons.Rounded.Pause
                    state == null -> Icons.Rounded.Schedule
                    else -> Icons.Rounded.ArrowDownward
                }, null, tint = if (error) MaterialTheme.colorScheme.error else rose,
                    modifier = Modifier.size(36.dp).background(rose.copy(.09f), CircleShape).padding(7.dp))
                Column(Modifier.weight(1f).padding(start = 10.dp)) {
                    task.batch?.let {
                        Text("${it.name} · #${it.number}", color = rose, style = MaterialTheme.typography.labelSmall,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Text(task.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium)
                    val status = when {
                        task.failure != null -> task.failure
                        task.paused -> "已暂停"
                        state == null -> "等待下载"
                        state.retryIn > 0 -> "中断，${state.retryIn} 秒后重试"
                        else -> buildString {
                            append(bytesLabel(state.received))
                            if (state.total > 0) append(" / ${bytesLabel(state.total)}")
                            if (state.speed > 0) append(" · ${bytesLabel(state.speed)}/s")
                        }
                    }
                    Text(status, style = MaterialTheme.typography.bodySmall,
                        color = if (error) MaterialTheme.colorScheme.error else LocalContentColor.current.copy(.65f))
                }
                if (error || task.paused) TextButton({ queue.retry(task.id) }, enabled = !model.wrapperBusy) {
                    Text(if (error) "重试" else "继续")
                } else Action(Icons.Rounded.Pause, "暂停下载", 22, rose) { queue.pause(task.id) }
                if (state != null && !task.paused) Action(Icons.Rounded.Close, "取消下载", 22) { queue.remove(task.id) }
                else TextButton({ queue.remove(task.id) }) { Text("移除") }
            }
            if (state != null && !task.paused && task.failure == null && state.retryIn == 0) {
                val bar = Modifier.fillMaxWidth().padding(top = 10.dp)
                if (state.total > 0) LinearProgressIndicator(progress = {
                    (state.received.toFloat() / state.total).coerceIn(0f, 1f)
                }, modifier = bar)
                else LinearProgressIndicator(bar)
            }
        }
    }
    item("other") {
        val focus = LocalFocusManager.current
        val wrapperReady = WrapperLiteRuntime.ready
        if (!wrapperReady && !model.wrapperBusy) {
            DownloadGroup {
                Row(Modifier.fillMaxWidth().clickable { showAccount() }.padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.AccountCircle, null, tint = rose)
                    Text("Apple Music 账号", Modifier.weight(1f).padding(horizontal = 12.dp))
                    Icon(Icons.Rounded.ChevronRight, "查看账号", tint = LocalContentColor.current.copy(.5f))
                }
            }
        } else DownloadGroup {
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
        }
        if (completed.isNotEmpty()) DownloadHeading("已下载")
    }
    itemsIndexed(completed, key = { _, song -> song.id }) { index, song ->
        DownloadGroup {
            var confirm by remember { mutableStateOf(false) }
            Row(Modifier.fillMaxWidth().clickable { play(completed, index) }.padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Cover(song, Modifier.size(45.dp))
                Column(Modifier.weight(1f).padding(horizontal = 8.dp)) {
                    Title(song)
                    val original = files.sizes[song.id] ?: 0L
                    val converted = files.exports.sizes[song.id]
                    Text(bytesLabel(original) + (converted?.let { " + " + bytesLabel(it) } ?: ""),
                        style = MaterialTheme.typography.bodySmall)
                    files.exports.results[song.id]?.let { result ->
                        Text(result.text, style = MaterialTheme.typography.bodySmall,
                            color = if (result.failed) MaterialTheme.colorScheme.error else LocalContentColor.current.copy(.7f))
                    }
                }
                if (model.isExporting(song)) {
                    CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                    Text("处理中", Modifier.padding(start = 8.dp), style = MaterialTheme.typography.bodySmall)
                } else {
                    Action(Icons.Rounded.SaveAlt, "导出文件") { model.requestExport(song, export) }
                    Action(Icons.Rounded.DeleteOutline, "删除文件") { confirm = true }
                }
            }
            if (!model.isExporting(song)) EditTags(files, song)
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

@Composable
private fun QueueControls(model: Downloads, tasks: List<DirectTask>, batch: BatchTrack? = null) {
    val queue = model.direct
    var open by remember(batch?.id) { mutableStateOf(false) }
    var removing by remember(batch?.id) { mutableStateOf(emptySet<String>()) }
    val active = tasks.mapNotNull { queue.progress(it.id) }
    val failed = tasks.count { it.failure != null }
    val paused = tasks.count { it.paused }
    val speed = active.sumOf { if (it.retryIn == 0) it.speed else 0L }
    val title = batch?.let { "${it.kind.label} · ${it.name}" } ?: "下载队列"
    Row(Modifier.fillMaxWidth().padding(horizontal = Grid.current.margin, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("$title · ${tasks.size}", maxLines = 1, overflow = TextOverflow.Ellipsis,
                fontWeight = FontWeight.Bold, fontSize = if (batch == null) Grid.current.sectionSize else 16.sp)
            Text(buildList {
                add("下载中 ${active.size}")
                if (paused > 0) add("暂停 $paused")
                if (failed > 0) add("失败 $failed")
                if (speed > 0) add("${bytesLabel(speed)}/s")
            }.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = LocalContentColor.current.copy(.65f))
        }
        Box {
            TextButton({ open = true }) { Text(if (batch == null) "管理队列" else "管理批次") }
            DropdownMenu(open, { open = false }) {
                for (action in QueueAction.values()) {
                    if (action == QueueAction.FIRST && batch == null) continue
                    val enabled = when (action) {
                        QueueAction.PAUSE -> tasks.size > paused + failed
                        QueueAction.RESUME -> paused > 0 && !model.wrapperBusy
                        QueueAction.RETRY -> failed > 0 && !model.wrapperBusy
                        QueueAction.FIRST -> tasks.any { !it.paused && it.failure == null }
                        QueueAction.REMOVE -> true
                    }
                    DropdownMenuItem(text = { Text(action.label) }, enabled = enabled, onClick = {
                        open = false
                        val ids = tasks.mapTo(mutableSetOf()) { it.id }
                        if (action == QueueAction.REMOVE) removing = ids else queue.manage(ids, action)
                    })
                }
            }
        }
    }
    if (removing.isNotEmpty()) AlertDialog(onDismissRequest = { removing = emptySet() },
        title = { Text("移除 ${removing.size} 个任务？") },
        text = { Text("仅移除「$title」中未完成的任务，已下载文件不受影响。") },
        confirmButton = { TextButton({
            queue.manage(removing, QueueAction.REMOVE)
            removing = emptySet()
        }) { Text("确认移除") } },
        dismissButton = { TextButton({ removing = emptySet() }) { Text("取消") } })
}

@Composable
private fun DownloadHeading(text: String) {
    Text(text, Modifier.padding(Grid.current.margin, 12.dp, Grid.current.margin, 4.dp),
        fontSize = Grid.current.sectionSize, fontWeight = FontWeight.Bold)
}

@Composable
private fun DownloadGroup(content: @Composable ColumnScope.() -> Unit) {
    val dark = MaterialTheme.colorScheme.background.luminance() < .5f
    Column(Modifier.fillMaxWidth().padding(Grid.current.margin, 5.dp)
        .background(if (dark) Color(0xff232325) else Color.White, RoundedCornerShape(22.dp))
        .padding(horizontal = 16.dp, vertical = 12.dp), content = content)
}

@Composable
internal fun ParallelMenu(queue: DownloadQueue) {
    val permission = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) { }
    var open by remember { mutableStateOf(false) }
    Box {
        TextButton({ open = true }) {
            Text("并行 ${queue.concurrency}")
            Icon(Icons.Rounded.ExpandMore, "并行下载数", Modifier.size(18.dp))
        }
        DropdownMenu(open, { open = false }) {
            DropdownMenuItem(text = { Text(if (queue.wifiOnly) "仅 Wi-Fi  ✓" else "仅 Wi-Fi") },
                onClick = { queue.toggleWifi(); open = false })
            if (android.os.Build.VERSION.SDK_INT >= 33)
                DropdownMenuItem(text = { Text("允许下载通知") },
                    onClick = { open = false; permission.launch(android.Manifest.permission.POST_NOTIFICATIONS) })
            for (count in 1..8) DropdownMenuItem(
                text = { Text(if (count == 3) "3 路（默认）" else "$count 路") },
                trailingIcon = { if (queue.concurrency == count) Icon(Icons.Rounded.Check, null, tint = rose) },
                onClick = { queue.changeConcurrency(count); open = false })
        }
    }
}
