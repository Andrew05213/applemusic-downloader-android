package dev.amdl.mobile

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.ReturnCode
import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class AudioOutputTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext

    private fun audio(vararg args: String) {
        val session = FFmpegKit.executeWithArguments(arrayOf("-v", "error", "-nostdin", "-n", *args))
        assertTrue(session.output.take(500), ReturnCode.isSuccess(session.returnCode))
    }

    private fun tone(path: File, bits: Int) {
        audio("-f", "lavfi", "-i", "sine=frequency=440:sample_rate=48000:duration=2",
            "-ac", "2", "-c:a", "pcm_s${bits}le", "-metadata", "title=Summer", "-metadata",
            "artist=AMDL", "-f", "wav", path.path)
    }

    @Test fun realCodecsAndLosslessRoundTrip() {
        val root = File(app.cacheDir, UUID.randomUUID().toString()).apply { mkdirs() }
        try {
            for (bits in listOf(16, 24)) {
                val wav = File(root, "source-$bits.wav")
                tone(wav, bits)
                val pcm = File(root, "source-$bits.raw")
                audio("-i", wav.path, "-f", "s24le", pcm.path)
                for (quality in AudioQuality.entries.drop(1)) {
                    if (bits == 24 && quality in listOf(AudioQuality.MP3, AudioQuality.AAC)) continue
                    val out = File(root, "$bits-${quality.name}.part")
                    val jpeg = File(root, "cover.jpg")
                    if (!jpeg.exists()) {
                        val image = android.graphics.Bitmap.createBitmap(64, 64, android.graphics.Bitmap.Config.ARGB_8888)
                        jpeg.outputStream().use { image.compress(android.graphics.Bitmap.CompressFormat.JPEG, 95, it) }
                        image.recycle()
                    }
                    AudioConverter.convert(wav, out, quality, fields = mapOf("album" to "Test Album"), cover = jpeg)
                    val info = AudioConverter.probe(out)
                    assertEquals(quality.codec, info.codec)
                    assertEquals("Test Album", info.tags["album"])
                    val reader = android.media.MediaMetadataRetriever()
                    try {
                        reader.setDataSource(out.path)
                        assertNotNull(reader.embeddedPicture)
                    } finally { reader.release() }
                    assertEquals(48000, info.rate)
                    assertEquals(2, info.channels)
                    assertEquals(2.0, info.duration, 0.1)
                    val decoded = File(root, "$bits-${quality.name}.raw")
                    audio("-i", out.path, "-f", "s24le", decoded.path)
                    assertTrue(decoded.length() > 500000)
                    if (quality == AudioQuality.FLAC || quality == AudioQuality.ALAC) {
                        assertEquals(bits, info.bits)
                        assertArrayEquals(pcm.readBytes(), decoded.readBytes())
                    } else {
                        if (quality == AudioQuality.MP3) assertEquals(320000L, info.bitRate)
                        val rejected = File(root, "rejected")
                        assertThrows(TransferError::class.java) { AudioConverter.convert(out, rejected, AudioQuality.FLAC) }
                        assertFalse(rejected.exists())
                    }
                }
            }
        } finally { root.deleteRecursively() }
    }

    @Test fun privateExportAndCleanup() {
        val root = File(app.cacheDir, UUID.randomUUID().toString()).apply { mkdirs() }
        val prefs = app.getSharedPreferences(root.name, 0)
        try {
            val source = File(root, UUID.randomUUID().toString())
            tone(source, 16)
            val files = DownloadFiles(root, prefs, app.contentResolver)
            val song = files.inspect(source, source)
            val original = ExportFile(source, "Summer.wav", "audio/wav")
            val share = shareMusic(app, original)
            val shared = requireNotNull(share.getParcelableExtra<android.net.Uri>(android.content.Intent.EXTRA_STREAM))
            assertEquals("content", shared.scheme)
            assertEquals(app.packageName + ".share", shared.authority)
            assertTrue(share.flags and android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
            val resolver = app.contentResolver
            assertArrayEquals(source.readBytes(), resolver.openInputStream(shared)!!.use { it.readBytes() })
            if (android.os.Build.VERSION.SDK_INT >= 29) {
                val published = publishMusic(app, original, song)
                try {
                    assertArrayEquals(source.readBytes(), resolver.openInputStream(published)!!.use { it.readBytes() })
                } finally { resolver.delete(published, null, null) }
            }
            runBlocking(Dispatchers.Main) {
                files.exports.configure(OutputSettings(AudioQuality.FLAC, "{artist} - {title} [{codec}]"))
                files.exports.process(song, manual = false)
                assertEquals("AMDL - Summer [FLAC].flac", files.exports.results[song.id]?.text)
                val again = DownloadFiles(root, prefs, app.contentResolver)
                again.load()
                assertEquals(AudioQuality.FLAC, again.exports.settings.quality)
                assertTrue(again.exports.sizes.getValue(song.id) > 0)
                again.exports.process(song, manual = true) {
                    assertEquals("AMDL - Summer [FLAC].flac", it.name)
                    assertEquals("audio/flac", it.mime)
                }
                again.exports.forget(song)
                assertTrue(again.exports.sizes.isEmpty())
            }
            assertTrue(source.exists())
            assertTrue(File(root, "output").listFiles()!!.isEmpty())
        } finally {
            root.deleteRecursively()
            app.deleteSharedPreferences(root.name)
        }
    }

    @Test fun persistedTreeReceivesQueuedDownloads() {
        if (InstrumentationRegistry.getArguments().getString("m6Tree") != "true") return
        check(BuildConfig.M3_FIXTURE && app.packageName == "dev.amdl.mobile.fixture")
        val root = File(app.cacheDir, UUID.randomUUID().toString()).apply { mkdirs() }
        val scope = MainScope()
        try {
            val source = File(root, "tone.wav")
            tone(source, 16)
            val client = OkHttpClient.Builder().addInterceptor { chain ->
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("ok")
                    .body(source.readBytes().toResponseBody("audio/wav".toMediaType())).build()
            }.build()
            val files = DownloadFiles(File(root, "music"), app.getSharedPreferences("download-names", 0), app.contentResolver)
            val settings = files.exports.settings
            assertEquals(AudioQuality.FLAC, settings.quality)
            assertTrue(android.net.Uri.parse(requireNotNull(settings.tree)).lastPathSegment!!.endsWith("/AMDL-Exports"))
            runBlocking(Dispatchers.Main) {
                val q = DownloadQueue(files, QueueStore(File(root, "snapshot")), client, scope)
                withTimeout(45000) {
                    while (!q.ready) delay(50)
                    val facts = DeviceChecks.scan(app, files.root, settings.tree, null)
                    assertEquals(GrantState.GRANTED, facts.output)
                    assertEquals(GrantState.UNLINKED, facts.library)
                    assertEquals(StorageState.READY, facts.storage)
                    q.enqueue("https://example.org/a.wav\nhttps://example.org/b.wav")
                    while (files.completed.size < 2 || files.exports.results.size < 2 || files.exports.pending.isNotEmpty()) delay(50)
                }
                val results = files.exports.results.values.map { it.text }.toSet()
                assertEquals(setOf("已导出 · AMDL - Summer.flac", "已导出 · AMDL - Summer (2).flac"), results)
                val song = files.completed.first()
                val nested = settings.copy(folder = "{artist} - {codec}")
                files.exports.configure(nested)
                val restored = DownloadFiles(files.root, files.prefs, app.contentResolver)
                assertEquals(nested, restored.exports.settings)
                suspend fun save(policy: ConflictPolicy): ExportResult {
                    files.exports.configure(nested.copy(conflict = policy))
                    files.exports.process(song, true)
                    return files.exports.results.getValue(song.id)
                }
                val path = "AMDL - FLAC/AMDL - Summer.flac"
                assertEquals(ExportResult("已导出 · $path"), save(ConflictPolicy.NUMBER))
                assertEquals(ExportResult("已跳过 · $path"), save(ConflictPolicy.SKIP))
                assertEquals(ExportResult("同名冲突 · $path", true), save(ConflictPolicy.REPORT))
                val tree = ExportTree(app.contentResolver, android.net.Uri.parse(requireNotNull(settings.tree)))
                val output = ExportFile(source, "AMDL - Summer.flac", "audio/flac", "AMDL - FLAC")
                withContext(Dispatchers.IO) {
                    // Simulate a provider that acknowledges a short write.
                    assertTrue(runCatching {
                        tree.save(output, ConflictPolicy.REPLACE) { _, target ->
                            checkNotNull(app.contentResolver.openOutputStream(target, "wt")).use { it.write(1) }
                        }
                    }.isFailure)
                }
                assertEquals(ExportResult("已跳过 · $path"), save(ConflictPolicy.SKIP))
                val replaced = save(ConflictPolicy.REPLACE)
                assertEquals(ExportResult("已覆盖 · $path"), replaced)
                val saved = DownloadFiles(files.root, files.prefs, app.contentResolver)
                assertEquals(ConflictPolicy.REPLACE, saved.exports.settings.conflict)
                files.completed.forEach { files.exports.forget(it) }
            }
        } finally {
            runBlocking { scope.coroutineContext.job.cancelAndJoin() }
            root.deleteRecursively()
        }
    }
}
