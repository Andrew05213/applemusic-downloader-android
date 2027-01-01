package dev.amdl.mobile

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class LrcTest {
    private fun parse(text: String) = Lrc.parse(text.toByteArray())

    @Test fun sortsRepeatedTimestampsAndRespectsSignedOffset() {
        val lines = parse("\uFEFF[ar:Artist]\r\n[offset:+250]\r\n[01:03.05][00:02]two\n[00:01.345]one")
        assertEquals(listOf(1095, 1750, 62800), lines.map { it.ms })
        assertEquals(listOf("one", "two", "two"), lines.map { it.text })
        assertEquals(0, lines[0].highlight(1094))
        assertEquals(3, lines[0].highlight(1095))
        assertEquals(425, parse("[offset:-125]\n[00:00.3]first").single().ms)
    }

    @Test fun enhancedMarkersAndTranslations() {
        val rows = parse("[00:01.00][00:11.00]<00:01.2>你<00:01.500>好<00:02.00>\n" +
            "[00:03]hello\n[00:03]你好")
        assertEquals("你好", rows.first().text)
        assertEquals(0, rows.first().highlight(1199))
        assertEquals(1, rows.first().highlight(1200))
        assertEquals(2, rows.first().highlight(1500))
        assertEquals("hello\n你好", rows[1].text)
        assertEquals(1, rows.last().highlight(11200))
    }

    @Test fun rejectsMalformedAndOversizeInputs() {
        assertThrows(IllegalArgumentException::class.java) { parse("[00:60]bad\n[00:05]") }
        assertThrows(IllegalArgumentException::class.java) { parse("[01:01]txt\n".repeat(2001)) }
        assertThrows(IllegalArgumentException::class.java) { parse("[00:01]".repeat(17) + "text") }
        assertThrows(IllegalArgumentException::class.java) { Lrc.read(ByteArray(262145).inputStream()) }
        assertEquals(262144, Lrc.read(ByteArray(262144).inputStream()).size)
    }

    @Test fun wordSweepPreservesGapsAndEndMarkers() {
        val row = parse("[00:01]<00:01>南<00:02><00:03>风<00:05>").single()
        assertEquals(LyricSweep(0, 0, 0f), row.sweep(990))
        assertEquals(LyricSweep(0, 1, .5f), row.sweep(1500))
        assertEquals(LyricSweep(0, 1, 1f), row.sweep(2500))
        assertEquals(LyricSweep(1, 2, .5f), row.sweep(4000))
        assertEquals(LyricSweep(1, 2, 1f), row.sweep(5900))
        val exported = parse(TimedText.lrc(listOf(row), -500)).single()
        assertEquals(row.sweep(4000), exported.sweep(4500))
    }

    @Test fun duplicateTimestampsKeepTheTimedPrimaryAndTranslations() {
        val rows = parse("[00:01]Light\n[00:01]<00:01>微<00:02>光<00:04>\n[00:01]Light")
        val row = rows.single()
        assertEquals("微光", row.primary)
        assertEquals("Light", row.secondary)
        assertEquals(LyricSweep(1, 2, .5f), row.sweep(3000))
        assertEquals(rows, parse(TimedText.lrc(rows, 0)))
    }

    @Test fun plainLinesAndBackwardsMarkersDoNotFakeTiming() {
        assertEquals(LyricSweep(0, 4, 1f), parse("[00:01]line").single().sweep(1000, 6000))
        assertEquals(LyricSweep(0, 2, 1f), parse("[00:01]<00:04>一<00:03>二").single().sweep(1000))
    }

    @Test fun repeatingCueTracksOffsetsAndSurrogatePairs() {
        val rows = parse("[offset:200]\n[00:01][00:06]<00:01>🌙<00:03>夜<00:04>")
        assertEquals(LyricSweep(0, 2, .5f), rows.last().sweep(6800))
        assertEquals(-1, lyricIndex(rows, 799))
        assertEquals(0, lyricIndex(rows, 800))
        assertEquals(1, lyricIndex(rows, 5800))
        assertEquals(1, lyricIndex(rows, 9200))
        assertEquals(0f, lyricSeekSeconds(800, 1000), .001f)
        assertEquals(6.3f, lyricSeekSeconds(5800, -500), .001f)
    }

    @Test fun ttmlDurationEndAndAuxiliarySpansStaySeparate() {
        val sample = """<tt xmlns:ttm="http://www.w3.org/ns/ttml#metadata"><body><p begin="1s" end="8s">
            <span begin="1s" dur="2s">微</span><span begin="4s" end="6s">光</span>
            <span ttm:role="x-translation">Light</span>
            <span ttm:role="x-roman"><span>wei guang</span></span>
        </p></body></tt>"""
        val row = TimedText.parse(sample.toByteArray()).single()
        assertEquals("微光", row.primary)
        assertEquals("Light", row.secondary)
        assertEquals("wei guang", row.pronunciation)
        assertEquals(LyricSweep(0, 1, .5f), row.sweep(2000))
        assertEquals(LyricSweep(1, 2, .5f), row.sweep(5000))
        val exported = parse(TimedText.lrc(listOf(row), 100)).single()
        assertEquals("Light\nwei guang", exported.secondary)
        assertEquals(row.sweep(5000), exported.sweep(4900))
    }

    @Test fun lastWordUsesLineEndOrNextCueWhenAvailable() {
        val row = TimedText.parse("""<tt><p begin="1s" end="5s"><span begin="1s">星</span></p></tt>""".toByteArray()).single()
        assertEquals(.5f, row.sweep(3000).fraction, .001f)
        val lrc = parse("[00:01]<00:01>星").single()
        assertEquals(.5f, lrc.sweep(3000, 5000).fraction, .001f)
        assertEquals(1f, lrc.sweep(3000).fraction, .001f)
    }
}
