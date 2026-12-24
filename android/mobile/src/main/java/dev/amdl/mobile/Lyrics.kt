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

// Local timeline fixture. No streaming, account or system audio session.
private val lines = listOf("沿着漫长的海岸", "风把影子吹散", "听见远方的列车", "穿过蓝色的夜晚",
    "云朵在天边打转", "你说再慢一点", "让落日停在眼前", "等一束光落在肩上", "我们就出发",
    "向着海的另一端", "晚风掠过车窗", "城市慢慢退场", "把时间留给月亮", "一路追着星光",
    "直到天色微亮", "再见吧 昨天")

@Composable
fun Lyrics(position: Float, seek: (Float) -> Unit) {
    val line = (position / 5).toInt()
    val progress = position / 5 - line
    val current by animateFloatAsState(line.toFloat(), tween(410), label = "line")
    BoxWithConstraints(Modifier.fillMaxSize().clipToBounds()) {
        val step = (maxHeight / 7).coerceIn(48.dp, 70.dp)
        for (i in (line - 5)..(line + 5)) {
            if (i < 0) continue
            val distance = abs(current - i)
            val opacity = (1f - distance * .235f).coerceIn(0f,1f)
            val active = i == line
            val size by animateFloatAsState(if (active) 1f else .91f, tween(330), label = "focus")
            key(i) {
                Text(lines[i % lines.size], Modifier.offset(y = maxHeight * .43f + step * (i - current))
                    .graphicsLayer {
                        alpha = opacity
                        scaleX = size; scaleY = size
                        transformOrigin = TransformOrigin(0f, .5f)
                    }.blur((distance - 1).coerceIn(0f, 3f).dp)
                    .clickable { seek(i * 5f) }
                    .drawWithContent {
                        if (active) {
                            clipRect(right = this.size.width * progress) { this@drawWithContent.drawContent() }
                            drawContext.canvas.saveLayer(androidx.compose.ui.geometry.Rect(
                                androidx.compose.ui.geometry.Offset.Zero, this.size), Paint().apply { alpha = .55f })
                            clipRect(left = this.size.width * progress) { this@drawWithContent.drawContent() }
                            drawContext.canvas.restore()
                        } else drawContent()
                    }, color = Color.White.copy(if (active) 1f else .74f),
                    fontSize = 29.sp, fontWeight = FontWeight.ExtraBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}
