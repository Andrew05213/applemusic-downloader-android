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

import androidx.compose.foundation.gestures.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.saveable.rememberSaveable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private fun time(seconds: Int) = "${seconds / 60}:" + (seconds % 60).toString().padStart(2, '0')

@Composable
fun Player(song: Song, audio: Playback, favorite: Boolean, like: () -> Unit, close: () -> Unit) {
    val playing = audio.running
    // Only the expanded player needs progress ticks. Compose suspends its frame
    // clock when the Activity stops; the service and system controls keep playing.
    val position = if (playing) {
        var seconds by remember(audio, song.id) { mutableFloatStateOf(audio.position) }
        LaunchedEffect(audio, song.id) {
            while (true) {
                withFrameMillis { seconds = audio.position }
                delay(150)
            }
        }
        seconds
    } else audio.position
    val length = audio.duration
    val seek: (Float) -> Unit = audio::seek
    val grid = Grid.current
    var lyrics by rememberSaveable { mutableStateOf(false) }
    var queue by rememberSaveable { mutableStateOf(false) }
    val shift = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val threshold = with(LocalDensity.current) { 86.dp.toPx() }
    val progress = position / length.coerceAtLeast(1f)
    val drag = rememberDraggableState { dy ->
        scope.launch { shift.snapTo((shift.value + dy).coerceAtLeast(0f)) }
    }
    BackHandler((!grid.wide && lyrics) || queue) { lyrics = false; queue = false }
    Box(Modifier.fillMaxSize().graphicsLayer { translationY = shift.value }
        .background(Color(0xff272336)).draggable(drag, Orientation.Vertical, onDragStopped = {
            if (shift.value > threshold || it > 1600) close()
            else shift.animateTo(0f, spring(.86f, 400f))
        })) {
        Crossfade(song.artwork, animationSpec = tween(550), label = "ambient") { art ->
            if (art != null) coil.compose.AsyncImage(art, null, Modifier.fillMaxSize().scale(1.45f).blur(45.dp),
                contentScale = ContentScale.Crop)
            else Box(Modifier.fillMaxSize().background(Brush.linearGradient(
                listOf(Color(0xff88465e), Color(0xff251f43)))))
        }
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(
            Color.Black.copy(.42f), Color.Black.copy(.30f), Color.Black.copy(.54f)))))
        CompositionLocalProvider(LocalContentColor provides Color.White) {
            val tight = grid.short || grid.font > 1.3f || grid.height < 660.dp
            val panel: @Composable (Modifier, Int) -> Unit = { bounds, target ->
                AnimatedContent(target,
                    bounds, label = "panel",
                    transitionSpec = {
                        (fadeIn(tween(330)) + scaleIn(initialScale = .93f)) togetherWith
                            (fadeOut(tween(190)) + scaleOut(targetScale = .94f))
                    }) { panel ->
                    when (panel) {
                        1 -> Lyrics(song, position, seek)
                        2 -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                            Text("播放队列", fontSize = 24.sp, fontWeight = FontWeight.Bold)
                            audio.queue.forEachIndexed { i, track ->
                                Row(Modifier.fillMaxWidth().clickable { audio.select(i); queue = false }
                                    .padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Cover(track, Modifier.size(44.dp), 7.dp)
                                    Spacer(Modifier.width(12.dp))
                                    Column { Title(track) }
                                }
                            }
                        }
                        else -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            val scale by animateFloatAsState(if (playing) 1f else .93f,
                                tween(380), label = "cover")
                            Crossfade(song, Modifier.aspectRatio(1f).scale(scale)
                                .shadow(22.dp, RoundedCornerShape(grid.coverRadius)), tween(440), label = "record") {
                                Cover(it, Modifier.fillMaxSize(), grid.coverRadius)
                            }
                        }
                    }
                }
            }
            val controls: @Composable ColumnScope.() -> Unit = {
                Row(Modifier.fillMaxWidth().padding(top = if (tight) 4.dp else 16.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(song.title, fontSize = if (tight) 20.sp else 24.sp, fontWeight = FontWeight.Bold, maxLines = 1,
                            overflow = TextOverflow.Ellipsis)
                        Text(song.artist, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = if (tight) 14.sp else 17.sp, color = Color.White.copy(.72f))
                    }
                    Action(if (favorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                        "收藏", 26, click = like)
                }
                Box(Modifier.fillMaxWidth().height(if (tight) 32.dp else 44.dp)
                    .pointerInput(song.id, length) { detectTapGestures { seek(it.x / size.width * length) } }
                    .pointerInput(song.id, length) { detectHorizontalDragGestures { change, _ ->
                        seek((change.position.x / size.width).coerceIn(0f, 1f) * length)
                    } }, contentAlignment = Alignment.CenterStart) {
                    Box(Modifier.fillMaxWidth().height(6.dp).background(Color.White.copy(.26f), CircleShape))
                    Box(Modifier.fillMaxWidth(progress.coerceIn(0f,1f)).height(6.dp).background(Color.White, CircleShape))
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(time(position.toInt()), fontSize = 12.sp, color = Color.White.copy(.76f))
                    Text("−" + time((length - position).toInt().coerceAtLeast(0)), fontSize = 12.sp, color = Color.White.copy(.76f))
                }
                Row(Modifier.fillMaxWidth().height(if (tight) 68.dp else 96.dp), horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically) {
                    Action(Icons.Rounded.SkipPrevious, "上一首", 44) { audio.select(audio.index - 1) }
                    Action(if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        if (playing) "暂停" else "播放", if (tight) 54 else 66, click = audio::toggle)
                    Action(Icons.Rounded.SkipNext, "下一首", 44) { audio.select(audio.index + 1) }
                }
                Row(Modifier.fillMaxWidth().padding(bottom = if (tight) 2.dp else 14.dp), horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically) {
                    Action(Icons.Rounded.Lyrics, "歌词", 26, Color.White.copy(if (lyrics || grid.wide && !queue) 1f else .69f)) {
                        if (!grid.wide) lyrics = !lyrics
                        queue = false
                    }
                    val uri = androidx.compose.ui.platform.LocalUriHandler.current
                    Text(audio.error ?: when {
                        audio.buffering -> "正在缓冲…"
                        song.preview -> "试听 · 在 Apple Music 打开 ↗"
                        song.id.startsWith("download:") -> "已下载"
                        else -> "本地音乐"
                    }, Modifier.weight(1f).clickable(enabled = song.link != null) {
                        song.link?.let { runCatching { uri.openUri(it) } }
                    }, fontSize = 12.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        maxLines = 2, color = Color.White.copy(.85f))
                    Action(Icons.Rounded.QueueMusic, "播放队列", 29, Color.White.copy(if (queue) 1f else .69f)) {
                        queue = !queue; lyrics = false
                    }
                }

            }
            Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = grid.playerMargin),
                horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.size(86.dp, if (tight) 42.dp else 56.dp)
                    .clickable(onClickLabel = "收起播放页", onClick = close), contentAlignment = Alignment.Center) {
                    Box(Modifier.size(38.dp, 5.dp).background(Color.White.copy(.56f), CircleShape))
                }
                if (grid.wide) {
                    Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(36.dp)) {
                        Column(Modifier.weight(1f).fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally) {
                            if (grid.height > 520.dp) {
                                panel(Modifier.weight(1f).fillMaxWidth(), 0)
                            } else {
                                Cover(song, Modifier.weight(1f).aspectRatio(1f), 12.dp)
                            }
                            controls()
                        }
                        panel(Modifier.weight(1.1f).fillMaxHeight(), if (queue) 2 else 1)
                    }
                } else {
                    panel(Modifier.weight(1f).fillMaxWidth(), if (queue) 2 else if (lyrics) 1 else 0)
                    controls()
                }
            }
        }
    }
}
