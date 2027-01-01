package dev.amdl.mobile

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*

@Composable
internal fun SearchControls(dir: Directory, submit: () -> Unit) {
    val margin = Grid.current.margin
    val foreground = LocalContentColor.current
    val focus = LocalFocusManager.current
    val tabs = rememberLazyListState()
    val local = dir.kind == SearchKind.LOCAL
    LaunchedEffect(dir.kind) {
        val index = dir.kind.ordinal
        if (tabs.layoutInfo.visibleItemsInfo.none { it.index == index }) tabs.scrollToItem(index)
    }
    TextField(dir.query, dir::editQuery, Modifier.fillMaxWidth().padding(margin, 8.dp),
        shape = RoundedCornerShape(26.dp), singleLine = true,
        colors = TextFieldDefaults.colors(
            focusedContainerColor = foreground.copy(.085f), unfocusedContainerColor = foreground.copy(.065f),
            focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent, cursorColor = rose),
        placeholder = { Text(if (local) "搜索本地音乐" else "关键词或 Apple Music 链接",
            maxLines = 1, overflow = TextOverflow.Ellipsis) },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { submit() }),
        trailingIcon = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (dir.query.isNotEmpty()) Action(Icons.Rounded.Cancel, "清空搜索", 19, foreground.copy(.5f)) {
                    dir.editQuery("")
                }
                Action(Icons.Rounded.Search, "执行搜索", 25, rose, submit)
            }
        })
    LazyRow(state = tabs, contentPadding = PaddingValues(horizontal = margin),
        horizontalArrangement = Arrangement.spacedBy(7.dp)) {
        items(SearchKind.entries) { kind ->
            val selected = dir.kind == kind
            FilterChip(selected, { focus.clearFocus(); dir.choose(kind) },
                label = { Text(kind.title, fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium) },
                border = null, shape = CircleShape, colors = FilterChipDefaults.filterChipColors(
                    containerColor = foreground.copy(.06f), selectedContainerColor = rose,
                    selectedLabelColor = Color.White))
        }
    }
}

internal val SearchKind.icon: ImageVector
    get() = when (this) {
        SearchKind.ALL -> Icons.Rounded.Search
        SearchKind.LOCAL -> Icons.Rounded.LibraryMusic
        SearchKind.SONG -> Icons.Rounded.MusicNote
        SearchKind.ALBUM -> Icons.Rounded.Album
        SearchKind.ARTIST -> Icons.Rounded.Person
        SearchKind.PLAYLIST -> Icons.AutoMirrored.Rounded.QueueMusic
    }

@Composable
internal fun SearchLanding(dir: Directory, count: Int) {
    val margin = Grid.current.margin
    val focus = LocalFocusManager.current
    val foreground = LocalContentColor.current
    val recent = if (dir.kind == SearchKind.LOCAL) dir.recent.filter { it.kind == SearchKind.LOCAL } else dir.recent
    var confirm by rememberSaveable(dir.country) { mutableStateOf(false) }
    var expanded by rememberSaveable(dir.country) { mutableStateOf(false) }
    if (dir.kind == SearchKind.ALL) {
        Row(Modifier.fillMaxWidth().padding(margin, 10.dp).clip(RoundedCornerShape(22.dp))
            .background(Brush.horizontalGradient(listOf(rose.copy(.17f), rose.copy(.055f))))
            .clickable { focus.clearFocus(); dir.choose(SearchKind.LOCAL) }.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(46.dp).background(rose, RoundedCornerShape(14.dp)), contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.LibraryMusic, null, tint = Color.White)
            }
            Text("在本机搜索", Modifier.weight(1f).padding(horizontal = 12.dp),
                fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
            Text("$count 首", style = MaterialTheme.typography.bodyMedium, color = foreground.copy(.72f))
            Icon(Icons.Rounded.ChevronRight, null, tint = rose)
        }
    }
    if (recent.isEmpty()) return
    Row(Modifier.fillMaxWidth().padding(horizontal = margin), verticalAlignment = Alignment.CenterVertically) {
        Text("最近搜索", Modifier.weight(1f), fontSize = Grid.current.sectionSize, fontWeight = FontWeight.Bold)
        TextButton({ confirm = true }) { Text("清空记录", color = rose) }
    }
    Column(Modifier.padding(horizontal = margin).clip(RoundedCornerShape(20.dp))
        .background(foreground.copy(.045f))) {
        recent.take(if (expanded) recent.size else 4).forEach { entry ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f).clickable(role = Role.Button) {
                    focus.clearFocus()
                    dir.repeatSearch(entry)
                }.heightIn(min = 52.dp).padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(entry.kind.icon, entry.kind.title, Modifier.size(20.dp), tint = foreground.copy(.72f))
                    Text(entry.term, Modifier.weight(1f).padding(horizontal = 10.dp), maxLines = 1,
                        overflow = TextOverflow.Ellipsis)
                }
                Action(Icons.Rounded.Close, "移除搜索记录 ${entry.term}", 17, foreground.copy(.6f)) { dir.forget(entry) }
            }
        }
        if (recent.size > 4) TextButton({ expanded = !expanded }, Modifier.fillMaxWidth()) {
            Text(if (expanded) "收起记录" else "查看全部记录", color = rose)
        }
    }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false }, title = { Text("清空搜索记录？") },
        text = { Text("将清除此浏览地区所有分类的搜索记录，保留最近播放和已下载的音乐。") },
        confirmButton = { TextButton({ dir.forget(); confirm = false }) { Text("确认清空") } },
        dismissButton = { TextButton({ confirm = false }) { Text("取消") } })
}
