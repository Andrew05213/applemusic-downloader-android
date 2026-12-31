package dev.amdl.mobile

import android.content.Context
import android.net.Uri
import android.util.AtomicFile
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class Lyric(val ms: Int, val text: String, val words: List<Pair<Int, Int>>) {
    // Plain LRC has no word timings: highlight the whole line, never invent a speed.
    fun highlight(now: Int): Int = when {
        now < ms -> 0
        words.isEmpty() -> text.length
        else -> words.lastOrNull { it.first <= now }?.second ?: 0
    }
}

internal object Lrc {
    private const val LIMIT = 256 * 1024
    private const val MAX_LINES = 2000
    private val stamp = Regex("""\[(\d{1,4}):([0-5]\d)(?:[.:](\d{1,3}))?]""")
    private val marker = Regex("""<(\d{1,4}):([0-5]\d)(?:[.:](\d{1,3}))?>""")
    private val offset = Regex("""\[offset:([+-]?\d{1,7})]""", RegexOption.IGNORE_CASE)

    private fun MatchResult.millis() = groupValues[1].toInt() * 60000 +
        groupValues[2].toInt() * 1000 + groupValues[3].padEnd(3, '0').toInt()

    fun read(input: InputStream): ByteArray {
        val bytes = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val n = input.read(buffer, 0, minOf(buffer.size, LIMIT + 1 - bytes.size()))
            if (n == -1) break
            require(n > 0 && bytes.size() + n <= LIMIT) { "歌词文件不能超过 256 KiB" }
            bytes.write(buffer, 0, n)
        }
        return bytes.toByteArray()
    }

    fun parse(bytes: ByteArray): List<Lyric> {
        val text = bytes.decodeToString(throwOnInvalidSequence = true).removePrefix("\uFEFF")
        val shift = offset.find(text)?.groupValues?.get(1)?.toInt() ?: 0
        val rows = mutableListOf<Lyric>()
        text.trimEnd('\r', '\n').lineSequence().forEachIndexed { index, raw ->
            require(index < MAX_LINES && raw.length <= 1024) { "歌词超过 2,000 行或单行过长" }
            if (raw.isBlank()) return@forEachIndexed
            val line = raw.trim()
            val times = mutableListOf<Int>()
            var start = 0
            while (true) {
                val tag = stamp.matchAt(line, start) ?: break
                require(times.size < 16) { "同一行时间标签过多" }
                times.add(tag.millis())
                start = tag.range.last + 1
            }
            if (times.isEmpty()) return@forEachIndexed
            val body = line.substring(start).trim()
            val plain = StringBuilder()
            val words = mutableListOf<Pair<Int, Int>>()
            var at = 0
            var previous = times.first()
            for (tag in marker.findAll(body)) {
                if (tag.range.first > at) {
                    plain.append(body, at, tag.range.first)
                    words.add(previous to plain.length)
                }
                previous = tag.millis()
                at = tag.range.last + 1
            }
            plain.append(body, at, body.length)
            if (plain.isBlank()) return@forEachIndexed
            if (at > 0 && at < body.length) words.add(previous to plain.length)
            val content = plain.toString()
            for (time in times) {
                require(rows.size < MAX_LINES) { "歌词时间点超过 2,000 个" }
                rows.add(Lyric((time - shift).coerceAtLeast(0), content, words.map { (ms, end) ->
                    (ms + time - times.first() - shift).coerceAtLeast(0) to end
                }))
            }
        }
        require(rows.isNotEmpty()) { "没有找到带时间戳的 LRC 歌词" }
        return rows.groupBy { it.ms }.toSortedMap().map { (ms, group) ->
            if (group.size == 1) group.first()
            else Lyric(ms, group.take(3).joinToString("\n") { it.text }, emptyList())
        }
    }
}

internal fun lyricFile(context: Context, id: String): AtomicFile {
    val key = MessageDigest.getInstance("SHA-256").digest(id.toByteArray())
        .joinToString("") { "%02x".format(it) }
    return AtomicFile(File(context.filesDir, "lyrics/$key.lrc"))
}

private suspend fun load(context: Context, id: String, uri: Uri?, online: ByteArray? = null): List<Lyric> =
    withContext(Dispatchers.IO) {
        val file = lyricFile(context, id)
        if (uri == null && online == null) {
            if (!file.baseFile.exists()) return@withContext emptyList()
            return@withContext TimedText.parse(file.openRead().use(Lrc::read))
        }
        val bytes = online ?: run {
            require(uri?.scheme == "content")
            requireNotNull(context.contentResolver.openInputStream(requireNotNull(uri))).use(Lrc::read)
        }
        val lines = TimedText.parse(bytes)
        // Validate before replacing a working binding. No persistent access to the LRC needed.
        val output = file.startWrite()
        try {
            output.write(bytes)
            file.finishWrite(output)
        } catch (e: Exception) {
            file.failWrite(output)
            throw e
        }
        lines
    }

@Composable
fun Lyrics(song: Song, position: Float, seek: (Float) -> Unit) {
    if (song.preview) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("试听片段不提供整曲歌词", color = Color.White.copy(.75f))
        }
        return
    }
    key(song.id) {
        val context = LocalContext.current.applicationContext
        val scope = rememberCoroutineScope()
        var lines by remember { mutableStateOf(emptyList<Lyric>()) }
        var busy by remember { mutableStateOf(true) }
        var error by remember { mutableStateOf<String?>(null) }
        val prefs = remember { context.getSharedPreferences("lyric-timing", 0) }
        val key = remember { lyricFile(context, song.id).baseFile.name }
        var shift by remember { mutableIntStateOf(prefs.getInt(key, 0)) }
        var options by remember { mutableStateOf(false) }
        var link by remember { mutableStateOf("") }
        var original by remember { mutableStateOf(false) }
        var format by remember { mutableStateOf("lrc") }
        val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
            if (uri != null) scope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        val bytes = if (original) lyricFile(context, song.id).openRead().use(Lrc::read)
                            else TimedText.lrc(lines, shift).toByteArray()
                        requireNotNull(context.contentResolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
                    }
                    error = "歌词已导出"
                } catch (_: Exception) { error = "歌词导出失败" }
            }
        }
        suspend fun read(uri: Uri?, online: String? = null) {
            busy = true
            error = null
            try {
                val bytes = online?.let { withContext(Dispatchers.IO) { TimedText.fetch(it, song) } }
                lines = load(context, song.id, uri, bytes)
                if (lines.isNotEmpty()) format = withContext(Dispatchers.IO) {
                    val raw = lyricFile(context, song.id).openRead().use(Lrc::read)
                    if (raw.decodeToString().removePrefix("\uFEFF").trimStart().startsWith("<")) "ttml" else "lrc"
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                error = "无法读取，请检查链接或选择 UTF-8 LRC / TTML（不超过 256 KiB、2,000 行）"
            } finally {
                busy = false
            }
        }
        LaunchedEffect(Unit) { read(null) }
        val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) scope.launch { read(uri) }
        }
        Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center) {
            if (lines.isNotEmpty()) Box(Modifier.weight(1f)) {
                SyncedLyrics(lines, position + shift / 1000f) { seek((it - shift / 1000f).coerceAtLeast(0f)) }
            }
            error?.let { Text(it, color = Color.White.copy(.8f), fontSize = 13.sp) }
            if (busy) Text("正在读取歌词…", color = Color.White.copy(.7f))
            else Row {
                TextButton(onClick = { picker.launch(arrayOf("*/*")) }) {
                    Text(if (lines.isEmpty()) "选择 LRC 歌词" else "更换歌词", color = Color.White.copy(.8f))
                }
                TextButton({ options = true }) { Text("TTML · 在线与导出", color = Color.White) }
            }
            if (options) AlertDialog(onDismissRequest = { options = false }, title = { Text("歌词设置") }, text = {
                Column(Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState())) {
                    TextButton({ options = false; picker.launch(arrayOf("*/*")) }) { Text("导入 TTML / LRC") }
                    OutlinedTextField(link, { link = it.take(4096) }, label = { Text("授权的 HTTPS 歌词地址") })
                    Text("链接直读歌词。以 / 结尾时，会向该服务发送歌名和艺人进行匹配。", style = MaterialTheme.typography.bodySmall)
                    TextButton({
                        val address = link.trim()
                        link = ""
                        options = false
                        scope.launch { read(null, address) }
                    }, enabled = link.isNotBlank()) { Text("获取并缓存") }
                    if (lines.isNotEmpty()) {
                        Text("歌词提前 $shift ms")
                        Row {
                            for (step in listOf(-100, 0, 100)) TextButton({
                                shift = if (step == 0) 0 else (shift + step).coerceIn(-30000, 30000)
                                prefs.edit().putInt(key, shift).apply()
                            }) { Text(if (step == 0) "复位" else if (step > 0) "+100" else "-100") }
                        }
                        Row {
                            TextButton({ options = false; original = false; save.launch("lyrics.lrc") }) { Text("导出 LRC") }
                            TextButton({ options = false; original = true; save.launch("lyrics.$format") }) { Text("导出原文") }
                        }
                    }
                }
            }, confirmButton = { TextButton({ options = false }) { Text("完成") } })
        }
    }
}

@Composable
private fun SyncedLyrics(lines: List<Lyric>, position: Float, seek: (Float) -> Unit) {
    val now = (position * 1000).roundToInt()
    val found = lines.binarySearchBy(now) { it.ms }
    val line = if (found < 0) (-found - 2).coerceAtLeast(0) else found
    val cursor = remember(lines) { Animatable(line.toFloat()) }
    LaunchedEffect(cursor, line) {
        if (abs(cursor.value - line) > 3) cursor.snapTo(line.toFloat())
        else cursor.animateTo(line.toFloat(), tween(420, easing = FastOutSlowInEasing))
    }
    val current = cursor.value
    val first = (line - 5).coerceAtLeast(0)
    BoxWithConstraints(Modifier.fillMaxSize().clipToBounds()) {
        val style = LocalAppearance.current
        val font = (maxWidth.value / 12f).coerceIn(21f, 32f).sp * style.lyricSize.scale
        val gap = (maxHeight / 20).coerceIn(10.dp, 24.dp) * if (style.looseLines) 1.6f else 1f
        Layout(content = {
            for (i in first..minOf(line + 5, lines.lastIndex)) key(i) {
                val distance = abs(current - i)
                val focus = (1f - distance).coerceIn(0f, 1f)
                val row = lines[i]
                val end = if (i == line) row.highlight(now) else 0
                val rich = remember(row, end) {
                    buildAnnotatedString {
                        append(row.text)
                        if (end > 0) addStyle(SpanStyle(color = Color.White), 0, end)
                    }
                }
                Text(rich, Modifier.graphicsLayer {
                    alpha = (1f - distance * .215f).coerceIn(0f, 1f)
                    scaleX = .93f + .07f * focus
                    scaleY = scaleX
                    transformOrigin = TransformOrigin(0f, .5f)
                }.blur(if (style.lyricBlur) (distance - 1).coerceIn(0f, 2f).dp else 0.dp)
                    .clickable { seek(row.ms / 1000f) },
                    color = Color.White.copy(.67f), fontSize = font,
                    lineHeight = font * 1.25f, fontWeight = FontWeight.Bold)
            }
        }) { children, bounds ->
            val rows = children.map { it.measure(bounds.copy(minWidth = 0, minHeight = 0, maxHeight = Constraints.Infinity)) }
            val spacing = gap.roundToPx()
            val offsets = rows.runningFold(0) { y, row -> y + row.height + spacing }
            val centers = rows.mapIndexed { i, row -> offsets[i] + row.height / 2f }
            val progress = (current - first).coerceIn(0f, rows.lastIndex.toFloat())
            val index = progress.toInt()
            val anchor = centers[index] + (centers.getOrElse(index + 1) { centers[index] } - centers[index]) * (progress - index)
            layout(bounds.maxWidth, bounds.maxHeight) {
                rows.forEachIndexed { i, row ->
                    row.placeRelative(0, (bounds.maxHeight * .46f - anchor + offsets[i]).roundToInt())
                }
            }
        }
    }
}
