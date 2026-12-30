package dev.amdl.mobile

import android.app.Application
import android.net.Uri
import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.FutureTask
import org.junit.After
import org.junit.Before
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PlaybackTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext.applicationContext as Application
    private lateinit var scenario: ActivityScenario<MusicActivity>
    private lateinit var audio: Playback
    private val temporary = mutableListOf<File>()

    private fun <T> main(block: () -> T): T {
        val task = FutureTask<T> { block() }
        instrumentation.runOnMainSync(task)
        return task.get()
    }

    @Before fun openPlayer() {
        // Android 15 requires a foreground app to acquire audio focus.
        scenario = ActivityScenario.launch(MusicActivity::class.java)
        scenario.onActivity { audio = it.playback }
    }

    @After fun release() {
        if (::scenario.isInitialized) scenario.close()
        temporary.forEach { it.delete() }
    }

    // A real, silent PCM stream: no microphone, system-volume changes or network.
    private fun wav(id: String, seconds: Int): Song {
        val rate = 16000
        val size = rate * 2 * seconds
        val wav = ByteBuffer.allocate(44 + size).order(ByteOrder.LITTLE_ENDIAN)
            .put("RIFF".toByteArray()).putInt(36 + size).put("WAVEfmt ".toByteArray())
            .putInt(16).putShort(1).putShort(1).putInt(rate).putInt(rate * 2)
            .putShort(2).putShort(16).put("data".toByteArray()).putInt(size)
        val file = File.createTempFile("playback-", ".wav", app.cacheDir)
        temporary.add(file)
        file.writeBytes(wav.array())
        // Deliberately wrong catalog length so a UI timer cannot pass this test.
        return Song(id, id, "Test", null, Uri.fromFile(file).toString(), 999, null, false)
    }

    private fun await(label: String, condition: Playback.() -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 25000
        do {
            if (main {
                check(audio.error == null) { "$label: ${audio.error}" }
                audio.condition()
            }) return
            SystemClock.sleep(80)
        } while (SystemClock.elapsedRealtime() < deadline)
        fail(main {
            "$label: index=${audio.index} position=${audio.position}/${audio.duration} " +
                "playing=${audio.running} buffering=${audio.buffering}"
        })
    }

    @Test fun nativeClockSeekAndQueue() {
        val first = wav("first", 18)
        val second = wav("second", 12)
        val blocked = first.copy(id = "missing", source = null)
        val played = mutableListOf<String>()
        main {
            audio.onPlayed = { played.add(it.id) }
            audio.play(listOf(blocked, first, blocked, second), 1)
        }
        await("first plays") { running && position > .2f && duration in 17.9f..18.1f }
        assertEquals(listOf(first, second), main { audio.queue })
        main { audio.pause() }
        await("paused") { !running && !buffering }
        val stopped = main { audio.position }
        SystemClock.sleep(550)
        assertEquals(stopped, main { audio.position }, .15f)
        main { audio.seek(6f) }
        await("seek while paused") { !running && !buffering && position in 5.8f..6.2f }
        main { audio.toggle() }
        await("resume") { running && position > 6.25f }
        main { audio.seek(17f) }
        await("automatic transition") {
            running && current == second && duration in 11.9f..12.1f && position > .1f
        }
        assertEquals(listOf(first.id, second.id), main { played.toList() })
        main { audio.select(audio.index + 1) }
        await("wrap to first") { running && current == first && duration in 17.9f..18.1f }
        main { audio.select(-1) }
        await("wrap to second") { running && current == second && duration in 11.9f..12.1f }
        main { audio.clear() }
        assertTrue(main { audio.queue.isEmpty() && audio.current == null && !audio.running })
    }

    @Test fun unavailableSelectionDoesNotPlayAnotherTrack() {
        val local = wav("local", 10)
        val absent = local.copy(source = null)
        val untrusted = local.copy(source = "https://example.invalid/not-apple.m4a", preview = true)
        for (item in listOf(absent, untrusted, local.copy(preview = true))) {
            main { audio.play(listOf(item, local), 0) }
            assertTrue(main { audio.error != null && audio.current == null && audio.queue.isEmpty() })
        }
    }
}
