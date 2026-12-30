package dev.amdl.mobile

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*

import androidx.compose.ui.graphics.drawscope.clipRect
import kotlin.math.abs
import kotlin.math.roundToInt
import androidx.compose.ui.layout.Layout

// Local timeline fixture. No streaming, account or system audio session.
private val lines = listOf("沿着漫长的海岸", "风把影子吹散", "听见远方的列车", "穿过蓝色的夜晚",
    "云朵在天边打转", "你说再慢一点", "让落日停在眼前", "等一束光落在肩上", "我们就出发",
    "向着海的另一端", "晚风掠过车窗", "城市慢慢退场", "把时间留给月亮", "一路追着星光",
    "直到天色微亮", "再见吧 昨天")

@Composable
fun Lyrics(position: Float, seek: (Float) -> Unit) {
    val line = (position / 5).toInt()
    val current by animateFloatAsState(line.toFloat(),
        tween(420, easing = FastOutSlowInEasing), label = "line")
    val first = (line - 5).coerceAtLeast(0)
    BoxWithConstraints(Modifier.fillMaxSize().clipToBounds()) {
        val font = (maxWidth.value / 12f).coerceIn(21f, 32f).sp
        val gap = (maxHeight / 20).coerceIn(10.dp, 24.dp)
        Layout(content = {
            for (i in first..(line + 5)) key(i) {
                val distance = abs(current - i)
                val focus = (1f - distance).coerceIn(0f, 1f)
                val text = lines[i % lines.size]
                val end = ((position / 5 - i) * text.length).roundToInt().coerceIn(0, text.length)
                val rich = androidx.compose.ui.text.buildAnnotatedString {
                    append(text)
                    if (end > 0 && i == line) addStyle(androidx.compose.ui.text.SpanStyle(color = Color.White), 0, end)
                }
                Text(rich, Modifier.graphicsLayer {
                    alpha = (1f - distance * .215f).coerceIn(0f, 1f)
                    scaleX = .93f + .07f * focus
                    scaleY = scaleX
                    transformOrigin = TransformOrigin(0f, .5f)
                }.blur((distance - 1).coerceIn(0f, 2f).dp)
                    .clickable { seek(i * 5f) },
                    color = Color.White.copy(.67f), fontSize = font,
                    lineHeight = font * 1.25f, fontWeight = FontWeight.Bold)
            }
        }) { children, bounds ->
            val rows = children.map { it.measure(bounds.copy(minWidth = 0, minHeight = 0, maxHeight = Constraints.Infinity)) }
            val spacing = gap.roundToPx()
            val offsets = rows.runningFold(0) { y, row -> y + row.height + spacing }
            val centers = rows.mapIndexed { i, row -> offsets[i] + row.height / 2f }
            val cursor = (current - first).coerceIn(0f, rows.lastIndex.toFloat())
            val index = cursor.toInt()
            val anchor = centers[index] + (centers.getOrElse(index + 1) { centers[index] } - centers[index]) * (cursor - index)
            layout(bounds.maxWidth, bounds.maxHeight) {
                rows.forEachIndexed { i, row ->
                    row.placeRelative(0, (bounds.maxHeight * .46f - anchor + offsets[i]).roundToInt())
                }
            }
        }
    }
}
