package dev.amdl.mobile

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*

import androidx.compose.foundation.lazy.*
import androidx.compose.runtime.saveable.rememberSaveable

@Composable
fun Browse(page: Int, favorites: Int, theme: () -> Unit, dark: Boolean,
           compact: (Boolean) -> Unit, pick: (Int) -> Unit) {
    val grid = Grid.current
    val scroll = rememberLazyListState()
    var query by rememberSaveable { mutableStateOf("") }
    val dim = LocalContentColor.current.copy(alpha = .57f)
    LaunchedEffect(scroll) {
        snapshotFlow { scroll.firstVisibleItemIndex > 0 || scroll.firstVisibleItemScrollOffset > 100 }
            .collect { compact(it) }
    }
    LazyColumn(Modifier.fillMaxSize().windowInsetsPadding(
        WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)).imePadding(), state = scroll,
        contentPadding = PaddingValues(bottom = grid.reserve + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding())) {
        item {
            Row(Modifier.fillMaxWidth().padding(grid.margin, 10.dp, grid.margin - 10.dp, 12.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text(pages[page], Modifier.weight(1f), fontWeight = FontWeight.ExtraBold, fontSize = grid.titleSize)
                Action(if (dark) Icons.Rounded.LightMode else Icons.Rounded.DarkMode,
                    if (dark) "切换外观：当前深色" else "切换外观：当前浅色", 22, rose, theme)
            }
        }
        if (page < 2) {
            item {
                val lead = if (page == 0) 0 else 7
                Box(Modifier.padding(horizontal = grid.margin).fillMaxWidth().height((grid.width * .51f).coerceIn(180.dp, 270.dp) + 54.dp * (grid.font - 1f).coerceAtLeast(0f))
                    .clip(RoundedCornerShape(grid.coverRadius)).clickable { pick(lead) }) {
                    Image(Art.current[lead], null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop,
                        alignment = Alignment.BottomCenter)
                    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(
                        listOf(Color.Black.copy(.18f), Color.Transparent, Color.Black.copy(.65f)))))
                    Text(if (page == 0) "今日精选" else "新歌推荐", Modifier.padding(18.dp, 14.dp),
                        color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    Column(Modifier.align(Alignment.BottomStart).padding(18.dp, 0.dp, 74.dp, 16.dp)) {
                        Text(songs[lead].title, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 25.sp, fontWeight = FontWeight.Bold)
                        Text(songs[lead].artist, color = Color.White.copy(.85f), maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 14.sp)
                    }
                    Box(Modifier.align(Alignment.BottomEnd).padding(17.dp).size(48.dp)
                        .background(Color.White.copy(.28f), CircleShape), contentAlignment = Alignment.Center) {
                        Icon(Icons.Rounded.PlayArrow, "打开精选", Modifier.size(29.dp), Color.White)
                    }
                }
            }
            item { Heading(if (page == 0) "最近播放" else "新歌速递") }
            item {
                LazyRow(contentPadding = PaddingValues(horizontal = grid.margin),
                    horizontalArrangement = Arrangement.spacedBy(13.dp)) {
                    items((if (page == 0) listOf(1, 2, 3, 7, 6) else listOf(8, 3, 4, 2, 0))) { i ->
                        Column(Modifier.width(grid.tile).clickable { pick(i) }) {
                            Cover(songs[i], Modifier.fillMaxWidth().aspectRatio(1f))
                            Spacer(Modifier.height(7.dp))
                            Title(songs[i])
                        }
                    }
                }
            }
            item { Heading(if (page == 0) "为你推荐" else "编辑精选") }
        }
        if (page == 4) item {
            OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth().padding(grid.margin, 8.dp),
                shape = CircleShape, singleLine = true, placeholder = { Text("歌曲或艺人") },
                leadingIcon = { Icon(Icons.Rounded.Search, null) })
        }
        if (page == 2) item { Heading("喜爱的歌曲") }
        val entries = when (page) {
            0 -> listOf(4, 5, 6, 7, 8, 3)
            1 -> listOf(1, 8, 2, 4, 0)
            2 -> songs.indices.filter { favorites and (1 shl it) != 0 }
            3 -> emptyList()
            else -> songs.indices.filter { (songs[it].title + " " + songs[it].artist).contains(query.trim(), true) }
        }
        if (entries.isEmpty()) item {
            Text(when(page) { 3 -> "暂无下载任务"; 2 -> "点亮播放页的爱心，把歌曲加入资料库"; else -> "没有匹配的歌曲" },
                Modifier.padding(20.dp), color = dim)
        }
        items(entries) { i ->
            Row(Modifier.fillMaxWidth().clickable { pick(i) }.padding(grid.margin, 7.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Cover(songs[i], Modifier.size(53.dp), 7.dp)
                Column(Modifier.weight(1f).padding(horizontal = 12.dp)) { Title(songs[i]) }
                Icon(Icons.Rounded.PlayArrow, "打开歌曲", tint = rose)
            }
        }
    }
}

@Composable
fun Title(song: Song) {
    Text(song.title, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
    Text(song.artist, fontSize = 13.sp, color = LocalContentColor.current.copy(.56f), maxLines = 1, overflow = TextOverflow.Ellipsis)
}

@Composable
fun Heading(text: String) {
    Text(text, Modifier.padding(horizontal = Grid.current.margin).padding(top = 24.dp, bottom = 10.dp), fontSize = Grid.current.sectionSize, fontWeight = FontWeight.Bold)
}
