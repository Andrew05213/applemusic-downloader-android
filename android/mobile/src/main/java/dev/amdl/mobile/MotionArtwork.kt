package dev.amdl.mobile

import android.content.Context
import android.media.MediaMetadataRetriever
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

internal object MotionArtwork {
    private const val LIMIT = 24L * 1024 * 1024
    private val songKey = Regex("apple:([a-z]{2}):([1-9][0-9]{0,17})")
    private val variants = listOf("motionDetailSquare", "motionSquareVideo1x1", "motionDetailTall", "motionTallVideo3x4")

    fun file(context: Context, id: String): File {
        val key = MessageDigest.getInstance("SHA-256").digest(id.toByteArray())
            .joinToString("") { "%02x".format(it) }
        return File(context.filesDir, "motion/$key.mp4")
    }

    // Copy the selected clip rather than retaining an extra document grant.
    // Reject before replacing a working clip, including on cancelled imports.
    suspend fun install(target: File, input: InputStream) = withContext(Dispatchers.IO) {
        val folder = requireNotNull(target.parentFile)
        check(folder.isDirectory || folder.mkdirs())
        val temp = File.createTempFile("art-", ".tmp", folder)
        try {
            temp.outputStream().use { output ->
                val buffer = ByteArray(65536)
                var count = 0L
                while (true) {
                    ensureActive()
                    val n = input.read(buffer)
                    if (n < 0) break
                    count += n
                    require(count <= LIMIT)
                    output.write(buffer, 0, n)
                }
            }
            val reader = MediaMetadataRetriever()
            try {
                reader.setDataSource(temp.path)
                require(reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO) == "yes")
                require(reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE) == "video/mp4")
                require((reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L) in 1L..60000L)
            } finally { reader.release() }
            ensureActive()
            check(temp.renameTo(target))
        } finally { temp.delete() }
    }

    fun allowed(source: String): Boolean {
        val url = source.toHttpUrlOrNull() ?: return false
        return source.length <= 4096 && url.isHttps && url.port == 443 && url.username.isEmpty() &&
            url.password.isEmpty() && (url.host.endsWith(".apple.com") || url.host.endsWith(".mzstatic.com"))
    }

    fun catalogKey(song: Song): String? {
        if (songKey.matches(song.id)) return song.id
        val link = song.link ?: return null
        val parsed = try { Catalog.query(link, "us") } catch (_: IOException) { return null }
        return parsed.track?.let { "apple:${parsed.region}:$it" }
    }

    fun source(json: JSONObject): String? {
        val data = json.optJSONArray("data")?.optJSONObject(0) ?: return null
        val video = data.optJSONObject("relationships")?.optJSONObject("albums")
            ?.optJSONArray("data")?.optJSONObject(0)?.optJSONObject("attributes")
            ?.optJSONObject("editorialVideo") ?: return null
        return variants.firstNotNullOfOrNull { key ->
            video.optJSONObject(key)?.optString("video")?.trim()?.takeIf(::allowed)
        }
    }

    private val catalog by lazy {
        OkHttpClient.Builder().followRedirects(false).retryOnConnectionFailure(false)
            .callTimeout(10, TimeUnit.SECONDS).build()
    }

    // Separate transport for the video, including every HLS playlist and segment.
    // No account headers or redirects are forwarded from the catalog.
    val media by lazy {
        OkHttpClient.Builder().followRedirects(false).callTimeout(15, TimeUnit.SECONDS)
            .addInterceptor { chain ->
                val request = chain.request()
                if (!allowed(request.url.toString())) throw IOException("Unsupported artwork host")
                chain.proceed(request)
            }.build()
    }

    suspend fun lookup(key: String): String? = withContext(Dispatchers.IO) {
        val match = songKey.matchEntire(key) ?: return@withContext null
        val (region, id) = match.destructured
        val endpoint = BuildConfig.TOKEN_SERVICE_URL
        if (endpoint.isEmpty() || BuildConfig.M3_FIXTURE) return@withContext null
        val token = DeveloperTokenService(endpoint).fetch()
        ensureActive()
        val request = Request.Builder().url("https://api.music.apple.com/v1/catalog/$region/songs/$id" +
            "?include=albums&extend%5Balbums%5D=editorialVideo")
            .header("Authorization", "Bearer $token").build()
        catalog.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return@withContext null
            val body = response.body?.source() ?: return@withContext null
            if (body.request(1024L * 1024 + 1)) return@withContext null
            source(JSONObject(body.readUtf8()))
        }
    }
}
