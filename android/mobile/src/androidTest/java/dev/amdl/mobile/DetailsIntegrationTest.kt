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

    @Test fun playlistDetailsAndDescription() {
        assumeTrue(BuildConfig.M3_FIXTURE && InstrumentationRegistry.getArguments().getString("details") == "true")
        ActivityScenario.launch(MusicActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val dir = activity.directory
                val card = CatalogCard(SearchKind.PLAYLIST, "pl.summer24", "海风与落日", "海岸电台", null, dir.country)
                val about = "从海边的午后听到日落。把木吉他、轻快的鼓点和海浪声，留给回家路上的你。\n" +
                    "第一首从码头出发，路过树影和白色屋顶。\n第二首沿着长堤走，等最后一班渡轮靠岸。\n每周五更新。"
                val tracks = listOf("日落之前", "海岸公路").mapIndexed { i, name ->
                    Song("apple:${dir.country}:${501 + i}", name, "南岸", null, null, 180, null, true)
                }
                dir.editQuery("海风")
                dir.detailCache.remember(card, Results(songs = tracks, playlist = true, collection = card.title,
                    playlistInfo = PlaylistInfo(card, about, "2026年8月20日")))
                dir.open(card)
            }
            tap(screen("playlist-home", "打开设置", "搜索"), "搜索")
            tap(screen("playlist", "海风与落日", "海岸电台", "2 首 · 6 分", "更新于 2026年8月20日",
                "展开简介", "曲目"), "展开简介")
            tap(screen("playlist-full", "收起简介", "‹ 返回上一级"), "收起简介")
            tap(screen("playlist-short", "展开简介", "‹ 返回上一级"), "‹ 返回上一级")
            screen("playlist-back", "海风", "全部")
        }
    }

    @Test fun bestSongAndAlbumReturnToSearch() {
        assumeTrue(BuildConfig.M3_FIXTURE && InstrumentationRegistry.getArguments().getString("details") == "true")
        ActivityScenario.launch(MusicActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val dir = activity.directory
                val region = dir.country
                val meta = JSONObject().put("wrapperType", "collection").put("collectionId", 201)
                    .put("collectionName", "星光漫游").put("artistId", 85).put("artistName", "海盐乐队")
                    .put("primaryGenreName", "独立音乐").put("releaseDate", "2025-06-21").put("trackCount", 1)
                val track = JSONObject(meta.toString()).put("wrapperType", "track").put("kind", "song")
                    .put("trackId", 52).put("trackName", "星光").put("trackTimeMillis", 213000)
                    .put("trackNumber", 1).put("discNumber", 1).put("composerName", "林海")
                val term = "星光"
                fun seed(kind: SearchKind, row: JSONObject) {
                    dir.engine.rememberFirstPage(term, region, kind, Catalog.searchPage(JSONArray().put(row), region, kind, 0))
                }
                seed(SearchKind.SONG, track)
                seed(SearchKind.ALBUM, meta)
                seed(SearchKind.ARTIST, meta)
                val album = Catalog.cards(JSONArray().put(meta), region, SearchKind.ALBUM).single()
                dir.detailCache.remember(album, Catalog.fromLookup(Catalog.query(album.link, region),
                    JSONObject().put("results", JSONArray().put(meta).put(track))))
                dir.editQuery(term)
                dir.search(record = false)
            }
            tap(screen("best-home", "搜索", "打开设置"), "搜索")
            val open = "查看歌曲《星光》详情"
            tap(screen("best-overview", "最佳结果", open), open)
            tap(screen("best-song", "3:33", "2025年6月21日", "所属专辑", "艺人主页"), "所属专辑")
            val back = "‹ 返回上一级"
            tap(screen("best-album", "星光漫游", "曲目", back), back)
            tap(screen("best-back", "3:33", "所属专辑", back), back)
            screen("best-return", "最佳结果", open)
            scenario.onActivity {
                assertFalse(it.directory.nested)
                assertEquals("星光", it.directory.query)
                assertEquals(SearchKind.SONG, it.directory.matches.best.first().kind)
            }
        }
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
