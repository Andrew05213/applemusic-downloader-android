package dev.amdl.mobile

import android.content.SharedPreferences
import android.graphics.BitmapFactory
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

internal object TrackTags {
    val names = linkedMapOf("title" to "歌名", "artist" to "艺人", "album" to "专辑", "album_artist" to "专辑艺人",
        "genre" to "流派", "year" to "年份", "tracknum" to "曲序", "total" to "总曲数", "disk" to "碟号",
        "composer" to "作曲", "copyright" to "版权", "isrc" to "ISRC")
    fun read(obj: JSONObject?) = (names.keys + "art").mapNotNull { key ->
        obj?.optString(key)?.takeIf { it.isNotBlank() && it != "null" }?.let { key to it.take(if (key == "art") 2048 else 256) }
    }.toMap()

    fun saved(prefs: SharedPreferences, id: String) =
        prefs.getString("$id:tags", null)?.let {
            val obj = JSONObject(it)
            read(obj) + if (obj.has("lyrics")) mapOf("lyrics" to obj.getString("lyrics")) else emptyMap()
        }.orEmpty()

    fun catalog(item: JSONObject, art: String?) = read(JSONObject()
        .put("album", item.optString("collectionName")).put("genre", item.optString("primaryGenreName"))
        .put("album_artist", item.optString("collectionArtistName")).put("composer", item.optString("composerName"))
        .put("year", item.optString("releaseDate").take(4)).put("tracknum", item.optString("trackNumber"))
        .put("total", item.optString("trackCount")).put("disk", item.optString("discNumber"))
        .put("copyright", item.optString("copyright")).put("isrc", item.optString("isrc"))
        .put("art", art?.replace("/600x600bb.", "/1200x1200bb.")))

    fun arguments(fields: Map<String, String>): Array<String> = (names.keys + "lyrics").flatMap { key ->
        val value = fields[key]?.replace("\u0000", "")?.takeIf { it.isNotBlank() } ?: return@flatMap emptyList()
        val entry = when (key) {
            "year" -> "date=$value"
            "disk" -> "disc=$value"
            "tracknum" -> "track=$value" + fields["total"]?.let { "/$it" }.orEmpty()
            "total" -> return@flatMap emptyList()
            else -> "$key=$value"
        }
        listOf("-metadata", entry)
    }.toTypedArray()

    private val client by lazy { OkHttpClient.Builder().followRedirects(false).callTimeout(12, TimeUnit.SECONDS).build() }
    fun cover(value: String): ByteArray {
        val url = requireNotNull(value.toHttpUrlOrNull())
        require(url.isHttps && url.host.endsWith(".mzstatic.com") && url.port == 443 &&
            url.username.isEmpty() && url.password.isEmpty())
        return client.newCall(Request.Builder().url(url).build()).execute().use {
            val source = requireNotNull(it.body).source()
            require(it.isSuccessful && !source.request(6L * 1024 * 1024 + 1))
            val bytes = source.readByteArray()
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
            require(options.outWidth in 1..4096 && options.outHeight in 1..4096 && options.outMimeType == "image/jpeg")
            bytes
        }
    }
}

@Composable
internal fun EditTags(files: DownloadFiles, song: Song) {
    var open by remember { mutableStateOf(false) }
    TextButton({ open = true }) { Text("标签与封面") }
    if (!open) return
    val id = song.id.removePrefix("download:")
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var fields by remember { mutableStateOf(mapOf("title" to song.title, "artist" to song.artist) +
        TrackTags.saved(files.prefs, id)) }
    var note by remember { mutableStateOf("标签和高清封面用于转换副本，原格式保留原件。") }
    var busy by remember { mutableStateOf(false) }
    var choices by remember { mutableStateOf(emptyList<Song>()) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/jpeg")) { uri ->
        if (uri != null) scope.launch {
            busy = true
            note = try {
                withContext(Dispatchers.IO) {
                    val data = TrackTags.cover(fields.getValue("art"))
                    requireNotNull(context.contentResolver.openOutputStream(uri, "wt")).use { it.write(data) }
                }
                "封面已保存"
            } catch (_: Exception) { "无法保存高清封面" }
            busy = false
        }
    }
    AlertDialog(onDismissRequest = { open = false }, title = { Text("标签与封面") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Text(note)
            Row {
                TextButton({
                    busy = true
                    scope.launch {
                        try {
                            val country = context.getSharedPreferences("catalog", 0).getString("country", "cn") ?: "cn"
                            choices = Catalog.search("${fields["title"]} ${fields["artist"]}".trim(), country).songs.take(5)
                            note = if (choices.isEmpty()) "没有匹配的曲目" else "选择一个版本补全标签"
                        } catch (_: Exception) { note = "无法查询目录，请稍后重试" }
                        busy = false
                    }
                }, enabled = !busy) { Text("重新匹配") }
                if ("art" in fields) TextButton({ save.launch("cover.jpg") }, enabled = !busy) { Text("保存高清封面") }
            }
            if (busy) LinearProgressIndicator()
            choices.forEach { item ->
                TextButton({
                    fields = (fields - "art") + item.tags + mapOf("title" to item.title, "artist" to item.artist)
                    choices = emptyList()
                    note = "请核对标签，保存后重新导出"
                }) { Text("${item.title} · ${item.artist} · ${item.tags["album"].orEmpty()}") }
            }
            TextButton({
                busy = true
                scope.launch {
                    try {
                        val text = withContext(Dispatchers.IO) {
                            val bytes = lyricFile(context, song.id).openRead().use(Lrc::read)
                            TimedText.parse(bytes).joinToString("\n") { it.text }.also { require(it.toByteArray().size <= 60000) }
                        }
                        fields = fields + ("lyrics" to text)
                        note = "已添加歌词，保存后重新转换即可写入"
                    } catch (_: Exception) { note = "请先在播放页绑定歌词，纯文本需小于 60 KB" }
                    busy = false
                }
            }, enabled = !busy) { Text("附加已绑定歌词") }
            if ("lyrics" in fields) TextButton({ fields = fields - "lyrics" }) { Text("移除附加歌词") }
            TrackTags.names.forEach { (key, title) ->
                OutlinedTextField(fields[key].orEmpty(), { fields = fields + (key to it.take(256)) },
                    Modifier.fillMaxWidth(), label = { Text(title) }, singleLine = true)
            }
        }
    }, confirmButton = {
        TextButton({
            files.updateTags(song, fields.filterValues { it.isNotBlank() })
            open = false
        }, enabled = !busy && song.id !in files.exports.pending) { Text("保存") }
    }, dismissButton = { TextButton({ open = false }) { Text("取消") } })
}
