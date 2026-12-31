package dev.amdl.mobile

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class BatchTest {
    private val url = "https://example.org/first.wav"

    @Test fun readsUtf8AndRetainsOriginalNumbersAndNames() {
        val text = "\uFEFF#EXTM3U\r\n#PLAYLIST:漫游\r\n$url\n#EXTINF:45,演奏者 - 倒影\nhttps://example.org/a.flac"
        val list = BatchSources.parse(BatchSources.read(text.byteInputStream()))
        assertEquals("漫游", list.name)
        assertEquals(TrackLabel("first"), list.tracks.first().label)
        val task = BatchSources.tasks(BatchKind.PLAYLIST, list.name, list.tracks.drop(1), true).single()
        assertTrue(task.paused)
        val group = requireNotNull(task.batch)
        assertEquals(2, group.number)
        assertEquals(TrackLabel("倒影", "演奏者"), group.label)
        assertEquals(group, BatchTrack.decode(group.encode()))
        val resumed = task.withStatus()
        assertNotSame(task, resumed)
        assertFalse(resumed.paused)
        assertEquals(group, resumed.withStatus(failure = "offline").batch)
    }

    @Test fun validatesWholeListWithoutEchoingPrivateUrls() {
        for (bad in listOf("http://example.org/a", "https://audio-ssl.itunes.apple.com/sample.m4a",
            "https://music.apple.com/us/album/12", "https://a.test/1.m3u8", "file:///a", "$url $url",
            "#EXT-X-TARGETDURATION:4")) {
            val error = assertThrows(BatchError::class.java) { BatchSources.parse("$url\n$bad?secret=private") }
            assertFalse(error.message.orEmpty().contains("private"))
        }
        assertThrows(BatchError::class.java) { BatchSources.parse("#EXTM3U\n") }
    }

    @Test fun catalogLabelsOverrideUntrustedPlaylistAndRequireExactMatch() {
        val labels = listOf(TrackLabel("开场"), TrackLabel("终曲"))
        assertThrows(BatchError::class.java) { BatchSources.parse(url, labels) }
        val rows = BatchSources.parse("#EXTINF:-1,Other\n$url\n$url?take=2", labels).tracks
        val tasks = BatchSources.tasks(BatchKind.ALBUM, "Live", rows, false)
        assertEquals(labels, tasks.map { it.batch!!.label })
        assertEquals(1, tasks.map { it.batch!!.id }.distinct().size)
        assertNotEquals(BatchSources.fingerprint(tasks[0].url), BatchSources.fingerprint(tasks[1].url))
    }

    @Test fun enforcesLimitsAndStrictUtf8() {
        val full = (1..QUEUE_LIMIT).joinToString("\n") { "$url?i=$it" }
        assertEquals(QUEUE_LIMIT, BatchSources.parse(full).tracks.size)
        assertThrows(BatchError::class.java) { BatchSources.parse("$full\n$url") }
        assertThrows(BatchError::class.java) { BatchSources.read(ByteArray(BatchSources.MAX_BYTES + 1).inputStream()) }
        assertThrows(java.nio.charset.CharacterCodingException::class.java) {
            BatchSources.read(byteArrayOf(-1).inputStream())
        }
    }

    @Test fun playlistPagesStayOnCatalogAndRejectStalledPagination() {
        val query = Catalog.query("https://music.apple.com/us/playlist/pl.abc123", "jp")
        val base = query.url
        val info = JSONObject("""{"data":[{"id":"pl.abc123","attributes":{"name":"Evening"}}]}""")
        val calls = mutableListOf<String>()
        val result = runBlocking {
            Catalog.playlist(query) { url ->
                calls += url
                when (url) {
                    base -> info
                    "$base/tracks?limit=100&offset=0" -> JSONObject("""{"next":"https://example.org/path",
                        "data":[{"type":"music-videos"},{"id":"1","type":"songs","attributes":{"name":"Moon","artistName":"A"}}]}""")
                    "$base/tracks?limit=100&offset=2" -> JSONObject("""{"data":[
                        {"id":"2","type":"songs","attributes":{"name":"Sky","artistName":"A"}}]}""")
                    else -> error("Unexpected page")
                }
            }
        }
        assertEquals(3, calls.size)
        assertEquals(listOf("Moon", "Sky"), result.songs.map { it.title })
        assertEquals("Evening", result.collection)
        assertTrue(result.playlist)
        assertThrows(Catalog.Failure::class.java) {
            runBlocking {
                Catalog.playlist(query) { if (it == base) info else JSONObject("""{"data":[],"next":"again"}""") }
            }
        }
    }

    @Test fun playlistUsesOnlyStorefrontAndIdAndKeepsRepeatedSongs() {
        val query = Catalog.query("https://music.apple.com/jp/playlist/foo/pl.u-Ab12Cd?l=en", "us")
        assertEquals("https://api.music.apple.com/v1/catalog/jp/playlists/pl.u-Ab12Cd", query.url)
        val row = """{"id":"42","type":"songs","attributes":{"name":"Rain","artistName":"A",
            "previews":[{"url":"https://example.org/sample.mp3"}]}}"""
        val songs = Catalog.playlistRows("jp", JSONArray("""[$row,{"type":"music-videos"},$row]"""))
        assertEquals(listOf("apple:jp:42", "apple:jp:42"), songs.map { it.id })
        assertTrue(songs.all { it.preview && it.source == null })
    }
}
