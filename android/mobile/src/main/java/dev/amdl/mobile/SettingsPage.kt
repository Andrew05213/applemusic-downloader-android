package dev.amdl.mobile

import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.FactCheck
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import coil.imageLoader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun SettingsPage(model: AppSettings, directory: Directory, downloads: Downloads,
    account: AccountController, library: Library, dark: Boolean,
    close: () -> Unit, showAccount: () -> Unit, showDownloads: () -> Unit) {
    val queue = downloads.direct
    var checks by rememberSaveable { mutableStateOf(false) }
    var about by rememberSaveable { mutableStateOf(false) }
    fun back() { if (about) about = false else close() }
    BackHandler { back() }
    val wide = Grid.current.wide
    val settingsScroll = rememberScrollState()
    val aboutScroll = rememberScrollState()
    val card = if (dark) Color(0xff212124) else Color.White
    val bg = if (dark) Color(0xff0e0e10) else Color(0xfff3f3f7)
    if (checks) {
        DeviceCheckPage(downloads, account, model.checklist, card, bg, { checks = false }, showAccount, showDownloads)
        return
    }
    Box(Modifier.fillMaxSize().background(bg)) {
        Box(Modifier.fillMaxWidth().height(340.dp).background(Brush.verticalGradient(
            listOf(rose.copy(if (dark) .21f else .12f), Color.Transparent))))
        Row(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = Grid.current.margin),
            horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            if (wide) Column(Modifier.width(180.dp).padding(top = 16.dp).verticalScroll(rememberScrollState())) {
                CloseSettings(card, close)
                Spacer(Modifier.height(22.dp))
                SectionTabs(about, card, true) { about = it }
            }
            Column(Modifier.weight(1f).fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally) {
                Row(Modifier.widthIn(max = 660.dp).fillMaxWidth().padding(vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    if (!wide) {
                        CloseSettings(card, close)
                        Spacer(Modifier.width(14.dp))
                    }
                    val grid = Grid.current
                    val compact = grid.width < 390.dp || grid.font > 1.15f && grid.width < 520.dp
                    val heading = when {
                        about -> "关于"
                        compact && grid.font > 1.5f -> "设置"
                        else -> "设置与状态"
                    }
                    Text(heading, Modifier.weight(1f), fontWeight = FontWeight.Bold,
                        fontSize = if (compact) 24.sp else grid.titleSize, maxLines = 1)
                    if (compact) {
                        Action(Icons.AutoMirrored.Rounded.FactCheck, "设备自检", 26, rose) { checks = true }
                    } else TextButton({ checks = true }) {
                        Icon(Icons.AutoMirrored.Rounded.FactCheck, null, Modifier.size(20.dp))
                        Text("设备自检", Modifier.padding(start = 6.dp))
                    }
                }
                Column(Modifier.weight(1f).widthIn(max = 660.dp).fillMaxWidth()
                    .verticalScroll(if (about) aboutScroll else settingsScroll)
                    .padding(bottom = if (wide) 28.dp else 12.dp)) {
                    if (about) AboutSettings(model, card, downloads, account)
                    else Preferences(model, directory, queue, account, library, card, showAccount, showDownloads)
                }
                if (!wide) Box(Modifier.padding(vertical = 12.dp)) {
                    SectionTabs(about, card, false) { about = it }
                }
            }
        }
    }
}

@Composable
private fun CloseSettings(card: Color, close: () -> Unit) {
    Surface(shape = CircleShape, color = card) { Action(Icons.Rounded.Close, "关闭设置", 22, click = close) }
}

@Composable
private fun SectionTabs(about: Boolean, card: Color, rail: Boolean, select: (Boolean) -> Unit) {
    @Composable fun tab(info: Boolean) {
        val active = info == about
        Row((if (rail) Modifier.fillMaxWidth() else Modifier)
            .clip(CircleShape).background(if (active) rose.copy(.14f) else Color.Transparent)
            .selectable(active, role = Role.Tab) { select(info) }.heightIn(min = 48.dp)
            .padding(horizontal = 18.dp), verticalAlignment = Alignment.CenterVertically) {
            val color = if (active) rose else LocalContentColor.current.copy(.7f)
            Icon(if (info) Icons.Rounded.Info else Icons.Rounded.Tune, null, Modifier.size(21.dp), tint = color)
            Spacer(Modifier.width(7.dp))
            Text(if (info) "关于" else "设置", color = color, fontWeight = FontWeight.SemiBold)
        }
    }
    Surface(shape = RoundedCornerShape(30.dp), color = card, shadowElevation = if (rail) 0.dp else 8.dp) {
        val modifier = Modifier.padding(5.dp).selectableGroup()
        if (rail) Column(modifier) { tab(false); tab(true) }
        else Row(modifier) { tab(false); tab(true) }
    }
}

@Composable
internal fun SettingsGroup(title: String, card: Color, content: @Composable ColumnScope.() -> Unit) {
    Text(title, Modifier.padding(start = 12.dp, top = 16.dp, bottom = 7.dp),
        fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.labelLarge,
        color = LocalContentColor.current.copy(.65f))
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(card)
        .padding(vertical = 4.dp), content = content)
}

@Composable
internal fun Disclosure(label: String, content: @Composable () -> Unit) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().semantics { stateDescription = if (expanded) "已展开" else "已收起" }
            .clickable(role = Role.Button) { expanded = !expanded }.heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text(label, Modifier.weight(1f), fontWeight = FontWeight.Medium)
            Icon(if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null, tint = rose)
        }
        if (expanded) Column(Modifier.padding(bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            ProvideTextStyle(MaterialTheme.typography.bodyMedium) { content() }
        }
    }
}

@Composable
internal fun SettingRow(icon: ImageVector, label: String, detail: String = "",
    click: (() -> Unit)? = null, checked: Boolean? = null, end: (@Composable () -> Unit)? = null) {
    val action = when {
        click == null -> Modifier
        checked != null -> Modifier.toggleable(checked, role = Role.Switch) { click() }
        else -> Modifier.clickable(onClick = click)
    }
    Row(Modifier.fillMaxWidth().then(action).heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, Modifier.size(24.dp), tint = rose)
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(label, fontWeight = FontWeight.Medium)
            if (detail.isNotEmpty()) Text(detail, style = MaterialTheme.typography.bodyMedium,
                color = LocalContentColor.current.copy(.68f))
        }
        when {
            end != null -> end()
            checked != null -> Switch(checked, onCheckedChange = null,
                colors = SwitchDefaults.colors(checkedThumbColor = Color.White, checkedTrackColor = rose))
            click != null -> Icon(Icons.Rounded.ChevronRight, null, tint = LocalContentColor.current.copy(.45f))
        }
    }
}

@Composable
private fun <T> Choice(icon: ImageVector, label: String, options: Collection<T>, value: T,
    title: (T) -> String, select: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    SettingRow(icon, label, click = { open = true }) {
        Box {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title(value), color = LocalContentColor.current.copy(.64f))
                Icon(Icons.Rounded.UnfoldMore, null, Modifier.size(20.dp), tint = rose)
            }
            DropdownMenu(open, { open = false }) {
                for (item in options) DropdownMenuItem(text = { Text(title(item)) },
                    trailingIcon = { if (item == value) Icon(Icons.Rounded.Check, null, tint = rose) },
                    onClick = { open = false; select(item) })
            }
        }
    }
}

@Composable
private fun Preferences(model: AppSettings, directory: Directory, queue: DownloadQueue,
    account: AccountController, library: Library, card: Color, showAccount: () -> Unit, showDownloads: () -> Unit) {
    val style = model.appearance
    val files = queue.files
    LaunchedEffect(files) { files.refreshSpace() }
    SettingsGroup("账号与浏览", card) {
        val status = account.status().summary
        SettingRow(Icons.Rounded.AccountCircle, "Apple Music 账号", status, showAccount)
        Choice(Icons.Rounded.Public, "浏览地区", regions.keys, directory.country, { regions[it] ?: it }, directory::region)
    }
    SettingsGroup("下载与存储", card) {
        Box(Modifier.padding(horizontal = 16.dp)) { OutputPreferences(files.exports) }
        SettingRow(Icons.Rounded.Speed, "并行下载") { ParallelMenu(queue) }
        val used = files.sizes.values.sum() + files.exports.sizes.values.sum()
        SettingRow(Icons.Rounded.Folder, "已下载 ${files.completed.size} 首",
            "占用 ${bytesLabel(used)} · 可用 ${bytesLabel(files.available)}", showDownloads)
    }
    SettingsGroup("外观与交互", card) {
        Choice(Icons.Rounded.Contrast, "外观", ThemeMode.entries, style.theme, { it.label }) {
            model.change(style.copy(theme = it))
        }
        SettingRow(Icons.Rounded.MotionPhotosOn, "自动播放动态封面",
            if (style.motion) "在线封面仅用非计费网络" else "",
            { model.change(style.copy(motion = !style.motion)) }, style.motion)
        SettingRow(Icons.Rounded.ViewAgenda, "滚动时收起底栏",
            click = { model.change(style.copy(compactDock = !style.compactDock)) }, checked = style.compactDock)
    }
    SettingsGroup("歌词", card) {
        Choice(Icons.Rounded.FormatSize, "歌词字号", LyricSize.entries, style.lyricSize, { it.label }) {
            model.change(style.copy(lyricSize = it))
        }
        SettingRow(Icons.Rounded.FormatLineSpacing, "宽松行距",
            click = { model.change(style.copy(looseLines = !style.looseLines)) }, checked = style.looseLines)
        if (Build.VERSION.SDK_INT >= 31) SettingRow(Icons.Rounded.BlurOn, "模糊远处歌词",
            click = { model.change(style.copy(lyricBlur = !style.lyricBlur)) }, checked = style.lyricBlur)
        Column(Modifier.padding(12.dp).fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(
            Brush.linearGradient(listOf(Color(0xff843651), Color(0xff372942)))).padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(if (style.looseLines) 20.dp else 10.dp)) {
            val size = 23.sp * style.lyricSize.scale
            Text("正在播放的这一行", fontSize = size, fontWeight = FontWeight.Bold, color = Color.White)
            Text("远处的歌词", Modifier.blur(if (style.lyricBlur) 2.dp else 0.dp),
                fontSize = size, fontWeight = FontWeight.Bold, color = Color.White.copy(.55f))
        }
    }
    SettingsGroup("本机数据", card) {
        Choice(Icons.Rounded.Storage, "封面缓存上限", CoverLimit.entries, model.coverLimit,
            { it.label }, model::changeCoverLimit)
        if (model.coverLimit != model.initialCoverLimit) {
            Text("下次冷启动时生效，当前为${model.initialCoverLimit.label}", Modifier.padding(horizontal = 18.dp),
                style = MaterialTheme.typography.bodySmall, color = LocalContentColor.current.copy(.65f))
        }
        CoverCache()
        var confirm by remember { mutableStateOf(false) }
        if (library.history.isNotEmpty()) SettingRow(Icons.Rounded.History, "清空最近播放",
            click = { confirm = true })
        if (confirm) ClearHistoryDialog(library) { confirm = false }
        library.error?.let { TextButton(library::clearError) { Text(it) } }
    }
}

@OptIn(coil.annotation.ExperimentalCoilApi::class)
@Composable
private fun CoverCache() {
    val loader = LocalContext.current.imageLoader
    val scope = rememberCoroutineScope()
    var size by remember { mutableStateOf("正在统计…") }
    var confirm by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    suspend fun refresh(clear: Boolean) {
        busy = true
        try {
            size = withContext(Dispatchers.IO) {
                val disk = loader.diskCache
                if (clear) {
                    loader.memoryCache?.clear()
                    disk?.clear()
                }
                if (disk == null) "未启用磁盘缓存"
                else "磁盘 ${bytesLabel(disk.size)} / ${bytesLabel(disk.maxSize)}"
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            size = "无法访问缓存，请重试"
        } finally { busy = false }
    }
    LaunchedEffect(loader) { refresh(false) }
    SettingRow(Icons.Rounded.CleaningServices, "清理封面缓存", size, { if (!busy) confirm = true })
    if (confirm) ConfirmClear("清理封面缓存？", "保留音乐和播放记录，浏览时将重新加载封面。",
        { confirm = false }) { scope.launch { refresh(true) } }
}

@Composable
internal fun ClearHistoryDialog(library: Library, dismiss: () -> Unit) {
    ConfirmClear("清空最近播放？", "只移除本机播放记录，保留收藏和音乐文件。", dismiss, library::clearHistory)
}

@Composable
private fun ConfirmClear(title: String, message: String, dismiss: () -> Unit, clear: () -> Unit) {
    AlertDialog(onDismissRequest = dismiss, title = { Text(title) }, text = { Text(message) },
        confirmButton = { TextButton({ dismiss(); clear() }) { Text("确认清空") } },
        dismissButton = { TextButton(dismiss) { Text("取消") } })
}
