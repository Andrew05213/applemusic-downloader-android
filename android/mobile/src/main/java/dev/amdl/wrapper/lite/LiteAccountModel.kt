package dev.amdl.wrapper.lite

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.amdl.mobile.AccountController
import dev.amdl.mobile.CloudLibrary
import dev.amdl.mobile.CloudPlaylist
import dev.amdl.mobile.CloudShelf
import dev.amdl.mobile.CloudSong
import dev.amdl.mobile.Membership
import dev.amdl.mobile.Prompt
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Account controller for the standalone Wrapper Lite path. Authentication is
 * performed by Wrapper's own AuthInteraction v1 login flow in the :engine
 * process; no MusicKit AAR or developer-token service is required.
 */
internal class LiteAccountModel(app: Application) : AndroidViewModel(app), AccountController {
    private companion object {
        val ids = AtomicLong()
        const val CA_ASSET = "cacert.pem"
        const val MAX_ERROR = 180
    }

    private val engineDir = File(app.noBackupFilesDir, "wrapper-lite")
    private val caFile = File(app.noBackupFilesDir, "wrapper-lite-ca.pem")
    private var client by mutableStateOf<CloudLibrary?>(null)
    private var operation = 0L
    override var checked by mutableStateOf(false)
        private set
    override var disconnected by mutableStateOf(false)
        private set
    override var signingOut by mutableStateOf(false)
        private set
    override var authorizationDenied by mutableStateOf(false)
        private set
    private var cancelled = false
    private var loading: Job? = null
    private var regionJob: Job? = null

    override val supported: Boolean get() = WrapperLiteRuntime.supported
    override val canLogin: Boolean get() = supported
    override val canRestore: Boolean get() = supported && cachedSessionPresent()
    override val missingAuthorization: String?
        get() = if (supported) null else buildString {
            append("本机 Wrapper Lite 引擎未加载；")
            append(WrapperLiteRuntime.message ?: "需要包含合法 Apple 原生库的本机引擎构建")
        }
    override val signedIn: Boolean get() = client != null && WrapperLiteRuntime.ready

    override var loadingRegion by mutableStateOf(false)
        private set
    override var regionFailed by mutableStateOf(false)
        private set
    override var canClear by mutableStateOf(false)
        private set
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

    private val removeLossObserver: () -> Unit

    init {
        WrapperLiteRuntime.initialize(app)
        removeLossObserver = WrapperLiteRuntime.observeLoss {
            checked = false
            disconnected = !signingOut
            if (client != null || busy) {
                forget()
                prompt = null
                canClear = cachedSessionPresent()
                error = "本机账号服务已断开，请重新打开账号页"
            }
        }
    }

    private data class Prepared(val caBundle: File, val dns: String)

    override fun open() {
        if (!checked && !busy) restore()
    }

    override fun login() {
        if (busy || !supported) return
        checked = true
        disconnected = false
        authorizationDenied = false
        val owner = ids.incrementAndGet()
        operation = owner
        cancelled = false
        prompt = null
        error = null
        busy = true
        forget()
        canClear = false
        WrapperLiteRuntime.onAnswerRejected = {
            if (operation == owner) {
                error = "输入不符合本次验证要求，请重新检查后重试"
                WrapperLiteRuntime.cancel(owner)
            }
        }
        viewModelScope.launch {
            try {
                if (!WrapperLiteRuntime.probe()) {
                    error = WrapperLiteRuntime.message ?: "Wrapper Lite 运行时不可用"
                    return@launch
                }
                val prepared = withContext(Dispatchers.IO) { prepareFiles() }
                ensureActive()
                val status = WrapperLiteRuntime.login(
                    engineDir.absolutePath, prepared.caBundle.absolutePath, prepared.dns, owner
                ) { next ->
                    if (operation == owner && !cancelled) prompt = next
                }
                prompt = null
                if (cancelled) return@launch
                when (status) {
                    1 -> finishLogin(prepared)
                    3 -> error = "Apple 账户或验证信息被拒绝，请检查账号、密码和验证码"
                    4 -> error = "无法完成验证，请检查网络连接、证书和本机存储"
                    5 -> Unit
                    6 -> error = "验证已超时，请重新登录"
                    7 -> error = "当前验证界面暂不支持，请稍后重试"
                    else -> error = "Wrapper Lite 引擎暂不可用，请检查本机 Apple 原生库"
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                error = "无法完成 Wrapper Lite 本机登录"
            } finally {
                if (operation == owner) {
                    operation = 0
                    prompt = null
                    WrapperLiteRuntime.onAnswerRejected = null
                    canClear = canClear || cachedSessionPresent()
                    busy = false
                }
            }
        }
    }

    override fun restore() {
        if (busy) return
        checked = true
        disconnected = false
        authorizationDenied = false
        busy = true
        prompt = null
        error = null
        forget()
        viewModelScope.launch {
            try {
                if (!WrapperLiteRuntime.probe() || !cachedSessionPresent()) return@launch
                val prepared = withContext(Dispatchers.IO) { prepareFiles() }
                restoreSession(prepared)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                error = "无法恢复本机 Wrapper Lite 会话"
            } finally {
                canClear = signedIn || cachedSessionPresent()
                prompt = null
                busy = false
            }
        }
    }

    private suspend fun finishLogin(prepared: Prepared) {
        val tokens = withContext(Dispatchers.IO) { readWrapperTokens(engineDir) }
        if (tokens == null) {
            error = "登录完成但无法读取本机会话，请重试"
            canClear = true
            return
        }
        canClear = true
        val started = startWrapperEngine(prepared)
        if (started == null) {
            runCatching { WrapperLiteRuntime.stopEngine() }
            return
        }
        val (code, codeRegion) = started
        if (code != 0) {
            if (error == null) error = "登录完成，但 Wrapper Lite 引擎启动失败（" + code + "）"
            return
        }
        if (codeRegion == null) {
            runCatching { WrapperLiteRuntime.stopEngine() }
            error = "登录完成，但未能建立 Apple Music 会话"
            return
        }
        acceptSession(tokens, codeRegion)
    }

    private suspend fun restoreSession(prepared: Prepared) {
        val (code, status) = startWrapperEngine(prepared) ?: return
        if (code != 0) {
            runCatching { WrapperLiteRuntime.stopEngine() }
            if (error == null) error = "Wrapper Lite 引擎启动失败（" + code + "）"
            return
        }
        if (status == null) {
            runCatching { WrapperLiteRuntime.stopEngine() }
            forget()
            return
        }
        val tokens = withContext(Dispatchers.IO) { readWrapperTokens(engineDir) }
        if (tokens == null) {
            runCatching { WrapperLiteRuntime.stopEngine() }
            error = "本机会话文件已损坏，请重新登录"
            return
        }
        acceptSession(tokens, status)
    }

    private fun acceptSession(tokens: WrapperTokenSnapshot, storefront: String) {
        // The service can disappear while reading the cache or waiting for status.
        if (!WrapperLiteRuntime.supported || WrapperLiteRuntime.baseUrl == null || (cancelled && operation != 0L)) {
            WrapperLiteRuntime.markAuthenticated(false)
            return
        }
        WrapperLiteRuntime.markAuthenticated(true)
        attachLibrary(CloudLibrary(tokens.developer, tokens.user), storefront)
    }

    internal fun attachLibrary(library: CloudLibrary, storefront: String?) {
        check(WrapperLiteRuntime.ready)
        client = library
        region = storefront
        membership = Membership.Unknown
        canClear = true
        browse(CloudShelf.Playlists)
    }

    /** Returns (startCode, authenticatedRegion), or null if the port/capability could not be prepared. */
    private suspend fun startWrapperEngine(prepared: Prepared): Pair<Int, String?>? {
        return try {
            runCatching { WrapperLiteRuntime.stopEngine() }
            val port = withContext(Dispatchers.IO) { freeLoopbackPort() }
            val capability = randomCapability()
            val code = WrapperLiteRuntime.startEngine(
                port, capability, engineDir.absolutePath, prepared.caBundle.absolutePath, prepared.dns
            )
            if (code != 0) return code to null
            val region = withContext(Dispatchers.IO) {
                WrapperLiteClient("http://127.0.0.1:" + port, capability).status()
            }
            code to region
        } catch (e: WrapperLiteFailure) {
            error = e.message?.take(MAX_ERROR) ?: "无法连接本机 Wrapper Lite 引擎"
            1 to null
        } catch (_: IOException) {
            error = "无法启动本机 Wrapper Lite 引擎"
            1 to null
        }
    }

    private fun prepareFiles(): Prepared {
        if (!engineDir.isDirectory && !engineDir.mkdirs()) throw IOException("engine directory")
        val app = getApplication<Application>()
        val bytes = app.assets.open(CA_ASSET).use { it.readBytes() }
        if (bytes.isEmpty() || bytes.size > 1024 * 1024) throw IOException("ca asset")
        val caParent = caFile.parentFile ?: throw IOException("ca parent")
        if (!caParent.isDirectory && !caParent.mkdirs()) throw IOException("ca parent")
        val same = caFile.isFile && caFile.length() == bytes.size.toLong() &&
            runCatching { caFile.readBytes().contentEquals(bytes) }.getOrDefault(false)
        if (!same) {
            val temporary = File(caParent, caFile.name + ".tmp")
            temporary.outputStream().use { output -> output.write(bytes) }
            if (!temporary.renameTo(caFile)) {
                temporary.delete()
                throw IOException("ca install")
            }
        }
        return Prepared(caFile, dnsServers())
    }

    private fun dnsServers(): String {
        val app = getApplication<Application>()
        val manager = app.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val properties = manager?.let { value -> value.activeNetwork?.let(value::getLinkProperties) }
        val valid = (properties?.dnsServers ?: emptyList<InetAddress>())
            .mapNotNull { it.hostAddress }
            .map { it.substringBefore('%') }
            .filter { address ->
                val octets = address.split('.')
                (octets.size == 4 && octets.all { part ->
                    part.isNotEmpty() && part.length <= 3 && part.all { it.isDigit() } &&
                        (part.toIntOrNull() ?: 256) in 0..255
                }) || (address.contains(':') && address.length <= 45 &&
                    address.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' || it == ':' || it == '.' })
            }
            .distinct().take(8)
        return if (valid.isEmpty()) "8.8.8.8,8.8.4.4" else valid.joinToString(",")
    }

    private fun freeLoopbackPort(): Int {
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { return it.localPort }
    }

    private fun randomCapability(): String {
        val bytes = ByteArray(16)
        SecureRandom().nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    private fun cachedSessionPresent(): Boolean =
        File(engineDir, "token_cache.json").isFile

    override fun cancel() {
        if (operation == 0L) return
        cancelled = true
        prompt = null
        WrapperLiteRuntime.cancel(operation)
    }

    override fun timeout() {
        cancel()
        error = "验证已超时，请重新登录"
    }

    override fun leave() {
        cancel()
        cancelRegion()
        loading?.cancel()
        loading = null
        fetching = false
    }

    override fun respond(button: Long, fields: Map<Long, String>) {
        val request = prompt ?: return
        error = null
        when (WrapperLiteRuntime.respond(operation, request, button, fields)) {
            0 -> prompt = null
            else -> {
                error = "输入不符合本次验证要求，请检查后重试"
                cancel()
            }
        }
    }

    private fun cancelRegion() {
        regionJob?.cancel()
        regionJob = null
        loadingRegion = false
        regionFailed = false
    }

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
            } catch (e: CloudLibrary.Failure) {
                ensureActive()
                if (!invalidateIfDenied(e)) regionFailed = true
            } finally {
                if (isActive) loadingRegion = false
            }
        }
    }

    private fun invalidateIfDenied(failure: CloudLibrary.Failure): Boolean {
        if (failure.status != 401 && failure.status != 403) return false
        forget()
        authorizationDenied = true
        canClear = cachedSessionPresent()
        error = failure.message
        return true
    }

    private fun forget() {
        WrapperLiteRuntime.markAuthenticated(false)
        cancelRegion()
        loading?.cancel()
        loading = null
        fetching = false
        client = null
        region = null
        membership = Membership.Unknown
        playlists = emptyList()
        songs = emptyList()
        playlist = null
        shelf = CloudShelf.Playlists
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
                if (!invalidateIfDenied(e)) error = e.message
            } finally {
                if (isActive) fetching = false
            }
        }
    }

    override fun logout() {
        if (busy) return
        cancel()
        signingOut = true
        authorizationDenied = false
        disconnected = false
        forget()
        busy = true
        prompt = null
        error = null
        viewModelScope.launch {
            try {
                runCatching { WrapperLiteRuntime.stopEngine() }
                val wiped = runCatching { WrapperLiteRuntime.wipe(engineDir.absolutePath) }.getOrDefault(false)
                if (wiped) {
                    // wipe 会异步终止 :engine 进程以清除内存中的旧账号；等它退出后再重新探测。
                    val deadline = System.nanoTime() + 2_000_000_000L
                    delay(900)
                    while (System.nanoTime() < deadline) {
                        if (runCatching { WrapperLiteRuntime.probe() }.getOrDefault(false)) break
                        delay(250)
                    }
                }
                checked = true
                canClear = !wiped
                if (!wiped) error = "已退出当前会话，但未能清除本机引擎数据"
            } finally {
                signingOut = false
                operation = 0
                prompt = null
                WrapperLiteRuntime.onAnswerRejected = null
                busy = false
            }
        }
    }

    override fun onCleared() {
        removeLossObserver()
        cancel()
        forget()
        prompt = null
        WrapperLiteRuntime.onAnswerRejected = null
        super.onCleared()
    }
}
