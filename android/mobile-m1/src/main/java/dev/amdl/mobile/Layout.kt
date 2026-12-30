package dev.amdl.mobile

import androidx.compose.runtime.*
import androidx.compose.ui.unit.*

@Immutable
data class Rhythm(val width: Dp, val height: Dp, val font: Float) {
    val wide = width >= 620.dp && width > height
    val short = height < 520.dp
    val margin = when {
        wide -> 32.dp
        width < 360.dp -> 16.dp
        else -> 20.dp
    }
    val coverRadius = (width * .044f).coerceIn(14.dp, 22.dp)
    val sectionSize = if (width < 360.dp) 19.sp else 21.sp
    val tile = (width * .37f).coerceIn(120.dp, 184.dp)
    val titleSize = if (short || width < 360.dp) 28.sp else 32.sp
    val playerMargin = margin + 6.dp
    val mini = 56.dp + 32.dp * (font - 1f).coerceAtLeast(0f)
    val iconOnly = short || font > 1.35f || width < 340.dp
    val nav = if (iconOnly) 52.dp else 62.dp
    val reserve = if (wide) maxOf(mini, nav) + 32.dp else mini + nav + 36.dp
}
val Grid = staticCompositionLocalOf<Rhythm> { error("Missing layout") }
