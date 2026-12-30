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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.core.view.WindowCompat
import kotlinx.coroutines.delay

data class Song(val title: String, val artist: String, val art: Int, val length: Int)
val songs = listOf(
    Song("落日巡游", "林屿 & The Coast", 0, 224),
    Song("红色来信", "许知夏", 1, 198),
    Song("Tidal", "Ocean Archive", 2, 252),
    Song("月光落在山顶", "蒋川", 3, 188),
    Song("Summer Radio", "No. 9", 4, 215),
    Song("Blue Hour", "Miles Ray", 5, 242),
    Song("一朵花的时间", "小满", 6, 206),
    Song("深林", "空山乐队", 7, 264),
    Song("Soft Metal", "NOVA", 8, 187)
)
val rose = Color(0xFFFA3156)
val pages = listOf("主页", "新发现", "资料库", "下载", "搜索")
val navIcons = listOf(Icons.Rounded.Home, Icons.Rounded.Explore, Icons.Rounded.LibraryMusic,
    Icons.Rounded.FileDownload, Icons.Rounded.Search)

class MusicActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val systemDark = isSystemInDarkTheme()
            var dark by rememberSaveable { mutableStateOf(systemDark) }
            var expanded by rememberSaveable { mutableStateOf(false) }
            SideEffect {
                val controller = WindowCompat.getInsetsController(window, window.decorView)
                controller.isAppearanceLightStatusBars = !dark && !expanded
                controller.isAppearanceLightNavigationBars = !dark && !expanded
            }
            val covers = remember {
                val sheet = BitmapFactory.decodeResource(resources, R.drawable.records)
                val side = sheet.width / 3
                List(9) { Bitmap.createBitmap(sheet, it % 3 * side + 3, it / 3 * side + 3,
                    side - 6, side - 6).asImageBitmap() }
            }
            MaterialTheme(colorScheme = if (dark) darkColorScheme(primary = rose,
                background = Color(0xff101012)) else lightColorScheme(primary = rose,
                background = Color(0xfffafafa))) {
                BoxWithConstraints(Modifier.fillMaxSize()) {
                    val grid = Rhythm(maxWidth, maxHeight, LocalDensity.current.fontScale)
                    CompositionLocalProvider(Grid provides grid, Art provides covers,
                        LocalContentColor provides MaterialTheme.colorScheme.onBackground) {
                        Music(dark, { dark = !dark }, expanded) { expanded = it }
                    }
                }
            }
        }
    }
}

@Composable
fun Music(dark: Boolean, theme: () -> Unit, open: Boolean, expand: (Boolean) -> Unit) {
    val context = LocalContext.current
    val prefs = remember(context) { context.getSharedPreferences("preview_library_v1", 0) }
    var index by rememberSaveable { mutableIntStateOf(songs.indexOfFirst { it.art == prefs.getInt("art", 0) }.coerceAtLeast(0)) }
    var page by rememberSaveable { mutableIntStateOf(0) }
    var position by rememberSaveable { mutableFloatStateOf(0f) }
    var running by rememberSaveable { mutableStateOf(false) }
    var favorites by rememberSaveable { mutableIntStateOf(prefs.getInt("favorites", 1)) }
    var compact by remember { mutableStateOf(false) }
    val song = songs[index]
    val back = rememberGraphicsLayer()
    val select: (Int) -> Unit = {
        index = it.mod(songs.size)
        prefs.edit().putInt("art", songs[index].art).apply()
        position = 0f
    }
    LaunchedEffect(running, index) {
        while (running) {
            delay(100)
            position += 0.1f
            if (position >= song.length) select(index + 1)
        }
    }
    BackHandler(open || page != 0) { if (open) expand(false) else page = 0 }
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Box(Modifier.fillMaxSize().drawWithContent {
            back.record { this@drawWithContent.drawContent() }
            drawLayer(back)
        }) {
            key(page) {
                Browse(page, favorites, theme, dark, { compact = it }) { select(it); expand(true) }
            }
        }
        Dock(back, dark, page, compact, song, running, { page = it }, { expand(true) },
            { running = !running }, { select(index + 1) })
        AnimatedVisibility(open,
            enter = fadeIn(tween(300)) + slideInVertically(tween(440, easing = LinearOutSlowInEasing)) { it / 4 },
            exit = fadeOut(tween(240)) + slideOutVertically(tween(300)) { it / 4 }) {
            Player(song, position, running, favorites and (1 shl song.art) != 0,
                { favorites = favorites xor (1 shl song.art); prefs.edit().putInt("favorites", favorites).apply() }, { running = !running },
                { position = it.coerceIn(0f, song.length.toFloat()) }, select, { expand(false) })
        }
    }
}

val Art = staticCompositionLocalOf<List<ImageBitmap>> { error("No covers") }

@Composable
fun Cover(song: Song, modifier: Modifier, radius: Dp = 10.dp) {
    Image(Art.current[song.art], null, modifier.clip(RoundedCornerShape(radius)),
        contentScale = ContentScale.Crop)
}

@Composable
fun Action(icon: ImageVector, label: String, size: Int = 25, color: Color = LocalContentColor.current, click: () -> Unit) {
    IconButton(onClick = click, modifier = Modifier.size(maxOf(size + 8, 48).dp)) {
        Icon(icon, label, Modifier.size(size.dp), tint = color)
    }
}
