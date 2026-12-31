package dev.amdl.mobile

import android.app.Application
import androidx.media3.common.MediaItem
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import okhttp3.OkHttpClient

internal val Song.online get() = id.startsWith("stream:")

internal fun SourceTrack.stream(): Song {
    require(audioLink(url.toString()) == url)
    return Song("stream:" + BatchSources.fingerprint(url), label.title, label.artist.ifBlank { "在线音乐" },
        null, url.toString(), 0, null, false)
}

// Only explicitly supplied, cacheable progressive audio enters this source.
// The platform player continues to handle local files and uncached previews.
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class OnlineAudio(app: Application,
    client: OkHttpClient = OkHttpClient.Builder().followRedirects(false).build()) {
    private val db = StandaloneDatabaseProvider(app)
    private val cache = SimpleCache(app.cacheDir.resolve("stream-audio"),
        LeastRecentlyUsedCacheEvictor(128L * 1024 * 1024), db)
    private val upstream = OkHttpDataSource.Factory(client)
        .setContentTypePredicate { type ->
            type?.startsWith("audio/", true) == true || type?.startsWith("application/octet-stream", true) == true
        }
    internal val dataSource = CacheDataSource.Factory().setCache(cache)
        .setUpstreamDataSourceFactory(upstream).setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
    private val factory = ProgressiveMediaSource.Factory(dataSource)

    fun source(item: MediaItem, key: String) =
        factory.createMediaSource(item.buildUpon().setCustomCacheKey(key).build())

    fun clear() = cache.keys.forEach { cache.removeResource(it) }

    fun release() {
        cache.release()
        db.close()
    }
}
