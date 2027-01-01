package dev.amdl.mobile

import android.graphics.Bitmap
import android.graphics.Rect
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class DetailsIntegrationTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val automation by lazy { instrumentation.uiAutomation }
    private val context = instrumentation.targetContext

    private fun screen(name: String, vararg required: String): Map<String, Rect> {
        val deadline = SystemClock.elapsedRealtime() + 15000
        val bounds = mutableMapOf<String, Rect>()
        fun visit(node: AccessibilityNodeInfo) {
            if (node.packageName == context.packageName && node.isVisibleToUser) {
                listOfNotNull(node.text, node.contentDescription).forEach {
                    bounds[it.toString()] = Rect().also(node::getBoundsInScreen)
                }
            }
            repeat(node.childCount) { node.getChild(it)?.let(::visit) }
        }
        do {
            SystemClock.sleep(350)
            bounds.clear()
            automation.rootInActiveWindow?.let(::visit)
            if (required.all { it in bounds }) {
                SystemClock.sleep(400)
                val bitmap = requireNotNull(automation.takeScreenshot())
                try {
                    File(context.filesDir, "details-$name.png").outputStream().use {
                        check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                    }
                } finally { bitmap.recycle() }
                return bounds
            }
        } while (SystemClock.elapsedRealtime() < deadline)
        error("$name missing ${required.toList()} in ${bounds.keys.take(40)}")
    }

    private fun tap(bounds: Map<String, Rect>, label: String) {
        val rect = bounds.getValue(label)
        val cmd = "input tap ${rect.centerX()} ${rect.centerY()}"
        ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand(cmd)).use { it.readBytes() }
    }

    @Test fun openLatestAndReturnToArtist() {
        assumeTrue(BuildConfig.M3_FIXTURE && InstrumentationRegistry.getArguments().getString("details") == "true")
        ActivityScenario.launch(MusicActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val dir = activity.directory
                val region = dir.country
                val artist = CatalogCard(SearchKind.ARTIST, "85", "海盐乐队", "独立音乐", null, region)
                fun record(id: Int, title: String, date: String) = JSONObject()
                    .put("wrapperType", "collection").put("collectionId", id).put("collectionName", title)
                    .put("artistId", 85).put("artistName", artist.title).put("primaryGenreName", "独立音乐")
                    .put("trackCount", 3).put("releaseDate", date)
                val latest = record(201, "夏日来信", "2025-06-21").put("copyright", "℗ 2025 海盐乐队")
                    .put("recordLabel", "潮汐唱片")
                val works = artistWorks(JSONArray().put(record(207, "白昼梦", "2023-03-15"))
                    .put(latest).put(record(192, "往南的风", "2024-09-01")).put(record(96, "沿岸", "2021-05-27")), artist)
                val rows = JSONArray().put(latest)
                listOf("潮声", "夏至", "傍晚六点").forEachIndexed { i, title ->
                    rows.put(JSONObject().put("kind", "song").put("collectionId", 201)
                        .put("artistId", 85).put("artistName", artist.title).put("trackId", 100 + i)
                        .put("trackName", title).put("trackTimeMillis", 210000))
                }
                val album = Catalog.fromLookup(Catalog.query(works.first().link, region), JSONObject().put("results", rows))
                dir.editQuery("未提交的搜索")
                dir.detailCache.remember(artist, Results(songs = album.songs, cards = works))
                dir.detailCache.remember(works.first(), album)
                dir.explore(artist)
            }
            tap(screen("home", "新发现", "打开设置"), "新发现")
            tap(screen("artist", "最新发布", "2025年6月21日", "夏日来信", "其他专辑", "2024年 · 3 首"), "夏日来信")
            val album = screen("album", "夏日来信", "独立音乐 · 2025年6月21日 · 3 首 · 10 分 30 秒",
                "海盐乐队", "潮声", "曲目")
            tap(album, "海盐乐队")
            screen("return", "最新发布", "夏日来信", "其他专辑")
            scenario.onActivity {
                assertEquals("未提交的搜索", it.directory.query)
                assertEquals(SearchKind.ARTIST, it.directory.discoveryDetail.detail?.kind)
                it.directory.leaveDiscoveryDetail()
                assertNull(it.directory.discoveryDetail.detail)
            }
        }
    }
}
