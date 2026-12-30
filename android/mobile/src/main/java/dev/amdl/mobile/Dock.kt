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

import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics

@Composable
private fun Lens(dark: Boolean, modifier: Modifier, children: @Composable BoxScope.() -> Unit) {
    val base = if (dark) Color(0xff252528) else Color.White
    Box(modifier
        .shadow(12.dp, CircleShape, ambientColor = Color.Black.copy(.22f), spotColor = Color.Black.copy(.24f))
        .clip(CircleShape).background(base.copy(.88f))
        .border(1.dp, Brush.verticalGradient(listOf(Color.White.copy(if (dark) .23f else .92f),
            Color.White.copy(.04f), Color.Black.copy(.07f))), CircleShape)) {
        Box(Modifier.matchParentSize()
            .background(Brush.verticalGradient(
                0f to Color.White.copy(if (dark) .13f else .42f),
                .08f to Color.White.copy(if (dark) .055f else .15f),
                .55f to Color.Transparent,
                1f to Color.Black.copy(.035f))))
        children()
    }
}

@Composable
fun BoxScope.Dock(dark: Boolean, page: Int, compact: Boolean,
                  song: Song?, running: Boolean, navigate: (Int) -> Unit, open: () -> Unit,
                  toggle: () -> Unit, next: () -> Unit) {
    val shrink by animateFloatAsState(if (compact) 1f else 0f, spring(.84f, 360f), label = "dock")
    val grid = Grid.current
    val side = if (grid.wide) grid.margin else grid.margin - 4.dp + 12.dp * shrink
    val height = if (grid.iconOnly) grid.nav else grid.nav - 8.dp * shrink
    val surface = MaterialTheme.colorScheme.background
    Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth()
        .background(Brush.verticalGradient(listOf(Color.Transparent, surface.copy(.85f))))
        .navigationBarsPadding().height(if (song == null) grid.nav + 26.dp else grid.reserve + 18.dp))

    val mini: @Composable (Modifier) -> Unit = { mod ->
        if (song != null) Lens(dark, mod.height(grid.mini)) {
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
        Lens(dark, mod.height(height)) {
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
