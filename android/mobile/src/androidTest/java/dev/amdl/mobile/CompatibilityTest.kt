package dev.amdl.mobile

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class CompatibilityTest : OfflineQueueFixture() {
    @Test fun coldAndWarmScanWithPartialInvalidation() {
        val folder = File(app.cacheDir, UUID.randomUUID().toString()).apply { mkdirs() }
        val prefs = app.getSharedPreferences(folder.name, 0)
        val index = app.getSharedPreferences(folder.name + "-index", 0)
        fun scan() = DownloadFiles(folder, prefs, app.contentResolver, index).also {
            runBlocking(Dispatchers.Main) { it.load() }
        }
        try {
            val files = List(64) { File(folder, UUID.randomUUID().toString()).apply { writeBytes(wav) } }
            val cold = scan()
            assertEquals(64, cold.completed.size)
            assertEquals(64, cold.stats.inspected)
            val warm = scan()
            assertEquals(cold.completed.associateBy { it.id }, warm.completed.associateBy { it.id })
            assertEquals(64, warm.stats.cached)
            assertEquals(0, warm.stats.inspected)
            android.util.Log.i("AMDLPerf", "files=64 coldMs=${cold.stats.elapsedMs} warmMs=${warm.stats.elapsedMs} hits=${warm.stats.cached}")

            val song = warm.completed.first { it.id == "download:" + files[0].name }
            main { warm.updateTags(song, mapOf("title" to "Edited")) }
            index.edit().putString("audio:" + files[1].name, "broken").apply()
            files[2].writeText("invalid")
            assertTrue(files[3].delete())
            val changed = scan()
            assertEquals(62, changed.completed.size)
            assertEquals("Edited", changed.completed.first { it.id == song.id }.title)
            assertEquals(60, changed.stats.cached)
            assertEquals(3, changed.stats.inspected)
            assertEquals(1, changed.stats.skipped)
            for (file in files.slice(2..3)) assertFalse(index.contains("audio:" + file.name))
        } finally {
            folder.deleteRecursively()
            app.deleteSharedPreferences(folder.name)
            app.deleteSharedPreferences(folder.name + "-index")
        }
    }

    @Test fun pageSizeAndLocalCodec() {
        val folder = File(app.cacheDir, UUID.randomUUID().toString()).apply { mkdirs() }
        try {
            val device = runBlocking { DeviceChecks.scan(app, folder, null, null) }
            val expected = InstrumentationRegistry.getArguments().getString("expectedPageBytes")
            if (expected != null) {
                assertEquals(expected.toLong(), device.pageBytes)
                assertEquals(NetworkState.OFFLINE, device.network)
            }
            assertTrue(device.memoryClass > 0)
            android.util.Log.i("AMDLPerf", "pageBytes=${device.pageBytes} heapMiB=${device.memoryClass}")
            val source = File(folder, "audio.wav").apply { writeBytes(wav) }
            val output = File(folder, "output.flac")
            AudioConverter.convert(source, output, AudioQuality.FLAC)
            assertEquals("flac", AudioConverter.probe(output).codec)
        } finally {
            folder.deleteRecursively()
        }
    }
}
