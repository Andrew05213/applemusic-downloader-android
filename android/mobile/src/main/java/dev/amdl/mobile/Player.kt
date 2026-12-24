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
import kotlinx.coroutines.launch

private fun time(seconds: Int) = "${seconds / 60}:" + (seconds % 60).toString().padStart(2, '0')

@Composable
fun Player(song: Song, position: Float, playing: Boolean, favorite: Boolean,
           like: () -> Unit, toggle: () -> Unit, seek: (Float) -> Unit,
           select: (Int) -> Unit, close: () -> Unit) {
    var lyrics by remember { mutableStateOf(false) }
    var queue by remember { mutableStateOf(false) }
    val shift = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val threshold = with(LocalDensity.current) { 86.dp.toPx() }
    val progress = position / song.length
    val drag = rememberDraggableState { dy ->
        scope.launch { shift.snapTo((shift.value + dy).coerceAtLeast(0f)) }
    }
    BackHandler(lyrics || queue) { lyrics = false; queue = false }
    Box(Modifier.fillMaxSize().graphicsLayer { translationY = shift.value }
        .background(Color(0xff272336)).draggable(drag, Orientation.Vertical, onDragStopped = {
            if (shift.value > threshold || it > 1600) close()
            else shift.animateTo(0f, spring(.86f, 400f))
        })) {
        Crossfade(song.art, animationSpec = tween(550), label = "ambient") { art ->
            Image(Art.current[art], null, Modifier.fillMaxSize().scale(1.45f).blur(62.dp),
                contentScale = ContentScale.Crop)
        }
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(
            Color.Black.copy(.28f), Color.Black.copy(.22f), Color.Black.copy(.54f)))))
        CompositionLocalProvider(LocalContentColor provides Color.White) {
            Column(Modifier.fillMaxSize().systemBarsPadding().padding(horizontal = 28.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.fillMaxWidth().height(60.dp), contentAlignment = Alignment.Center) {
                    Box(Modifier.size(80.dp, 44.dp).clickable { close() }, contentAlignment = Alignment.Center) {
                        Box(Modifier.size(40.dp, 5.dp).background(Color.White.copy(.58f), CircleShape))
                    }
                }
                AnimatedContent(if (queue) 2 else if (lyrics) 1 else 0,
                    Modifier.weight(1f).fillMaxWidth(), label = "panel",
                    transitionSpec = {
                        (fadeIn(tween(330)) + scaleIn(initialScale = .93f)) togetherWith
                            (fadeOut(tween(190)) + scaleOut(targetScale = .94f))
                    }) { panel ->
                    when (panel) {
                        1 -> Lyrics(position, seek)
                        2 -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                            Text("播放队列", fontSize = 24.sp, fontWeight = FontWeight.Bold)
                            songs.forEach { track ->
                                Row(Modifier.fillMaxWidth().clickable { select(track.art); queue = false }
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
                                .shadow(22.dp, RoundedCornerShape(19.dp)), tween(440), label = "record") {
                                Cover(it, Modifier.fillMaxSize(), 19.dp)
                            }
                        }
                    }
                }
                Row(Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 10.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(song.title, fontSize = 24.sp, fontWeight = FontWeight.Bold, maxLines = 1,
                            overflow = TextOverflow.Ellipsis)
                        Text(song.artist, fontSize = 17.sp, color = Color.White.copy(.72f))
                    }
                    Action(if (favorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                        "收藏", 26, click = like)
                }
                Box(Modifier.fillMaxWidth().height(32.dp)
                    .pointerInput(song) { detectTapGestures { seek(it.x / size.width * song.length) } }
                    .pointerInput(song) { detectHorizontalDragGestures { change, _ ->
                        seek((change.position.x / size.width).coerceIn(0f, 1f) * song.length)
                    } }, contentAlignment = Alignment.CenterStart) {
                    Box(Modifier.fillMaxWidth().height(6.dp).background(Color.White.copy(.26f), CircleShape))
                    Box(Modifier.fillMaxWidth(progress.coerceIn(0f,1f)).height(6.dp).background(Color.White, CircleShape))
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(time(position.toInt()), fontSize = 12.sp, color = Color.White.copy(.76f))
                    Text("−" + time(song.length - position.toInt()), fontSize = 12.sp, color = Color.White.copy(.76f))
                }
                Row(Modifier.fillMaxWidth().height(98.dp), horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically) {
                    Action(Icons.Rounded.SkipPrevious, "上一首", 44) { select(song.art - 1) }
                    Action(if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        if (playing) "暂停" else "播放", 66, click = toggle)
                    Action(Icons.Rounded.SkipNext, "下一首", 44) { select(song.art + 1) }
                }
                Row(Modifier.fillMaxWidth().padding(bottom = 18.dp), horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically) {
                    Action(Icons.Rounded.Lyrics, "歌词", 26, Color.White.copy(if (lyrics) 1f else .69f)) {
                        lyrics = !lyrics; queue = false
                    }
                    Text("演示模式", fontSize = 12.sp, color = Color.White.copy(.65f))
                    Action(Icons.Rounded.QueueMusic, "播放队列", 29, Color.White.copy(if (queue) 1f else .69f)) {
                        queue = !queue; lyrics = false
                    }
                }
            }
        }
    }
}
