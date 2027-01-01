package dev.amdl.mobile

import android.app.Activity
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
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
    val showLocal = page == 4 && (dir.kind == SearchKind.LOCAL ||
        (term.isNotBlank() && dir.kind in listOf(SearchKind.ALL, SearchKind.SONG) && !isCatalogLink(term)))
    val index by produceState<LocalSearch?>(null, offline, showLocal) {
        value = null
        if (showLocal) value = withContext(Dispatchers.Default) { LocalSearch(offline) }
    }
    val results = remember(term, index, showLocal) {
        if (showLocal) index?.find(term).orEmpty() else emptyList()
    }
    val history = lib.history
    val charts = dir.charts.songs
    val wrapperReady = WrapperLiteRuntime.ready
    val discovering = page == 1
    val found = if (discovering) dir.discoveryDetail else dir.matches
    val detail = found.detail
    val summary = if (page == 4 && (detail?.kind == SearchKind.SONG || detail == null && isCatalogLink(term)))
        found.profiles.values.singleOrNull() else null
    var genre by rememberSaveable(dir.country) { mutableStateOf<String?>(null) }
    val feed = if (discovering) dir.discovery else null
    val selected = genre?.takeIf { feed?.genres?.contains(it) == true }
    val selection = remember(feed, selected) { feed?.filtered(selected) }
    val back: () -> Unit = if (discovering) dir::leaveDiscoveryDetail else dir::back
    val showCard: (CatalogCard) -> Unit = if (discovering) dir::explore else dir::open
    LaunchedEffect(page, detail, dir.kind) {
        if ((page == 4 || discovering) && detail != null) scroll.scrollToItem(0)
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
                dir.openLink(link)
                navigate(4)
            }, showAccount) { output ->
                export.launch(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                    .setType(output.mime).putExtra(Intent.EXTRA_TITLE, output.name))
            }
            return@LazyColumn
        }
        if (page == 0) {
            val hero = history.ifEmpty { offline }.ifEmpty { charts }
            if (hero.isNotEmpty()) item {
                Feature(hero.first(), if (history.isNotEmpty()) "上次播放" else
                    if (hero.first().preview) "本区热门" else "本地音乐") { play(hero, 0) }
            }
            item("home-picks") { Recommendations(dir, offline, lib, ::play) }
            if (history.isNotEmpty()) {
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
            if (history.isEmpty()) item {
                TextButton(onClick = { navigate(2) }, Modifier.padding(horizontal = 10.dp)) { Text("从资料库导入音乐 ›") }
            }
            item { Heading("热门歌曲") }
            item { ResultStatus(dir.charts, dir::refresh) }
        }
        if (page == 4 || discovering && detail != null) item {
            if (!discovering && detail == null) {
                SearchControls(dir, submit)
                if (term.isBlank()) SearchLanding(dir, offline.size)
            }
            if (detail != null) TextButton(back) { Text("‹ 返回上一级") }
            if (summary != null) SongSummary(summary, showCard)
            else if (detail != null || found.albumInfo != null || found.playlistInfo != null) DetailHero(found, showCard)
            found.playlistInfo?.let { PlaylistNotes(it, found.incomplete) }
            if (!found.more) ResultStatus(found) {
                if (detail == null) submit()
                else if (discovering) dir.explore(detail)
                else { dir.back(); dir.open(detail) }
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
        fun LazyListScope.tracks(entries: List<Song>, removable: Boolean = false,
                                 profiles: Map<String, SongProfile> = emptyMap()) {
            itemsIndexed(entries) { i, song ->
                val profile = profiles[song.id]
                Row(Modifier.fillMaxWidth().clickable {
                    if (profile != null) dir.open(profile.card) else play(entries, i)
                }.padding(grid.margin, 7.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    if (summary != null) {
                        Text(if (song.canPlay()) "试听" else "在 Apple Music 打开",
                            Modifier.weight(1f), color = rose, fontWeight = FontWeight.Medium)
                    } else {
                        Cover(song, Modifier.size(53.dp), 7.dp)
                        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) { Title(song, profile != null) }
                    }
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
            2 -> {
                tracks(offline, true)
                item { Heading("喜爱的歌曲") }
                if (lib.favorites.isEmpty()) item { Text("点亮播放页的星标即可收藏", Modifier.padding(grid.margin), color = dim) }
                tracks(lib.favorites)
            }
            1, 4 -> if (discovering && detail == null) {
                discoverySections(dir, selection, selected, { genre = it }, ::play)
                selection?.let { tracks(it.songs) }
            } else {
                if (found.best.isNotEmpty()) item { BestResults(found.best, dir::open) }
                if (detail == null && showLocal && index != null) {
                    val localOnly = dir.kind == SearchKind.LOCAL
                    if (results.isNotEmpty()) {
                        val limited = !localOnly && results.size > 4
                        item {
                            SearchSection("本地音乐 · ${results.size} 首", if (limited) "查看本地" else null) {
                                dir.choose(SearchKind.LOCAL)
                            }
                        }
                        tracks(if (limited) results.take(4) else results)
                    } else if (localOnly) item {
                        Text(if (offline.isEmpty()) "请先在资料库导入音乐，或在下载页保存音频。"
                            else "没有匹配的本地音乐", Modifier.padding(grid.margin), color = dim)
                    }
                }
                BestMatches.sections(found.best).forEach { kind ->
                    val section = found.groups[kind] ?: return@forEach
                    if (section.songs.isNotEmpty()) {
                        item { SearchSection("歌曲", "更多歌曲") { dir.choose(kind) } }
                        tracks(section.songs.take(4), profiles = section.profiles)
                    }
                    if (section.cards.isNotEmpty()) item {
                        SearchSection(kind.title, "更多${kind.title}") { dir.choose(kind) }
                        CatalogStrip(section.cards.take(8), dir::open, dir::preload)
                    }
                }
                if (detail?.kind == SearchKind.ARTIST) {
                    item { ArtistReleases(found, showCard) }
                } else if (found.cards.isNotEmpty()) {
                    items(found.cards) { card ->
                        Row(Modifier.fillMaxWidth().catalogClick(card, dir::preload, showCard).padding(grid.margin, 7.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            CatalogArt(card, 60)
                            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                                Text(card.title, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Text(card.subtitle.ifBlank { card.kind.title }, color = dim, style = MaterialTheme.typography.bodySmall)
                            }
                            Icon(Icons.Rounded.ChevronRight, "查看详情", tint = dim)
                        }
                    }
                }
                if (found.songs.isNotEmpty() && summary == null) item {
                    val name = found.collection
                    if (name == null) Heading(when {
                        found.rankedOnly -> "上榜歌曲"
                        detail != null -> "热门歌曲"
                        else -> "Apple Music"
                    })
                    else Row(Modifier.fillMaxWidth().padding(horizontal = grid.margin, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        if (found.albumInfo == null && found.playlistInfo == null) Cover(found.songs.first(), Modifier.size(52.dp))
                        val kind = if (found.playlist) BatchKind.PLAYLIST else BatchKind.ALBUM
                        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                            if (found.albumInfo != null || found.playlistInfo != null) {
                                Text("曲目", fontSize = grid.sectionSize, fontWeight = FontWeight.Bold)
                            } else {
                                Text(name, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Text("${kind.label} · ${found.songs.size} 首", color = dim, style = MaterialTheme.typography.bodySmall)
                            }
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
                tracks(found.songs, profiles = if (summary == null) found.profiles else emptyMap())
                found.albumInfo?.let { info -> item { AlbumFooter(info, found.rankedOnly, dir, showCard) } }
                if (found.more) item {
                    if (found.busy || found.message != null) ResultStatus(found, dir::nextPage)
                    else TextButton(dir::nextPage, Modifier.fillMaxWidth()) { Text("载入更多", color = rose) }
                }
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
fun Title(song: Song, showDuration: Boolean = false) {
    Text(song.title, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
    Text((if (!song.preview) "" else if (song.canPlay()) "试听 · " else "仅目录 · ") +
        (if (showDuration && song.length > 0) durationLabel(song.length) + " · " else "") + song.artist,
        fontSize = 13.sp, color = LocalContentColor.current.copy(.62f), maxLines = 1, overflow = TextOverflow.Ellipsis)
}

@Composable
fun Heading(text: String) {
    Text(text, Modifier.padding(horizontal = Grid.current.margin).padding(top = 24.dp, bottom = 10.dp),
        fontSize = Grid.current.sectionSize, fontWeight = FontWeight.Bold)
}

@Composable
internal fun CatalogArt(card: CatalogCard, size: Int) {
    val artist = card.kind == SearchKind.ARTIST
    val hue = (card.id.hashCode() and 0xffff) % 360
    val tint = Color.hsv(hue.toFloat(), .59f, .8f)
    Box(Modifier.size(size.dp).clip(if (artist) CircleShape else RoundedCornerShape(12.dp))
        .background(Brush.linearGradient(listOf(tint, Color(0xff342038)))), contentAlignment = Alignment.Center) {
        Icon(if (artist) Icons.Rounded.Person else Icons.Rounded.Album, null,
            Modifier.fillMaxSize(.46f), tint = Color.White.copy(.74f))
        if (card.art != null) coil.compose.AsyncImage(card.art, null, Modifier.fillMaxSize(),
            contentScale = androidx.compose.ui.layout.ContentScale.Crop)
    }
}

@Composable
private fun SearchSection(title: String, action: String?, click: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = Grid.current.margin).padding(top = 10.dp)
        .heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), fontSize = Grid.current.sectionSize, fontWeight = FontWeight.Bold)
        if (action != null) TextButton(click) {
            Text(action, color = rose)
            Icon(Icons.Rounded.ChevronRight, null, Modifier.size(18.dp), tint = rose)
        }
    }
}

@Composable
internal fun CatalogStrip(cards: List<CatalogCard>, open: (CatalogCard) -> Unit,
                          preload: ((CatalogCard) -> Unit)? = null) {
    val side = Grid.current.tile.value.toInt()
    LazyRow(contentPadding = PaddingValues(horizontal = Grid.current.margin),
        horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        items(cards, key = { it.id }) { card ->
            val artist = card.kind == SearchKind.ARTIST
            Column(Modifier.width(side.dp).clip(RoundedCornerShape(12.dp)).catalogClick(card, preload, open),
                horizontalAlignment = if (artist) Alignment.CenterHorizontally else Alignment.Start) {
                CatalogArt(card, side)
                Text(card.title, Modifier.padding(top = 8.dp), fontWeight = FontWeight.SemiBold, maxLines = 1,
                    overflow = TextOverflow.Ellipsis)
                Text(card.subtitle.ifBlank { card.kind.title }, style = MaterialTheme.typography.bodySmall,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, color = LocalContentColor.current.copy(.62f))
            }
        }
    }
}
