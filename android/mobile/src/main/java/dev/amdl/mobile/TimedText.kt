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
            val main = StringBuilder()
            val secondary = StringBuilder()
            var auxiliary = -1
            val points = mutableListOf<Pair<Int, Int>>()
            override fun resolveEntity(publicId: String?, systemId: String?) = throw IllegalArgumentException()
            override fun startElement(uri: String, local: String, q: String, a: Attributes) {
                require(++depth <= 32)
                if (local == "p") {
                    require(line < 0)
                    line = depth
                    time = millis(a.getValue("begin")) ?: -1
                    main.clear()
                    secondary.clear()
                    points.clear()
                } else if (line > 0 && local == "span") {
                    val role = (0 until a.length).firstOrNull { a.getLocalName(it) == "role" }?.let { a.getValue(it) }.orEmpty()
                    if (auxiliary < 0 && (role.contains("translation") || role.contains("roman"))) {
                        auxiliary = depth
                        secondary.append('\n')
                    }
                    if (auxiliary < 0) {
                        word = millis(a.getValue("begin")) ?: -1
                        if (time < 0) time = word
                    }
                }
            }
            override fun characters(ch: CharArray, offset: Int, length: Int) {
                if (line < 0) return
                val out = if (auxiliary < 0) main else secondary
                out.append(ch, offset, length)
                require(main.length + secondary.length <= 1024)
            }
            override fun endElement(uri: String, local: String, q: String) {
                if (local == "span" && word >= 0 && auxiliary < 0) {
                    points.add(word to main.length)
                    word = -1
                }
                if (depth == auxiliary) auxiliary = -1
                if (depth == line) {
                    if (time >= 0 && main.isNotBlank()) {
                        require(rows.size < 2000)
                        rows += Lyric(time, main.toString() + secondary, points.toList())
                    }
                    line = -1
                    word = -1
                }
                depth--
            }
        }
        parser.parse(InputSource(StringReader(xml)), handler)
        require(rows.isNotEmpty())
        return rows.sortedBy { it.ms }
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
                append("[${stamp(line.ms)}]")
                var from = 0
                for ((ms, end) in line.words) {
                    append("<${stamp(ms)}>")
                    append(line.text.substring(from, end))
                    from = end
                }
                append(line.text.substring(from))
            }.replace(Regex("""[\r\n]+"""), " / ")
        }
    }
}
