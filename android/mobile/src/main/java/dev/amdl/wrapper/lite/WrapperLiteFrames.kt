package dev.amdl.wrapper.lite

import android.os.SystemClock
import dev.amdl.mobile.AuthButton
import dev.amdl.mobile.AuthField
import dev.amdl.mobile.Membership
import dev.amdl.mobile.Prompt
import java.io.ByteArrayInputStream
import java.io.DataInputStream

internal data class LiteLogin(
    val status: Int,
    val membership: Membership = Membership.Unknown,
    val developer: String? = null,
    val user: String? = null
)

internal object WrapperLiteFrames {
    fun firstStatus(frame: ByteArray): Int {
        if (frame.size < 4) return 4
        val value = ((frame[0].toInt() and 0xff) shl 24) or
            ((frame[1].toInt() and 0xff) shl 16) or
            ((frame[2].toInt() and 0xff) shl 8) or (frame[3].toInt() and 0xff)
        frame.fill(0)
        return value
    }

    fun decodeLogin(frame: ByteArray): LiteLogin = try {
        DataInputStream(ByteArrayInputStream(frame)).use { data ->
            val status = data.readInt()
            if (status != 1) {
                require(data.available() == 0)
                LiteLogin(status)
            } else {
                val membership = Membership.entries.getOrElse(data.readInt()) { Membership.Unknown }
                val developer = data.text(16384)
                val user = data.text(16384)
                require(data.available() == 0 && developer.isNotEmpty() && user.isNotEmpty())
                LiteLogin(status, membership, developer, user)
            }
        }
    } finally {
        frame.fill(0)
    }

    fun decodePrompt(frame: ByteArray): Prompt? = try {
        DataInputStream(ByteArrayInputStream(frame)).use { data ->
            if (data.readInt() != 1) null else {
                val attempt = data.readLong()
                val request = data.readLong()
                val kind = data.readInt()
                val deadline = SystemClock.elapsedRealtime() + data.readInt().also { require(it in 1..300000) }
                val title = data.text(1024)
                val message = data.text(8192)
                val buttons = List(data.readInt().also { require(it in 0..16) }) {
                    AuthButton(data.readLong(), data.text(512), data.readInt(), data.readInt() != 0)
                }
                val fields = List(data.readInt().also { require(it in 0..16) }) {
                    AuthField(data.readLong(), data.readInt(), data.text(512), data.readInt() != 0,
                        data.readInt(), data.readInt(), data.readInt() != 0)
                }
                require(data.available() == 0)
                Prompt(attempt, request, kind, title, message, deadline, buttons, fields)
            }
        }
    } catch (_: RuntimeException) {
        null
    } finally {
        frame.fill(0)
    }

    private fun DataInputStream.text(limit: Int): String {
        val n = readInt()
        require(n in 0..limit && n <= available())
        val bytes = ByteArray(n)
        return try {
            readFully(bytes)
            bytes.decodeToString(throwOnInvalidSequence = true)
        } finally {
            bytes.fill(0)
        }
    }
}
