package dev.amdl.mobile

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

internal enum class DeviceTrial(val label: String, val instruction: String) {
    AUDIO("本地音频", "导入一首自己的音频，播放、拖动进度，再切换歌曲。"),
    LOCK("锁屏与通知", "播放时锁屏，使用系统媒体卡片暂停和继续，确认声音同步变化。"),
    HEADSET("耳机按键", "连接常用耳机，用按键暂停、继续和切歌。"),
    EXPORT("导出文件", "选择保存目录，导出一首有权保存的音乐，用其他播放器打开副本。"),
    RESTART("重启恢复", "添加一个暂停的批次，重新打开应用，核对曲序和暂停状态。"),
    ACCOUNT("账号状态", "在支持登录的版本中，核对账号页与设置页的登录和订阅状态。")
}

internal enum class TrialResult(val label: String) {
    PENDING("未测"), PASS("通过"), FAIL("异常");
    companion object {
        fun parse(raw: String?) = entries.firstOrNull { it.name == raw } ?: PENDING
    }
}

internal fun trials(fixture: Boolean) = DeviceTrial.entries.filterNot { fixture && it == DeviceTrial.ACCOUNT }

internal fun manualSummary(results: Map<DeviceTrial, TrialResult>): String {
    val tested = results.values.count { it != TrialResult.PENDING }
    val failures = results.values.count { it == TrialResult.FAIL }
    return "已测 $tested / ${results.size} · 异常 $failures"
}

internal fun restoreTrials(values: Map<String, *>, build: String, fixture: Boolean) =
    trials(fixture).associateWith { trial ->
        if (values["build"] == build) TrialResult.parse(values[trial.name] as? String)
        else TrialResult.PENDING
    }

// Reinstalling a build or upgrading Android invalidates earlier manual observations.
internal class DeviceChecklist(context: Context) {
    private val preferences = context.getSharedPreferences("device-trials", Context.MODE_PRIVATE)
    @Suppress("DEPRECATION")
    private val build = context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime.toString() +
        "-" + android.os.Build.VERSION.SDK_INT
    var results by mutableStateOf(restoreTrials(preferences.all, build, BuildConfig.M3_FIXTURE))
        private set

    fun mark(trial: DeviceTrial, value: TrialResult) {
        if (trial !in results) return
        results = results + (trial to value)
        val edit = preferences.edit().clear().putString("build", build)
        results.forEach { (test, result) -> edit.putString(test.name, result.name) }
        edit.apply()
    }
}

@Composable
internal fun ManualChecks(checks: DeviceChecklist, card: Color, background: Color, back: () -> Unit) {
    BackHandler(onBack = back)
    Column(Modifier.fillMaxSize().background(background).safeDrawingPadding(),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.widthIn(max = 660.dp).fillMaxWidth().padding(10.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Action(Icons.Rounded.ChevronLeft, "返回自检", 30, rose, back)
            Text("真机手测", Modifier.weight(1f), fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleLarge)
            Text(manualSummary(checks.results), style = MaterialTheme.typography.bodySmall)
        }
        Column(Modifier.widthIn(max = 660.dp).fillMaxWidth().verticalScroll(rememberScrollState())
            .padding(horizontal = Grid.current.margin).padding(bottom = 22.dp)) {
            Text("请在手机上实际操作后再标记。结果保存在本机，更新安装包后重新记录。",
                style = MaterialTheme.typography.bodyMedium)
            checks.results.forEach { (trial, current) ->
                SettingsGroup(trial.label, card) {
                    Text(trial.instruction, Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        TrialResult.entries.forEach { value ->
                            FilterChip(current == value, { checks.mark(trial, value) }, { Text(value.label) })
                        }
                    }
                }
            }
        }
    }
}
