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

/** All player callbacks and UI commands run on the main thread. No player exists until first use. */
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

    private var engine: ExoPlayer? = null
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
        segmentStart = index.mod(queue.size)
        this.index = segmentStart
        position = 0f
        duration = 0f
        reported = false
        error = null
        // A store preview requires a new user gesture. Don't even preload a preview
        // from the end of a local playlist, or continue automatically after one.
        var end = segmentStart + 1
        if (!queue[segmentStart].preview) {
            while (end < queue.size && !queue[end].preview) end++
        }
        val segment = queue.subList(segmentStart, end).map { track ->
            MediaItem.Builder().setMediaId(track.id).setUri(requireNotNull(track.source)).build()
        }
        val player = engine ?: ExoPlayer.Builder(getApplication<Application>())
            .setAudioAttributes(AudioAttributes.DEFAULT, true)
            .setHandleAudioBecomingNoisy(true)
            .build().also { engine = it; it.addListener(this) }
        player.setMediaItems(segment, 0, 0L)
        player.prepare()
        player.play()
    }

    fun toggle() {
        val player = engine ?: return
        error = null
        when {
            player.playbackState == Player.STATE_ENDED || player.playbackState == Player.STATE_IDLE ->
                select(index)
            player.playWhenReady -> pause()
            else -> player.play()
        }
    }

    fun seek(seconds: Float) {
        val player = engine ?: return
        if (!seconds.isFinite() || !player.isCurrentMediaItemSeekable || duration <= 0f) return
        player.seekTo((seconds.coerceIn(0f, duration) * 1000).toLong())
        readTimes(player)
    }

    fun pause() {
        engine?.pause()
    }

    private fun readTimes(player: Player) {
        // In particular the store's full track duration is NOT the preview duration.
        duration = player.duration.coerceAtLeast(0L) / 1000f
        position = player.currentPosition.coerceAtLeast(0L) / 1000f
    }

    override fun onEvents(player: Player, events: Player.Events) {
        if (player !== engine) return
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
        engine?.removeListener(this)
        engine?.release()
        engine = null
        queue = emptyList()
        index = -1
        position = 0f
        duration = 0f
        running = false
        buffering = false
        error = null
    }

    override fun onCleared() {
        clear()
        super.onCleared()
    }
}
