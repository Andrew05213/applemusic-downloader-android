package dev.amdl.mobile

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import java.io.IOException
import java.util.UUID

/** A single export inside the user's SAF grant. AudioExports serializes writers. */
internal class ExportTree(private val resolver: ContentResolver, private val tree: Uri) {
    private data class Entry(val id: String, val name: String, val mime: String, val flags: Int) {
        val directory get() = mime == Document.MIME_TYPE_DIR
    }

    private fun uri(id: String) = DocumentsContract.buildDocumentUriUsingTree(tree, id)

    private fun children(id: String): List<Entry> {
        val query = DocumentsContract.buildChildDocumentsUriUsingTree(tree, id)
        val columns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE, Document.COLUMN_FLAGS)
        return resolver.query(query, columns, null, null, null)?.use { rows ->
            val items = mutableListOf<Entry>()
            while (rows.moveToNext()) {
                items.add(Entry(rows.getString(0), rows.getString(1), rows.getString(2), rows.getInt(3)))
            }
            if (rows.extras.getBoolean(DocumentsContract.EXTRA_LOADING)) throw TransferError("目录尚未载入，请稍后重试")
            items
        } ?: throw IOException()
    }

    private fun create(parent: String, mime: String, name: String, previous: List<Entry>): Uri {
        val result = DocumentsContract.createDocument(resolver, uri(parent), mime, name) ?: throw IOException()
        val id = DocumentsContract.getDocumentId(result)
        if (id == parent || previous.any { it.id == id }) throw TransferError("目录返回已有文件，已停止写入")
        return result
    }

    fun save(output: ExportFile, policy: ConflictPolicy, write: (ExportFile, Uri) -> Unit): ExportResult {
        var parent = DocumentsContract.getTreeDocumentId(tree)
        var entries = children(parent)
        if (output.folder.isNotEmpty()) {
            val found = entries.filter { it.name.equals(output.folder, true) }
            parent = when {
                found.isEmpty() -> DocumentsContract.getDocumentId(
                    create(parent, Document.MIME_TYPE_DIR, output.folder, entries))
                found.size == 1 && found.single().directory -> found.single().id
                else -> throw TransferError("子文件夹同名冲突，请修改文件夹模板")
            }
            entries = children(parent)
        }

        val path = if (output.folder.isEmpty()) "" else output.folder + "/"
        val matches = entries.filter { it.name.equals(output.name, true) }
        var name = output.name
        if (matches.isNotEmpty()) when (policy) {
            ConflictPolicy.SKIP -> return ExportResult("已跳过 · $path$name")
            ConflictPolicy.REPORT -> return ExportResult("同名冲突 · $path$name", true)
            ConflictPolicy.NUMBER -> {
                val names = entries.mapTo(hashSetOf()) { it.name.lowercase() }
                var index = 2
                while (name.lowercase() in names) {
                    name = output.name.substringBeforeLast('.') + " (" + index++ + ")." + output.name.substringAfterLast('.')
                }
            }
            ConflictPolicy.REPLACE -> {
                val old = matches.singleOrNull() ?: throw TransferError("存在多个同名项，无法安全覆盖")
                return replace(parent, entries, old, output, path, write)
            }
        }
        val target = create(parent, output.mime, name, entries)
        try {
            write(output, target)
        } catch (e: Exception) {
            runCatching { DocumentsContract.deleteDocument(resolver, target) }
            throw e
        }
        return ExportResult("已导出 · $path$name")
    }

    private fun rename(file: Uri, name: String) =
        DocumentsContract.renameDocument(resolver, file, name) ?: throw IOException()

    // SAF has no atomic replace. Stage and verify the new file first, then keep
    // the original under a recovery name until the final rename is confirmed.
    private fun replace(parent: String, entries: List<Entry>, old: Entry, output: ExportFile,
        path: String, write: (ExportFile, Uri) -> Unit): ExportResult {
        if (old.directory || !old.mime.startsWith("audio/") ||
            old.flags and Document.FLAG_SUPPORTS_RENAME == 0 ||
            old.flags and Document.FLAG_SUPPORTS_DELETE == 0) {
            throw TransferError("此同名项不支持安全覆盖，请选择自动编号")
        }
        val suffix = UUID.randomUUID().toString() + "." + old.name.substringAfterLast('.')
        val backupName = "AMDL-backup-$suffix"
        val staged = create(parent, output.mime, "AMDL-new-$suffix", entries)
        var temporary: Uri? = staged
        try {
            write(output, staged)
            // A successful close alone does not prove that a provider kept all bytes.
            output.file.inputStream().use { expected ->
                checkNotNull(resolver.openInputStream(staged)).use { actual ->
                    val a = ByteArray(65536)
                    val b = ByteArray(a.size)
                    while (true) {
                        val n = expected.read(a)
                        if (n < 0) break
                        var offset = 0
                        while (offset < n) {
                            val count = actual.read(b, offset, n - offset)
                            check(count > 0)
                            offset += count
                        }
                        check(a.contentEquals(b))
                    }
                    check(actual.read() == -1)
                }
            }
            val stagedId = DocumentsContract.getDocumentId(staged)
            val snapshot = children(parent)
            check(snapshot.single { it.name.equals(old.name, true) }.id == old.id)
            check(snapshot.single { it.id == stagedId }.flags and Document.FLAG_SUPPORTS_RENAME != 0)
            val backup = rename(uri(old.id), backupName)
            try {
                temporary = rename(staged, old.name)
                val placed = DocumentsContract.getDocumentId(temporary)
                check(children(parent).single { it.id == placed }.name == old.name)
                temporary = null
            } catch (e: Exception) {
                val restored = runCatching {
                    val original = rename(backup, old.name)
                    children(parent).single { it.id == DocumentsContract.getDocumentId(original) }.name == old.name
                }.getOrDefault(false)
                throw TransferError(if (restored) "覆盖失败，原文件已恢复" else "覆盖中断，请检查 $path$backupName")
            }
            if (!runCatching { DocumentsContract.deleteDocument(resolver, backup) }.getOrDefault(false)) {
                return ExportResult("已覆盖，旧文件保留在 $path$backupName")
            }
            return ExportResult("已覆盖 · $path${old.name}")
        } finally {
            temporary?.let { file -> runCatching { DocumentsContract.deleteDocument(resolver, file) } }
        }
    }
}
