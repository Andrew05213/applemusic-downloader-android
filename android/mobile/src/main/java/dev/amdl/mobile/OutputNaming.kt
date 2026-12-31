package dev.amdl.mobile

import java.util.Locale

internal enum class AudioQuality(val label: String, val codec: String, val extension: String) {
    SOURCE("原格式", "", ""),
    ALAC("ALAC 无损", "alac", "m4a"),
    FLAC("FLAC 无损", "flac", "flac"),
    MP3("MP3 · 320 kbps", "mp3", "mp3"),
    AAC("AAC-LC · 256 kbps", "aac", "m4a");

    companion object {
        fun from(name: String?) = entries.firstOrNull { it.name == name } ?: SOURCE
    }
}

internal enum class ConflictPolicy(val label: String) {
    NUMBER("自动编号"), SKIP("跳过"), REPLACE("覆盖"), REPORT("报告冲突");

    companion object {
        fun from(name: String?) = entries.find { it.name == name } ?: NUMBER
    }
}

internal const val DEFAULT_PATTERN = "{artist} - {title}"
internal data class OutputSettings(
    val quality: AudioQuality = AudioQuality.SOURCE,
    val pattern: String = DEFAULT_PATTERN,
    val tree: String? = null,
    val folder: String = "",
    val conflict: ConflictPolicy = ConflictPolicy.NUMBER
)

internal object OutputNaming {
    val folderFields = listOf("artist", "album", "year", "id", "codec")
    val fields = listOf("title", "artist", "album", "tracknum:02d", "disk", "year", "codec",
        "album_artist", "composer", "genre")
    private val aliases = mapOf("SongName" to "title", "TrackNumber" to "tracknum",
        "DiscNumber" to "disk", "Codec" to "codec", "SongNumer" to "tracknum")
    private val token = Regex("""\{([a-zA-Z_]+)(?::(0?[1-9])d)?\}""")
    private val forbidden = Regex("""[\\/<>:"|?*\p{Cntrl}\p{Cf}]""")
    private val extension = Regex("""(?i)\.(aac|flac|m4a|mp3|opus|ogg|wav|alac|mp4|aiff)$""")
    private val reserved = Regex("""(?i)^(con|prn|aux|nul|com[1-9]|lpt[1-9])(\..*)?$""")

    fun validFolder(pattern: String): Boolean {
        if (pattern.isEmpty()) return true
        if (pattern.toByteArray().size > 256 || pattern.trim().all { it == '.' } ||
            forbidden.containsMatchIn(pattern)) return false
        val literal = token.replace(pattern, "")
        return '{' !in literal && '}' !in literal &&
            token.findAll(pattern).all { it.groupValues[1] in folderFields }
    }

    fun valid(pattern: String): Boolean {
        if (pattern.isBlank() || pattern.toByteArray().size > 256 || pattern.trim().all { it == '.' } ||
            extension.containsMatchIn(pattern.trim())) return false
        val literal = token.replace(pattern, "")
        if (forbidden.containsMatchIn(literal) || '{' in literal || '}' in literal) return false
        return token.findAll(pattern).all {
            val name = it.groupValues[1]
            (name in fields || name == "tracknum" || name in aliases) &&
                (it.groupValues[2].isEmpty() || name in listOf("tracknum", "disk", "year"))
        }
    }

    fun render(pattern: String, tags: Map<String, String>, suffix: String): String {
        require(valid(pattern))
        val ext = suffix.lowercase(Locale.ROOT).takeIf { it.matches(Regex("[a-z0-9]{1,8}")) } ?: "audio"
        return stem(pattern, tags) + "." + ext
    }

    fun folder(pattern: String, tags: Map<String, String>): String {
        require(validFolder(pattern))
        return if (pattern.isEmpty()) "" else stem(pattern, tags)
    }

    private fun stem(pattern: String, tags: Map<String, String>): String {
        val value = token.replace(pattern) {
            val field = it.groupValues[1]
            val raw = tags[aliases[field] ?: field].orEmpty().take(256)
            val width = it.groupValues[2].toIntOrNull() ?: if (field == "SongNumer") 2 else 0
            if (raw.isNotBlank()) raw.padStart(width, '0') else ""
        }
        var stem = forbidden.replace(value, "_").trim(' ', '.', '-', '_')
        if (stem.isBlank()) stem = "音乐"
        if (reserved.matches(stem)) stem = "_$stem"
        // Leave space for a provider's collision suffix, without cutting a UTF-8 character.
        val safe = StringBuilder()
        var bytes = 0
        var i = 0
        while (i < stem.length) {
            val cp = stem.codePointAt(i)
            bytes += when { cp < 128 -> 1; cp < 2048 -> 2; cp < 65536 -> 3; else -> 4 }
            if (bytes > 210) break
            safe.appendCodePoint(cp)
            i += Character.charCount(cp)
        }
        return safe.toString().trimEnd(' ', '.').ifEmpty { "音乐" }
    }

    fun preview(settings: OutputSettings): String {
        val tags = mapOf("id" to "123456",
            "artist" to "示例艺人", "title" to "夏至", "album" to "夏日来信", "tracknum" to "3",
            "disk" to "1", "year" to "2026", "album_artist" to "示例艺人", "composer" to "示例作曲",
            "genre" to "流行", "codec" to settings.quality.codec.uppercase().ifBlank { "WAV" }
        )
        val file = render(settings.pattern, tags, settings.quality.extension.ifEmpty { "wav" })
        return listOf(folder(settings.folder, tags), file).filter { it.isNotEmpty() }.joinToString("/")
    }
}
