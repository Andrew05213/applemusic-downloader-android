package dev.amdl.mobile

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.MediaStore
import android.provider.DocumentsContract
import android.net.Uri
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.DateFormat
import java.util.Date

internal data class DownloadRecord(val id: String, val title: String, val artist: String, val album: String,
    val batch: String, val group: String, val time: Long, val size: Long) {
    companion object {
        fun encode(records: List<DownloadRecord>) = JSONArray().apply {
            records.take(500).forEach {
                put(JSONObject().put("id", it.id).put("title", it.title).put("artist", it.artist)
                    .put("album", it.album).put("batch", it.batch).put("group", it.group)
                    .put("time", it.time).put("size", it.size))
            }
        }.toString()

        fun decode(text: String) = runCatching {
            val rows = JSONArray(text)
            List(minOf(rows.length(), 500)) { index ->
                val row = rows.getJSONObject(index)
                DownloadRecord(row.getString("id"), row.getString("title"), row.getString("artist"),
                    row.getString("album"), row.getString("batch"), row.getString("group"),
                    row.getLong("time"), row.getLong("size"))
            }
        }.getOrDefault(emptyList())
    }
}

internal fun publishMusic(context: Context, file: ExportFile, song: Song): Uri {
    require(Build.VERSION.SDK_INT >= 29)
    val resolver = context.contentResolver
    val row = ContentValues().apply {
        put(MediaStore.Audio.Media.DISPLAY_NAME, file.name)
        put(MediaStore.Audio.Media.MIME_TYPE, file.mime)
        put(MediaStore.Audio.Media.TITLE, song.title)
        put(MediaStore.Audio.Media.ARTIST, song.artist)
        put(MediaStore.Audio.Media.RELATIVE_PATH, "Music/AMDL/")
        put(MediaStore.Audio.Media.IS_PENDING, 1)
    }
    val uri = requireNotNull(resolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, row))
    try {
        requireNotNull(resolver.openOutputStream(uri)).use { out ->
            file.file.inputStream().use { check(it.copyTo(out) == file.file.length()) }
        }
        row.clear()
        row.put(MediaStore.Audio.Media.IS_PENDING, 0)
        check(resolver.update(uri, row, null, null) == 1)
        return uri
    } catch (e: Exception) {
        resolver.delete(uri, null, null)
        throw e
    }
}

internal fun shareMusic(context: Context, file: ExportFile): Intent {
    val root = context.cacheDir.resolve("shared-audio")
    check(root.isDirectory || root.mkdirs())
    root.listFiles()?.filter { it.isFile && it.lastModified() < System.currentTimeMillis() - 86400000L }
        ?.forEach { it.delete() }
    checkSpace(root.usableSpace, file.file.length())
    val copy = File.createTempFile("track-", "." + file.name.substringAfterLast('.'), root)
    try {
        file.file.copyTo(copy, overwrite = true)
        val uri = FileProvider.getUriForFile(context, context.packageName + ".share", copy, file.name)
        return Intent(Intent.ACTION_SEND).setType(file.mime).putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    } catch (e: Exception) {
        copy.delete()
        throw e
    }
}

@Composable
internal fun DownloadHistory(files: DownloadFiles, play: (List<Song>, Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    IconButton({ open = true }) { Icon(Icons.Rounded.History, "下载历史与文件", tint = rose) }
    if (!open) return
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var mode by remember { mutableIntStateOf(0) }
    var filter by remember { mutableStateOf("") }
    var note by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf(false) }
    val completed = remember(files.completed) { files.completed.associateBy { it.id } }
    val songs = files.completed
    val history = files.records
    val groupedFiles by produceState<List<DownloadRecord>?>(null, songs, history) {
        value = null
        value = withContext(Dispatchers.IO) {
            val times = history.associate { it.id to it.time }
            songs.map { song ->
                ensureActive()
                files.record(song, times[song.id] ?: 0L)
            }
        }
    }
    val all = if (mode == 0) history else groupedFiles
    val records = remember(all, mode, filter) {
        all.orEmpty().filter { row -> filter.isEmpty() || row.title.contains(filter, true) ||
            row.artist.contains(filter, true) || row.batch.contains(filter, true) || row.album.contains(filter, true) }
            .groupBy { when (mode) {
                1 -> it.group
                2 -> it.album
                3 -> it.artist
                else -> ""
            } }
    }
    fun output(song: Song, share: Boolean) {
        scope.launch {
            note = "正在准备文件…"
            try {
                val intent = files.exports.useOutput(song) { file ->
                    if (share) shareMusic(context, file) else {
                        publishMusic(context, file, song)
                        null
                    }
                }
                if (intent != null) context.startActivity(Intent.createChooser(intent, "分享音乐"))
                note = if (share) "" else "已添加至系统音乐库 · Music/AMDL"
            } catch (_: Exception) { note = "无法处理文件，请检查音频格式、空间和权限" }
        }
    }
    Dialog({ open = false }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.safeDrawingPadding().padding(horizontal = 16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton({ open = false }) { Icon(Icons.Rounded.ArrowBack, "返回") }
                    Text("下载历史与文件", Modifier.weight(1f), fontWeight = FontWeight.Bold)
                    TextButton({ confirm = true }) { Text("清空历史") }
                }
                OutlinedTextField(filter, { filter = it.take(150) }, Modifier.fillMaxWidth(),
                    placeholder = { Text("搜索歌曲、艺人、专辑或批次") }, singleLine = true, shape = CircleShape)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("历史", "批次", "专辑", "艺人").forEachIndexed { i, name ->
                        FilterChip(mode == i, { mode = i }, label = { Text(name) }, shape = CircleShape)
                    }
                }
                files.exports.settings.tree?.let {
                    TextButton({
                        runCatching {
                            val tree = Uri.parse(it)
                            val folder = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
                            context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(folder, DocumentsContract.Document.MIME_TYPE_DIR)
                                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                        }.onFailure { note = "系统未提供目录浏览器" }
                    }) { Text("打开导出目录 ›") }
                }
                if (note.isNotEmpty()) Text(note)
                if (all == null) LinearProgressIndicator(Modifier.fillMaxWidth())
                else if (records.isEmpty()) Text(if (mode == 0) "没有匹配的历史记录" else "没有匹配的文件")
                LazyColumn {
                    records.forEach { (group, rows) ->
                        if (mode != 0) item {
                            val label = if (mode == 1) rows.first().batch.ifBlank { "单独下载" } else group.ifBlank { "未分类" }
                            Text("$label · ${rows.size} 首", Modifier.padding(vertical = 12.dp), color = rose, fontWeight = FontWeight.Bold)
                        }
                        items(rows) { record ->
                            val song = completed[record.id]
                            val date = if (record.time == 0L) "" else DateFormat.getDateTimeInstance(
                                DateFormat.SHORT, DateFormat.SHORT).format(Date(record.time))
                            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f).clickable(enabled = song != null) {
                                    val available = rows.mapNotNull { completed[it.id] }
                                    open = false
                                    play(available, available.indexOfFirst { it.id == song?.id })
                                }) {
                                    Text(song?.title ?: record.title, fontWeight = FontWeight.SemiBold)
                                    Text("${song?.artist ?: record.artist} · ${bytesLabel(record.size)}", style = MaterialTheme.typography.bodySmall)
                                    Text(date + if (song == null) " · 文件已移除" else "", style = MaterialTheme.typography.bodySmall)
                                }
                                if (song != null && song.id !in files.exports.pending) {
                                    Action(Icons.Rounded.Share, "分享音乐", 21, rose) { output(song, true) }
                                    if (Build.VERSION.SDK_INT >= 29)
                                        Action(Icons.Rounded.LibraryAdd, "添加至系统音乐库", 21, rose) { output(song, false) }
                                }
                            }
                            HorizontalDivider(color = LocalContentColor.current.copy(.08f))
                        }
                    }
                }
            }
        }
        if (confirm) AlertDialog({ confirm = false }, title = { Text("清空下载历史？") },
            text = { Text("保留所有音乐文件和批次信息。") },
            confirmButton = { TextButton({ files.clearRecords(); confirm = false }) { Text("清空") } },
            dismissButton = { TextButton({ confirm = false }) { Text("取消") } })
    }
}
