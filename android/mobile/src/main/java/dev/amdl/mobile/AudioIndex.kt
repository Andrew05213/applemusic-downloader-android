package dev.amdl.mobile

import org.json.JSONObject

// UUIDs refer to immutable private files. Rebuild paths and artwork from current app state.
internal data class IndexedAudio(val size: Long, val modified: Long, val title: String,
                                val artist: String, val seconds: Int, val suffix: String?) {
    fun encode() = JSONObject().put("v", 1).put("size", size).put("mtime", modified)
        .put("title", title).put("artist", artist).put("seconds", seconds).put("suffix", suffix).toString()

    companion object {
        fun read(text: String?, size: Long, modified: Long): IndexedAudio? {
            if (text == null || text.length > 8192 || size <= 0 || modified <= 0) return null
            return runCatching {
                val row = JSONObject(text)
                require(row.getInt("v") == 1 && row.getLong("size") == size && row.getLong("mtime") == modified)
                val title = row.getString("title")
                val artist = row.getString("artist")
                val seconds = row.getInt("seconds")
                val suffix = row.optString("suffix").takeIf { it.isNotBlank() }
                require(seconds >= 0 && title.length in 1..256 && artist.length in 1..256)
                require(suffix == null || suffix.length <= 16 && suffix.all { it.isLetterOrDigit() })
                IndexedAudio(size, modified, title, artist, seconds, suffix)
            }.getOrNull()
        }
    }
}

internal data class ScanStats(val cached: Int = 0, val inspected: Int = 0, val skipped: Int = 0,
                             val elapsedMs: Long = 0)
