package dev.amdl.mobile

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import java.io.IOException

@Composable
internal fun DetailHero(result: Results, open: (CatalogCard) -> Unit) {
    val info = result.albumInfo
    val card = info?.card ?: result.playlistInfo?.card ?: result.detail ?: return
    val artist = card.kind == SearchKind.ARTIST
    val grid = Grid.current
    val secondary = LocalContentColor.current.copy(.68f)
    val counts = when {
        result.busy -> null
        artist -> listOfNotNull(
            result.songs.size.takeIf { it > 0 }?.let { "$it 首歌曲" },
            result.cards.size.takeIf { it > 0 }?.let { "$it 张专辑" }
        ).joinToString(" · ")
        result.songs.isNotEmpty() -> result.trackSummary()
        else -> null
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = grid.margin).clip(RoundedCornerShape(24.dp))
        .background(Brush.linearGradient(listOf(rose.copy(.18f), rose.copy(.045f)))).padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            CatalogArt(card, if (grid.width < 360.dp || grid.font > 1.25f) 80 else 108)
            Column(Modifier.weight(1f).padding(start = 16.dp)) {
                Text(if (result.rankedOnly) "本区热播榜 · ${card.kind.title}" else card.kind.title,
                    color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold,
                    style = MaterialTheme.typography.labelLarge)
                Text(card.title, Modifier.padding(vertical = 4.dp), fontWeight = FontWeight.ExtraBold,
                    style = MaterialTheme.typography.titleLarge, maxLines = 3, overflow = TextOverflow.Ellipsis)
                if (info?.artist != null) {
                    Row(Modifier.clip(RoundedCornerShape(8.dp)).clickable { open(info.artist) }.heightIn(min = 44.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text(info.artist.title, Modifier.weight(1f, fill = false), maxLines = 2,
                            overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium)
                        Icon(Icons.Rounded.ChevronRight, "查看艺人", Modifier.size(19.dp), tint = rose)
                    }
                } else {
                    val description = info?.artistName ?: card.subtitle
                    if (description.isNotBlank()) Text(description, color = secondary, maxLines = 2,
                        overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        val metadata = listOfNotNull(info?.genre, info?.card?.released?.label(), counts)
            .filter { it.isNotBlank() }.joinToString(" · ")
        if (metadata.isNotBlank()) {
            HorizontalDivider(Modifier.padding(vertical = 12.dp), color = secondary.copy(.12f))
            Text(metadata, color = secondary, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
internal fun ArtistReleases(result: Results, open: (CatalogCard) -> Unit) {
    val works = result.cards
    if (works.isEmpty()) return
    val newest = works.firstOrNull()?.takeIf { !result.rankedOnly && it.released != null }
    if (newest != null) {
        Heading("最新发布")
        Row(Modifier.fillMaxWidth().padding(horizontal = Grid.current.margin).clip(RoundedCornerShape(18.dp))
            .background(LocalContentColor.current.copy(.055f)).clickable { open(newest) }.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically) {
            CatalogArt(newest, 76)
            Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
                Text(requireNotNull(newest.released).label(), color = LocalContentColor.current.copy(.65f),
                    style = MaterialTheme.typography.bodySmall)
                Text(newest.title, Modifier.padding(top = 4.dp), maxLines = 2,
                    overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Bold)
            }
            Icon(Icons.Rounded.ChevronRight, "查看最新发布", tint = rose)
        }
    }
    val rest = if (newest == null) works else works.drop(1)
    if (rest.isNotEmpty()) {
        Heading(if (result.rankedOnly) "上榜专辑" else if (newest != null) "其他专辑" else "专辑")
        CatalogStrip(rest, open)
    }
}

@Composable
internal fun AlbumFooter(info: AlbumInfo, rankedOnly: Boolean, dir: Directory, open: (CatalogCard) -> Unit) {
    val credits = listOfNotNull(info.copyright, info.label).joinToString("\n")
    if (credits.isNotBlank()) Text(credits, Modifier.padding(Grid.current.margin, 12.dp),
        color = LocalContentColor.current.copy(.62f), style = MaterialTheme.typography.bodySmall)
    if (info.artist == null) return
    key(info.card.link, rankedOnly) {
        var retry by remember { mutableIntStateOf(0) }
        var failure by remember { mutableStateOf(false) }
        var related by remember { mutableStateOf(emptyList<CatalogCard>()) }
        LaunchedEffect(info, retry) {
            failure = false
            related = emptyList()
            try {
                related = dir.related(info, rankedOnly)
            } catch (_: IOException) {
                failure = true
            }
        }
        if (failure) TextButton({ retry++ }, Modifier.padding(horizontal = Grid.current.margin)) {
            Text("重新加载同艺人作品")
        }
        if (related.isNotEmpty()) {
            Heading(if (rankedOnly) "同艺人上榜专辑" else "同艺人作品")
            CatalogStrip(related, open)
        }
    }
}
