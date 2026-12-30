package dev.amdl.mobile

import android.app.Application
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

fun Song.canPlay(): Boolean {
    val url = source ?: return false
    if (preview) return Catalog.isPreview(url)
    val uri = Uri.parse(url)
    return when (uri.scheme) {
        "content", "android.resource" -> !uri.authority.isNullOrEmpty()
        "file" -> !uri.path.isNullOrEmpty()
        "https" -> !uri.host.isNullOrEmpty() && uri.userInfo == null && !Catalog.isPreview(url)
        else -> false
    }
}

/** Service-owned state. All session commands and callbacks run on the main thread. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class Playback(app: Application) : AndroidViewModel(app), Player.Listener {
    var queue by mutableStateOf(emptyList<Song>())
        private set
    var index by mutableIntStateOf(-1)
        private set
    val current: Song? get() = queue.getOrNull(index)
    var position by mutableFloatStateOf(0f)
        private set
    var duration by mutableFloatStateOf(0f)
        private set
    var running by mutableStateOf(false)
        private set
    var buffering by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var onPlayed: (Song) -> Unit = {}

    internal val engine = ExoPlayer.Builder(app)
        .setAudioAttributes(AudioAttributes.DEFAULT, true)
        .setHandleAudioBecomingNoisy(true)
        .setWakeMode(C.WAKE_MODE_LOCAL)
        .build().also { it.addListener(this) }
    private var polling: Job? = null
    private var segmentStart = 0
    private var reported = false

    fun play(items: List<Song>, start: Int) {
        if (items.getOrNull(start)?.canPlay() != true) {
            error = "这首歌没有可用的播放地址"
            return
        }
        queue = items.filter { it.canPlay() }
        select(items.take(start).count { it.canPlay() })
    }

    fun select(index: Int) {
        if (queue.isEmpty()) return
        val selected = index.mod(queue.size)
        this.index = selected
        position = 0f
        duration = 0f
        reported = false
        error = null
        // Include previous local tracks for system controls. Never put a preview
        // into a continuous playlist, even as a preloaded neighbor.
        segmentStart = selected
        var end = selected + 1
        if (!queue[selected].preview) {
            while (segmentStart > 0 && !queue[segmentStart - 1].preview) segmentStart--
            while (end < queue.size && !queue[end].preview) end++
        }
        val segment = queue.subList(segmentStart, end).mapIndexed { offset, track ->
            val metadata = MediaMetadata.Builder()
                .setTitle(track.title)
                .setArtist(track.artist)
                .build()
            // Local Song ids can include document URIs. Use opaque queue indices in the session.
            MediaItem.Builder().setMediaId((segmentStart + offset).toString())
                .setMediaMetadata(metadata).setUri(requireNotNull(track.source)).build()
        }
        val player = engine
        player.setMediaItems(segment, selected - segmentStart, 0L)
        player.prepare()
        player.play()
    }

    fun toggle() {
        if (queue.isEmpty()) return
        val player = engine
        error = null
        when {
            player.playbackState == Player.STATE_ENDED || player.playbackState == Player.STATE_IDLE ->
                select(index)
            player.playWhenReady -> pause()
            else -> player.play()
        }
    }

    fun seek(seconds: Float) {
        if (queue.isEmpty()) return
        val player = engine
        if (!seconds.isFinite() || !player.isCurrentMediaItemSeekable || duration <= 0f) return
        player.seekTo((seconds.coerceIn(0f, duration) * 1000).toLong())
        readTimes(player)
    }

    fun pause() {
        engine.pause()
    }

    private fun readTimes(player: Player) {
        // In particular the store's full track duration is NOT the preview duration.
        duration = player.duration.coerceAtLeast(0L) / 1000f
        position = player.currentPosition.coerceAtLeast(0L) / 1000f
    }

    override fun onEvents(player: Player, events: Player.Events) {
        if (player !== engine || player.mediaItemCount == 0) return
        val active = segmentStart + player.currentMediaItemIndex
        if (active != index) {
            index = active
            reported = false
        }
        running = player.isPlaying
        buffering = player.playbackState == Player.STATE_BUFFERING
        readTimes(player)
        if (running) {
            if (polling == null) polling = viewModelScope.launch {
                while (true) {
                    delay(150)
                    readTimes(player)
                }
            }
            if (!reported) {
                reported = true
                current?.let(onPlayed)
            }
        } else {
            polling?.cancel()
            polling = null
        }
    }

    override fun onPlayerError(error: PlaybackException) {
        // Never surface the exception message: it may include a signed media URL or local path.
        this.error = when (error.errorCode) {
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> "网络不可用或连接超时，请重试"
            PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS -> "音频地址已失效或服务暂不可用"
            PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND,
            PlaybackException.ERROR_CODE_IO_NO_PERMISSION -> "无法读取音频，请重新选择文件"
            PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED -> "设备不支持此音频格式"
            else -> "音频播放失败（${error.errorCode}）"
        }
    }

    fun clear() {
        polling?.cancel()
        polling = null
        engine.stop()
        engine.clearMediaItems()
        queue = emptyList()
        index = -1
        position = 0f
        duration = 0f
        running = false
        buffering = false
        error = null
    }

    override fun onCleared() {
        engine.removeListener(this)
        engine.release()
        super.onCleared()
    }
}
