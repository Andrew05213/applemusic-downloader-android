package dev.amdl.mobile

import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*

@Composable
internal fun Recommendations(dir: Directory, local: List<Song>, library: Library, play: (List<Song>, Int) -> Unit) {
    val feed = dir.discovery
    val history = library.history
    val liked = library.favorites
    val picks by produceState<List<HomePick>>(emptyList(), feed, local, liked, history) {
        value = emptyList()
        value = withContext(Dispatchers.Default) { HomeMix.select(feed, local, liked, history) }
    }
    if (picks.isEmpty()) return
    val grid = Grid.current
    var start by rememberSaveable(dir.country) { mutableIntStateOf(0) }
    val offset = start % picks.size
    val shown = picks.drop(offset) + picks.take(offset)
    val dim = LocalContentColor.current.copy(.66f)
    Row(Modifier.fillMaxWidth().padding(horizontal = grid.margin).padding(top = 12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text("为你推荐", Modifier.weight(1f), fontSize = grid.sectionSize, fontWeight = FontWeight.Bold)
        if (picks.size > 1) Action(Icons.Rounded.Refresh, "换一批", color = rose) {
            start = (offset + minOf(3, picks.size - 1)) % picks.size
        }
    }
    key(offset) {
        LazyRow(contentPadding = PaddingValues(horizontal = grid.margin),
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            items(shown, key = { it.song.id }) { pick ->
                val song = pick.song
                Row(Modifier.width((grid.width * .78f).coerceIn(232.dp, 322.dp))
                    .clip(RoundedCornerShape(20.dp))
                    .background(Brush.linearGradient(listOf(rose.copy(.17f), rose.copy(.04f))))
                    .clickable {
                        val queue = shown.map { it.song }.filter { it.preview == song.preview }
                        play(queue, queue.indexOf(song))
                    }.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(76.dp)) {
                        Cover(song, Modifier.fillMaxSize(), 13.dp)
                        Icon(when (pick.reason) {
                            HomeReason.FAVORITE -> Icons.Rounded.Favorite
                            HomeReason.ARTIST -> Icons.Rounded.Person
                            HomeReason.GENRE -> Icons.Rounded.GraphicEq
                            HomeReason.CHART -> Icons.Rounded.LocalFireDepartment
                            HomeReason.LOCAL -> Icons.Rounded.LibraryMusic
                        }, pick.reason.label, Modifier.align(Alignment.BottomEnd)
                            .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(10.dp))
                            .padding(4.dp).size(16.dp), tint = rose)
                    }
                    Column(Modifier.weight(1f).padding(horizontal = 10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(song.title, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(song.artist, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.bodyMedium, color = dim)
                    }
                    val playable = song.canPlay()
                    Icon(if (playable) Icons.Rounded.PlayCircle else Icons.AutoMirrored.Rounded.OpenInNew,
                        if (!playable) "打开推荐歌曲" else if (song.preview) "试听推荐歌曲" else "播放推荐歌曲", tint = rose)
                }
            }
        }
    }
}

@Composable
internal fun PlaylistNotes(info: PlaylistInfo, incomplete: Boolean) {
    var expanded by rememberSaveable(info.card.link) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(horizontal = Grid.current.margin, vertical = 8.dp)) {
        info.updated?.let { Text("更新于 $it", style = MaterialTheme.typography.bodyMedium) }
        if (incomplete) Text("仅显示已载入的歌曲，部分曲目不可用", color = rose)
        info.description?.let { text ->
            var clipped by remember(text) { mutableStateOf(false) }
            Row(Modifier.padding(top = 6.dp)) {
                Text(text, Modifier.weight(1f).padding(top = 8.dp), maxLines = if (expanded) Int.MAX_VALUE else 2,
                    overflow = TextOverflow.Ellipsis, onTextLayout = { if (!expanded) clipped = it.hasVisualOverflow })
                // Keep the text width stable while measuring overflow.
                Box(Modifier.width(48.dp)) {
                    if (clipped || expanded) IconButton({ expanded = !expanded }) {
                        Icon(if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                            if (expanded) "收起简介" else "展开简介", tint = rose)
                    }
                }
            }
        }
    }
}

internal fun Modifier.catalogClick(card: CatalogCard, preload: ((CatalogCard) -> Unit)?,
                                   open: (CatalogCard) -> Unit) = composed {
    val source = remember(card.link) { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val focused by source.collectIsFocusedAsState()
    LaunchedEffect(card.link, pressed || focused) {
        if ((pressed || focused) && preload != null) {
            delay(140)
            preload(card)
        }
    }
    clickable(interactionSource = source, indication = LocalIndication.current) { open(card) }
}
