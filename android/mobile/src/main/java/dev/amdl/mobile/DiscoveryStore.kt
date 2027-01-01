package dev.amdl.mobile

import android.util.AtomicFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

internal class DiscoveryStore(private val folder: File) {
    private fun file(store: String): AtomicFile {
        require(store.matches(Regex("[a-z]{2}")))
        return AtomicFile(File(folder, "discovery-v1-$store.json"))
    }

    suspend fun read(store: String): DiscoveryFeed? = withContext(Dispatchers.IO) {
        lock.withLock {
            try {
                file(store).openRead().use { input ->
                    if (input.channel.size() !in 1L..DiscoverySnapshot.MAX_BYTES.toLong()) return@use null
                    DiscoverySnapshot.decode(store, input.bufferedReader().readText(), System.currentTimeMillis())
                }
            } catch (_: IOException) { null }
        }
    }

    suspend fun save(feed: DiscoveryFeed) = withContext(Dispatchers.IO) {
        val bytes = DiscoverySnapshot.encode(feed).toByteArray()
        if (bytes.size > DiscoverySnapshot.MAX_BYTES || feed.entries.isEmpty()) return@withContext
        lock.withLock {
            currentCoroutineContext().ensureActive()
            val target = file(feed.store)
            try {
                val output = target.startWrite()
                try {
                    output.write(bytes)
                    target.finishWrite(output)
                } catch (error: IOException) {
                    target.failWrite(output)
                }
            } catch (_: IOException) {
                // A full or unavailable cache must not hide a successful network response.
            }
        }
    }

    private companion object { val lock = Mutex() }
}
