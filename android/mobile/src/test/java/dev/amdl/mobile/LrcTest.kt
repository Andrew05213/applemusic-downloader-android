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
}
