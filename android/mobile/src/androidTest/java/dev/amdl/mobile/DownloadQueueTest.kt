package dev.amdl.mobile

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.FutureTask

@RunWith(AndroidJUnit4::class)
class DownloadQueueTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext
    private val wav = ByteBuffer.allocate(32044).order(ByteOrder.LITTLE_ENDIAN)
        .put("RIFF".toByteArray()).putInt(32036).put("WAVEfmt ".toByteArray())
        .putInt(16).putShort(1).putShort(1).putInt(16000).putInt(32000)
        .putShort(2).putShort(16).put("data".toByteArray()).putInt(32000).array()

    private fun <T> main(block: () -> T): T {
        val task = FutureTask<T> { block() }
        instrumentation.runOnMainSync(task)
        return task.get()
    }

    private fun await(condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 20000
        while (SystemClock.elapsedRealtime() < deadline) {
            if (main(condition)) return
            SystemClock.sleep(40)
        }
        fail("Queue did not reach expected state")
    }

    private fun exercise(status: (Interceptor.Chain) -> Int, test: (DownloadQueue, File) -> Unit) {
        val folder = File(app.cacheDir, UUID.randomUUID().toString())
        val snapshot = File(folder, "queue")
        val scope = MainScope()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(status(chain)).message("fixture").body(wav.toResponseBody("audio/wav".toMediaType())).build()
        }.build()
        try {
            val files = DownloadFiles(File(folder, "music"), app.getSharedPreferences(folder.name, 0))
            val queue = main { DownloadQueue(files, QueueStore(snapshot), client, scope) }
            await { queue.ready }
            test(queue, snapshot)
        } finally {
            runBlocking { scope.coroutineContext.job.cancelAndJoin() }
            folder.deleteRecursively()
            app.deleteSharedPreferences(folder.name)
        }
    }

    @Test fun automaticRetryFailureIsolationAndManualRetry() {
        val calls = CopyOnWriteArrayList<String>()
        exercise({ chain ->
            val name = chain.request().url.pathSegments.last()
            calls.add(name)
            when {
                name == "first.wav" && calls.size == 1 -> 503
                name == "second.wav" && calls.count { it == name } == 1 -> 404
                else -> 200
            }
        }) { q, snapshot ->
            main {
                q.enqueue("https://example.org/first.wav")
                q.enqueue("https://example.org/first.wav#duplicate")
                q.enqueue("https://example.org/second.wav?access=private-value")
                q.enqueue("https://example.org/third.wav")
            }
            await { q.activeId == null && q.files.completed.size == 2 && q.tasks.size == 1 }
            assertEquals(listOf("first.wav", "first.wav", "second.wav", "third.wav"), calls)
            assertEquals(64088L, main { q.files.sizes.values.sum() })
            assertFalse(snapshot.readText(Charsets.ISO_8859_1).contains("private-value"))
            val restored = QueueStore(snapshot).read().single()
            assertTrue(restored.failure.orEmpty().contains("404"))
            assertEquals("private-value", restored.url.queryParameter("access"))
            main { q.retry(restored.id) }
            await { q.activeId == null && q.tasks.isEmpty() && q.files.completed.size == 3 }
            assertFalse(snapshot.exists())
            assertEquals("second.wav", calls.last())
            assertEquals(3, q.files.root.listFiles()!!.size)
        }
    }

    @Test fun cancellingRunningAndWaitingTasksMovesOn() {
        val calls = CopyOnWriteArrayList<String>()
        exercise({ chain ->
            val name = chain.request().url.pathSegments.last()
            calls.add(name)
            if (name == "slow.wav") {
                val until = SystemClock.elapsedRealtime() + 15000
                while (!chain.call().isCanceled() && SystemClock.elapsedRealtime() < until) SystemClock.sleep(25)
            }
            200
        }) { q, snapshot ->
            main {
                listOf("slow", "skip", "keep").forEach { q.enqueue("https://example.org/$it.wav") }
            }
            await { calls.isNotEmpty() && q.tasks.size == 3 }
            main {
                q.remove(q.tasks[1].id)
                q.remove(q.tasks.first().id)
            }
            await { q.activeId == null && q.tasks.isEmpty() && q.files.completed.size == 1 }
            assertEquals(listOf("slow.wav", "keep.wav"), calls)
            assertFalse(snapshot.exists())
            assertEquals(32044L, q.files.root.listFiles()!!.single().length())
        }
    }

    @Test fun restoreInterruptedTaskAndSkipAlreadyPublishedFile() {
        val calls = CopyOnWriteArrayList<String>()
        val folder = File(app.cacheDir, UUID.randomUUID().toString())
        val scope = MainScope()
        try {
            val root = File(folder, "music").apply { mkdirs() }
            val store = QueueStore(File(folder, "queue"))
            val tasks = listOf("done", "pending", "failed").map {
                DirectTask(UUID.randomUUID().toString(), audioLink("https://example.org/$it.wav")!!,
                    if (it == "failed") "服务器返回 HTTP 404" else null)
            }
            store.write(tasks)
            File(root, tasks[0].id).writeBytes(wav)
            File(root, tasks[1].id + ".part").writeText("incomplete")
            val unrelated = File(root, "other.part").apply { writeText("untouched") }
            val files = DownloadFiles(root, app.getSharedPreferences(folder.name, 0))
            val client = OkHttpClient.Builder().addInterceptor { chain ->
                calls.add(chain.request().url.pathSegments.last())
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(200).message("fixture").body(wav.toResponseBody("audio/wav".toMediaType())).build()
            }.build()
            val q = main { DownloadQueue(files, store, client, scope) }
            await { q.ready && q.activeId == null && files.completed.size == 2 }
            assertEquals(listOf("pending.wav"), calls)
            assertEquals(tasks[2].id, store.read().single().id)
            assertEquals("untouched", unrelated.readText())
            assertEquals(3, root.listFiles()!!.size)
        } finally {
            runBlocking { scope.coroutineContext.job.cancelAndJoin() }
            folder.deleteRecursively()
            app.deleteSharedPreferences(folder.name)
        }
    }

    @Test fun seedFailedTaskForColdLaunch() {
        // Only the fresh, offline CI installation may receive this fixture.
        if (InstrumentationRegistry.getArguments().getString("m6Seed") != "true") return
        check(BuildConfig.M3_FIXTURE && app.packageName == "dev.amdl.mobile.fixture")
        val snapshot = File(app.noBackupFilesDir, "direct-queue")
        check(!snapshot.exists())
        val id = UUID.randomUUID().toString()
        QueueStore(snapshot).write(listOf(DirectTask(id, audioLink("https://example.org/Summer.wav")!!,
            "服务器返回 HTTP 404")))
        val root = File(app.filesDir, "music").apply { mkdirs() }
        File(root, id + ".part").writeText("interrupted")
    }
}
