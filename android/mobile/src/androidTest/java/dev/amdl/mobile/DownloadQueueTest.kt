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

abstract class OfflineQueueFixture {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    protected val app = instrumentation.targetContext
    protected val wav = ByteBuffer.allocate(32044).order(ByteOrder.LITTLE_ENDIAN)
        .put("RIFF".toByteArray()).putInt(32036).put("WAVEfmt ".toByteArray())
        .putInt(16).putShort(1).putShort(1).putInt(16000).putInt(32000)
        .putShort(2).putShort(16).put("data".toByteArray()).putInt(32000).array()

    protected fun <T> main(block: () -> T): T {
        val task = FutureTask<T> { block() }
        instrumentation.runOnMainSync(task)
        return task.get()
    }

    protected fun await(condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 20000
        while (SystemClock.elapsedRealtime() < deadline) {
            if (main(condition)) return
            SystemClock.sleep(40)
        }
        fail("Queue did not reach expected state")
    }

    internal fun exercise(status: (Interceptor.Chain) -> Int, test: (DownloadQueue, File) -> Unit) {
        val folder = File(app.cacheDir, UUID.randomUUID().toString())
        val snapshot = File(folder, "queue")
        val scope = MainScope()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(status(chain)).message("fixture").body(wav.toResponseBody("audio/wav".toMediaType())).build()
        }.build()
        try {
            val files = DownloadFiles(File(folder, "music"), app.getSharedPreferences(folder.name, 0), app.contentResolver)
            val queue = main { DownloadQueue(files, QueueStore(snapshot), client, scope) }
            await { queue.ready }
            test(queue, snapshot)
        } finally {
            runBlocking { scope.coroutineContext.job.cancelAndJoin() }
            folder.deleteRecursively()
            app.deleteSharedPreferences(folder.name)
        }
    }
}

@RunWith(AndroidJUnit4::class)
class DownloadQueueTest : OfflineQueueFixture() {
    @Test fun manageGroupsAndRetryOnlyUnfinishedSongs() {
        val calls = CopyOnWriteArrayList<String>()
        exercise({ chain ->
            val name = chain.request().url.pathSegments.last()
            calls.add(name)
            if (name == "b.wav" && calls.count { it == name } == 1) 404 else 200
        }) { q, snapshot ->
            main { q.changeConcurrency(1) }
            fun batch(name: String, vararg tracks: String) = BatchSources.tasks(BatchKind.ALBUM, name,
                BatchSources.parse(tracks.joinToString("\n") { "https://example.org/$it.wav" }).tracks, true)
            fun submit(items: List<DirectTask>, skip: Boolean = true) = runBlocking(Dispatchers.Main) {
                q.enqueueBatch(items, skip)
            }
            val later = batch("Later", "c")
            val first = batch("Private album", "a", "b", "a")
            val ids = first.map { it.id }.toSet()
            assertTrue(submit(later))
            assertTrue(submit(first))
            assertFalse(submit(batch("Duplicate", "a")))
            main { q.manage(ids, QueueAction.FIRST) }
            await { q.tasks.first().id == first.first().id }
            val restored = QueueStore(snapshot).read()
            assertEquals(listOf("a", "b", "c"), restored.map { it.title })
            assertTrue(restored.all { it.paused })
            assertEquals(first.first().batch, restored.first().batch)
            assertFalse(snapshot.readText(Charsets.ISO_8859_1).contains("Private album"))
            main { q.manage(ids, QueueAction.RESUME) }
            await { q.runningCount == 0 && q.files.completed.size == 1 && q.tasks.any { it.failure != null } }
            assertEquals(listOf("a.wav", "b.wav"), calls)
            assertEquals("Private album", q.files.prefs.getString(first.first().id + ":collection", null))
            main { q.manage(q.tasks.map { it.id }.toSet(), QueueAction.RETRY) }
            await { q.runningCount == 0 && q.files.completed.size == 2 && q.tasks.size == 1 }
            assertEquals(listOf("a.wav", "b.wav", "b.wav"), calls)
            assertEquals(2, q.files.prefs.getInt(first[1].id + ":number", 0))
            assertFalse(submit(batch("Repeat", "a", "b")))
            assertTrue(submit(batch("Repeat", "a", "b"), skip = false))
            main { q.manage(q.tasks.map { it.id }.toSet(), QueueAction.REMOVE) }
            await { q.tasks.isEmpty() }
            assertFalse(snapshot.exists())
            assertEquals(2, q.files.root.listFiles()!!.size)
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
                q.changeConcurrency(1)
                q.enqueue("https://example.org/first.wav")
                q.enqueue("https://example.org/first.wav#duplicate")
                q.enqueue("https://example.org/second.wav?access=private-value")
                q.enqueue("https://example.org/third.wav")
            }
            await { q.runningCount == 0 && q.files.completed.size == 2 && q.tasks.size == 1 }
            assertEquals(listOf("first.wav", "first.wav", "second.wav", "third.wav"), calls)
            assertEquals(64088L, main { q.files.sizes.values.sum() })
            assertFalse(snapshot.readText(Charsets.ISO_8859_1).contains("private-value"))
            val restored = QueueStore(snapshot).read().single()
            assertTrue(restored.failure.orEmpty().contains("404"))
            assertEquals("private-value", restored.url.queryParameter("access"))
            main { q.retry(restored.id) }
            await { q.runningCount == 0 && q.tasks.isEmpty() && q.files.completed.size == 3 }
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
                q.changeConcurrency(1)
                listOf("slow", "skip", "keep").forEach { q.enqueue("https://example.org/$it.wav") }
            }
            await { calls.isNotEmpty() && q.tasks.size == 3 }
            main {
                q.remove(q.tasks[1].id)
                q.remove(q.tasks.first().id)
            }
            await { q.runningCount == 0 && q.tasks.isEmpty() && q.files.completed.size == 1 }
            assertEquals(listOf("slow.wav", "keep.wav"), calls)
            assertFalse(snapshot.exists())
            assertEquals(32044L, q.files.root.listFiles()!!.single().length())
        }
    }

    @Test fun boundedBatchPauseResumeAndIsolation() {
        val calls = CopyOnWriteArrayList<String>()
        val release = java.util.concurrent.CountDownLatch(1)
        exercise({ chain ->
            calls.add(chain.request().url.pathSegments.last())
            val until = SystemClock.elapsedRealtime() + 12000
            while (!chain.call().isCanceled() && release.count > 0 && SystemClock.elapsedRealtime() < until)
                SystemClock.sleep(20)
            200
        }) { q, snapshot ->
            try {
                main {
                    assertEquals(3, q.concurrency)
                    q.changeConcurrency(2)
                    q.enqueue("https://example.org/unwanted.wav\nhttp://example.org/rejected.wav")
                    assertTrue(q.message.contains("第 2 行"))
                    q.enqueue(listOf("one", "two", "three", "one").joinToString("\n") { "https://example.org/$it.wav" })
                }
                await { calls.size == 2 && q.tasks.size == 3 }
                assertEquals(setOf("one.wav", "two.wav"), calls.toSet())
                val id = main { q.tasks.first().id }
                main { q.pause(id) }
                await { q.tasks.first().paused && calls.size == 3 && q.runningCount == 2 }
                assertTrue(QueueStore(snapshot).read().first().paused)
                assertEquals("three.wav", calls.last())
                release.countDown()
                await { q.runningCount == 0 && q.files.completed.size == 2 && q.tasks.singleOrNull()?.paused == true }
                main { q.retry(id) }
                await { q.runningCount == 0 && q.files.completed.size == 3 && q.tasks.isEmpty() }
                assertEquals(2, calls.count { it == "one.wav" })
                assertFalse(snapshot.exists())
            } finally {
                release.countDown()
            }
        }
    }

    @Test fun restoreInterruptedTaskAndSkipAlreadyPublishedFile() {
        val calls = CopyOnWriteArrayList<String>()
        val folder = File(app.cacheDir, UUID.randomUUID().toString())
        val scope = MainScope()
        try {
            val root = File(folder, "music").apply { mkdirs() }
            val store = QueueStore(File(folder, "queue"))
            val tasks = listOf("done", "pending", "failed", "paused").map {
                DirectTask(UUID.randomUUID().toString(), audioLink("https://example.org/$it.wav")!!,
                    if (it == "failed") "服务器返回 HTTP 404" else null, paused = it == "paused")
            }
            store.write(tasks)
            File(root, tasks[0].id).writeBytes(wav)
            val offset = 4096
            val etag = "\"fixture-v1\""
            File(root, tasks[1].id + ".part").writeBytes(wav.copyOf(offset))
            File(root, tasks[1].id + ".part.etag").writeText(etag)
            val headers = CopyOnWriteArrayList<Headers>()
            val unrelated = File(root, "other.part").apply { writeText("untouched") }
            val files = DownloadFiles(root, app.getSharedPreferences(folder.name, 0), app.contentResolver)
            val client = OkHttpClient.Builder().addInterceptor { chain ->
                calls.add(chain.request().url.pathSegments.last())
                headers.add(chain.request().headers)
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(206).message("partial").header("ETag", etag)
                    .header("Content-Range", "bytes $offset-${wav.lastIndex}/${wav.size}")
                    .body(wav.copyOfRange(offset, wav.size).toResponseBody("audio/wav".toMediaType())).build()
            }.build()
            val q = main { DownloadQueue(files, store, client, scope) }
            await { q.ready && q.runningCount == 0 && files.completed.size == 2 }
            assertEquals(listOf("pending.wav"), calls)
            assertEquals("bytes=$offset-", headers.single()["Range"])
            assertEquals(etag, headers.single()["If-Range"])
            assertArrayEquals(wav, File(root, tasks[1].id).readBytes())
            assertEquals(tasks.drop(2).map { it.id }, store.read().map { it.id })
            assertTrue(main { q.tasks.last().paused })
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

@RunWith(AndroidJUnit4::class)
class ShareDownloadsTest : OfflineQueueFixture() {
    // Run only after the real system picker granted the fixture read access.
    @Test fun sharedCollectionsFromPersistedLibrary() {
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("m10Share") == "true")
        check(BuildConfig.M3_FIXTURE && app.packageName == "dev.amdl.mobile.fixture")
        val calls = CopyOnWriteArrayList<String>()
        exercise({ chain ->
            check(chain.request().url.host == "example.org")
            calls.add(chain.request().url.pathSegments.last())
            200
        }) { q, _ ->
            val scope = MainScope()
            try {
                val album = requireNotNull(SharedCollection.parse("https://music.apple.com/us/album/morning/123"))
                val playlist = requireNotNull(SharedCollection.parse("https://music.apple.com/us/playlist/summer/pl.123456"))
                var lookups = 0
                val shares = main {
                    q.changeConcurrency(1)
                    ShareDownloads(app, q, scope, { false }) { request ->
                        lookups++
                        if (request.album != null) {
                            Catalog.fromLookup(request, org.json.JSONObject("""{"results":[
                                {"wrapperType":"collection","collectionId":123,"collectionName":"Morning","trackCount":2},
                                {"kind":"song","collectionId":123,"trackId":2,"artistName":"Studio","trackName":"Waves"},
                                {"kind":"song","collectionId":123,"trackId":1,"artistName":"Studio","trackName":"Dawn"}]}"""))
                        } else Catalog.playlist(request) { url ->
                            if (url == request.url) org.json.JSONObject("""{"data":[{"id":"pl.123456","attributes":{"name":"Summer"}}]}""")
                            else org.json.JSONObject("""{"data":[
                                {"type":"songs","id":"1","attributes":{"name":"Dawn","artistName":"Studio"}},
                                {"type":"songs","id":"3","attributes":{"name":"Forest","artistName":"Studio"}}]}""")
                        }
                    }
                }
                main {
                    assertTrue(shares.linked)
                    shares.download(album)
                    shares.download(album)
                }
                await { !shares.busy && q.runningCount == 0 && q.tasks.isEmpty() }
                assertEquals(1, lookups)
                assertEquals(listOf("Waves.wav", "Dawn.wav"), calls)
                main { shares.download(playlist) }
                await { !shares.busy && q.runningCount == 0 && q.tasks.isEmpty() }
                assertEquals(listOf("Waves.wav", "Dawn.wav", "Forest.wav"), calls)
                assertEquals(3, main { q.files.completed.size })
                val id = main { q.files.completed.first().id.removePrefix("download:") }
                assertEquals("Summer", q.files.prefs.getString("$id:collection", null))
                assertEquals(2, q.files.prefs.getInt("$id:number", 0))
                main { shares.download(playlist) }
                await { !shares.busy }
                assertEquals(3, calls.size)
                assertTrue(main { q.message.contains("均已下载") })
                val before = calls.size
                main {
                    val unknown = Song("apple:us:99", "Unknown", "Studio", null, null, 0, null, true)
                    shares.download(album, Results(listOf(unknown), collection = "Unknown"))
                }
                await { !shares.busy }
                assertTrue(main { shares.message.contains("未匹配") })
                assertEquals(before, calls.size)
            } finally {
                runBlocking { scope.coroutineContext.job.cancelAndJoin() }
            }
        }
    }
}
