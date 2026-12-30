package dev.amdl.mobile

import android.app.Activity
import android.os.SystemClock
import dev.amdl.wrapper.AccountProvider
import dev.amdl.wrapper.ActivityAuthorizer
import java.io.ByteArrayInputStream
import java.io.DataInputStream

class AuthButton(val id: Long, val label: String, val role: Int, val enabled: Boolean)
class AuthField(val id: Long, val type: Int, val label: String, val required: Boolean,
                val min: Int, val max: Int, val digits: Boolean)
class Prompt(val attempt: Long, val request: Long, val kind: Int, val title: String, val message: String,
             val deadline: Long, val buttons: List<AuthButton>, val fields: List<AuthField>)

internal enum class Membership { Unknown, Active, Inactive }
internal class SessionResult(val status: Int, val membership: Membership = Membership.Unknown,
                             val client: CloudLibrary? = null)

internal object WrapperNative {
    private val linked = try { System.loadLibrary("amdl_account"); true } catch (_: UnsatisfiedLinkError) { false }
    private external fun available(): Boolean
    private external fun execute(owner: Long, action: Int, path: String): ByteArray
    private external fun poll(owner: Long): ByteArray?
    private external fun answer(owner: Long, attempt: Long, request: Long, button: Long, ids: LongArray, values: Array<ByteArray>): Int
    external fun cancel(owner: Long)
    val ready: Boolean get() = linked && available()

    // Process-scoped registration. The SDK authorizer holds only a weak Activity reference.
    // Recreating the screen must not release native state during an authorization flight.
    private var provider: AccountProvider? = null
    private var ui: ActivityAuthorizer? = null
    val providerBound get() = provider != null
    val canRestore get() = providerBound && BuildConfig.TOKEN_SERVICE_URL.isNotEmpty()
    val canLogin get() = canRestore && ui != null

    fun attach(activity: Activity) {
        if (BuildConfig.M3_FIXTURE || !ready) return
        if (providerBound) {
            ui?.attach(activity)
            return
        }
        val authorizer = try { musicKitUi(activity) }
            catch (_: LinkageError) { null }
            catch (_: RuntimeException) { null }
        val tokens = BuildConfig.TOKEN_SERVICE_URL.takeIf { it.isNotEmpty() }?.let { url ->
            val service = DeveloperTokenService(url)
            AccountProvider.DeveloperTokens { service.fetch() }
        }
        try {
            val instance = AccountProvider(activity.applicationContext, tokens, authorizer, null)
            if (instance.bind()) {
                provider = instance
                ui = authorizer
            }
        } catch (_: LinkageError) {
            // Missing native entry points must not prevent playback or local library use.
        }
    }

    private fun DataInputStream.text(limit: Int): String {
        val n = readInt()
        require(n in 0..limit && n <= available())
        val bytes = ByteArray(n)
        return try { readFully(bytes); bytes.decodeToString(throwOnInvalidSequence = true) }
        finally { bytes.fill(0) }
    }

    private fun <T> ByteArray.decode(block: DataInputStream.() -> T): T = try {
        DataInputStream(ByteArrayInputStream(this)).use { data ->
            data.block().also { require(data.available() == 0) }
        }
    } finally { fill(0) }

    fun run(owner: Long, action: Int, path: String, factory: (String, String) -> CloudLibrary): SessionResult =
        execute(owner, action, path).decode {
            val status = readInt()
            if (status != 1) SessionResult(status)
            else {
                val membership = Membership.entries.getOrElse(readInt()) { Membership.Unknown }
                SessionResult(status, membership, factory(text(16384), text(16384)))
            }
        }

    fun pending(owner: Long): Prompt? = poll(owner)?.decode {
        require(readInt() == 1)
        val attempt = readLong()
        val request = readLong()
        val kind = readInt()
        val deadline = SystemClock.elapsedRealtime() + readInt().also { require(it in 1..300000) }
        val title = text(1024)
        val message = text(8192)
        val buttons = List(readInt().also { require(it in 0..16) }) {
            AuthButton(readLong(), text(512), readInt(), readInt() != 0)
        }
        val fields = List(readInt().also { require(it in 0..16) }) {
            AuthField(readLong(), readInt(), text(512), readInt() != 0, readInt(), readInt(), readInt() != 0)
        }
        Prompt(attempt, request, kind, title, message, deadline, buttons, fields)
    }

    fun submit(owner: Long, prompt: Prompt, button: Long, values: Map<Long, String>): Int {
        val entries = values.entries.toList()
        val raw = Array(entries.size) { entries[it].value.encodeToByteArray() }
        return try {
            answer(owner, prompt.attempt, prompt.request, button, LongArray(raw.size) { entries[it].key }, raw)
        } finally { raw.forEach { it.fill(0) } }
    }
}
