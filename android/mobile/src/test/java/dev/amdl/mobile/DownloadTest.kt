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

    @Test fun fragmentsDoNotCreateDuplicateTasks() {
        assertEquals(audioLink("https://example.org/track.wav"), audioLink("https://example.org/track.wav#position"))
        assertNotEquals(audioLink("https://example.org/track.wav?a"), audioLink("https://example.org/track.wav?b"))
    }

    @Test fun preserveStorageReserve() {
        val reserve = 8L * 1024 * 1024
        checkSpace(reserve + AUDIO_LIMIT, AUDIO_LIMIT)
        assertThrows(TransferError::class.java) { checkSpace(reserve + AUDIO_LIMIT - 1, AUDIO_LIMIT) }
        assertThrows(TransferError::class.java) { checkSpace(reserve - 1, -1) }
    }

    @Test fun retryOnlyTransientHttpResponses() {
        val part = File.createTempFile("transfer", ".part")
        try {
            for (code in listOf(301, 400, 401, 403, 404, 408, 429, 500, 502, 503, 504)) {
                val response = Response.Builder().request(Request.Builder().url("https://example.org").build())
                    .protocol(Protocol.HTTP_1_1).code(code).message("test")
                    .body("abc".toResponseBody("audio/mpeg".toMediaType())).build()
                val error = assertThrows(TransferError::class.java) {
                    response.use { saveAudio(it, part) { _, _ -> } }
                }
                assertEquals(code in setOf(408, 500, 502, 503, 504), error.retryable)
            }
        } finally { part.delete() }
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
