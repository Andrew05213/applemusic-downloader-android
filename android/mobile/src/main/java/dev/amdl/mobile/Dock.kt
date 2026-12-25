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
            .background(Brush.verticalGradient(
                0f to Color.White.copy(if (dark) .13f else .42f),
                .08f to Color.White.copy(if (dark) .055f else .15f),
                .55f to Color.Transparent,
                1f to Color.Black.copy(.035f))))
        children()
    }
}

@Composable
fun BoxScope.Dock(layer: GraphicsLayer, dark: Boolean, page: Int, compact: Boolean,
                  song: Song, running: Boolean, navigate: (Int) -> Unit, open: () -> Unit,
                  toggle: () -> Unit, next: () -> Unit) {
    val shrink by animateFloatAsState(if (compact) 1f else 0f, spring(.84f, 360f), label = "dock")
    val grid = Grid.current
    val side = if (grid.wide) grid.margin else grid.margin - 4.dp + 5.dp * shrink
    val height = if (grid.iconOnly) grid.nav else grid.nav - 6.dp * shrink
    val surface = MaterialTheme.colorScheme.background
    // Fade the *blurred copy* into the original scroll surface rather than painting a shelf.
    var edge by remember { mutableStateOf(Offset.Zero) }
    Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth()
        .onGloballyPositioned { edge = it.positionInRoot() }
        .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
        .drawWithContent {
            drawContent()
            drawRect(Brush.verticalGradient(0f to Color.Transparent, .32f to Color.Black,
                1f to Color.Black), blendMode = BlendMode.DstIn)
        }
        .background(surface).navigationBarsPadding().height(grid.reserve + 18.dp)) {
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            Box(Modifier.fillMaxSize().blur(22.dp).drawBehind {
                translate(-edge.x, -edge.y) { drawLayer(layer) }
            }.drawWithContent {
                drawContent()
                drawRect(surface.copy(.55f))
            })
        }
    }

    val mini: @Composable (Modifier) -> Unit = { mod ->
        Lens(layer, dark, mod.height(grid.mini)) {
            Row(Modifier.fillMaxSize().clickable(onClick = open).padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Cover(song, Modifier.size(40.dp).semantics { contentDescription = "展开播放页" }, 10.dp)
                Column(Modifier.weight(1f).padding(horizontal = 9.dp)) { Title(song) }
                Action(if (running) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    if (running) "暂停" else "播放", 28, click = toggle)
                if (grid.width >= 350.dp && grid.font <= 1.5f)
                    Action(Icons.Rounded.SkipNext, "下一首", 27, click = next)
            }
        }
    }
    val tabs: @Composable (Modifier) -> Unit = { mod ->
        Lens(layer, dark, mod.height(height)) {
            BoxWithConstraints(Modifier.fillMaxSize().padding(4.dp)) {
                val cell = maxWidth / pages.size
                val offset by animateDpAsState(cell * page, spring(.91f, 410f), label = "selection")
                Box(Modifier.offset(x = offset).width(cell).fillMaxHeight()
                    .background(if (dark) Color.White.copy(.13f) else Color.Black.copy(.062f), CircleShape))
                Row {
                    pages.forEachIndexed { i, name ->
                        val color by animateColorAsState(if (page == i) rose else LocalContentColor.current,
                            tween(180), label = "tab tint")
                        Column(Modifier.width(cell).fillMaxHeight().clip(CircleShape).clickable { navigate(i) },
                            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                            Icon(navIcons[i], if (grid.iconOnly) name else null, Modifier.size(24.dp), tint = color)
                            if (!grid.iconOnly) Text(name, color = color, fontSize = 11.sp, maxLines = 1,
                                lineHeight = 14.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        }
    }
    val bounds = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().displayCutoutPadding()
        .widthIn(max = if (grid.wide) 880.dp else 540.dp).fillMaxWidth()
        .padding(horizontal = side, vertical = 9.dp)
    if (grid.wide) {
        Row(bounds, horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            mini(Modifier.weight(1f))
            tabs(Modifier.weight(1.1f))
        }
    } else {
        Column(bounds, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            mini(Modifier.fillMaxWidth())
            tabs(Modifier.fillMaxWidth())
        }
    }
}
