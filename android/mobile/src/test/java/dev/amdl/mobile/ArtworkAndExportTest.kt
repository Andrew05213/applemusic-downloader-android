package dev.amdl.mobile

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ArtworkAndExportTest {
    @org.junit.Test fun repeatedTextureCallbacksDoNotProveMotion() {
        val frames = CoverFrames()
        org.junit.Assert.assertFalse(frames.update(0))
        org.junit.Assert.assertFalse(frames.update(0))
        org.junit.Assert.assertTrue(frames.update(100))
        org.junit.Assert.assertTrue(frames.update(100))
        org.junit.Assert.assertEquals(2L, frames.count)
        frames.reset()
        org.junit.Assert.assertFalse(frames.update(100))
        org.junit.Assert.assertTrue(frames.update(200))
    }

    @Test fun folderFieldsAndCombinedPreview() {
        val settings = OutputSettings(AudioQuality.FLAC, "{tracknum:02d} {title}",
            folder = "{artist} - {album} [{year}] {codec} {id}")
        assertEquals("示例艺人 - 夏日来信 [2026] FLAC 123456/03 夏至.flac", OutputNaming.preview(settings))
        assertEquals("03 夏至.flac", OutputNaming.preview(settings.copy(folder = "")))
        assertEquals("音乐", OutputNaming.folder("{album}", emptyMap()))
    }

    @Test fun folderIsOneSafeSegment() {
        for (value in listOf("..", " . ", "/", "a\\b", "../test", "{artist}/{album}", "{album:02d}",
                "{title}", "{artist", "unknown}", "{id}\u0000", "字".repeat(86))) {
            assertFalse(value, OutputNaming.validFolder(value))
        }
        assertTrue(OutputNaming.validFolder("字".repeat(85)))
        assertEquals("_CON", OutputNaming.folder("{album}", mapOf("album" to "CON")))
        assertEquals("a_b", OutputNaming.folder("{album}", mapOf("album" to "../a/b")))
        val name = OutputNaming.folder("{artist}", mapOf("artist" to "🌺".repeat(200)))
        assertTrue(name.toByteArray().size <= 210 && name.endsWith("🌺"))
    }

    @Test fun olderPreferencesKeepBothCopies() {
        assertEquals(ConflictPolicy.NUMBER, ConflictPolicy.from(null))
        assertEquals(ConflictPolicy.NUMBER, ConflictPolicy.from("unknown"))
        for (policy in ConflictPolicy.entries) assertEquals(policy, ConflictPolicy.from(policy.name))
        assertTrue(OutputSettings().folder.isEmpty())
    }

    @Test fun editorialArtChoosesSquareThenTallAndRejectsUnexpectedHosts() {
        fun source(square: String) = MotionArtwork.source(JSONObject("""{"data":[{"relationships":{"albums":{
            "data":[{"attributes":{"editorialVideo":{"motionDetailSquare":{"video":"$square"},
            "motionTallVideo3x4":{"video":"https://video.music.apple.com/portrait.m3u8"}}}}]}}}]}"""))
        assertEquals("https://a.mzstatic.com/clip.mp4", source("https://a.mzstatic.com/clip.mp4"))
        assertEquals("https://video.music.apple.com/portrait.m3u8", source("https://example.org/test"))
        assertNull(MotionArtwork.source(JSONObject("{}")))
        for (value in listOf("file:///test", "http://video.apple.com/a", "https://music.apple.com.example.org/b",
            "https://u@video.apple.com/a", "https://a.mzstatic.com:8443/v")) assertFalse(MotionArtwork.allowed(value))
    }

    @Test fun catalogKeysUseOnlyRegionAndTrackId() {
        val song = Song("apple:us:123", "track", "", null, null, 0, null, true)
        assertEquals(song.id, MotionArtwork.catalogKey(song))
        assertEquals("apple:jp:345", MotionArtwork.catalogKey(song.copy(id = "download:abc",
            link = "https://music.apple.com/jp/album/music/123?i=345")))
        assertNull(MotionArtwork.catalogKey(song.copy(id = "local:abc")))
        assertNull(MotionArtwork.catalogKey(song.copy(id = "apple:us:abc")))
        assertTrue(Appearance().motion)
    }
}
