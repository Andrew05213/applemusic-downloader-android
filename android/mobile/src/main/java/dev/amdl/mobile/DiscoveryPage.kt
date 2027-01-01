package dev.amdl.mobile

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import java.text.SimpleDateFormat
import java.util.*

internal fun LazyListScope.discoverySections(
    dir: Directory, selection: DiscoveryFeed?, selected: String?, select: (String?) -> Unit,
    play: (List<Song>, Int) -> Unit
) {
    val feed = dir.discovery
    val status = dir.charts
    item("discovery-header") {
        val grid = Grid.current
        Row(Modifier.fillMaxWidth().padding(horizontal = grid.margin), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("本区热播榜", fontSize = grid.sectionSize, fontWeight = FontWeight.Bold)
                val stamp = remember(feed?.updated) {
                    feed?.let { SimpleDateFormat("MM/dd HH:mm", Locale.getDefault()).format(Date(it.updated)) }
                }
                Text(if (stamp == null) "Apple Music" else if (dir.savedChart) "离线快照 · $stamp"
                    else "更新于 $stamp", style = MaterialTheme.typography.bodySmall,
                    color = LocalContentColor.current.copy(.62f))
            }
            if (status.busy) CircularProgressIndicator(Modifier.padding(12.dp).size(22.dp), color = rose, strokeWidth = 2.dp)
            else Action(Icons.Rounded.Refresh, "刷新榜单", 24, rose, dir::refresh)
        }
        status.message?.let { message ->
            Text(message, Modifier.padding(horizontal = grid.margin, vertical = 6.dp),
                color = LocalContentColor.current.copy(.68f), style = MaterialTheme.typography.bodySmall)
        }
    }
    if (selection == null || feed == null) return
    if (feed.genres.size > 1) item("genres-" + feed.store) {
        LazyRow(contentPadding = PaddingValues(horizontal = Grid.current.margin, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(listOf<String?>(null) + feed.genres) { genre ->
                val active = genre == selected
                FilterChip(active, { select(genre) }, label = { Text(genre ?: "全部风格") },
                    border = null, shape = CircleShape, colors = FilterChipDefaults.filterChipColors(
                        containerColor = LocalContentColor.current.copy(.065f), selectedContainerColor = rose,
                        selectedLabelColor = Color.White))
            }
        }
    }
    val key = feed.store + "-" + (selected?.let { "genre-$it" } ?: "all")
    item("highlights-$key") {
        LazyRow(contentPadding = PaddingValues(horizontal = Grid.current.margin, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            items(selection.highlights, key = { it.song.id }) { item ->
                Spotlight(item.song, feed.entries.indexOf(item) + 1) {
                    play(selection.songs, selection.entries.indexOf(item))
                }
            }
        }
    }
    if (selection.albums.isNotEmpty()) item("albums-$key") {
        ShelfHeading("上榜专辑", selection.albums.size)
        CatalogStrip(selection.albums, dir::explore, dir::preload)
    }
    if (selection.artists.isNotEmpty()) item("artists-$key") {
        ShelfHeading("榜上艺人", selection.artists.size)
        CatalogStrip(selection.artists, dir::explore, dir::preload)
    }
    item("songs-$key") { ShelfHeading("榜单歌曲", selection.songs.size) }
}

@Composable
private fun ShelfHeading(title: String, count: Int) {
    Row(Modifier.fillMaxWidth().padding(horizontal = Grid.current.margin).padding(top = 16.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(title, fontSize = Grid.current.sectionSize, fontWeight = FontWeight.Bold)
        Text(count.toString(), Modifier.padding(start = 8.dp), color = LocalContentColor.current.copy(.54f))
    }
}

@Composable
private fun Spotlight(song: Song, rank: Int, play: () -> Unit) {
    val grid = Grid.current
    val color = when (rank % 4) {
        1 -> Color(0xffce3e62)
        2 -> Color(0xff475bb6)
        3 -> Color(0xff007c76)
        else -> Color(0xff8b4da5)
    }
    Box(Modifier.width((grid.width * .815f).coerceAtMost(398.dp))
        .height(190.dp + 72.dp * (grid.font - 1f).coerceAtLeast(0f))
        .clip(RoundedCornerShape(grid.coverRadius)).background(
            Brush.linearGradient(listOf(color, Color(0xff25172e)))).clickable(onClick = play)) {
        Box(Modifier.align(Alignment.CenterEnd).offset(x = 24.dp).size(194.dp)
            .background(Color.White.copy(.12f), CircleShape).padding(15.dp)
            .border(1.dp, Color.White.copy(.25f), CircleShape).padding(18.dp)
            .border(1.dp, Color.White.copy(.17f), CircleShape), contentAlignment = Alignment.Center) {
            Icon(Icons.Rounded.MusicNote, null, Modifier.size(68.dp), tint = Color.White.copy(.42f))
        }
        if (song.artwork != null) coil.compose.AsyncImage(song.artwork, null,
            Modifier.matchParentSize(), contentScale = ContentScale.Crop)
        Box(Modifier.matchParentSize().background(Brush.verticalGradient(
            listOf(Color.Black.copy(.12f), Color.Transparent, Color.Black.copy(.78f)))))
        Text("热播 · #$rank", Modifier.padding(16.dp).background(Color.Black.copy(.42f), CircleShape)
            .padding(horizontal = 12.dp, vertical = 6.dp), color = Color.White, fontWeight = FontWeight.Bold,
            style = MaterialTheme.typography.labelLarge)
        Row(Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(16.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(end = 10.dp)) {
                Text(song.title, fontWeight = FontWeight.Bold, fontSize = 23.sp, lineHeight = 27.sp,
                    color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(song.artist, color = Color.White.copy(.84f), fontSize = 15.sp, maxLines = 1,
                    overflow = TextOverflow.Ellipsis)
            }
            Icon(if (song.canPlay()) Icons.Rounded.PlayArrow else Icons.Rounded.OpenInNew,
                if (song.canPlay()) "播放精选歌曲" else "在 Apple Music 打开",
                Modifier.size(44.dp).background(Color.White.copy(.27f), CircleShape).padding(10.dp), tint = Color.White)
        }
    }
}
