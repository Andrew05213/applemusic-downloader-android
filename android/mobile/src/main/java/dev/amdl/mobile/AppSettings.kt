package dev.amdl.mobile

import android.app.Application
import android.content.SharedPreferences
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

internal enum class ThemeMode(val label: String) {
    SYSTEM("跟随系统"), LIGHT("浅色"), DARK("深色");

    fun dark(systemDark: Boolean) = this == DARK || this == SYSTEM && systemDark

    companion object {
        fun load(value: String?, legacyDark: Boolean?) = entries.find { it.name == value }
            ?: when (legacyDark) {
                true -> DARK
                false -> LIGHT
                null -> SYSTEM
            }
    }
}

internal enum class LyricSize(val label: String, val scale: Float) {
    SMALL("小号", .85f), NORMAL("标准", 1f), LARGE("大号", 1.18f)
}

internal data class Appearance(
    val theme: ThemeMode = ThemeMode.SYSTEM,
    val compactDock: Boolean = true,
    val lyricSize: LyricSize = LyricSize.NORMAL,
    val lyricBlur: Boolean = true,
    val looseLines: Boolean = false,
    val motion: Boolean = true
) {
    companion object {
        fun read(prefs: SharedPreferences) = from(prefs.all)
        internal fun from(values: Map<String, *>) = Appearance(
            ThemeMode.load(values["theme"] as? String, values["dark"] as? Boolean),
            values["compactDock"] as? Boolean ?: true,
            LyricSize.entries.find { it.name == values["lyricSize"] } ?: LyricSize.NORMAL,
            values["lyricBlur"] as? Boolean ?: true,
            values["looseLines"] as? Boolean ?: false,
            values["motion"] as? Boolean ?: true
        )
    }
}

internal fun SharedPreferences.savedCoverLimit() = CoverLimit.read(all["coverMiB"] as? Int ?: 0)

internal val LocalAppearance = compositionLocalOf { Appearance() }

internal class AppSettings(app: Application) : AndroidViewModel(app) {
    internal val checklist by lazy { DeviceChecklist(app) }
    private val prefs = app.getSharedPreferences("appearance", 0)
    var appearance by mutableStateOf(Appearance.read(prefs))
        private set
    val initialCoverLimit = (app as MusicApplication).initialCoverLimit
    var coverLimit by mutableStateOf(prefs.savedCoverLimit())
        private set

    fun changeCoverLimit(value: CoverLimit) {
        prefs.edit().putInt("coverMiB", value.mib).apply()
        coverLimit = value
    }

    var updateStatus by mutableStateOf("")
        private set
    var checking by mutableStateOf(false)
        private set

    fun change(value: Appearance) {
        appearance = value
        prefs.edit().remove("dark").putString("theme", value.theme.name)
            .putBoolean("compactDock", value.compactDock).putString("lyricSize", value.lyricSize.name)
            .putBoolean("lyricBlur", value.lyricBlur).putBoolean("looseLines", value.looseLines)
            .putBoolean("motion", value.motion).apply()
    }

    fun checkUpdates() {
        if (checking) return
        checking = true
        viewModelScope.launch {
            try {
                updateStatus = withContext(Dispatchers.IO) { AndroidReleases.check(BuildConfig.VERSION_NAME) }
            } finally {
                checking = false
            }
        }
    }
}

internal object AndroidReleases {
    private const val REPO = "Andrew05213/applemusic-downloader-android"
    const val PROJECT = "https://github.com/$REPO"
    private val client by lazy {
        OkHttpClient.Builder().callTimeout(12, TimeUnit.SECONDS).followRedirects(false).build()
    }

    // /latest returns published, non-prerelease releases. Local alpha builds can
    // have the same three version numbers as the new stable release.
    private val version = Regex("""[vV]?(\d+)\.(\d+)\.(\d+)(-[a-zA-Z0-9.-]+)?(?:\+[a-zA-Z0-9.-]+)?""")

    fun describe(current: String, tag: String): String {
        val unknown = "无法比较版本，请查看发布页"
        val local = version.matchEntire(current) ?: return unknown
        val remote = version.matchEntire(tag) ?: return unknown
        if (remote.groupValues[4].isNotEmpty()) return unknown
        for (i in 1..3) {
            val a = local.groupValues[i].toIntOrNull() ?: return unknown
            val b = remote.groupValues[i].toIntOrNull() ?: return unknown
            if (a < b) return "有新版本 $tag"
            if (a > b) return "暂无更新"
        }
        return if (local.groupValues[4].isNotEmpty()) "有新版本 $tag" else "暂无更新"
    }

    fun check(current: String, http: OkHttpClient = client): String {
        val request = Request.Builder().url("https://api.github.com/repos/$REPO/releases/latest")
            .header("Accept", "application/vnd.github+json").build()
        return try {
            http.newCall(request).execute().use { response ->
                when (response.code) {
                    200 -> describe(current, JSONObject(response.body?.string().orEmpty()).optString("tag_name"))
                    404 -> "暂无正式版本"
                    403, 429 -> "请求受限，请稍后重试"
                    else -> "检查失败，请稍后重试"
                }
            }
        } catch (_: IOException) {
            "无法连接 GitHub，请检查网络"
        } catch (_: JSONException) {
            "版本信息异常，请查看发布页"
        }
    }
}
