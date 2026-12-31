package dev.amdl.mobile

import android.animation.ValueAnimator
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.view.Surface
import android.net.ConnectivityManager
import android.net.Uri
import android.view.TextureView
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player as VideoPlayer
import androidx.media3.common.VideoSize
import androidx.media3.datasource.FileDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import kotlinx.coroutines.*
import java.io.File

// Surface creation and crop changes can each deliver a callback without
// presenting a new frame. Count only changes to the texture timestamp.
internal class CoverFrames {
    private var last: Long? = null
    var count = 0L
        private set

    fun update(timestamp: Long): Boolean {
        if (last != timestamp) {
            last = timestamp
            count++
        }
        return count >= 2
    }

    fun reset() {
        last = null
        count = 0
    }
}

internal class MotionState(val file: File, val key: String?) {
    var source by mutableStateOf<Uri?>(null)
    var local by mutableStateOf(false)
    var paused by mutableStateOf(false)
    var failed by mutableStateOf(false)
    var rendered by mutableStateOf(false)
    var revision by mutableIntStateOf(0)
    var importing by mutableStateOf(false)

    fun refresh() {
        paused = false
        failed = false
        source = null
        rendered = false
        revision++
    }
}

@Composable
internal fun rememberMotion(song: Song, visible: Boolean): MotionState {
    val context = LocalContext.current
    val state = remember(song.id, song.link) {
        MotionState(MotionArtwork.file(context, song.id), MotionArtwork.catalogKey(song))
    }
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val active = lifecycle.isAtLeast(Lifecycle.State.RESUMED)
    val enabled = LocalAppearance.current.motion && visible && active && ValueAnimator.areAnimatorsEnabled()
    LaunchedEffect(state, state.revision, enabled) {
        state.source = null
        state.local = withContext(Dispatchers.IO) { state.file.isFile }
        if (!enabled || state.failed) return@LaunchedEffect
        if (state.local) {
            state.source = Uri.fromFile(state.file)
        } else if (state.key != null && BuildConfig.TOKEN_SERVICE_URL.isNotEmpty()) {
            val network = context.getSystemService(ConnectivityManager::class.java)
            if (network == null || network.isActiveNetworkMetered ||
                network.restrictBackgroundStatus == ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED) return@LaunchedEffect
            delay(250)
            try {
                state.source = MotionArtwork.lookup(state.key)?.let { Uri.parse(it) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Missing optional artwork must not interrupt the audio player.
                state.failed = true
            }
        }
    }
    return state
}

@Composable
internal fun MotionMenu(state: MotionState) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var menu by remember { mutableStateOf(false) }
    var remove by remember { mutableStateOf(false) }
    var pending by rememberSaveable { mutableStateOf<String?>(null) }
    fun notice(message: String) = Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { result ->
        val target = pending
        pending = null
        if (result == null || target != state.file.name) return@rememberLauncherForActivityResult
        scope.launch {
            state.importing = true
            try {
                withContext(Dispatchers.IO) {
                    require(result.scheme == "content")
                    checkNotNull(context.contentResolver.openInputStream(result)).use { MotionArtwork.install(state.file, it) }
                }
                state.refresh()
                notice("已设置动态封面")
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                notice("请选择可读取的 MP4，最长 60 秒、最大 24 MiB")
            } finally { state.importing = false }
        }
    }
    Box {
        Action(Icons.Rounded.MotionPhotosOn, "动态封面", 24) { menu = true }
        DropdownMenu(menu, { menu = false }) {
            if (!LocalAppearance.current.motion || !ValueAnimator.areAnimatorsEnabled()) {
                DropdownMenuItem(text = { Text("自动播放已关闭") }, enabled = false, onClick = {})
            } else if (state.failed) DropdownMenuItem(text = { Text("加载失败，重试") },
                onClick = { menu = false; state.refresh() })
            DropdownMenuItem(text = { Text(if (state.importing) "正在导入…" else "选择本地 MP4") },
                enabled = !state.importing, onClick = {
                    menu = false
                    pending = state.file.name
                    runCatching { picker.launch(arrayOf("video/mp4")) }.onFailure {
                        pending = null
                        notice("无法打开系统文件选择器")
                    }
                })
            if (state.local) DropdownMenuItem(text = { Text("移除本地封面") },
                enabled = !state.importing, onClick = { menu = false; remove = true })
        }
    }
    if (remove) AlertDialog(onDismissRequest = { remove = false },
        title = { Text("移除动态封面？") }, text = { Text("只删除本曲的应用内视频副本，保留原视频和音乐。") },
        confirmButton = { TextButton({
            remove = false
            scope.launch {
                if (withContext(Dispatchers.IO) { state.file.delete() || !state.file.exists() }) state.refresh()
                else notice("无法移除封面，请重试")
            }
        }) { Text("移除") } }, dismissButton = { TextButton({ remove = false }) { Text("取消") } })
}

private fun TextureView.crop(video: VideoSize) {
    if (width == 0 || height == 0 || video.width == 0 || video.height == 0) return
    val ratio = video.width * video.pixelWidthHeightRatio / video.height * height / width
    setTransform(Matrix().apply {
        setScale(maxOf(1f, ratio), maxOf(1f, 1f / ratio), width / 2f, height / 2f)
    })
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
internal fun MotionVideo(state: MotionState, playing: Boolean) {
    val source = state.source ?: return
    if (state.failed) return
    val context = LocalContext.current
    val local = source.scheme == "file"
    var rebuilt by remember(state, source, state.revision) { mutableStateOf(false) }
    key(state, source, state.revision, rebuilt) {
        val frames = remember { CoverFrames() }
        val texture = remember { TextureView(context).apply { isOpaque = false } }
        val player = remember {
            ExoPlayer.Builder(context).build().apply {
                volume = 0f
                repeatMode = VideoPlayer.REPEAT_MODE_ONE
                trackSelectionParameters = trackSelectionParameters.buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true)
                    .setMaxVideoSize(1080, 1080).setMaxVideoBitrate(4_000_000).build()
            }
        }
        AndroidView(factory = { texture }, modifier = Modifier.fillMaxSize())
        DisposableEffect(player) {
            var surface: Surface? = null
            fun detach() {
                player.clearVideoSurface()
                surface?.release()
                surface = null
                frames.reset()
                state.rendered = false
            }
            fun attach(buffer: SurfaceTexture) {
                if (surface != null) detach()
                surface = Surface(buffer)
                player.setVideoSurface(surface)
                texture.crop(player.videoSize)
            }
            texture.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                override fun onSurfaceTextureAvailable(buffer: SurfaceTexture, width: Int, height: Int) = attach(buffer)
                override fun onSurfaceTextureSizeChanged(buffer: SurfaceTexture, width: Int, height: Int) =
                    texture.crop(player.videoSize)
                override fun onSurfaceTextureDestroyed(buffer: SurfaceTexture): Boolean {
                    detach()
                    return true
                }
                override fun onSurfaceTextureUpdated(buffer: SurfaceTexture) {
                    val visible = !local || frames.update(buffer.timestamp)
                    if (visible && !state.rendered) state.rendered = true
                }
            }
            if (texture.isAvailable) texture.surfaceTexture?.let(::attach)
            player.addListener(object : VideoPlayer.Listener {
                override fun onVideoSizeChanged(videoSize: VideoSize) { texture.crop(videoSize) }
                override fun onPlayerError(error: PlaybackException) { state.failed = true }
            })
            val item = MediaItem.fromUri(source)
            val video = when {
                source.scheme == "file" -> ProgressiveMediaSource.Factory(FileDataSource.Factory()).createMediaSource(item)
                source.lastPathSegment?.endsWith(".mp4", true) == true ->
                    ProgressiveMediaSource.Factory(OkHttpDataSource.Factory(MotionArtwork.media)).createMediaSource(item)
                else -> HlsMediaSource.Factory(OkHttpDataSource.Factory(MotionArtwork.media)).createMediaSource(item)
            }
            player.setMediaSource(video)
            player.prepare()
            onDispose {
                texture.surfaceTextureListener = null
                detach()
                player.release()
            }
        }
        val shouldPlay = playing && !state.paused
        LaunchedEffect(player, shouldPlay) {
            if (!shouldPlay) return@LaunchedEffect
            if (!local) {
                delay(15000)
                if (!state.rendered) state.failed = true
                return@LaunchedEffect
            }
            // Recreate only the cover surface and decoder once. Pausing the
            // song or cover cancels this check and never affects the session.
            while (isActive) {
                val before = frames.count
                delay(5000)
                if (frames.count == before || frames.count < 2) {
                    state.rendered = false
                    if (rebuilt) state.failed = true else rebuilt = true
                    break
                }
            }
        }
        SideEffect { player.playWhenReady = shouldPlay }
    }
}
