package dev.amdl.mobile

// Word offsets use the UTF-16 indices of the original line only. Alternate
// lines (translations or pronunciation) never extend its final timed range.
internal data class Lyric(
    val ms: Int,
    val text: String,
    val words: List<Pair<Int, Int>>,
    val ends: List<Int?> = emptyList(),
    val endMs: Int? = null,
    val pronunciation: String = ""
) {
    val primary = text.substringBefore('\n')
    val secondary = text.substringAfter('\n', "")
    private val timed = words.isNotEmpty() && words.indices.all { i ->
        val (start, end) = words[i]
        start >= 0 && end in 1..primary.length &&
            (i == 0 || start >= words[i - 1].first && end > words[i - 1].second)
    }

    // No fabricated syllables for plain LRC or invalid word sequences.
    fun sweep(now: Int, nextLine: Int? = null): LyricSweep {
        if (now < ms) return LyricSweep(0, 0, 0f)
        if (!timed) return LyricSweep(0, primary.length, 1f)
        var lo = 0
        var hi = words.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (words[mid].first <= now) lo = mid + 1 else hi = mid
        }
        if (lo == 0) return LyricSweep(0, 0, 0f)
        val i = lo - 1
        val (start, to) = words[i]
        val from = words.getOrNull(i - 1)?.second ?: 0
        val next = words.getOrNull(i + 1)?.first
        val stop = ends.getOrNull(i) ?: next ?: endMs ?: nextLine
        val fraction = if (stop == null || stop <= start) 1f
            else ((now - start).toFloat() / (stop - start)).coerceIn(0f, 1f)
        return LyricSweep(from, to, fraction)
    }

    fun highlight(now: Int) = sweep(now).to
}

internal data class LyricSweep(val from: Int, val to: Int, val fraction: Float)

internal fun mergeLyricRows(rows: List<Lyric>) = rows.groupBy { it.ms }.toSortedMap().map { (_, group) ->
    if (group.size == 1) group.first() else {
        val main = group.firstOrNull { it.words.isNotEmpty() } ?: group.first()
        val text = (listOf(main) + group.filterNot { it === main })
            .flatMap { it.text.lines() }.filter { it.isNotBlank() }.distinct().take(3)
        main.copy(text = text.joinToString("\n"))
    }
}

internal fun lyricIndex(lines: List<Lyric>, now: Int): Int {
    val index = lines.binarySearchBy(now) { it.ms }
    return if (index < 0) -index - 2 else index
}

internal fun lyricSeekSeconds(rowMs: Int, shift: Int) = (rowMs - shift).coerceAtLeast(0) / 1000f
