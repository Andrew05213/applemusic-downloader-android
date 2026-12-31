package dev.amdl.mobile

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.Mockito.*

class DeviceChecksTest {
    @get:Rule val files = TemporaryFolder()
    private val account = mock(AccountController::class.java)
    private val device = DeviceFacts(35, "arm64-v8a", true, false, true, NetworkState.OFFLINE, true,
        false, 12000000, StorageState.READY, GrantState.DEFAULT, GrantState.GRANTED)
    private val queue = QueueSummary(true, 2, 3, 6, 1, 2, AudioQuality.FLAC)

    @Test fun freshStartIsNotAConnectionFailureOrSubscriptionCheck() {
        assertEquals(AccountPhase.UNCHECKED, account.status().phase)
        doReturn(true).`when`(account).busy
        assertEquals(AccountPhase.CHECKING, account.status().phase)
        doReturn(true).`when`(account).signingOut
        assertEquals(AccountPhase.CLEARING, account.status().phase)
        doReturn(false).`when`(account).busy
        doReturn(false).`when`(account).signingOut
        doReturn(true).`when`(account).checked
        doReturn(true).`when`(account).canClear
        doReturn(Membership.Active).`when`(account).membership
        val unavailable = account.status()
        assertEquals(AccountPhase.UNAVAILABLE, unavailable.phase)
        assertEquals(Membership.Unknown, unavailable.membership)
        assertTrue(unavailable.summary.contains("本机记录"))
        assertEquals("未检查订阅", unavailable.subscription)
        doReturn(true).`when`(account).supported
        assertEquals(AccountPhase.SAVED, account.status().phase)
    }

    @Test fun signedInDoesNotImplySubscriptionOrHealthyLibrary() {
        doReturn(true).`when`(account).signedIn
        doReturn(Membership.Unknown).`when`(account).membership
        assertEquals("已登录 · 订阅状态未确认", account.status().summary)
        doReturn("transient").`when`(account).error
        assertTrue(account.status().libraryError)
        doReturn(Membership.Inactive).`when`(account).membership
        assertEquals("订阅未生效", account.status().subscription)
        doReturn(Membership.Active).`when`(account).membership
        assertEquals("订阅有效", account.status().subscription)
        doReturn(true).`when`(account).authorizationDenied
        assertEquals(AccountPhase.DENIED, account.status().phase)
        doReturn(true).`when`(account).disconnected
        assertEquals(AccountPhase.DISCONNECTED, account.status().phase)
        assertEquals(Membership.Unknown, account.status().membership)
    }

    @Test fun noDiagnosticContainsRawModelFieldsOrUnknownArchitecture() {
        val data = "https://example.org/private?access=secret"
        doReturn(data).`when`(account).error
        doReturn(data).`when`(account).region
        doReturn(data).`when`(account).missingAuthorization
        doReturn(true).`when`(account).checked
        val report = diagnosticText(device.copy(abi = data), account.status(), queue, mapOf(
            DeviceTrial.AUDIO to TrialResult.FAIL, DeviceTrial.HEADSET to TrialResult.PENDING))
        assertTrue(report.contains("未知架构"))
        assertTrue(report.contains("已测 1 / 2 · 异常 1"))
        assertTrue(report.contains("运行 2 / 3 · 未完成 6"))
        for (field in listOf("https", "private", "secret", "example.org", "access=")) assertFalse(report.contains(field))
        verify(account, never()).region
        verify(account, never()).missingAuthorization
    }

    @Test fun separatesConfiguredFromOnlineAndUnsupportedFromHealthy() {
        assertTrue(device.catalog.contains("未联网验证"))
        assertTrue(device.architecture.contains("arm64-v8a"))
        assertEquals("未配置目录服务", device.copy(fixture = true).catalog)
        assertEquals("系统未提供此检查", device.copy(api = 26).background)
        assertEquals("系统已限制后台活动", device.copy(restricted = true).background)
        assertEquals("无法读取", device.copy(restricted = null).background)
    }

    @Test fun privateStorageProbePreservesFilesAndCleansUp() {
        val existing = files.newFile("keep.tmp").apply { writeText("keep") }
        assertEquals(StorageState.READY, DeviceChecks.storage(files.root, 32L * 1024 * 1024))
        assertEquals(StorageState.LOW, DeviceChecks.storage(files.root, 8L * 1024 * 1024))
        assertEquals(StorageState.FAILED, DeviceChecks.storage(existing, Long.MAX_VALUE))
        assertEquals(StorageState.FAILED, DeviceChecks.storage(files.root, -1))
        assertEquals("keep", existing.readText())
        assertEquals(listOf(existing), files.root.listFiles()!!.toList())
    }

    @Test fun exportNeedsBothGrantsWhileM3uOnlyNeedsRead() {
        assertEquals(GrantState.DEFAULT, DeviceChecks.grant(false, true, false, false))
        assertEquals(GrantState.UNLINKED, DeviceChecks.grant(false, false, false, false))
        assertEquals(GrantState.GRANTED, DeviceChecks.grant(true, false, true, false))
        assertEquals(GrantState.MISSING, DeviceChecks.grant(true, true, true, false))
        assertEquals(GrantState.MISSING, DeviceChecks.grant(true, false, false, true))
        assertEquals(GrantState.GRANTED, DeviceChecks.grant(true, true, true, true))
    }

    @Test fun manualResultsAreNeverInferredFromAutomaticChecks() {
        assertEquals(TrialResult.PENDING, TrialResult.parse("invalid"))
        assertFalse(DeviceTrial.ACCOUNT in trials(true))
        assertTrue(DeviceTrial.ACCOUNT in trials(false))
        assertEquals("已测 0 / 5 · 异常 0", manualSummary(trials(true).associateWith { TrialResult.PENDING }))
    }
}
