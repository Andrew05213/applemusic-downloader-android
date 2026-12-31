package dev.amdl.mobile

import android.content.Context
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

internal enum class BatchStep { TRACKS, SOURCES, PREVIEW }

// Keep draft URLs only in memory, including on rotation. Persist only confirmed tasks.
internal class BatchDraft(kind: BatchKind = BatchKind.PLAYLIST, name: String = "",
    val catalog: List<TrackLabel> = emptyList(), val initial: String = "") {
    var step by mutableStateOf(if (catalog.isEmpty()) BatchStep.SOURCES else BatchStep.TRACKS)
    var kind by mutableStateOf(kind)
    var name by mutableStateOf(name.take(120))
    var input by mutableStateOf(initial)
    var preview by mutableStateOf(emptyList<SourceTrack>())
    var chosen by mutableStateOf(catalog.indices.toSet())
    var included by mutableStateOf(emptySet<Int>())
    var paused by mutableStateOf(false)
    var skipCompleted by mutableStateOf(true)
    var busy by mutableStateOf(false)
    var done by mutableStateOf(false)
    var error by mutableStateOf("")

    fun back(close: () -> Unit) {
        if (busy) return
        error = ""
        when {
            step == BatchStep.PREVIEW -> step = BatchStep.SOURCES
            step == BatchStep.SOURCES && catalog.isNotEmpty() -> step = BatchStep.TRACKS
            else -> close()
        }
    }
}

private class OpenPlaylist : ActivityResultContracts.OpenDocument() {
    override fun createIntent(context: Context, input: Array<String>) =
        super.createIntent(context, input).putExtra(DocumentsContract.EXTRA_INITIAL_URI,
            DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:Download"))
}

@Composable
internal fun BatchDialog(model: Downloads, draft: BatchDraft, close: (Boolean) -> Unit) = with(draft) {
    val open = rememberLauncherForActivityResult(remember { OpenPlaylist() }) {
        if (it != null) model.readBatch(this, it)
    }
    LaunchedEffect(done) { if (done) close(true) }
    val back = { back { close(false) } }
    Dialog(onDismissRequest = back, properties = DialogProperties(usePlatformDefaultWidth = false,
        decorFitsSystemWindows = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(rose.copy(.17f),
                Color.Transparent), endY = 740f)).safeDrawingPadding().imePadding().padding(horizontal = 18.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(back, enabled = !busy) { Icon(Icons.Rounded.ChevronLeft, "返回") }
                    Text(when (step) {
                        BatchStep.TRACKS -> "选择曲目"
                        BatchStep.SOURCES -> "批量下载"
                        BatchStep.PREVIEW -> "确认下载"
                    }, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    Text("队列 ${model.direct.tasks.size}/$QUEUE_LIMIT", style = MaterialTheme.typography.bodySmall)
                }
                if (step == BatchStep.SOURCES) {
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                        if (catalog.isEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            for (option in BatchKind.values()) FilterChip(option == kind, { kind = option },
                                label = { Text(option.label) }, enabled = !busy)
                        }
                        BatchName(draft)
                        Text(if (catalog.isEmpty()) "每行一条有权保存的 HTTPS 整曲直链，或导入 UTF-8 M3U 清单。"
                            else "已选 ${chosen.size} 首，请按选曲顺序提供等量的 HTTPS 整曲直链。目录试听不参与下载。",
                            Modifier.padding(vertical = 12.dp), style = MaterialTheme.typography.bodyMedium)
                        OutlinedButton({ open.launch(arrayOf("*/*")) }, Modifier.fillMaxWidth(), enabled = !busy) {
                            Icon(Icons.Rounded.Folder, null)
                            Text("导入 M3U 清单", Modifier.padding(start = 8.dp))
                        }
                        if (input.length > 65536) TextButton({ input = "" }, enabled = !busy) {
                            Text("已粘贴长清单 · 清空")
                        } else OutlinedTextField(input, { input = it; error = "" }, Modifier.fillMaxWidth().padding(top = 10.dp),
                            placeholder = { Text("粘贴音频直链或清单") }, enabled = !busy,
                            minLines = 4, maxLines = 8, shape = RoundedCornerShape(18.dp))
                    }
                } else key(step) {
                    val reviewing = step == BatchStep.PREVIEW
                    val count = if (reviewing) preview.size else catalog.size
                    val selection = if (reviewing) included else chosen
                    fun select(value: Set<Int>) {
                        if (reviewing) included = value else chosen = value
                        error = ""
                    }
                    if (reviewing) BatchName(draft)
                    else Text(name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("已选 ${selection.size} / $count 首", Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
                        val all = selection.size == count
                        TextButton({ select(if (all) emptySet() else (0 until count).toSet()) }, enabled = !busy) {
                            Text(if (all) "清空选择" else "全选")
                        }
                    }
                    Surface(Modifier.weight(1f).fillMaxWidth(), shape = RoundedCornerShape(20.dp),
                        color = MaterialTheme.colorScheme.onSurface.copy(.055f)) {
                        LazyColumn {
                            items(count) { i ->
                                val source = if (reviewing) preview[i] else null
                                val label = source?.label ?: catalog[i]
                                val checked = i in selection
                                Row(Modifier.fillMaxWidth().clickable(enabled = !busy) {
                                    select(if (checked) selection - i else selection + i)
                                }.padding(14.dp, 10.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Text((source?.number ?: i + 1).toString(), Modifier.width(36.dp), color = rose)
                                    Column(Modifier.weight(1f)) {
                                        Text(label.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        val origin = source?.url?.let { url ->
                                            val file = url.pathSegments.last()
                                            if (catalog.isNotEmpty() && file.isNotBlank()) "$file · ${url.host}" else url.host
                                        }
                                        val sub = listOfNotNull(label.artist.takeIf { it.isNotBlank() }, origin)
                                        if (sub.isNotEmpty()) Text(sub.joinToString(" · "), maxLines = 1,
                                            overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall,
                                            color = LocalContentColor.current.copy(.65f))
                                    }
                                    Checkbox(checked, null, enabled = !busy)
                                }
                            }
                        }
                    }
                    if (reviewing) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        FilterChip(skipCompleted, { skipCompleted = !skipCompleted }, { Text("跳过已下载") },
                            enabled = !busy, leadingIcon = { if (skipCompleted) Icon(Icons.Rounded.Check, null) })
                        FilterChip(paused, { paused = !paused }, { Text("加入后暂停") },
                            enabled = !busy, leadingIcon = { if (paused) Icon(Icons.Rounded.Check, null) })
                    }
                }
                if (step == BatchStep.TRACKS && chosen.size > QUEUE_LIMIT)
                    Text("单批最多 $QUEUE_LIMIT 首，请清空选择后分批勾选", color = MaterialTheme.colorScheme.error)
                if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                Button({
                    when (step) {
                        BatchStep.TRACKS -> step = BatchStep.SOURCES
                        BatchStep.SOURCES -> model.readBatch(this@with)
                        BatchStep.PREVIEW -> model.submitBatch(this@with)
                    }
                }, Modifier.fillMaxWidth().padding(vertical = 10.dp), enabled = !busy && when (step) {
                    BatchStep.TRACKS -> chosen.size in 1..QUEUE_LIMIT
                    BatchStep.SOURCES -> input.isNotBlank()
                    BatchStep.PREVIEW -> included.isNotEmpty() && model.ready && !model.wrapperBusy
                }, colors = ButtonDefaults.buttonColors(contentColor = Color.White)) {
                    Text(when (step) {
                        BatchStep.TRACKS -> "提供音源 · ${chosen.size} 首"
                        BatchStep.SOURCES -> "预览曲目"
                        BatchStep.PREVIEW -> "加入队列 · ${included.size} 首"
                    })
                }
            }
        }
    }
}

@Composable
private fun BatchName(draft: BatchDraft) {
    OutlinedTextField(draft.name, { draft.name = it.take(120) }, Modifier.fillMaxWidth(),
        label = { Text("${draft.kind.label}名称") }, singleLine = true, enabled = !draft.busy,
        shape = RoundedCornerShape(16.dp))
}
