package dev.amdl.mobile

import kotlinx.coroutines.*

// All access runs on the Directory main dispatcher. At most one speculative lookup is active.
internal class CatalogPages(
    private val scope: CoroutineScope,
    private val cache: DetailCache,
    private val request: suspend (CatalogCard) -> Results
) {
    private var pending: Pair<String, Deferred<Results>>? = null

    fun cancelPreload() {
        pending?.second?.cancel()
        pending = null
    }

    fun preload(card: CatalogCard) {
        if (card.kind != SearchKind.ALBUM && card.kind != SearchKind.ARTIST) return
        if (cache[card] != null || pending?.first == card.link) return
        cancelPreload()
        val job = scope.async(start = CoroutineStart.LAZY) {
            try {
                load(card)
            } finally {
                if (pending?.second === coroutineContext.job) pending = null
            }
        }
        pending = card.link to job
        job.start()
    }

    suspend fun open(card: CatalogCard): Results {
        cache[card]?.let { return it }
        val active = pending
        if (active?.first != card.link) {
            cancelPreload()
            return load(card)
        }
        pending = null
        return try {
            active.second.await()
        } finally {
            active.second.cancel()
        }
    }

    private suspend fun load(card: CatalogCard): Results {
        val result = request(card)
        currentCoroutineContext().ensureActive()
        cache.remember(card, result)
        return result
    }
}
