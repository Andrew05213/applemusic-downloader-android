package dev.amdl.mobile

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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

@Composable
fun DownloadPanel(model: Downloads, audio: Playback, lib: Library, play: (List<Song>, Int) -> Unit, navigate: (Int) -> Unit) {
    val focus = LocalFocusManager.current
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("audio/*")) {
        if (it != null) model.export(it) else model.exportId = null
    }
    val wrapperReady = WrapperLiteRuntime.ready
    Column(Modifier.fillMaxWidth().padding(horizontal = Grid.current.margin)) {
        Text("仅限有权保存的音频直链，最大 512 MiB。文件保存在应用内，卸载前请导出。", color = LocalContentColor.current.copy(.65f))
        OutlinedTextField(model.address, { model.address = it.take(4096) }, Modifier.fillMaxWidth().padding(vertical = 12.dp),
            enabled = !model.busy, label = { Text("HTTPS 音频直链") }, singleLine = true)
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (model.busy) TextButton(model::cancel) { Text("取消下载") }
            else Button({ focus.clearFocus(); model.start() }, enabled = model.ready && model.address.isNotBlank()) { Text("开始下载") }
            TextButton({ navigate(4) }) { Text("搜索 Apple Music") }
        }
        if (model.busy) {
            if (model.wrapperBusy) LinearProgressIndicator(Modifier.fillMaxWidth())
            else if (model.total > 0) LinearProgressIndicator(progress = { (model.received.toFloat() / model.total).coerceIn(0f,1f) }, modifier = Modifier.fillMaxWidth())
            else LinearProgressIndicator(Modifier.fillMaxWidth())
            Text((if (model.wrapperBusy) "正在下载并解密整曲… 已接收 " else "已接收 ") + "${model.received / 1024} KiB")
        }
        if (model.message.isNotBlank()) Text(model.message, Modifier.padding(vertical = 10.dp))
        HorizontalDivider(Modifier.padding(vertical = 8.dp))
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
        if (model.completed.isNotEmpty()) Text("已下载", Modifier.padding(vertical = 14.dp), fontSize = 20.sp)
        model.completed.forEachIndexed { index, song ->
            key(song.id) {
                var confirm by remember { mutableStateOf(false) }
                Row(Modifier.fillMaxWidth().clickable { play(model.completed, index) }.padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Cover(song, Modifier.size(45.dp))
                    Column(Modifier.weight(1f).padding(horizontal = 8.dp)) { Title(song) }
                    Action(Icons.Rounded.SaveAlt, "导出文件") {
                        model.exportId = song.id
                        export.launch(song.title.replace('/', '_') + (song.suffix?.let { ".$it" } ?: ""))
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
}
