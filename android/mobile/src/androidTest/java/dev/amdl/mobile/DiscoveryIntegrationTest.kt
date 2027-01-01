package dev.amdl.mobile

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DiscoveryIntegrationTest {
    @Test fun seedOfflineChart() = runBlocking {
        assumeTrue(BuildConfig.M3_FIXTURE &&
            InstrumentationRegistry.getArguments().getString("seedDiscovery") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val region = context.getSharedPreferences("catalog", 0).getString("country", "cn") ?: "cn"
        val store = DiscoveryStore(context.cacheDir)
        val rows = JSONArray()
        val titles = listOf("午后列车", "海边散步", "风吹麦田", "星河漫游", "青色山谷")
        val albums = listOf("晴天手记", "晚风电台", "森林来信", "夜航日记", "晴天手记")
        val artists = listOf("远山", "南岸", "冬青", "海盐", "远山")
        val genres = listOf("流行", "电子", "民谣", "电子", "流行")
        val ranked = titles.mapIndexed { i, title ->
            rows.put(JSONObject().put("kind", "song").put("trackId", 10 + i)
                .put("artistId", 20 + artists.indexOf(artists[i])).put("artistName", artists[i])
                .put("collectionId", 30 + albums.indexOf(albums[i])).put("collectionName", albums[i])
                .put("primaryGenreName", genres[i]))
            Song("apple:$region:${10 + i}", title, artists[i], null, null, 0, null, true)
        }
        val feed = DiscoveryFeed.build(region, ranked, rows, System.currentTimeMillis())
        store.save(feed)
        val saved = requireNotNull(store.read(region))
        assertEquals(ranked.map { it.title }, saved.songs.map { it.title })
        assertEquals(4, saved.albums.size)
        assertEquals(2, saved.filtered("电子").songs.size)
        assertNull(store.read(if (region == "cn") "us" else "cn"))
    }
}
