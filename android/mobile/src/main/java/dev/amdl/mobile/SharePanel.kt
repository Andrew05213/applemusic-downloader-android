package dev.amdl.mobile

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

@Composable
internal fun SourceSettings(shares: ShareDownloads) {
    val picker = rememberLauncherForActivityResult(remember { OpenPlaylist() }, shares::link)
    if (!shares.showLibrary) return
    AlertDialog(
        onDismissRequest = { shares.showLibrary = false },
        icon = { Icon(Icons.Rounded.LibraryMusic, null, tint = rose) },
        title = { Text("关联音源库") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("选择一份包含可保存 HTTPS 整曲直链的 UTF-8 M3U 清单，以后点「下载全部」会重新读取这份文件。")
                Text("用歌曲 ID 命名文件（如 apple-12345.flac），或在链接上一行标注 #EXTINF:-1,艺人 - 歌名。")
                Text("清单最多 2 MiB、10000 条。只保留文件读取权限，解除关联不会删除清单。", style = MaterialTheme.typography.bodySmall)
                if (shares.linked) TextButton({
                    shares.showLibrary = false
                    shares.forget()
                }, enabled = !shares.busy) { Text("解除关联") }
            }
        },
        confirmButton = { TextButton({
            shares.showLibrary = false
            picker.launch(arrayOf("*/*"))
        }, enabled = !shares.busy) { Text(if (shares.linked) "更换清单" else "选择清单") } },
        dismissButton = { TextButton({ shares.showLibrary = false }) { Text("取消") } }
    )
}

@Composable
internal fun SharePanel(model: Downloads, collection: SharedCollection, catalog: (String) -> Unit) {
    val focus = LocalFocusManager.current
    val shares = model.shares
    val input = model.address
    Column(Modifier.padding(top = 12.dp).fillMaxWidth().background(rose.copy(.08f), RoundedCornerShape(18.dp))
        .padding(14.dp, 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(if (collection.kind == BatchKind.ALBUM) Icons.Rounded.Album else Icons.Rounded.LibraryMusic,
                null, Modifier.size(30.dp), tint = rose)
            Column(Modifier.weight(1f).padding(start = 10.dp)) {
                Text("Apple Music ${collection.kind.label}", fontWeight = FontWeight.SemiBold)
                Text(if (shares.linked) "按原曲序匹配 · 跳过已下载" else "先关联 M3U 音源库，再下载整曲",
                    style = MaterialTheme.typography.bodySmall, color = LocalContentColor.current.copy(.72f))
            }
        }
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton({ focus.clearFocus(); catalog(collection.link) }, enabled = !shares.busy) { Text("查看曲目") }
            Spacer(Modifier.weight(1f))
            if (shares.resolving) TextButton(shares::cancel) { Text("取消匹配") }
            else Button({
                focus.clearFocus()
                model.shares.download(collection) { if (model.address == input) model.address = "" }
            }, enabled = model.ready && !model.wrapperBusy && !shares.busy,
                colors = ButtonDefaults.buttonColors(contentColor = Color.White)) {
                Icon(Icons.Rounded.ArrowDownward, null, Modifier.size(18.dp))
                Text("下载全部", Modifier.padding(start = 6.dp))
            }
        }
    }
}
