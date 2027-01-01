package dev.amdl.mobile

import android.content.ComponentName
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.IBinder
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.foundation.lazy.rememberLazyListState
import kotlinx.coroutines.launch
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.*
import androidx.core.view.WindowCompat
import coil.compose.AsyncImage
import dev.amdl.wrapper.lite.LiteAccountModel
import dev.amdl.wrapper.lite.WrapperLiteRuntime

data class Song(
    val id: String, val title: String, val artist: String, val artwork: String?,
    val source: String?, val length: Int, val link: String?, val preview: Boolean,
    val suffix: String? = null, val tags: Map<String, String> = emptyMap()
)
val rose = Color(0xFFFA3156)
val pages = listOf("主页", "新发现", "资料库", "下载", "搜索")
val navIcons = listOf(Icons.Rounded.Home, Icons.Rounded.Explore, Icons.Rounded.LibraryMusic,
    Icons.Rounded.FileDownload, Icons.Rounded.Search)

class MusicActivity : ComponentActivity() {
    internal var playerService by mutableStateOf<PlaybackService?>(null)
        private set
    private var bindFailed by mutableStateOf(false)
    private var bound = false
    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            playerService = (binder as PlaybackService.LocalBinder).service
        }

        override fun onServiceDisconnected(name: ComponentName) {
            playerService = null
        }

        override fun onBindingDied(name: ComponentName) = connectPlayer()
        override fun onNullBinding(name: ComponentName) { bindFailed = true }
    }

    private fun connectPlayer() {
        if (bound) unbindService(connection)
        playerService = null
        val intent = Intent(this, PlaybackService::class.java).setAction(PlaybackService.LOCAL)
        bound = bindService(intent, connection, BIND_AUTO_CREATE)
        bindFailed = !bound
    }
    private val settings by viewModels<AppSettings>()
    val directory by viewModels<Directory>()
    val downloads by viewModels<Downloads>()
    private val account by viewModels<LiteAccountModel>()

    private fun receive(intent: Intent?) {
        if (intent?.action != Intent.ACTION_SEND || intent.type != "text/plain") return
        val text = runCatching { intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString() }.getOrNull() ?: return
        SharedCollection.parse(text)?.let { downloads.incoming = it }
    }

    override fun onResume() {
        super.onResume()
        downloads.direct.recheck()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        receive(intent)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WrapperLiteRuntime.initialize(application)
        WrapperNative.attach(this)
        if (savedInstanceState == null) receive(intent)
        enableEdgeToEdge()
        connectPlayer()
        setContent {
            val service = playerService
            if (service == null) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    if (bindFailed) Button(onClick = ::connectPlayer) { Text("重新连接播放器") }
                    else CircularProgressIndicator(color = rose)
                }
                return@setContent
            }
            val playback = service.playback
            val library = service.library
            val dark = settings.appearance.theme.dark(isSystemInDarkTheme())
            var expanded by rememberSaveable { mutableStateOf(false) }
            val open = expanded && playback.current != null
            SideEffect {
                val controller = WindowCompat.getInsetsController(window, window.decorView)
                controller.isAppearanceLightStatusBars = !dark && !open
                controller.isAppearanceLightNavigationBars = !dark && !open
            }
            MaterialTheme(colorScheme = if (dark) darkColorScheme(primary = rose,
                background = Color(0xff101012)) else lightColorScheme(primary = rose,
                background = Color(0xfffafafa))) {
                BoxWithConstraints(Modifier.fillMaxSize()) {
                    val grid = Rhythm(maxWidth, maxHeight, LocalDensity.current.fontScale)
                    CompositionLocalProvider(Grid provides grid, LocalAppearance provides settings.appearance,
                        LocalContentColor provides MaterialTheme.colorScheme.onBackground) {
                        Music(directory, library, downloads, playback, account, settings, dark, open) { expanded = it }
                    }
                }
            }
        }
    }

    override fun onDestroy() {
        if (bound) unbindService(connection)
        bound = false
        super.onDestroy()
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Music(dir: Directory, lib: Library, downloads: Downloads, audio: Playback, account: AccountController,
                  settings: AppSettings, dark: Boolean, open: Boolean, expand: (Boolean) -> Unit) {
    var page by rememberSaveable { mutableIntStateOf(0) }
    var accountOpen by rememberSaveable { mutableStateOf(false) }
    var settingsOpen by rememberSaveable { mutableStateOf(false) }
    val holder = rememberSaveableStateHolder()
    val lists = pages.mapIndexed { index, _ ->
        if (index == 4) key(dir.country, dir.kind, dir.query) { rememberLazyListState() }
        else rememberLazyListState()
    }
    val discoveringDetail = page == 1 && dir.discoveryDetail.detail != null
    val scroll = if (discoveringDetail || page == 4 && dir.matches.detail != null)
        rememberLazyListState() else lists[page]
    val scope = rememberCoroutineScope()
    fun navigate(target: Int) {
        if (target == page) scope.launch { scroll.animateScrollToItem(0) }
        page = target
    }
    SourceSettings(downloads.shares)
    downloads.batch?.let { draft ->
        BatchPage(downloads, draft) { accepted ->
            downloads.batch = null
            if (accepted) {
                if (accountOpen) account.leave()
                accountOpen = false
                settingsOpen = false
                page = 3
                scope.launch { lists[3].scrollToItem(0) }
            }
        }
        return
    }
    downloads.incoming?.let { share ->
        LaunchedEffect(share) {
            if (accountOpen) account.leave()
            accountOpen = false
            settingsOpen = false
            expand(false)
            downloads.shares.clearMessage()
            downloads.address = share.link
            downloads.incoming = null
            page = 3
        }
    }
    if (page == 3) {
        val address = downloads.address
        LaunchedEffect(page, address) {
            if (SharedCollection.parse(address) != null) lists[3].scrollToItem(0)
        }
    }
    if (accountOpen) {
        AccountPage(account, downloads) { accountOpen = false }
        return
    }
    if (settingsOpen) {
        holder.SaveableStateProvider("settings") {
            SettingsPage(settings, dir, downloads, account, lib, dark,
                close = { settingsOpen = false }, showAccount = { accountOpen = true },
                showDownloads = { settingsOpen = false; navigate(3) })
        }
        return
    }
    val compact by remember(scroll) {
        derivedStateOf { scroll.firstVisibleItemIndex > 0 || scroll.firstVisibleItemScrollOffset > 100 }
    }
    val song = audio.current
    BackHandler(open || page != 0) {
        when {
            open -> expand(false)
            discoveringDetail -> dir.leaveDiscoveryDetail()
            page == 4 && dir.nested -> dir.back()
            else -> page = 0
        }
    }
    val background = MaterialTheme.colorScheme.background
    Box(Modifier.fillMaxSize().background(background)) {
        if (page == 3) Box(Modifier.fillMaxWidth().height(360.dp).background(
            Brush.verticalGradient(listOf(rose.copy(if (dark) .16f else .09f), Color.Transparent))))
        holder.SaveableStateProvider(page) {
            Browse(page, dir, lib, downloads, audio, {
                settings.change(settings.appearance.copy(theme = if (dark) ThemeMode.LIGHT else ThemeMode.DARK))
            }, dark, scroll, ::navigate, { accountOpen = true }, { settingsOpen = true }) { items, index ->
                audio.play(items, index)
                if (audio.current?.id == items.getOrNull(index)?.id) expand(true)
            }
        }
        if (!WindowInsets.isImeVisible) Dock(dark, page, compact && settings.appearance.compactDock, song, audio.running, ::navigate,
            { expand(true) }, audio::toggle, { audio.next(1) })
        AnimatedVisibility(open && song != null,
            enter = fadeIn(tween(300)) + slideInVertically(tween(440, easing = LinearOutSlowInEasing)) { it / 4 },
            exit = fadeOut(tween(240)) + slideOutVertically(tween(300)) { it / 4 }) {
            if (song != null) Player(song, audio, lib.favorites.any { it.id == song.id },
                { lib.toggle(song) }, { expand(false) })
        }
    }
}

@Composable
fun Cover(song: Song, modifier: Modifier, radius: Dp = 10.dp) {
    Box(modifier.clip(RoundedCornerShape(radius)).background(
        Brush.linearGradient(listOf(Color(0xffbc5269), Color(0xff4a355a)))), contentAlignment = Alignment.Center) {
        Icon(Icons.Rounded.MusicNote, null, Modifier.fillMaxSize(.45f), tint = Color.White.copy(.7f))
        if (song.artwork != null) AsyncImage(song.artwork, null, Modifier.matchParentSize(), contentScale = ContentScale.Crop)
    }
}

@Composable
fun Action(icon: ImageVector, label: String, size: Int = 25, color: Color = LocalContentColor.current, click: () -> Unit) {
    IconButton(onClick = click, modifier = Modifier.size(maxOf(size + 8, 48).dp)) {
        Icon(icon, label, Modifier.size(size.dp), tint = color)
    }
}
