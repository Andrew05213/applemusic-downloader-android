package dev.amdl.mobile

import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class DownloadTest {
    @Test fun historyRetainsBatchDetailsButNeverSourceLocations() {
        val items = List(550) { DownloadRecord("download:$it", "Song $it", "Artist", "Album", "Mix", "group", 100L, 12L) }
        val text = DownloadRecord.encode(items)
        assertEquals(items.take(500), DownloadRecord.decode(text))
        assertFalse(text.contains("source"))
        assertTrue(DownloadRecord.decode("invalid").isEmpty())
    }

    @Test fun streamKeysDoNotExposeTemporaryLinks() {
        val url = "https://example.org/song.mp3?signature=private"
        val track = BatchSources.parse(url).tracks.single().stream()
        assertTrue(track.online)
        assertFalse(track.id.contains("private"))
        assertEquals(url, track.source)
        assertThrows(BatchError::class.java) { BatchSources.parse("https://example.org/index.m3u8") }
    }

    @Test fun joinOnlyVerifiedByteRanges() {
        val part = File.createTempFile("range", ".part")
        try {
            part.writeText("abc")
            fun resume(tag: String, range: String) {
                val request = Request.Builder().url("https://example.org").header("If-Range", "v1").build()
                Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(206).message("partial")
                    .header("ETag", tag).header("Content-Range", range)
                    .body("def".toResponseBody("audio/mpeg".toMediaType())).build().use {
                        saveAudio(it, part, 3) { _, _ -> }
                    }
            }
            assertThrows(TransferError::class.java) { resume("v2", "bytes 3-5/6") }
            assertThrows(TransferError::class.java) { resume("v1", "bytes 2-4/6") }
            resume("v1", "bytes 3-5/6")
            assertEquals("abcdef", part.readText())
        } finally { part.delete() }
    }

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

    @Test fun nativeTemplateAndPadding() {
        val tags = mapOf("tracknum" to "7", "title" to "夏至", "artist" to "AMDL", "disk" to "1", "codec" to "FLAC")
        assertEquals("1-07. 夏至 [FLAC].flac",
            OutputNaming.render("{disk}-{tracknum:02d}. {title} [{codec}]", tags, "flac"))
        assertEquals("07 夏至.m4a", OutputNaming.render("{SongNumer} {SongName}", tags, "m4a"))
        assertEquals("夏至.mp3", OutputNaming.render("{album} - {title}", tags, "mp3"))
    }

    @Test fun templateDoesNotAcceptPathsOrUnknownFields() {
        for (s in listOf("../{title}", "..", "", "{bad}", "{artist:02d}", "{title}.mp3", "a:b", "x{title",
            "文".repeat(86), "dir\\name", "{disk:090d}")) assertFalse(s, OutputNaming.valid(s))
        for (field in OutputNaming.fields) assertTrue(field, OutputNaming.valid("{$field}"))
    }

    @Test fun metadataCannotEscapeTheDirectory() {
        val name = OutputNaming.render("{title}", mapOf("title" to "../A:B?*"), "mp3")
        assertEquals("A_B.mp3", name)
        assertEquals("_CON.flac", OutputNaming.render("{title}", mapOf("title" to "CON"), "flac"))
        val long = OutputNaming.render("{title}", mapOf("title" to "🎵".repeat(100)), "mp3")
        assertTrue(long.toByteArray().size <= 214)
        assertFalse(long.contains("?"))
        assertTrue(long.endsWith("🎵.mp3"))
    }
}
