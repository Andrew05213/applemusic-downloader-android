package dev.amdl.mobile

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

@Composable
internal fun AccountPage(model: AccountController, downloads: Downloads, close: () -> Unit) {
    val margin = Grid.current.margin
    val playlists = model.playlists
    val songs = model.songs
    val region = model.region
    val status = model.status()
    var confirmClear by remember { mutableStateOf(false) }
    if (confirmClear && model.canClear && !model.busy) {
        AlertDialog(onDismissRequest = { confirmClear = false },
            title = { Text(if (model.signedIn) "退出登录？" else "清除本机账号记录？") },
            text = { Text("清除本机登录记录，下次需重新登录。已下载的音乐和队列会保留。") },
            confirmButton = { TextButton({ confirmClear = false; model.logout() }) { Text("确认清除") } },
            dismissButton = { TextButton({ confirmClear = false }) { Text("取消") } })
    }
    fun back() {
        if (model.shelf == CloudShelf.Tracks) model.browse(CloudShelf.Playlists)
        else { model.leave(); close() }
    }
    BackHandler { back() }
    LaunchedEffect(model) { model.open() }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.safeDrawingPadding()) {
            Row(Modifier.padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Action(Icons.Rounded.ChevronLeft, "返回", 30, rose, ::back)
                Text("Apple Music 账号", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold)
                if (model.canClear && !model.busy) TextButton({ confirmClear = true }) {
                    Text(if (model.signedIn) "退出登录" else "清除本机记录")
                }
            }
            key(model.shelf, model.playlist?.id) {
                LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(margin),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (model.busy || model.fetching) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                    if (model.busy) item { Text(status.phase.label) }
                    model.error?.let { message -> item { Text(message, color = MaterialTheme.colorScheme.error) } }
                    if (!model.signedIn) {
                        if (!model.busy) item {
                            val missing = model.missingAuthorization
                            if (missing != null) {
                                Icon(Icons.Rounded.CloudOff, null, Modifier.size(40.dp), tint = rose)
                                Spacer(Modifier.height(16.dp))
                                Text("暂时无法登录", style = MaterialTheme.typography.titleLarge)
                                Spacer(Modifier.height(8.dp))
                                Text(if (BuildConfig.M3_FIXTURE) "离线测试版不提供账号登录。可继续体验本地播放和文件管理。"
                                    else "本机账号组件未就绪。你仍可使用搜索、试听和本地音乐。",
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                                if (status.canClear) Text("检测到本机记录，当前未登录。")
                                if (!BuildConfig.M3_FIXTURE) TextButton(model::restore) { Text("重新检查账号") }
                            } else {
                                Text(status.summary, style = MaterialTheme.typography.titleMedium)
                                Text("授权后可查看云端歌单与歌曲。此操作不会更改浏览地区。")
                                Spacer(Modifier.height(18.dp))
                                Button(model::login, Modifier.fillMaxWidth()) { Text("前往 Apple Music 授权") }
                            }
                            if (model.canRestore)
                                TextButton(model::restore, Modifier.fillMaxWidth()) { Text("恢复已有会话") }
                        }
                        return@LazyColumn
                    }
                    item {
                        Text(region?.let { "账号地区 · " + it.uppercase() } ?: "已登录 Apple Music",
                            style = MaterialTheme.typography.titleMedium)
                        Text(status.subscription, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Row {
                            if (region == null) TextButton(model::showRegion, enabled = !model.loadingRegion) {
                                Text(when {
                                    model.loadingRegion -> "正在查询地区…"
                                    model.regionFailed -> "地区查询失败，重试"
                                    else -> "查看账号地区"
                                })
                            }
                            TextButton(model::restore) { Text("重新验证账号") }
                        }
                    }
                    item {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            FilterChip(model.shelf != CloudShelf.Songs, { model.browse(CloudShelf.Playlists) }, { Text("歌单") })
                            Spacer(Modifier.width(10.dp))
                            FilterChip(model.shelf == CloudShelf.Songs, { model.browse(CloudShelf.Songs) }, { Text("歌曲") })
                            Spacer(Modifier.weight(1f))
                            Action(Icons.Rounded.Refresh, "刷新云端资料库") {
                                model.browse(model.shelf, model.playlist)
                            }
                        }
                        model.playlist?.let { Text(it.name, style = MaterialTheme.typography.titleLarge) }
                    }
                    if (!model.fetching && model.error == null && playlists.isEmpty() && songs.isEmpty())
                        item { Text("此处还没有内容") }
                    items(playlists) { list ->
                        Row(Modifier.fillMaxWidth().clickable { model.browse(CloudShelf.Tracks, list) }
                            .padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.AutoMirrored.Rounded.QueueMusic, null, tint = rose)
                            Text(list.name, Modifier.weight(1f).padding(horizontal = 12.dp))
                            Icon(Icons.Rounded.ChevronRight, "查看歌单")
                        }
                    }
                    model.playlist?.let { list ->
                        if (songs.isNotEmpty() && !model.fetching) item {
                            TextButton({
                                downloads.batch = BatchDraft(BatchKind.PLAYLIST, list.name,
                                    songs.map { TrackLabel(it.title, it.artist) })
                            }) { Text("批量下载 · ${songs.size} 首") }
                        }
                    }
                    items(songs) { song ->
                        Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                            Text(song.title, fontWeight = FontWeight.SemiBold)
                            Text(listOfNotNull(song.artist, song.album).joinToString(" · "),
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
    model.prompt?.let { AccountDialog(it, model.error, model::respond, model::cancel, model::timeout) }
}
