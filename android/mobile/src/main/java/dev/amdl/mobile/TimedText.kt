package dev.amdl.mobile

import okhttp3.OkHttpClient
import okhttp3.Request
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.helpers.DefaultHandler
import java.io.StringReader
import java.util.Locale
import java.util.concurrent.TimeUnit
import javax.xml.parsers.SAXParserFactory
import kotlin.math.roundToInt

internal object TimedText {
    private val client by lazy { OkHttpClient.Builder().followRedirects(false).callTimeout(12, TimeUnit.SECONDS).build() }

    fun fetch(value: String, song: Song): ByteArray {
        val template = requireNotNull(audioLink(value))
        val url = if (value.endsWith("/")) template.newBuilder()
            .addQueryParameter("title", song.title).addQueryParameter("artist", song.artist).build() else template
        return client.newCall(Request.Builder().url(url).build()).execute().use {
            require(it.code == 200)
            Lrc.read(requireNotNull(it.body).byteStream())
        }
    }

    fun parse(bytes: ByteArray): List<Lyric> {
        require(bytes.size <= 256 * 1024)
        val xml = bytes.decodeToString(throwOnInvalidSequence = true).removePrefix("\uFEFF").trimStart()
        if (!xml.startsWith("<")) return Lrc.parse(bytes)
        require(!xml.contains("<!DOCTYPE", true) && !xml.contains("<!ENTITY", true))
        val rows = mutableListOf<Lyric>()
        val parser = SAXParserFactory.newInstance().apply { isNamespaceAware = true }.newSAXParser()
        val handler = object : DefaultHandler() {
            var depth = 0
            var line = -1
            var time = -1
            var word = -1
            var wordDepth = -1
            var wordEnd: Int? = null
            var lineEnd: Int? = null
            val stops = mutableListOf<Int?>()
            fun until(a: Attributes, start: Int) = millis(a.getValue("end"))
                ?: millis(a.getValue("dur"))?.let { if (start >= 0) start + it else null }
            val main = StringBuilder()
            val secondary = StringBuilder()
            var auxiliary = -1
            val roman = StringBuilder()
            var annotation = secondary
            val points = mutableListOf<Pair<Int, Int>>()
            override fun resolveEntity(publicId: String?, systemId: String?) = throw IllegalArgumentException()
            override fun startElement(uri: String, local: String, q: String, a: Attributes) {
                require(++depth <= 32)
                if (local == "p") {
                    require(line < 0)
                    line = depth
                    time = millis(a.getValue("begin")) ?: -1
                    lineEnd = until(a, time)
                    stops.clear()
                    main.clear()
                    secondary.clear()
                    roman.clear()
                    points.clear()
                } else if (line > 0 && local == "span") {
                    val role = (0 until a.length).firstOrNull { a.getLocalName(it) == "role" }?.let { a.getValue(it) }.orEmpty()
                    if (auxiliary < 0 && (role.contains("translation") || role.contains("roman"))) {
                        auxiliary = depth
                        annotation = if (role.contains("roman")) roman else secondary
                        annotation.append('\n')
                    }
                    if (auxiliary < 0 && wordDepth < 0) {
                        val start = millis(a.getValue("begin")) ?: return
                        word = start
                        wordDepth = depth
                        wordEnd = until(a, word)
                        if (time < 0) time = word
                    }
                }
            }
            override fun characters(ch: CharArray, offset: Int, length: Int) {
                if (line < 0) return
                val out = if (auxiliary < 0) main else annotation
                // Indentation in pretty-printed XML is not a translation line.
                val value = String(ch, offset, length)
                if ('\n' in value || '\r' in value) out.append(value.trim().replace(Regex("""\s+"""), " "))
                else out.append(value)
                require(main.length + secondary.length + roman.length <= 1024)
            }
            override fun endElement(uri: String, local: String, q: String) {
                if (depth == wordDepth) {
                    if (main.length > (points.lastOrNull()?.second ?: 0)) {
                        points.add(word to main.length)
                        stops.add(wordEnd)
                    }
                    wordDepth = -1
                    word = -1
                }
                if (depth == auxiliary) auxiliary = -1
                if (depth == line) {
                    if (time >= 0 && main.isNotBlank()) {
                        require(rows.size < 2000)
                        val extra = secondary.lines().map { it.trim() }.filter { it.isNotEmpty() }
                        val text = (listOf(main.toString()) + extra).joinToString("\n")
                        rows += Lyric(time, text, points.toList(), stops.toList(), lineEnd, roman.toString().trim())
                    }
                    line = -1
                    word = -1
                }
                depth--
            }
        }
        parser.parse(InputSource(StringReader(xml)), handler)
        require(rows.isNotEmpty())
        return mergeLyricRows(rows)
    }

    private fun millis(value: String?): Int? {
        if (value == null) return null
        val ms = when {
            value.endsWith("ms") -> value.dropLast(2).toDouble()
            value.endsWith("s") -> value.dropLast(1).toDouble() * 1000
            else -> {
                val parts = value.split(':')
                require(parts.size in 1..3)
                parts.fold(0.0) { time, part -> time * 60 + part.toDouble() } * 1000
            }
        }
        require(ms in 0.0..86400000.0)
        return ms.roundToInt()
    }

    fun lrc(lines: List<Lyric>, shift: Int): String {
        fun stamp(ms: Int): String {
            val t = (ms - shift).coerceAtLeast(0)
            return String.format(Locale.ROOT, "%02d:%02d.%03d", t / 60000, t / 1000 % 60, t % 1000)
        }
        return lines.joinToString("\n") { line ->
            buildString {
                val tag = "[${stamp(line.ms)}]"
                append(tag)
                var from = 0
                for ((i, point) in line.words.withIndex()) {
                    val (ms, end) = point
                    append("<${stamp(ms)}>")
                    append(line.primary.substring(from, end))
                    val stop = line.ends.getOrNull(i) ?: line.endMs?.takeIf { i == line.words.lastIndex }
                    val next = line.words.getOrNull(i + 1)?.first
                    if (stop != null && stop > ms && (next == null || stop < next)) append("<${stamp(stop)}>")
                    from = end
                }
                append(line.primary.substring(from))
                for (extra in line.secondary.lines() + line.pronunciation.lines()) {
                    if (extra.isNotBlank()) append("\n$tag$extra")
                }
            }
        }
    }
}
