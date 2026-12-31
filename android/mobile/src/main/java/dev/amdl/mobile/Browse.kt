package dev.amdl.mobile

import android.app.Activity
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import dev.amdl.wrapper.lite.WrapperLiteRuntime

internal val regions = mapOf("cn" to "中国大陆", "us" to "美国", "jp" to "日本", "hk" to "香港", "tw" to "台湾", "gb" to "英国")

@Composable
fun Browse(page: Int, dir: Directory, lib: Library, downloads: Downloads, audio: Playback,
           theme: () -> Unit, dark: Boolean, scroll: LazyListState, navigate: (Int) -> Unit,
           showAccount: () -> Unit, showSettings: () -> Unit, pick: (List<Song>, Int) -> Unit) {
    val grid = Grid.current
    val focus = LocalFocusManager.current
    val browser = LocalUriHandler.current
    val dim = LocalContentColor.current.copy(alpha = .62f)
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments(), lib::importAudio)
    val export = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        downloads.export(if (it.resultCode == Activity.RESULT_OK) it.data?.data else null)
    }
    val offline = remember(downloads.completed, lib.local) { downloads.completed + lib.local }
    val term = if (page == 4) dir.query.trim() else ""
    val results = remember(term, offline) {
        if (term.isBlank()) emptyList() else offline.filter {
            it.title.contains(term, true) || it.artist.contains(term, true)
        }
    }
    val history = lib.history
    val charts = dir.charts.songs
    val wrapperReady = WrapperLiteRuntime.ready
    val detail = dir.matches.detail
    LaunchedEffect(page, detail, dir.kind) {
        if (page == 4) scroll.scrollToItem(0)
    }
    val submit = { focus.clearFocus(); dir.search() }
    fun open(song: Song) { song.link?.let { runCatching { browser.openUri(it) } } }
    fun play(list: List<Song>, i: Int) {
        if (list[i].canPlay()) pick(list, i) else open(list[i])
    }
    var confirmHistory by remember { mutableStateOf(false) }
    if (confirmHistory) ClearHistoryDialog(lib) { confirmHistory = false }
    LazyColumn(Modifier.fillMaxSize().windowInsetsPadding(
        WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)).imePadding(), state = scroll,
        contentPadding = PaddingValues(bottom = grid.reserve + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding())) {
        item {
            Row(Modifier.fillMaxWidth().padding(grid.margin, 10.dp, grid.margin - 10.dp, 12.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text(if (page == 3) "下载任务" else pages[page], Modifier.weight(1f), fontWeight = FontWeight.ExtraBold,
                    fontSize = grid.titleSize, lineHeight = grid.titleSize * 1.2f)
                if (page < 2 || page == 4) Box {
                    var show by remember { mutableStateOf(false) }
                    TextButton(onClick = { show = true }) {
                        Text(regions[dir.country] ?: dir.country)
                        Icon(Icons.Rounded.ExpandMore, "浏览地区", Modifier.size(18.dp))
                    }
                    DropdownMenu(show, { show = false }) {
                        regions.forEach { (code, name) ->
                            DropdownMenuItem({ Text(name) }, onClick = { show = false; dir.region(code) })
                        }
                    }
                }
                if (!grid.iconOnly) Action(if (dark) Icons.Rounded.LightMode else Icons.Rounded.DarkMode,
                    "切换外观", 22, rose, theme)
                Action(Icons.Rounded.Settings, "打开设置", 23, rose) {
                    focus.clearFocus()
                    showSettings()
                }
            }
        }
        if (page == 3) {
            downloadPanel(downloads, audio, lib, pick, { link ->
                dir.query = link
                dir.search()
                navigate(4)
            }, showAccount) { output ->
                export.launch(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                    .setType(output.mime).putExtra(Intent.EXTRA_TITLE, output.name))
            }
            return@LazyColumn
        }
        if (page < 2) {
            val hero = if (page == 0) history.ifEmpty { offline }.ifEmpty { charts } else charts
            if (hero.isNotEmpty()) item {
                Feature(hero.first(), if (page == 0 && history.isNotEmpty()) "上次播放" else
                    if (hero.first().preview) "本区热门" else "本地音乐") { play(hero, 0) }
            }
            if (page == 0 && history.isNotEmpty()) {
                item { Heading("最近播放") }
                item {
                    LazyRow(contentPadding = PaddingValues(horizontal = grid.margin),
                        horizontalArrangement = Arrangement.spacedBy(13.dp)) {
                        itemsIndexed(history) { i, song ->
                            Column(Modifier.width(grid.tile).clickable { play(history, i) }) {
                                Cover(song, Modifier.fillMaxWidth().aspectRatio(1f))
                                Spacer(Modifier.height(7.dp))
                                Title(song)
                            }
                        }
                    }
                }
            }
            if (page == 0 && history.isEmpty()) item {
                TextButton(onClick = { navigate(2) }, Modifier.padding(horizontal = 10.dp)) { Text("从资料库导入音乐 ›") }
            }
            item { Heading(if (page == 0) "热门歌曲" else "本区热播榜") }
            item { ResultStatus(dir.charts, dir::refresh) }
        }
        if (page == 4) item {
            OutlinedTextField(dir.query, { dir.query = it.take(2048); if (dir.query.isBlank()) dir.search() },
                Modifier.fillMaxWidth().padding(grid.margin, 8.dp), shape = CircleShape,
                singleLine = true, placeholder = { Text("歌曲、艺人或 Apple Music 链接", maxLines = 1) },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { submit() }),
                trailingIcon = {
                    Row {
                        if (dir.query.isNotEmpty()) Action(Icons.Rounded.Cancel, "清空搜索", 20, dim) {
                            dir.query = ""
                            dir.search()
                        }
                        Action(Icons.Rounded.Search, "执行搜索", click = submit)
                    }
                })
            LazyRow(contentPadding = PaddingValues(horizontal = grid.margin),
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(SearchKind.entries) { kind ->
                    FilterChip(dir.kind == kind, { focus.clearFocus(); dir.choose(kind) },
                        label = { Text(kind.title) }, shape = CircleShape)
                }
            }
            if (detail != null) {
                TextButton(dir::back) { Text("‹ 返回上一级") }
                Row(Modifier.fillMaxWidth().padding(horizontal = grid.margin)
                    .background(Brush.horizontalGradient(listOf(rose.copy(.16f), rose.copy(.03f))),
                        RoundedCornerShape(24.dp)).padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    CatalogArt(detail, 92)
                    Column(Modifier.padding(start = 16.dp)) {
                        Text(detail.title, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleLarge)
                        Text(detail.subtitle.ifBlank { detail.kind.title }, color = dim)
                    }
                }
            }
            ResultStatus(dir.matches) {
                if (detail != null) { dir.back(); dir.open(detail) } else submit()
            }
        }
        if (page == 2) {
            item {
                ListItem(
                    headlineContent = { Text("Apple Music 账号") },
                    supportingContent = { Text("订阅状态与云端资料库") },
                    leadingContent = { Icon(Icons.Rounded.AccountCircle, null, tint = rose) },
                    trailingContent = { Icon(Icons.Rounded.ChevronRight, null) },
                    modifier = Modifier.fillMaxWidth().clickable(onClick = showAccount),
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent)
                )
            }
            item {
                Row(Modifier.padding(horizontal = grid.margin)) {
                    FilledTonalButton({ importer.launch(arrayOf("audio/*")) }, enabled = !lib.importing) {
                        Text(if (lib.importing) "正在导入…" else "导入音乐")
                    }
                    if (history.isNotEmpty()) TextButton({ confirmHistory = true }) { Text("清空最近播放") }
                }
                lib.error?.let { TextButton(lib::clearError) { Text(it) } }
                Heading("本地音乐")
                if (offline.isEmpty()) Text("导入的音频和已下载的文件会显示在这里。", Modifier.padding(grid.margin), color = dim)
            }
        }
        fun LazyListScope.tracks(entries: List<Song>, removable: Boolean = false) {
            itemsIndexed(entries) { i, song ->
                Row(Modifier.fillMaxWidth().clickable { play(entries, i) }.padding(grid.margin, 7.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Cover(song, Modifier.size(53.dp), 7.dp)
                    Column(Modifier.weight(1f).padding(horizontal = 12.dp)) { Title(song) }
                    if (song.preview && song.link != null)
                        Action(Icons.Rounded.OpenInNew, "在 Apple Music 打开", 20, dim) { open(song) }
                    if (downloads.shares.linked && song.appleTrackId() != null && !downloads.shares.busy)
                        Action(Icons.Rounded.PlaylistAdd, "从音源库下载", 22, rose) {
                            downloads.shares.single(song)
                            navigate(3)
                        }
                    if (wrapperReady && song.appleTrackId() != null && !downloads.busy)
                        Action(Icons.Rounded.Download, "下载整曲", 22, rose) { downloads.startWrapper(song) }
                    if (removable && song.id.startsWith("local:")) {
                        var confirm by remember(song.id) { mutableStateOf(false) }
                        Action(Icons.Rounded.RemoveCircleOutline, "移出资料库", 20, dim) { confirm = true }
                        if (confirm) AlertDialog(onDismissRequest = { confirm = false },
                            title = { Text("移出资料库？") }, text = { Text("将移除这首歌的收藏和历史记录，保留手机里的原文件。") },
                            confirmButton = { TextButton({
                                if (audio.queue.any { it.id == song.id }) audio.clear()
                                lib.forget(song)
                                confirm = false
                            }) { Text("移出") } }, dismissButton = { TextButton({ confirm = false }) { Text("取消") } })
                    }
                    if (song.canPlay()) Action(Icons.Rounded.PlayArrow,
                        if (song.preview) "试听" else "播放歌曲", 24, rose) { play(entries, i) }
                }
            }
        }
        when (page) {
            0 -> tracks(charts.take(8))
            1 -> tracks(charts)
            2 -> {
                tracks(offline, true)
                item { Heading("喜爱的歌曲") }
                if (lib.favorites.isEmpty()) item { Text("点亮播放页的星标即可收藏", Modifier.padding(grid.margin), color = dim) }
                tracks(lib.favorites)
            }
            4 -> {
                val found = dir.matches
                if (found.cards.isNotEmpty()) {
                    if (detail != null) item { Heading("专辑 · ${found.cards.size}") }
                    items(found.cards) { card ->
                        Row(Modifier.fillMaxWidth().clickable { dir.open(card) }.padding(grid.margin, 7.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            CatalogArt(card, 60)
                            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                                Text(card.title, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Text(card.subtitle.ifBlank { card.kind.title }, color = dim, style = MaterialTheme.typography.bodySmall)
                            }
                            Icon(Icons.Rounded.ChevronRight, "查看详情", tint = dim)
                        }
                    }
                    if (found.more) item { TextButton(dir::nextPage, enabled = !found.busy) { Text("载入更多") } }
                }
                if (detail == null && dir.kind == SearchKind.SONG && results.isNotEmpty()) {
                    item { Heading("本地音乐") }
                    tracks(results)
                }
                if (found.songs.isNotEmpty()) item {
                    val name = found.collection
                    if (name == null) Heading(if (detail != null) "热门歌曲" else "Apple Music")
                    else Row(Modifier.fillMaxWidth().padding(horizontal = grid.margin, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Cover(found.songs.first(), Modifier.size(52.dp))
                        val kind = if (found.playlist) BatchKind.PLAYLIST else BatchKind.ALBUM
                        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                            Text(name, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text("${kind.label} · ${found.songs.size} 首", color = dim, style = MaterialTheme.typography.bodySmall)
                        }
                        Column(horizontalAlignment = Alignment.End) {
                            val share = remember(found.origin) { found.origin?.let { SharedCollection.parse(it) } }
                            if (share != null) Button({
                                downloads.address = share.link
                                navigate(3)
                                downloads.shares.download(share, found) {
                                    if (downloads.address == share.link) downloads.address = ""
                                }
                            }, enabled = downloads.ready && !downloads.wrapperBusy && !downloads.shares.busy,
                                colors = ButtonDefaults.buttonColors(contentColor = Color.White)) { Text("下载全部") }
                            TextButton({
                                downloads.batch = BatchDraft(kind, name, found.songs.map { TrackLabel(it.title, it.artist, it.appleTrackId(), it.tags) })
                            }) { Text("批量下载") }
                        }
                    }
                }
                tracks(dir.matches.songs)
            }
        }
    }
}

@Composable
private fun ResultStatus(results: Results, retry: () -> Unit) {
    if (results.busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(Grid.current.margin))
    else results.message?.let { message ->
        Column(Modifier.padding(horizontal = Grid.current.margin, vertical = 12.dp)) {
            Text(message, color = LocalContentColor.current.copy(.7f))
            TextButton(retry) { Text("重试") }
        }
    }
}

@Composable
private fun Feature(song: Song, caption: String, click: () -> Unit) {
    val grid = Grid.current
    Box(Modifier.padding(horizontal = grid.margin).fillMaxWidth()
        .height((grid.width * .51f).coerceIn(180.dp, 270.dp) + 54.dp * (grid.font - 1f).coerceAtLeast(0f))
        .clip(RoundedCornerShape(grid.coverRadius)).clickable(onClick = click)) {
        Cover(song, Modifier.fillMaxSize(), grid.coverRadius)
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(
            listOf(Color.Black.copy(.25f), Color.Transparent, Color.Black.copy(.74f)))))
        Text(caption, Modifier.padding(18.dp, 14.dp), color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold)
        Column(Modifier.align(Alignment.BottomStart).padding(18.dp, 0.dp, 74.dp, 16.dp)) {
            Text(song.title, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 25.sp, fontWeight = FontWeight.Bold)
            Text(song.artist + if (!song.preview) "" else if (song.canPlay()) " · 试听" else " · Apple Music",
                color = Color.White.copy(.85f), maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 14.sp)
        }
        Box(Modifier.align(Alignment.BottomEnd).padding(17.dp).size(48.dp)
            .background(Color.White.copy(.28f), CircleShape), contentAlignment = Alignment.Center) {
            Icon(if (song.canPlay()) Icons.Rounded.PlayArrow else Icons.Rounded.OpenInNew, "打开精选", Modifier.size(29.dp), Color.White)
        }
    }
}

@Composable
fun Title(song: Song) {
    Text(song.title, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
    Text((if (!song.preview) "" else if (song.canPlay()) "试听 · " else "仅目录 · ") + song.artist,
        fontSize = 13.sp, color = LocalContentColor.current.copy(.62f), maxLines = 1, overflow = TextOverflow.Ellipsis)
}

@Composable
fun Heading(text: String) {
    Text(text, Modifier.padding(horizontal = Grid.current.margin).padding(top = 24.dp, bottom = 10.dp),
        fontSize = Grid.current.sectionSize, fontWeight = FontWeight.Bold)
}

@Composable
private fun CatalogArt(card: CatalogCard, size: Int) {
    val artist = card.kind == SearchKind.ARTIST
    Box(Modifier.size(size.dp).clip(if (artist) CircleShape else RoundedCornerShape(12.dp))
        .background(rose.copy(.1f)), contentAlignment = Alignment.Center) {
        Icon(if (artist) Icons.Rounded.Person else Icons.Rounded.Album, null, tint = rose)
        if (card.art != null) coil.compose.AsyncImage(card.art, null, Modifier.fillMaxSize())
    }
}
