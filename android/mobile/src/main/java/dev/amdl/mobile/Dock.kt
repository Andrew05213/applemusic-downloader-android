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

import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics

// Replay only the content layer behind each lens. Blur never touches controls.
@Composable
private fun Lens(layer: GraphicsLayer, dark: Boolean, modifier: Modifier, children: @Composable BoxScope.() -> Unit) {
    var origin by remember { mutableStateOf(Offset.Zero) }
    val blur = android.os.Build.VERSION.SDK_INT >= 31
    val base = if (dark) Color(0xff202023) else Color.White
    Box(modifier.onGloballyPositioned { origin = it.positionInRoot() }
        .shadow(12.dp, CircleShape, ambientColor = Color.Black.copy(.22f), spotColor = Color.Black.copy(.24f))
        .clip(CircleShape).background(base)) {
        if (blur) Box(Modifier.matchParentSize().blur(14.dp).drawBehind {
            scale(1.09f, 1.14f, center) {
                translate(-origin.x, -origin.y) { drawLayer(layer) }
            }
        })
        Box(Modifier.matchParentSize().background(base.copy(if (blur) .48f else .96f))
            .background(Brush.verticalGradient(listOf(Color.White.copy(.12f), Color.Transparent, Color.Black.copy(.035f))))
            .border(.7.dp, Brush.linearGradient(listOf(Color.White.copy(if (dark) .35f else .95f),
                Color.White.copy(.08f), Color.White.copy(.32f))), CircleShape))
        children()
    }
}

@Composable
fun BoxScope.Dock(layer: GraphicsLayer, dark: Boolean, page: Int, compact: Boolean,
                  song: Song, running: Boolean, navigate: (Int) -> Unit, open: () -> Unit,
                  toggle: () -> Unit, next: () -> Unit) {
    val shrink by animateFloatAsState(if (compact) 1f else 0f, spring(.84f, 360f), label = "dock")
    val side = (16 + shrink * 9).dp
    val height = (64 - shrink * 10).dp
    // Hide unblurred text in the gaps. Lenses still sample the original content layer.
    val surface = MaterialTheme.colorScheme.background
    Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth()
        .background(Brush.verticalGradient(0f to surface.copy(0f), .19f to surface, 1f to surface))
        .navigationBarsPadding().height((174 - shrink * 10).dp))
    Column(Modifier.align(Alignment.BottomCenter).navigationBarsPadding()
        .widthIn(max = 560.dp).fillMaxWidth().padding(horizontal = side, vertical = 9.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Lens(layer, dark, Modifier.fillMaxWidth().height(60.dp)) {
            Row(Modifier.fillMaxSize().clickable(onClick = open).padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Cover(song, Modifier.size(42.dp).semantics { contentDescription = "展开播放页" }, 10.dp)
                Column(Modifier.weight(1f).padding(horizontal = 10.dp)) { Title(song) }
                Action(if (running) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    if (running) "暂停" else "播放", 30, click = toggle)
                Action(Icons.Rounded.SkipNext, "下一首", 29, click = next)
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Lens(layer, dark, Modifier.weight(1f).height(height)) {
                BoxWithConstraints(Modifier.fillMaxSize().padding(5.dp)) {
                    val cell = maxWidth / 4
                    val offset by animateDpAsState(cell * page.coerceAtMost(3), spring(.78f, 430f), label = "selection")
                    if (page < 4) Box(Modifier.offset(x = offset).width(cell).fillMaxHeight()
                        .background(if (dark) Color.White.copy(.15f) else Color.Black.copy(.07f), CircleShape))
                    Row {
                        repeat(4) { i ->
                            val color = if (page == i) rose else LocalContentColor.current
                            Column(Modifier.width(cell).fillMaxHeight().clip(CircleShape).clickable { navigate(i) },
                                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                                Icon(navIcons[i], null, Modifier.size(25.dp), tint = color)
                                if (shrink < .65f) Text(pages[i], color = color, fontSize = 11.sp,
                                    lineHeight = 14.sp, fontWeight = FontWeight.SemiBold)
                                else Text(pages[i], color = color, fontSize = 10.sp, lineHeight = 12.sp)
                            }
                        }
                    }
                }
            }
            Lens(layer, dark, Modifier.size(height)) {
                Box(Modifier.fillMaxSize().clickable { navigate(4) }, contentAlignment = Alignment.Center) {
                    Icon(navIcons[4], "搜索", Modifier.size(30.dp), tint = if (page == 4) rose else LocalContentColor.current)
                }
            }
        }
    }
}
