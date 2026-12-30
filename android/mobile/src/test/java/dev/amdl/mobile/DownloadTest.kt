package dev.amdl.mobile

import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class DownloadTest {
    @Test fun restrictSource() {
        assertNotNull(audioLink("https://example.org/audio.mp3"))
        for (s in listOf("file:///sdcard/private","http://example.org", "https://name:pass@example.com",
            "https://audio-ssl.itunes.apple.com./test", "https://music.apple.com/cn/album/test/1",
            "https://audio-ssl.mzstatic.com/sample")) assertNull(audioLink(s))
    }

    @Test fun refusePartialAndWebResponses() {
        val part = File.createTempFile("transfer",".part")
        try {
            for ((status,type) in listOf(206 to "audio/mpeg", 302 to "audio/mpeg", 200 to "text/html", 200 to "audio/mpeg")) {
                val response = Response.Builder().request(Request.Builder().url("https://example.org").build())
                    .protocol(Protocol.HTTP_1_1).code(status).message("test")
                    .body("abc".toResponseBody(type.toMediaType())).build()
                val result = runCatching { response.use { saveAudio(it, part) { _, _ -> } } }
                assertEquals(status == 200 && type == "audio/mpeg", result.isSuccess)
            }
            assertEquals("abc", part.readText())
        } finally { part.delete() }
    }
}
