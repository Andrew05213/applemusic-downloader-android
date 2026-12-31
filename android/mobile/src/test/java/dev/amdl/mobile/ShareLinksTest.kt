package dev.amdl.mobile

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ShareLinksTest {
    private val album = "https://music.apple.com/jp/album/night/123"
    private val playlist = "https://music.apple.com/us/playlist/drive/pl.u-1a2BCd"
    private val origin = "https://files.example.org"
    private fun song(id: Int, title: String) = Song("apple:jp:$id", title, "Studio", null,
        "https://audio-ssl.itunes.apple.com/sample.m4a", 25, null, true)
    private fun result(vararg songs: Song) = Results(songs.toList(), collection = "Night")

    @Test fun stableIdsSurviveRestartAndLinkRotation() {
        fun task(token: String) = SourceIndex.read("$origin/apple-1.flac?token=$token")
            .tasks(result(song(1, "Night"))).single()
        val first = task("first")
        val second = task("second")
        assertEquals("1", BatchTrack.decode(first.batch!!.encode()).label.catalogId)
        assertEquals(listOf(first), uniqueTasks(emptyList(), listOf(first, second)))
        assertTrue(uniqueTasks(listOf(first), listOf(second)).isEmpty())
    }

    @Test fun extractsOnlyOneCollectionWithoutChangingStorefront() {
        val a = requireNotNull(SharedCollection.parse("试听《夜》\n$album?l=zh&ls=1"))
        assertEquals(BatchKind.ALBUM, a.kind)
        assertEquals("jp", a.request.region)
        assertEquals("123", a.request.album)
        assertFalse(a.request.url.contains("ls="))
        val p = requireNotNull(SharedCollection.parse(playlist.removePrefix("https://")))
        assertEquals(BatchKind.PLAYLIST, p.kind)
        assertEquals("pl.u-1a2BCd", p.request.playlist)
    }

    @Test fun refusesSongSharesMultipleLinksAndLookalikeHosts() {
        for (s in listOf("$album?i=456", "$playlist?i=456", "$album\n$playlist", "$album\n$origin/a.mp3",
            "http://music.apple.com/us/album/1", "https://music.apple.com.example.org/us/album/1",
            "https://a@music.apple.com/us/album/1", "https://music.apple.com/us/song/1",
            "https://music.apple.com/us/playlist/pl.1", "x".repeat(4096) + album)) {
            assertNull(s.take(45), SharedCollection.parse(s))
        }
    }

    @Test fun idWinsAndReorderedLibraryNeverUsesPreviews() {
        val index = SourceIndex.read("#EXTM3U\n#EXTINF:-1,Studio - Rain\n$origin/old.wav\n" +
            "#EXTINF:50, Studio - Café  Blue\n$origin/blue.wav\n$origin/apple-1.flac\n$origin/3.flac")
        val songs = result(song(1, "Rain"), song(2, "CAFE\u0301 blue"), song(3, "Sky"))
        val tasks = index.tasks(songs)
        assertEquals(listOf("apple-1.flac", "blue.wav", "3.flac"), tasks.map { it.url.pathSegments.last() })
        assertEquals(listOf(1, 2, 3), tasks.map { it.batch!!.number })
        assertEquals(1, tasks.map { it.batch!!.id }.distinct().size)
        assertTrue(tasks.all { it.batch?.kind == BatchKind.ALBUM && !it.paused && it.url.host == "files.example.org" })
    }

    @Test fun ambiguousOrMissingSourcesRejectWholeBatch() {
        val rows = "#EXTINF:-1,Studio - First\n$origin/song.mp3?key=secret\n"
        for (s in listOf(rows, rows + "$origin/2.mp3\n$origin/2.flac")) {
            val error = assertThrows(BatchError::class.java) {
                SourceIndex.read(s).tasks(result(song(1, "First"), song(2, "Second")))
            }
            assertTrue(error.message.orEmpty().contains("第 2 首"))
            assertFalse(error.message.orEmpty().contains("secret"))
        }
        assertThrows(BatchError::class.java) { SourceIndex.read("$origin/untagged.wav") }
        assertThrows(BatchError::class.java) { SourceIndex.read("https://audio-ssl.itunes.apple.com/1.m4a") }
    }

    @Test fun repeatedPlaylistTracksAreAllowedButDifferentIdsCannotShareOneFile() {
        val index = SourceIndex.read("#EXTINF:-1,Studio - Rain\n$origin/rain.wav")
        val result = result(song(1, "Rain"), song(1, "Rain")).copy(playlist = true)
        val tasks = index.tasks(result)
        assertEquals(2, tasks.size)
        assertTrue(tasks.all { it.batch?.kind == BatchKind.PLAYLIST })
        assertThrows(BatchError::class.java) { index.tasks(result(song(1, "Rain"), song(2, "Rain"))) }
    }

    @Test fun incompleteAlbumStillAllowsBrowsingButNeverDownloadsAsComplete() {
        val matches = Catalog.fromLookup(Catalog.query(album, "us"), JSONObject("""{"results":[
            {"wrapperType":"collection","collectionName":"Night","collectionId":123,"trackCount":4},
            {"kind":"song","collectionId":123,"trackId":1,"trackName":"Rain","artistName":"Studio"}]}"""))
        assertTrue(matches.incomplete)
        assertEquals("Night", matches.collection)
        assertThrows(BatchError::class.java) { SourceIndex.read("$origin/1.flac").tasks(matches) }
    }

    @Test fun libraryCanBeLargerThanTheQueue() {
        val library = (1..501).joinToString("\n") { "$origin/$it.flac" }
        val index = SourceIndex.read(library)
        assertEquals("501.flac", index.tasks(result(song(501, "Last"))).single().url.pathSegments.last())
        assertThrows(BatchError::class.java) { BatchSources.parse(library) }
    }
}
