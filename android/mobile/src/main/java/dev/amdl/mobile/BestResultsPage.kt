package dev.amdl.mobile

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@Composable
internal fun BestResults(cards: List<CatalogCard>, open: (CatalogCard) -> Unit) {
    val margin = Grid.current.margin
    val dim = LocalContentColor.current.copy(alpha = .68f)
    Heading("最佳结果")
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val width = minOf(328.dp, maxWidth - margin * 2 - if (cards.size > 1) 24.dp else 0.dp)
        LazyRow(contentPadding = PaddingValues(horizontal = margin),
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            items(cards, key = { it.link }) { card ->
                Row(Modifier.width(width).clip(RoundedCornerShape(20.dp))
                    .background(Brush.linearGradient(listOf(rose.copy(.15f), rose.copy(.045f))))
                    .clickable { open(card) }.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    CatalogArt(card, 68)
                    Column(Modifier.weight(1f).padding(start = 12.dp, end = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(card.kind.title, style = MaterialTheme.typography.labelMedium, color = rose)
                        Text(card.title, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (card.subtitle.isNotBlank()) Text(card.subtitle, color = dim, maxLines = 1,
                            style = MaterialTheme.typography.bodySmall, overflow = TextOverflow.Ellipsis)
                    }
                    Icon(Icons.Rounded.ChevronRight, "查看${card.kind.title}《${card.title}》详情", tint = dim)
                }
            }
        }
    }
}

@Composable
internal fun SongSummary(profile: SongProfile, open: (CatalogCard) -> Unit) {
    val dim = LocalContentColor.current.copy(alpha = .68f)
    Column(Modifier.fillMaxWidth().padding(horizontal = Grid.current.margin)) {
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp))
            .background(Brush.linearGradient(listOf(rose.copy(.2f), rose.copy(.045f))))
            .padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            CatalogArt(profile.card, 92)
            Column(Modifier.weight(1f).padding(start = 16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("歌曲", color = rose, style = MaterialTheme.typography.labelLarge)
                Text(profile.song.title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Text(profile.song.artist, color = dim)
            }
        }
        Spacer(Modifier.height(12.dp))
        for ((key, value) in profile.facts()) {
            Row(Modifier.fillMaxWidth().padding(vertical = 5.dp)) {
                Text(key, Modifier.width(84.dp), color = dim)
                Text(value, Modifier.weight(1f))
            }
        }
        if (profile.album == null) profile.song.tags["album"]?.let {
            Row(Modifier.fillMaxWidth().padding(vertical = 5.dp)) {
                Text("专辑", Modifier.width(84.dp), color = dim)
                Text(it, Modifier.weight(1f))
            }
        }
        Spacer(Modifier.height(8.dp))
        for (card in listOfNotNull(profile.album, profile.artist)) {
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                .clickable { open(card) }.padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                CatalogArt(card, 46)
                Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                    Text(if (card.kind == SearchKind.ARTIST) "艺人主页" else "所属专辑",
                        style = MaterialTheme.typography.bodySmall, color = dim)
                    Text(card.title, maxLines = 2, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium)
                }
                Icon(Icons.Rounded.ChevronRight, "查看${card.kind.title}", tint = rose)
            }
        }
    }
}
