package dev.amdl.mobile

import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class SettingsTest {
    @org.junit.Test fun ttmlWordsTranslateAndExportAtTheAdjustedTime() {
        val text = """<tt xmlns="http://www.w3.org/ns/ttml"><body><div><p begin="00:01.2"><span begin="1200ms">雨</span><span begin="1.6s">夜</span><span role="x-translation">Rain</span></p></div></body></tt>"""
        val lines = TimedText.parse(text.toByteArray())
        org.junit.Assert.assertEquals("雨夜\nRain", lines.single().text)
        org.junit.Assert.assertEquals(1, lines.single().highlight(1300))
        val again = Lrc.parse(TimedText.lrc(lines, 100).toByteArray()).single()
        org.junit.Assert.assertEquals(1100, again.ms)
        org.junit.Assert.assertEquals(1, again.highlight(1350))
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
            TimedText.parse("<!DOCTYPE tt><tt/>".toByteArray())
        }
    }

    @Test fun migrateExplicitThemesAndFollowSystemOnFreshInstall() {
        assertEquals(ThemeMode.DARK, ThemeMode.load(null, true))
        assertEquals(ThemeMode.LIGHT, ThemeMode.load(null, false))
        assertEquals(ThemeMode.SYSTEM, ThemeMode.load("SYSTEM", true))
        assertEquals(ThemeMode.SYSTEM, ThemeMode.load("invalid", null))
        val fresh = ThemeMode.load(null, null)
        assertTrue(fresh.dark(true))
        assertFalse(fresh.dark(false))
        assertTrue(ThemeMode.DARK.dark(false))
        assertFalse(ThemeMode.LIGHT.dark(true))
    }

    @Test fun defaultsPreserveOriginalPlayerLayout() {
        val style = Appearance()
        assertEquals(1f, style.lyricSize.scale, 0f)
        assertTrue(style.compactDock && style.lyricBlur && !style.looseLines)
        assertTrue(LyricSize.SMALL.scale < 1f && LyricSize.LARGE.scale > 1f)
    }

    @Test fun invalidCacheLimitFallsBackToAutomatic() {
        assertEquals(CoverLimit.AUTO, CoverLimit.read(-1))
        assertEquals(CoverLimit.AUTO, CoverLimit.read(Int.MAX_VALUE))
        for (limit in CoverLimit.entries) assertEquals(limit, CoverLimit.read(limit.mib))
    }

    @Test fun releaseComparisonUsesNumericComponentsAndBuildType() {
        assertEquals("有新版本 v0.10.0", AndroidReleases.describe("0.9.9", "v0.10.0"))
        assertEquals("有新版本 0.3.0", AndroidReleases.describe("0.3.0-alpha.2", "0.3.0"))
        assertEquals("暂无更新", AndroidReleases.describe("1.0.0+123", "v1.0.0"))
        assertEquals("暂无更新", AndroidReleases.describe("1.0.0-beta", "0.9.9"))
        for (tag in listOf("nightly", "1.0", "v1.0.0-rc", "v999999999999.1.1")) {
            assertTrue(AndroidReleases.describe("1.0.0", tag).startsWith("无法比较"))
        }
    }

    private fun checkResponse(code: Int, body: String = ""): String {
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            assertEquals("https://api.github.com/repos/Andrew05213/applemusic-downloader-android/releases/latest",
                req.url.toString())
            assertNull(req.header("Authorization"))
            if (code == 0) throw IOException("offline")
            Response.Builder().request(req).code(code).message("fixture").protocol(Protocol.HTTP_1_1)
                .body(body.toResponseBody()).build()
        }.build()
        return AndroidReleases.check("0.3.0-alpha.2", http)
    }

    @Test fun detectsStableReleaseWithoutFollowingResponseLinks() {
        assertEquals("有新版本 v1.2.3", checkResponse(200, """{"tag_name":"v1.2.3","html_url":"https://example.org/"}"""))
        assertEquals("暂无正式版本", checkResponse(404))
    }

    @Test fun invalidAndUnavailableResponsesAreNotReportedAsUpToDate() {
        assertTrue(checkResponse(200, "{}").startsWith("无法比较"))
        assertTrue(checkResponse(200, "<html>").startsWith("版本信息异常"))
        assertTrue(checkResponse(0).startsWith("无法连接"))
        for (code in listOf(403, 429)) assertTrue(checkResponse(code).startsWith("请求受限"))
        for (code in listOf(302, 500)) assertTrue(checkResponse(code).startsWith("检查失败"))
    }
}
