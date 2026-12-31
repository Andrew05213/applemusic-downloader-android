package dev.amdl.mobile

import android.app.Application
import android.app.NotificationManager
import android.os.SystemClock
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DataSourceInputStream
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TransferIntegrationTest : OfflineQueueFixture() {
    @Test fun notificationControlsWhileOffline() {
        check(BuildConfig.M3_FIXTURE)
        ActivityScenario.launch(MusicActivity::class.java).use {
            val queue = main { DownloadQueue.get(app.applicationContext as Application) }
            await { queue.ready }
            val cm = requireNotNull(app.getSystemService(android.net.ConnectivityManager::class.java))
            val deadline = SystemClock.elapsedRealtime() + 15000
            while (cm.activeNetwork != null && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(200)
            assertNull("Fixture needs an offline default network before enqueue", cm.activeNetwork)
            main {
                if (!queue.wifiOnly) queue.toggleWifi()
                queue.enqueue("https://offline.invalid/offline-test.wav")
            }
            val manager = app.getSystemService(NotificationManager::class.java)
            fun action(label: String) {
                val deadline = SystemClock.elapsedRealtime() + 15000
                do {
                    val entry = manager.activeNotifications.firstOrNull { it.notification.channelId == "transfers" }
                    val button = entry?.notification?.actions?.firstOrNull { it.title.toString() == label }
                    if (button != null) {
                        button.actionIntent.send()
                        return
                    }
                    SystemClock.sleep(100)
                } while (SystemClock.elapsedRealtime() < deadline)
                fail("Transfer action unavailable: $label")
            }
            await { queue.waiting.isNotBlank() && queue.runningCount == 0 }
            action("全部暂停")
            await { queue.tasks.singleOrNull()?.paused == true }
            action("继续暂停项")
            await { queue.tasks.singleOrNull()?.paused == false && queue.waiting.isNotBlank() }
            action("取消进行中")
            await { queue.tasks.isEmpty() }
            main { queue.toggleWifi() }
        }
    }

    @Test fun androidTimedLyrics() {
        val sample = """<tt xmlns="http://www.w3.org/ns/ttml"><body><p begin="1s"><span begin="1.2s">夜</span></p></body></tt>"""
        val line = TimedText.parse(sample.toByteArray()).single()
        assertEquals(1, line.highlight(1200))
        assertEquals(0, line.highlight(1150))
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    @Test fun authorizedStreamHitsCacheAndCanBeEvicted() {
        var calls = 0
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            calls++
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("fixture").body(wav.toResponseBody("audio/wav".toMediaType())).build()
        }.build()
        val player = OnlineAudio(app.applicationContext as Application, client)
        try {
            val track = BatchSources.parse("https://example.org/stream.wav?x=private").tracks.single().stream()
            val request = DataSpec.Builder().setUri(requireNotNull(track.source)).setKey(track.id).build()
            fun listen() = DataSourceInputStream(player.dataSource.createDataSource(), request).use { it.readBytes() }
            assertArrayEquals(wav, listen())
            assertArrayEquals(wav, listen())
            assertEquals(1, calls)
            player.clear()
            assertArrayEquals(wav, listen())
            assertEquals(2, calls)
        } finally { player.release() }
    }
}
