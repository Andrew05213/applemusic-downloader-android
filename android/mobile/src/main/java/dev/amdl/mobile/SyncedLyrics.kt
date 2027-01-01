package dev.amdl.mobile

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.unit.*
import kotlin.math.abs
import kotlin.math.roundToInt

// Clip the shaped text instead of slicing it. A range can cross a line break
// or contain a surrogate pair; both must keep the original glyph positions.
private fun DrawScope.paintSweep(layout: TextLayoutResult, sweep: LyricSweep) {
    val (from, to, fraction) = sweep
    if (to == 0) return
    fun paint(start: Int, end: Int) {
        if (start < end) clipPath(layout.getPathForRange(start, end)) {
            drawText(layout, color = Color.White)
        }
    }
    if (fraction >= 1f) return paint(0, to)
    paint(0, from)
    if (fraction <= 0f || from >= to) return
    val count = (to - from) * fraction
    val cursor = (from + count.toInt()).coerceAtMost(to - 1)
    val line = layout.getLineForOffset(cursor)
    val a = maxOf(from, layout.getLineStart(line))
    val b = minOf(to, layout.getLineEnd(line))
    if (a >= b) return
    paint(from, a)
    val path = layout.getPathForRange(a, b)
    val box = path.getBounds()
    val rtl = layout.getBidiRunDirection(a) == ResolvedTextDirection.Rtl
    val width = box.width * ((count - (a - from)) / (b - a)).coerceIn(0f, 1f)
    clipRect(if (rtl) box.right - width else box.left, box.top,
        if (rtl) box.right else box.left + width, box.bottom) {
        clipPath(path) { drawText(layout, color = Color.White) }
    }
}

@Composable
internal fun SyncedLyrics(
    lines: List<Lyric>, now: Int, sweep: Boolean, translations: Boolean, pronunciation: Boolean,
    browsing: Boolean, browse: (Boolean) -> Unit, seek: (Int) -> Unit
) {
    val line = lyricIndex(lines, now)
    val target = line.coerceAtLeast(0)
    val list = rememberLazyListState(initialFirstVisibleItemIndex = target)
    val dragging by list.interactionSource.collectIsDraggedAsState()
    LaunchedEffect(dragging) { if (dragging) browse(true) }
    LaunchedEffect(target, browsing, dragging, lines) {
        if (!browsing && !dragging) {
            if (abs(list.firstVisibleItemIndex - target) > 3) list.scrollToItem(target)
            else list.animateScrollToItem(target)
        }
    }
    // The player samples every 150 ms. Only the active row reads this clock
    // in its drawing pass. A seek or line change snaps directly to its cue.
    val clock = remember(line) { Animatable(now.toFloat()) }
    LaunchedEffect(clock, now, sweep) {
        val delta = now - clock.value
        if (!sweep || delta !in 1f..250f) clock.snapTo(now.toFloat())
        else clock.animateTo(now.toFloat(), tween(minOf(120, delta.roundToInt()), easing = LinearEasing))
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val style = LocalAppearance.current
        val font = (maxWidth.value / 12f).coerceIn(21f, 32f).sp * style.lyricSize.scale
        val gap = (maxHeight / 20).coerceIn(10.dp, 24.dp) * if (style.looseLines) 1.6f else 1f
        LazyColumn(Modifier.fillMaxSize(), state = list,
            contentPadding = PaddingValues(top = maxHeight * .34f, bottom = maxHeight * .66f)) {
            itemsIndexed(lines) { index, row ->
                val active = index == line
                val distance = abs(index - target)
                val focus by animateFloatAsState(if (active) 1f else 0f, tween(210), label = "lyric focus")
                val dim = if (browsing) .73f else (.61f - distance * .085f).coerceAtLeast(.27f)
                val blur = if (style.lyricBlur && !browsing) (distance - 1).coerceIn(0, 2).dp else 0.dp
                Column(Modifier.fillMaxWidth().graphicsLayer {
                    alpha = dim + (1f - dim) * focus
                    scaleX = .94f + .06f * focus
                    scaleY = scaleX
                    transformOrigin = TransformOrigin(0f, .5f)
                }.blur(blur).clickable {
                    browse(false)
                    seek(row.ms)
                }.padding(vertical = gap / 2)) {
                    val timed = active && sweep && row.words.isNotEmpty()
                    var layout by remember(row) { mutableStateOf<TextLayoutResult?>(null) }
                    Text(row.primary, Modifier.drawWithContent {
                        drawContent()
                        if (timed) layout?.let {
                            paintSweep(it, row.sweep(clock.value.roundToInt(), lines.getOrNull(index + 1)?.ms))
                        }
                    }, onTextLayout = { layout = it },
                        color = Color.White.copy(if (timed) .40f else 1f), fontSize = font,
                        lineHeight = font * 1.23f, fontWeight = FontWeight.Bold)
                    if (pronunciation && row.pronunciation.isNotBlank()) {
                        Text(row.pronunciation, color = Color.White.copy(.88f), fontSize = font * .60f,
                            lineHeight = font * .82f, fontWeight = FontWeight.SemiBold)
                    }
                    if (translations && row.secondary.isNotBlank()) {
                        Text(row.secondary, Modifier.padding(top = 4.dp), color = Color.White.copy(.72f),
                            fontSize = font * .64f, lineHeight = font * .88f, fontWeight = FontWeight.Medium)
                    }
                }
            }
        }
    }
}
