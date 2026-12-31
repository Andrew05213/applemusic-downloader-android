package dev.amdl.mobile

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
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
    val motion = rememberMotion(song, grid.wide || !lyrics && !queue)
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
                listOf(Color(0xff814455), Color(0xff211a32), Color(0xff0b0a10)))))
        }
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(
            Color.Black.copy(.42f), Color.Black.copy(.30f), Color.Black.copy(.54f)))))
        // The cover blends into the controls and the second pane without tinting the lyrics.
        val edgeCover = !grid.short && grid.height >= 620.dp && grid.font <= 1.3f
        val showEdge = edgeCover && (grid.wide || (!lyrics && !queue))
        val width = if (grid.wide) grid.width * .51f else grid.width
        val height = minOf(width * 1.30f, grid.height * .70f)
        val artworkBounds = Modifier.size(width, height)
        AnimatedVisibility(showEdge, enter = fadeIn(tween(360)), exit = fadeOut(tween(220))) {
            Crossfade(song, artworkBounds.graphicsLayer {
                compositingStrategy = CompositingStrategy.Offscreen
            }.drawWithContent {
                drawContent()
                drawRect(Brush.verticalGradient(0f to Color.Black, .63f to Color.Black,
                    .87f to Color.Black.copy(.35f), 1f to Color.Transparent), blendMode = BlendMode.DstIn)
                if (grid.wide) drawRect(Brush.horizontalGradient(.65f to Color.Black, 1f to Color.Transparent),
                    blendMode = BlendMode.DstIn)
            }, tween(520), label = "artwork") { track ->
                if (track.artwork != null) {
                    coil.compose.AsyncImage(track.artwork, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                } else {
                    Box(Modifier.fillMaxSize().background(Brush.linearGradient(listOf(
                        Color(0xffc96a72), Color(0xff7d415b), Color(0xff302540)))), contentAlignment = Alignment.Center) {
                        Icon(Icons.Rounded.MusicNote, null, Modifier.fillMaxSize(.46f), tint = Color.White.copy(.89f))
                    }
                }
            }
        }
        // A TextureView needs a live surface outside the poster's offscreen
        // crossfade. Keep the poster underneath until the first frame arrives.
        if (showEdge && motion.source != null && !motion.failed) {
            Box(artworkBounds) {
                MotionVideo(motion, playing)
                if (motion.rendered) {
                    val shade = Color(0xff100d18)
                    Box(Modifier.matchParentSize().background(Brush.verticalGradient(
                        0f to shade.copy(.20f), .25f to Color.Transparent, .62f to Color.Transparent, 1f to shade)))
                    if (grid.wide) Box(Modifier.matchParentSize().background(Brush.horizontalGradient(
                        .62f to Color.Transparent, 1f to shade)))
                }
            }
        }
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
                        2 -> LazyColumn(Modifier.fillMaxSize()) {
                            item {
                                Text("播放队列", fontSize = 24.sp, fontWeight = FontWeight.Bold)
                                QueueOptions(audio)
                            }
                            itemsIndexed(audio.queue) { i, track ->
                                Row(Modifier.fillMaxWidth().clickable { audio.select(i); queue = false }
                                    .padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Cover(track, Modifier.size(44.dp), 7.dp)
                                    Spacer(Modifier.width(12.dp))
                                    Column(Modifier.weight(1f)) { Title(track) }
                                    if (i > 0) Action(Icons.Rounded.KeyboardArrowUp, "上移", 22) { audio.edit(i, false) }
                                    Action(Icons.Rounded.RemoveCircleOutline, "从队列移除", 21) {
                                        if (audio.queue.size == 1) close()
                                        audio.edit(i, true)
                                    }
                                }
                            }
                        }
                        else -> if (edgeCover) Spacer(Modifier.fillMaxSize()) else Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            val scale by animateFloatAsState(if (playing) 1f else .93f,
                                tween(380), label = "cover")
                            Crossfade(song, Modifier.aspectRatio(1f).scale(scale)
                                .shadow(22.dp, RoundedCornerShape(grid.coverRadius)), tween(440), label = "record") {
                                Box(Modifier.fillMaxSize().clip(RoundedCornerShape(grid.coverRadius))) {
                                    Cover(it, Modifier.fillMaxSize(), grid.coverRadius)
                                    if (it.id == song.id) MotionVideo(motion, playing)
                                }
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
                    MotionMenu(motion)
                    if (!song.online) Action(if (favorite) Icons.Rounded.Star else Icons.Rounded.StarBorder,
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
                    Action(Icons.Rounded.SkipPrevious, "上一首", 44) { audio.next(-1) }
                    Action(if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        if (playing) "暂停" else "播放", if (tight) 54 else 66, click = audio::toggle)
                    Action(Icons.Rounded.SkipNext, "下一首", 44) { audio.next(1) }
                }
                if (!tight) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.VolumeDown, null, Modifier.size(18.dp), tint = Color.White.copy(.7f))
                    Slider(audio.volume, audio::adjustVolume,
                        Modifier.weight(1f).padding(horizontal = 8.dp).semantics { contentDescription = "播放器音量" },
                        colors = SliderDefaults.colors(thumbColor = Color.White, activeTrackColor = Color.White.copy(.82f),
                            inactiveTrackColor = Color.White.copy(.25f)))
                    Icon(Icons.Rounded.VolumeUp, null, Modifier.size(18.dp), tint = Color.White.copy(.7f))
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
                        song.online -> "在线播放"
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
                Box(Modifier.fillMaxWidth().height(if (tight) 48.dp else 56.dp), contentAlignment = Alignment.Center) {
                    Box(Modifier.width(86.dp).fillMaxHeight().clickable(onClickLabel = "收起播放页", onClick = close),
                        contentAlignment = Alignment.Center) {
                        Box(Modifier.size(44.dp, 5.dp).background(Color.White.copy(.72f), CircleShape))
                    }
                    if (motion.rendered && playing) Box(Modifier.align(Alignment.CenterEnd)
                        .background(Color.Black.copy(.30f), CircleShape)) {
                        Action(if (motion.paused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                            if (motion.paused) "播放动态封面" else "暂停动态封面", 21) {
                            motion.paused = !motion.paused
                        }
                    }
                }
                if (grid.wide) {
                    Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(36.dp)) {
                        Column(Modifier.weight(1f).fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally) {
                            if (grid.height > 520.dp) {
                                panel(Modifier.weight(1f).fillMaxWidth(), 0)
                            } else {
                                Box(Modifier.weight(1f).aspectRatio(1f).clip(RoundedCornerShape(12.dp))) {
                                    Cover(song, Modifier.fillMaxSize(), 12.dp)
                                    MotionVideo(motion, playing)
                                }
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

@Composable
private fun QueueOptions(audio: Playback) {
    var timer by remember { mutableStateOf(false) }
    var cleared by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
        Action(Icons.Rounded.Shuffle, "随机播放", 22, if (audio.shuffled) rose else Color.White, audio::shuffle)
        val single = audio.repeat == androidx.media3.common.Player.REPEAT_MODE_ONE
        Action(if (single) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat,
            if (single) "单曲循环" else if (audio.repeat == 0) "顺序播放" else "列表循环",
            22, if (audio.repeat != 0) rose else Color.White, audio::cycleRepeat)
        Box {
            TextButton({ timer = true }) {
                Text(if (audio.minutesLeft > 0) "${audio.minutesLeft} 分钟后暂停" else "睡眠定时", color = Color.White)
            }
            DropdownMenu(timer, { timer = false }) {
                for (minutes in listOf(15, 30, 45, 60, 0)) DropdownMenuItem(
                    text = { Text(if (minutes > 0) "$minutes 分钟" else "关闭定时") },
                    onClick = { audio.timer(minutes); timer = false })
            }
        }
        TextButton({ audio.clearStreams(); cleared = true }) {
            Text(if (cleared) "已请求清理" else "清理播放缓存", color = Color.White)
        }
    }
}
