package dev.amdl.mobile

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList

class CloudLibraryTest {
    private val requests = CopyOnWriteArrayList<Request>()

    // Application interceptor always supplies the response; no DNS, device, account or network required.
    private fun library(vararg bodies: String, status: Int = 200, user: String = "test-user"): CloudLibrary {
        var index = 0
        val fake = OkHttpClient.Builder().followRedirects(false).addInterceptor { chain ->
            val request = chain.request()
            requests.add(request)
            val body = bodies.getOrNull(index++) ?: throw IOException("test-user https://private.invalid/")
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(status).message("test-user").body(body.toResponseBody()).build()
        }.build()
        return CloudLibrary("test-developer", user, fake)
    }

    private fun failure(block: suspend () -> Unit): CloudLibrary.Failure =
        assertThrows(CloudLibrary.Failure::class.java) { runBlocking { block() } }

    @Test fun authorizedReadOnlyRequestsAndPaging() = runBlocking {
        val cloud = library(
            """{"data":[{"type":"storefronts","id":"JP"}]}""",
            """{"data":[{"id":"p.F","type":"library-playlists","attributes":{"name":"一起听"}}],
                "next":"/v1/me/library/playlists?offset=100"}""",
            """{"data":[{"id":"p.B","type":"library-playlists","attributes":{"name":"Travel"}}]}"""
        )
        assertEquals("jp", cloud.storefront())
        assertEquals(listOf(CloudPlaylist("p.F","一起听"), CloudPlaylist("p.B","Travel")), cloud.playlists())
        assertEquals(listOf("/v1/me/storefront", "/v1/me/library/playlists", "/v1/me/library/playlists"),
            requests.map { it.url.encodedPath })
        assertEquals("100", requests.last().url.queryParameter("offset"))
        for (request in requests) {
            assertEquals("GET", request.method)
            assertEquals("api.music.apple.com", request.url.host)
            assertTrue(request.isHttps)
            assertEquals("no-store", request.header("Cache-Control"))
            assertEquals("Bearer test-developer", request.header("Authorization"))
            assertEquals("test-user", request.header("Music-User-Token"))
            assertFalse(request.url.toString().contains("test-"))
        }
    }

    @Test fun importedSongsAndPlaylistDuplicatesKeepTheirOwnIdentity() = runBlocking {
        val song = """{"id":"i.One","type":"library-songs","attributes":{"name":"Story","artistName":"Writer",
             "albumName":"Album","durationInMillis":246810,"playParams":{"catalogId":"123"},
             "artwork":{"url":"https://is1-ssl.mzstatic.com/image/{w}x{h}bb.jpg"}}}"""
        val cloud = library(
            """{"data":[{"id":"i.Local","type":"library-songs","attributes":{"name":"CD",
                "artwork":{"url":"https://mzstatic.com.example.net/a"}}},$song]}""",
            """{"data":[$song,{"id":"i.Video","type":"library-music-videos"}],
                "next":"https://api.music.apple.com/v1/me/library/playlists/p.R/tracks?offset=2"}""",
            """{"data":[$song,{"id":"111","type":"songs","attributes":{"name":"Third"}}]}"""
        )
        val songs = cloud.songs()
        assertEquals(2, songs.size)
        assertEquals("i.Local", songs[0].id)
        assertNull(songs[0].catalogId)
        assertNull(songs[0].artwork)
        assertEquals(CloudSong("i.One", "Story", "Writer", "Album", "123",
            "https://is1-ssl.mzstatic.com/image/300x300bb.jpg", 246810L), songs[1])
        val tracks = cloud.tracks("p.R")
        assertEquals(listOf("123", "123", "111"), tracks.map { it.catalogId })
        assertEquals("/v1/me/library/playlists/p.R/tracks", requests.last().url.encodedPath)
    }

    @Test fun doesNotFollowUntrustedOrMalformedNext() {
        val path = "/v1/me/library/songs?offset=42"
        for (next in listOf(
            "https://example.net$path", "//example.net$path", "http://api.music.apple.com$path",
            "https://api.music.apple.com:8443$path", "https://user@api.music.apple.com$path",
            "/v1/me/library/playlists?offset=42", "$path#foo", "$path&offset=43", "/v1/me/library/songs"
        )) {
            val count = requests.size
            val cloud = library("""{"data":[],"next":"$next"}""")
            failure { cloud.songs() }
            assertEquals(count + 1, requests.size)
        }
    }

    @Test fun failsClosedOnLoopOrOversizedResponse() {
        val page = """{"data":[],"next":"/v1/me/library/songs?offset=12"}"""
        failure { library(page, page).songs() }
        assertEquals(2, requests.size)
        failure { library("""{"data":[]}""" + " ".repeat(2 * 1024 * 1024)).songs() }
        failure { library("""{"data":"wrong"}""").playlists() }
        failure { library("""{"data":[]}""").storefront() }
    }

    @Test fun errorsDoNotExposeTokensOrCloudResponse() {
        for (code in listOf(302, 401, 403, 429, 503)) {
            val error = failure { library("test-user https://private.invalid/", status = code).songs() }
            assertEquals(code, error.status)
            assertFalse(error.toString().contains("test-user"))
            assertFalse(error.toString().contains("https:"))
            assertNull(error.cause)
        }
        val error = failure { library().playlists() }
        assertEquals(0, error.status)
        assertFalse(error.toString().contains("test-user"))
        assertNull(error.cause)
    }

    @Test fun invalidInputsNeverReachTransport() {
        failure { library(user = "bad\nheader").songs() }
        failure { library().tracks("../songs") }
        failure { library().tracks("p.X?other") }
        assertTrue(requests.isEmpty())
    }
}
