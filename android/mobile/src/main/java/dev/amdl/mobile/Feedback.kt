package dev.amdl.mobile

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal enum class ExitSummary(val label: String) {
    UNSUPPORTED("系统未提供此检查"), UNKNOWN("无法读取"), EMPTY("暂无记录"),
    CRASH("应用崩溃"), NATIVE("原生组件崩溃"), ANR("应用无响应"),
    MEMORY("系统内存不足"), USER("用户或系统请求退出"), OTHER("其他原因")
}

internal fun exitSummary(reason: Int?) = when (reason) {
    null -> ExitSummary.EMPTY
    ApplicationExitInfo.REASON_CRASH -> ExitSummary.CRASH
    ApplicationExitInfo.REASON_CRASH_NATIVE -> ExitSummary.NATIVE
    ApplicationExitInfo.REASON_ANR -> ExitSummary.ANR
    ApplicationExitInfo.REASON_LOW_MEMORY -> ExitSummary.MEMORY
    ApplicationExitInfo.REASON_USER_REQUESTED -> ExitSummary.USER
    else -> ExitSummary.OTHER
}

// Read only the last recorded exit of this build's UI process. Never read a trace or description.
@Suppress("DEPRECATION")
internal fun previousExit(context: Context, manager: ActivityManager?): ExitSummary {
    if (Build.VERSION.SDK_INT < 30) return ExitSummary.UNSUPPORTED
    if (manager == null) return ExitSummary.UNKNOWN
    return try {
        val name = context.packageName
        val since = context.packageManager.getPackageInfo(name, 0).lastUpdateTime
        val latest = manager.getHistoricalProcessExitReasons(name, 0, 12)
            .filter { it.processName == name && it.timestamp >= since }.maxByOrNull { it.timestamp }
        exitSummary(latest?.reason)
    } catch (_: Exception) { ExitSummary.UNKNOWN }
}

internal suspend fun <T> tryCheck(block: suspend () -> T): T? = try {
    block()
} catch (cancel: CancellationException) {
    throw cancel
} catch (_: Exception) {
    currentCoroutineContext().ensureActive()
    null
}

internal enum class FeedbackArea(val label: String) {
    HOME("首页与搜索"), PLAYER("播放与歌词"), FILES("下载与导出"), SYSTEM("后台与耳机"),
    PROFILE("账号与设置"), OTHER("其他")
}

internal enum class Symptom(val label: String) {
    ERROR("操作失败"), CRASH("闪退"), STUCK("卡顿或无响应"), DISPLAY("显示异常"), OTHER("其他现象")
}

internal enum class Frequency(val label: String) { ALWAYS("每次"), SOMETIMES("偶尔"), ONCE("仅一次") }

internal fun DeviceFacts.suggestions(): List<String> = buildList {
    when (storage) {
        StorageState.LOW -> add("可用空间不足，请先腾出空间再重试。")
        StorageState.FAILED, StorageState.CLEANUP -> add("应用目录检查失败，请核对存储空间后重新检查。")
        else -> Unit
    }
    if (output == GrantState.MISSING) add("请在下载偏好中重新选择导出文件夹。")
    if (library == GrantState.MISSING) add("请在下载页重新关联 M3U 音源库。")
    if (alerts == TransferAlerts.DISABLED || alerts == TransferAlerts.BLOCKED)
        add("收不到进度提醒时，请检查应用通知和下载通知渠道。")
    if (restricted == true || powerSave == true) add("后台中断时，请检查省电模式与应用后台限制。")
    if (network == NetworkState.OFFLINE || network == NetworkState.PORTAL) add("在线功能不可用时，请先确认网络连接。")
}

internal fun feedbackText(area: FeedbackArea, symptom: Symptom, frequency: Frequency,
                         device: DeviceFacts?, manual: Map<DeviceTrial, TrialResult>): String = buildString {
    appendLine("AMDL Android ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
    appendLine("${area.label} · ${symptom.label} · ${frequency.label}")
    appendLine("复现步骤（请补充）")
    appendLine("预期结果（请补充）")
    append("实际现象（请补充）")
    if (device != null) {
        appendLine()
        appendLine()
        appendLine("${device.build} · API ${device.api} · ${device.architecture}")
        appendLine("内存页 ${device.pageSize} · 应用堆 ${device.memory}")
        appendLine("最近一次主进程退出 · ${device.exit.label}")
        appendLine("网络 ${device.network.label} · 省电 ${device.battery}")
        appendLine("后台 ${device.background} · 通知 ${device.alerts.label}")
        appendLine("存储 ${device.storage.label} · 导出 ${device.output.label} · 音源库 ${device.library.label}")
        val failed = manual.filterValues { it == TrialResult.FAIL }.keys.joinToString("、") { it.label }
        append("手测 ${manualSummary(manual)}")
        if (failed.isNotEmpty()) append("（$failed）")
    }
}
