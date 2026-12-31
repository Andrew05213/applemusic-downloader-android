package dev.amdl.mobile

import android.app.Application
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.*

data class Results(val songs: List<Song> = emptyList(), val busy: Boolean = false, val message: String? = null,
                   val collection: String? = null, val playlist: Boolean = false, val incomplete: Boolean = false,
                   val origin: String? = null)

class Directory(app: Application) : AndroidViewModel(app) {
    private val prefs = app.getSharedPreferences("catalog", 0)
    var country by mutableStateOf(prefs.getString("country", "cn") ?: "cn")
        private set
    var query by mutableStateOf("")
    var charts by mutableStateOf(Results())
        private set
    var matches by mutableStateOf(Results())
        private set
    private var searchJob: Job? = null
    private var chartJob: Job? = null

    init { refresh() }

    fun region(value: String) {
        if (country == value) return
        country = value
        prefs.edit().putString("country", value).apply()
        refresh()
        search()
    }

    fun refresh() {
        chartJob?.cancel()
        val region = country
        charts = Results(busy = true)
        chartJob = viewModelScope.launch { charts = fetch { Results(Catalog.discover(region)) } }
    }

    fun search() {
        searchJob?.cancel()
        val term = query.trim()
        val region = country
        matches = Results(busy = term.isNotBlank())
        if (term.isNotBlank()) searchJob = viewModelScope.launch {
            matches = fetch { Catalog.search(term, region).copy(origin = term) }
        }
    }

    private suspend fun fetch(request: suspend () -> Results): Results {
        val result = try {
            val tracks = request()
            if (tracks.songs.isEmpty()) Results(message = "当前地区没有匹配的歌曲") else tracks
        } catch (e: CancellationException) {
            throw e
        } catch (e: Catalog.Failure) {
            Results(message = e.message)
        } catch (e: Exception) {
            Results(message = "暂时无法获取目录，请检查网络后重试")
        }
        currentCoroutineContext().ensureActive()
        return result
    }
}
