package dev.amdl.mobile

import android.app.ApplicationExitInfo
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class FeedbackTest {
    private val secret = "example@private.local /storage/emulated/0/Personal.mp3"
    private val device = DeviceFacts(35, secret, true, true, false, NetworkState.OFFLINE, true, true,
        991334567L, StorageState.LOW, GrantState.MISSING, GrantState.DEFAULT,
        pageBytes = 16384, alerts = TransferAlerts.BLOCKED, exit = ExitSummary.ANR)
    private val manual = mapOf(DeviceTrial.AUDIO to TrialResult.FAIL, DeviceTrial.EXPORT to TrialResult.PENDING)
    private fun template(facts: DeviceFacts?) =
        feedbackText(FeedbackArea.PLAYER, Symptom.STUCK, Frequency.SOMETIMES, facts, manual)

    @Test fun minimumTemplateOmitsDiagnostics() {
        val copy = template(null)
        assertTrue(copy.contains("播放与歌词 · 卡顿或无响应 · 偶尔"))
        assertTrue(copy.contains("复现步骤"))
        for (name in listOf("API", "主进程", "异常", "存储", "网络", "本地音频", secret)) assertFalse(copy.contains(name))
    }

    @Test fun attachedFeedbackRendersFixedCategoriesOnly() {
        val copy = template(device)
        for (name in listOf("API 35", "未知架构", "16 KiB", "应用无响应", "已测 1 / 2", "本地音频"))
            assertTrue(name, copy.contains(name))
        for (name in listOf("example@", "/storage", "991334567", "文件名", "授权有效", "导出文件", "账号状态"))
            assertFalse(name, copy.contains(name))
    }

    @Test fun recentExitIsCategorizedAndMissingRecordIsNotSuccess() {
        assertEquals(ExitSummary.EMPTY, exitSummary(null))
        assertEquals(ExitSummary.OTHER, exitSummary(-100))
        assertEquals(ExitSummary.NATIVE, exitSummary(ApplicationExitInfo.REASON_CRASH_NATIVE))
        assertEquals(ExitSummary.MEMORY, exitSummary(ApplicationExitInfo.REASON_LOW_MEMORY))
        assertEquals(ExitSummary.ANR, exitSummary(ApplicationExitInfo.REASON_ANR))
        assertEquals(ExitSummary.CRASH, exitSummary(ApplicationExitInfo.REASON_CRASH))
    }

    @Test fun suggestionsMatchOnlyObservedRestrictions() {
        val tips = device.suggestions().joinToString()
        assertTrue(tips.contains("空间") && tips.contains("导出") && tips.contains("后台") && tips.contains("通知"))
        assertFalse(tips.contains("M3U"))
        val ready = device.copy(storage = StorageState.READY, output = GrantState.DEFAULT, restricted = false,
            powerSave = false, network = NetworkState.ONLINE, alerts = TransferAlerts.ENABLED)
        assertTrue(ready.suggestions().isEmpty())
        assertTrue(ready.copy(library = GrantState.MISSING).suggestions().single().contains("M3U"))
    }

    @Test fun scanFailureDoesNotLeakExceptionAndCancellationPropagates() = runBlocking {
        assertNull(tryCheck<String> { throw SecurityException(secret) })
        assertEquals("ok", tryCheck { "ok" })
        try {
            tryCheck<Unit> { throw CancellationException("left page") }
            fail("Cancelled scan must not be converted into a failed scan")
        } catch (_: CancellationException) { }
    }

    @Test fun corruptedPreferencesRecoverIndependently() {
        val appearance = Appearance.from(mapOf("theme" to 2, "dark" to true, "lyricSize" to "LARGE",
            "looseLines" to 4, "motion" to false, "compactDock" to "false"))
        assertEquals(ThemeMode.DARK, appearance.theme)
        assertEquals(LyricSize.LARGE, appearance.lyricSize)
        assertTrue(appearance.compactDock && !appearance.looseLines && !appearance.motion)
        val values = mapOf("build" to "v1", "AUDIO" to "FAIL", "HEADSET" to 77)
        assertEquals(TrialResult.FAIL, restoreTrials(values, "v1", true)[DeviceTrial.AUDIO])
        assertEquals(TrialResult.PENDING, restoreTrials(values, "v1", true)[DeviceTrial.HEADSET])
        assertTrue(restoreTrials(values, "v2", true).values.all { it == TrialResult.PENDING })
    }
}
