package dev.amdl.mobile

// Keep account state independent of the browser region, network and local files.
// No raw service errors or user-provided text belong in the diagnostic export.
internal enum class AccountPhase(val label: String) {
    UNCHECKED("尚未检查账号"),
    CHECKING("正在验证账号…"),
    CHALLENGE("等待完成验证"),
    CLEARING("正在清理账号记录…"),
    DISCONNECTED("账号服务已断开"),
    UNAVAILABLE("暂时无法登录"),
    SIGNED_OUT("未登录"),
    SAVED("有本机记录，尚未登录"),
    DENIED("账号授权未通过"),
    FAILED("上次验证未完成"),
    SIGNED_IN("已登录")
}

internal data class AccountStatus(
    val phase: AccountPhase,
    val membership: Membership,
    val canClear: Boolean,
    val fetching: Boolean,
    val libraryError: Boolean,
    val regionFailed: Boolean
) {
    val subscription get() = when {
        phase != AccountPhase.SIGNED_IN -> "未检查订阅"
        membership == Membership.Active -> "订阅有效"
        membership == Membership.Inactive -> "订阅未生效"
        else -> "订阅状态未确认"
    }
    val summary get() = when {
        phase == AccountPhase.SIGNED_IN -> "已登录 · $subscription"
        phase == AccountPhase.UNAVAILABLE && canClear -> "暂时无法登录 · 有本机记录"
        else -> phase.label
    }
    val hint get() = when (phase) {
        AccountPhase.UNCHECKED -> "打开账号页检查本机组件。自检不会自动登录。"
        AccountPhase.DISCONNECTED -> "请重新打开账号页检查服务。"
        AccountPhase.UNAVAILABLE -> if (canClear) "本机记录不代表已登录，可在账号页清除。" else "本地播放和文件管理仍可使用。"
        AccountPhase.DENIED -> "请在账号页重新确认授权。"
        AccountPhase.FAILED, AccountPhase.SAVED -> "请在账号页检查或重新验证。"
        AccountPhase.SIGNED_IN -> when {
            fetching -> "正在读取云端资料库"
            libraryError -> "已登录，资料库读取异常，请刷新。"
            regionFailed -> "已登录，账号地区查询失败，请重试。"
            membership == Membership.Unknown -> "登录成功不代表订阅已确认。"
            else -> "账号地区与浏览地区分别管理。"
        }
        AccountPhase.SIGNED_OUT -> "可在账号页登录。"
        else -> "请在账号页完成操作。"
    }
}

internal fun AccountController.status(): AccountStatus {
    val phase = when {
        signingOut -> AccountPhase.CLEARING
        prompt != null -> AccountPhase.CHALLENGE
        busy -> AccountPhase.CHECKING
        disconnected -> AccountPhase.DISCONNECTED
        authorizationDenied -> AccountPhase.DENIED
        signedIn -> AccountPhase.SIGNED_IN
        !checked -> AccountPhase.UNCHECKED
        !supported -> AccountPhase.UNAVAILABLE
        error != null -> AccountPhase.FAILED
        canClear || canRestore -> AccountPhase.SAVED
        !canLogin -> AccountPhase.UNAVAILABLE
        else -> AccountPhase.SIGNED_OUT
    }
    val active = phase == AccountPhase.SIGNED_IN
    return AccountStatus(phase, if (active) membership else Membership.Unknown, canClear,
        active && fetching, active && error != null, active && regionFailed)
}
