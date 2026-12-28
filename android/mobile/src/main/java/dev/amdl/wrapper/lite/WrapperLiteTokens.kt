package dev.amdl.wrapper.lite

import org.json.JSONObject
import java.io.File

internal data class WrapperTokenSnapshot(val developer: String, val user: String)

internal fun parseWrapperTokens(raw: String): WrapperTokenSnapshot? {
    if (raw.length !in 1..262_144) return null
    val root = runCatching { JSONObject(raw) }.getOrNull() ?: return null
    val developer = root.opt("dev_token") as? String ?: return null
    val user = root.opt("music_token") as? String ?: return null
    if (!validWrapperToken(developer) || !validWrapperToken(user)) return null
    return WrapperTokenSnapshot(developer, user)
}

internal fun readWrapperTokens(baseDir: File): WrapperTokenSnapshot? {
    val file = File(baseDir, "token_cache.json")
    if (!file.isFile || file.length() !in 1L..262_144L) return null
    val bytes = runCatching { file.readBytes() }.getOrNull() ?: return null
    return try {
        if (bytes.size !in 1..262_144) return null
        parseWrapperTokens(bytes.decodeToString(throwOnInvalidSequence = true))
    } catch (_: RuntimeException) {
        null
    } finally {
        bytes.fill(0)
    }
}

private fun validWrapperToken(value: String): Boolean =
    value.length in 1..16384 && value.all { it.code in 33..126 }
