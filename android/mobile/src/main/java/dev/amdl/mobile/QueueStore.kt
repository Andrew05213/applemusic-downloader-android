package dev.amdl.mobile

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import okhttp3.HttpUrl
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal const val QUEUE_LIMIT = 500
internal fun uuid(name: String) = runCatching { UUID.fromString(name).toString() == name }.getOrDefault(false)

internal class DirectTask(val id: String, val url: HttpUrl, val failure: String? = null, val paused: Boolean = false,
                          val batch: BatchTrack? = null) {
    val title = batch?.label?.title ?: url.pathSegments.last().substringBeforeLast('.').take(100).ifBlank { "下载的音乐" }

    // Keep identity equality: a cancelled transfer cannot publish after a quick resume.
    fun withStatus(paused: Boolean = false, failure: String? = null) = DirectTask(id, url, failure, paused, batch)
}

// Signed URLs can contain private query parameters. Encrypt the entire snapshot, including filenames.
internal class QueueStore(file: File) {
    private val snapshot = AtomicFile(file)
    private val key by lazy {
        val alias = "amdl.direct.queue.v1"
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        store.getKey(alias, null) as? SecretKey ?: KeyGenerator.getInstance("AES", "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).build())
            generateKey()
        }
    }

    fun read(): List<DirectTask> {
        val bytes = try { snapshot.readFully() } catch (_: FileNotFoundException) { return emptyList() }
        if (bytes.isEmpty()) return emptyList()
        require(bytes.size >= 28)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, bytes, 0, 12))
        val rows = JSONArray(String(cipher.doFinal(bytes, 12, bytes.size - 12), Charsets.UTF_8))
        require(rows.length() <= QUEUE_LIMIT)
        return List(rows.length()) { i ->
            val row = rows.getJSONObject(i)
            val id = row.getString("id")
            require(uuid(id))
            DirectTask(id, requireNotNull(audioLink(row.getString("url"))),
                row.optString("failure").takeIf { it.isNotEmpty() }, row.optBoolean("paused"),
                row.optJSONObject("batch")?.let { BatchTrack.decode(it) })
        }
    }

    fun write(tasks: List<DirectTask>) {
        if (tasks.isEmpty()) {
            snapshot.delete()
            check(!snapshot.baseFile.exists())
            return
        }
        val rows = JSONArray()
        tasks.forEach {
            rows.put(JSONObject().put("id", it.id).put("url", it.url.toString()).put("failure", it.failure).put("paused", it.paused)
                .put("batch", it.batch?.encode()))
        }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val encrypted = cipher.doFinal(rows.toString().toByteArray())
        check(cipher.iv.size == 12)
        val output = snapshot.startWrite()
        try {
            output.write(cipher.iv)
            output.write(encrypted)
            snapshot.finishWrite(output)
        } catch (e: Exception) {
            snapshot.failWrite(output)
            throw e
        }
    }
}
