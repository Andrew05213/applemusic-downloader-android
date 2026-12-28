package dev.amdl.wrapper.lite

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File
import java.nio.file.Files

class WrapperLiteTokensTest {
    @Test fun parsesPinnedCacheShapeAndIgnoresStorefront() {
        val snapshot = parseWrapperTokens(
            """{"dev_token":"dev.value-123","music_token":"user.token-456","storefront_id":"143441-1,29"}"""
        )
        assertEquals(WrapperTokenSnapshot("dev.value-123", "user.token-456"), snapshot)
    }

    @Test fun rejectsMissingMalformedOrNonPrintableTokens() {
        assertNull(parseWrapperTokens("not json"))
        assertNull(parseWrapperTokens("[]"))
        assertNull(parseWrapperTokens("""{"dev_token":"only"}"""))
        assertNull(parseWrapperTokens("""{"dev_token":123,"music_token":"ok"}"""))
        assertNull(parseWrapperTokens("""{"dev_token":"has space","music_token":"ok"}"""))
        assertNull(parseWrapperTokens("""{"dev_token":"has\nnewline","music_token":"ok"}"""))
        assertNull(parseWrapperTokens("""{"dev_token":"","music_token":"ok"}"""))
        assertNull(parseWrapperTokens("{\"dev_token\":\"" + "x".repeat(16385) + "\",\"music_token\":\"ok\"}"))
    }

    @Test fun readsOnlyBoundedCacheFileInsideBaseDirectory() {
        val dir = Files.createTempDirectory("wrapper-tokens-test").toFile()
        try {
            assertNull(readWrapperTokens(dir))
            File(dir, "token_cache.json").writeText(
                """{"dev_token":"dev","music_token":"user","storefront_id":"us"}"""
            )
            assertEquals(WrapperTokenSnapshot("dev", "user"), readWrapperTokens(dir))
            File(dir, "token_cache.json").writeText("x".repeat(262_145))
            assertNull(readWrapperTokens(dir))
        } finally {
            dir.deleteRecursively()
        }
    }
}
