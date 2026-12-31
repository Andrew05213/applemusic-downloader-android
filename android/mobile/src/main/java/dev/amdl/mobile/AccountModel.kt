package dev.amdl.mobile

import android.app.Application
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.*

internal enum class CloudShelf { Playlists, Songs, Tracks }

internal class AccountModel(app: Application, private val offline: okhttp3.Call.Factory?) : AndroidViewModel(app), AccountController {
    constructor(app: Application) : this(app, null)
    private companion object {
        val ids = AtomicLong()
        const val LOGIN = 1
        const val RESTORE = 2
        const val LOGOUT = 3
    }

    // The fixture never runs from the launcher. An instrumentation test must supply its transport.
    private val fixture get() = BuildConfig.M3_FIXTURE && offline != null && WrapperNative.ready
    override val supported get() = fixture || (offline == null && WrapperNative.providerBound)
    override val canLogin get() = fixture || (supported && WrapperNative.canLogin)
    override val canRestore get() = fixture || (supported && WrapperNative.canRestore)
    override val missingAuthorization: String? get() = when {
        canLogin -> null
        !supported -> "本机账号组件未能启动"
        !canRestore && !BuildConfig.MUSIC_KIT_ENABLED -> "此版本未配置 MusicKit 认证组件和令牌服务"
        !canRestore -> "此版本未配置令牌服务"
        !BuildConfig.MUSIC_KIT_ENABLED -> "此版本未包含 MusicKit 认证组件"
        else -> "MusicKit 认证组件未能启动"
    }
    private var client by mutableStateOf<CloudLibrary?>(null)
    override val signedIn get() = client != null
    private var operation = 0L
    private var loading: Job? = null
    private var regionJob: Job? = null
    override var loadingRegion by mutableStateOf(false)
        private set
    override var regionFailed by mutableStateOf(false)
        private set
    override var signingOut by mutableStateOf(false)
        private set
    override var canClear by mutableStateOf(false)
        private set
    override var checked by mutableStateOf(false)
        private set
    private var cancelled = false
    override var busy by mutableStateOf(false)
        private set
    override var fetching by mutableStateOf(false)
        private set
    override var prompt by mutableStateOf<Prompt?>(null)
        private set
    override var error by mutableStateOf<String?>(null)
        private set
    override var membership by mutableStateOf(Membership.Unknown)
        private set
    override var region by mutableStateOf<String?>(null)
        private set
    override var shelf by mutableStateOf(CloudShelf.Playlists)
        private set
    override var playlist by mutableStateOf<CloudPlaylist?>(null)
        private set
    override var playlists by mutableStateOf(emptyList<CloudPlaylist>())
        private set
    override var songs by mutableStateOf(emptyList<CloudSong>())
        private set

    override fun open() { if (!checked && supported) restore() }
    override fun login() { if (canLogin) perform(LOGIN) }
    override fun restore() = perform(RESTORE)
    override fun logout() = perform(LOGOUT)

    override fun cancel() {
        if (operation == 0L || signingOut) return
        cancelled = true
        prompt = null
        WrapperNative.cancel(operation)
    }

    override fun timeout() {
        cancel()
        error = "验证已超时，请重新登录"
    }

    override fun leave() {
        cancel()
        cancelRegion()
        if (fetching) {
            forget()
            checked = false
        }
    }

    override fun respond(button: Long, fields: Map<Long, String>) {
        val request = prompt ?: return
        error = null
        when (WrapperNative.submit(operation, request, button, fields)) {
            0 -> prompt = null
            3 -> error = "输入不符合本次验证要求，请检查后重试"
            5 -> timeout()
            else -> cancel()
        }
    }

    private fun cancelRegion() {
        regionJob?.cancel()
        regionJob = null
        loadingRegion = false
        regionFailed = false
    }

    // Wrapper verified storefront before committing this session. Its result omits
    // the country code, so fetch the display value only on explicit request.
    override fun showRegion() {
        val session = client ?: return
        if (loadingRegion || region != null) return
        loadingRegion = true
        regionFailed = false
        regionJob = viewModelScope.launch {
            try {
                val code = session.storefront()
                ensureActive()
                region = code
            } catch (_: CloudLibrary.Failure) {
                ensureActive()
                regionFailed = true
            } finally {
                if (isActive) loadingRegion = false
            }
        }
    }

    private fun forget() {
        cancelRegion()
        loading?.cancel()
        fetching = false
        client = null
        region = null
        membership = Membership.Unknown
        playlists = emptyList()
        songs = emptyList()
        playlist = null
        shelf = CloudShelf.Playlists
    }

    private fun perform(action: Int) {
        if (!supported || busy) return
        val owner = ids.incrementAndGet()
        operation = owner
        signingOut = action == LOGOUT
        canClear = true
        busy = true
        checked = true
        cancelled = false
        error = null
        forget()
        viewModelScope.launch {
            try {
                val result = supervisorScope {
                    val worker = async(Dispatchers.IO) {
                        val dir = getApplication<Application>().noBackupFilesDir.resolve("account")
                        check(dir.isDirectory || dir.mkdirs())
                        ensureActive()
                        WrapperNative.run(owner, action, dir.absolutePath) { developer, user ->
                            if (offline != null) CloudLibrary(developer, user, offline)
                            else CloudLibrary(developer, user)
                        }
                    }
                    try {
                        while (!worker.isCompleted) {
                            if (cancelled) WrapperNative.cancel(owner)
                            else if (action == LOGIN && prompt == null) {
                                val next = WrapperNative.pending(owner)
                                if (next != null && !fixture && (next.kind != 1 || next.fields.isNotEmpty())) {
                                    // The app may request consent only. Apple handles all credential input.
                                    cancel()
                                    error = "请通过 Apple 授权界面完成验证"
                                } else prompt = next
                            }
                            delay(80)
                        }
                        worker.await()
                    } finally {
                        if (!worker.isCompleted) WrapperNative.cancel(owner)
                    }
                }
                prompt = null
                if (cancelled) return@launch
                if (action == LOGOUT) {
                    canClear = result.status != 2
                    if (canClear) error = "已清空内存，未能确认设备上的会话已注销"
                    return@launch
                }
                when (result.status) {
                    0 -> error = if (!canRestore) null else "授权服务暂不可用，请检查 MusicKit 和令牌服务"
                    1 -> {
                        client = checkNotNull(result.client)
                        membership = result.membership
                        browse(CloudShelf.Playlists)
                    }
                    2 -> canClear = false
                    5 -> Unit
                    3 -> error = "Apple Music 授权被拒绝，请重新授权或退出本机账号"
                    4 -> error = "无法完成验证，请检查网络连接和本机安全存储"
                    6 -> error = "验证已超时，请重新登录"
                    7 -> error = "当前版本不支持这一步验证"
                    else -> error = "未能完成账号验证，请稍后重试"
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                error = "无法访问本机账号服务"
            } finally {
                if (!isActive) WrapperNative.cancel(owner)
                signingOut = false
                operation = 0
                prompt = null
                busy = false
            }
        }
    }

    override fun browse(target: CloudShelf, selected: CloudPlaylist?) {
        val session = client ?: return
        if (target == CloudShelf.Tracks && selected == null) return
        loading?.cancel()
        shelf = target
        playlist = selected
        fetching = true
        error = null
        songs = emptyList()
        playlists = emptyList()
        loading = viewModelScope.launch {
            try {
                when (target) {
                    CloudShelf.Playlists -> playlists = session.playlists()
                    CloudShelf.Songs -> songs = session.songs()
                    CloudShelf.Tracks -> songs = session.tracks(checkNotNull(selected).id)
                }
            } catch (e: CloudLibrary.Failure) {
                ensureActive()
                if (e.status == 401 || e.status == 403) forget()
                error = e.message
            } finally {
                if (isActive) fetching = false
            }
        }
    }

    override fun onCleared() { cancel(); forget() }
}
