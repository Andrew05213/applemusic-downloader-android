package dev.amdl.mobile

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class CatalogTest {
    @Test fun keywordIsEncodedAndRegionIsExplicit() {
        val query = Catalog.query(" A&B + あ ", "JP")
        assertTrue(query.url.startsWith("https://itunes.apple.com/search?"))
        assertTrue(query.url.contains("country=jp"))
        assertTrue(query.url.endsWith("term=A%26B+%2B+%E3%81%82"))
    }

    @Test fun pastedLinkUsesTheEmbeddedCountryAndIgnoresTracking() {
        val track = Catalog.query("https://music.apple.com/us/album/echoes/1065973614?l=zh-Hans-CN&i=1065973623&ls", "cn")
        assertEquals("https://itunes.apple.com/lookup?country=us&id=1065973623", track.url)
        assertEquals("1065973623", track.track)
        assertEquals(track, Catalog.query("music.apple.com/us/song/1065973623", "jp"))
        val album = Catalog.query("https://music.apple.com/cn/album/范特西/536110584?ls", "us")
        assertEquals("536110584", album.album)
        assertTrue(album.url.endsWith("country=cn&id=536110584&entity=song&limit=200"))
    }

    @Test fun rejectsUnrecognizedUrlsAndAmbiguousIds() {
        listOf(
            "https://music.apple.com.evil.test/us/song/1",
            "https://music.apple.com@other.test/us/song/1",
            "https://music.apple.com/cn/album/1?i=2&i=3",
            "https://music.apple.com/cn/album/1?i",
            "https://music.apple.com/us/playlist/pl.12",
            "http://localhost/lookup?id=12",
            "https://music.apple.com/cn/album/not_an_id"
        ).forEach { text -> assertThrows(Catalog.Failure::class.java) { Catalog.query(text, "cn") } }
        assertThrows(Catalog.Failure::class.java) { Catalog.query("test", "us&country=cn") }
    }

    @Test fun onlyMatchingSongsAreReturnedOnceAndMissingSamplesStayMissing() {
        val json = JSONObject("""{"results":[
            {"wrapperType":"collection","collectionId":5},
            {"kind":"song","trackId":11,"collectionId":5,"trackName":"One","artistName":"A","trackTimeMillis":151202,
             "previewUrl":"https://audio-ssl.itunes.apple.com/itunes-assets/a.m4a","artworkUrl100":"https://is1-ssl.mzstatic.com/100x100bb.jpg"},
            {"kind":"song","trackId":11,"collectionId":5,"trackName":"Duplicate","artistName":"A"},
            {"kind":"song","trackId":12,"collectionId":5,"trackName":"Two","artistName":"B","previewUrl":"https://other.test/file",
             "artworkUrl100":"https://other.test/100x100bb.jpg","trackViewUrl":"https://other.test/"},
            {"kind":"music-video","trackId":13,"trackName":"Video","artistName":"A","collectionId":5},
            {"kind":"song","trackId":14,"trackName":"Other","artistName":"B","collectionId":6}
        ]}""")
        val album = Catalog.parse(Catalog.query("https://music.apple.com/us/album/5", "cn"), json)
        assertEquals(listOf("apple:us:11","apple:us:12"), album.map { it.id })
        assertEquals(151, album[0].length)
        assertTrue(album.all { it.preview })
        assertNotNull(album[0].source)
        assertTrue(album[0].artwork!!.endsWith("/600x600bb.jpg"))
        assertNull(album[1].source)
        assertNull(album[1].artwork)
        assertEquals("https://music.apple.com/us/song/12", album[1].link)
        assertEquals(album.takeLast(1), Catalog.parse(Catalog.query("https://music.apple.com/us/album/5?i=12", "us"), json))
    }

    @Test fun chartIsRegionalAndDoesNotTrustSampleUrlFields() {
        val feed = JSONObject("""{"feed":{"country":"cn","results":[
            {"id":"7","name":"First","artistName":"A","previewUrl":"https://audio-ssl.itunes.apple.com/sample.m4a"},
            {"id":"1","name":"Second","artistName":"B"}]}}""")
        val chart = Catalog.parseChart("cn", feed)
        assertEquals(listOf("apple:cn:7", "apple:cn:1"), chart.map { it.id })
        assertNull(chart.first().source)
        assertThrows(Catalog.Failure::class.java) { Catalog.parseChart("us", feed) }
        assertThrows(Catalog.Failure::class.java) { Catalog.parse(Catalog.query("A", "cn"), JSONObject()) }
    }

    @Test fun sampleUriRequiresAppleHttpsHost() {
        assertTrue(Catalog.isPreview("https://audio-ssl.itunes.apple.com/a.m4a"))
        assertFalse(Catalog.isPreview("https://audio-ssl.itunes.apple.com.evil.test/a.m4a"))
        assertFalse(Catalog.isPreview("http://audio-ssl.itunes.apple.com/a.m4a"))
        assertFalse(Catalog.isPreview("https://user@audio-ssl.itunes.apple.com/a.m4a"))
        assertFalse(Catalog.isPreview("https://audio-ssl.itunes.apple.com:444/a.m4a"))
    }

    @Test fun catalogMetadataIsBoundedAndKeepsAlbumTrackOrder() {
        val tags = TrackTags.catalog(JSONObject("""{"collectionName":"Original","trackNumber":3,
            "trackCount":10,"releaseDate":"2025-12-31"}"""), "https://a.mzstatic.com/600x600bb.jpg")
        assertEquals("Original", tags["album"])
        assertTrue(tags.getValue("art").endsWith("1200x1200bb.jpg"))
        val args = TrackTags.arguments(tags + ("title" to "x -i y")).toList()
        assertTrue("track=3/10" in args && "date=2025" in args && "title=x -i y" in args)
        assertFalse("-i" in args)
    }

    @Test fun cardIdsAreCheckedBeforeBuildingDetailLinks() {
        val rows = org.json.JSONArray("""[{"artistId":12,"artistName":"Sky"},
            {"artistId":"../private","artistName":"Rain"},{"artistId":12,"artistName":"Sky"}]""")
        assertEquals("Sky", Catalog.cards(rows, "cn", SearchKind.ARTIST).single().title)
        val albums = org.json.JSONArray("""[{"collectionId":13,"collectionName":"Sea","trackCount":3,
            "releaseDate":"2026-12-01","artworkUrl100":"https://example.org/x"}]""")
        val album = Catalog.cards(albums, "cn", SearchKind.ALBUM).single()
        assertEquals("13", Catalog.query(album.link, "us").album)
        assertTrue(album.subtitle.contains("2026"))
        assertNull(album.art)
    }
}
