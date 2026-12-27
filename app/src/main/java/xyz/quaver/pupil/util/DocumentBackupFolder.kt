package xyz.quaver.pupil.util

import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import androidx.core.net.toUri
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

private const val GRANT = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
private const val PREFIX = "LumiPupil-auto-"

private fun ContentResolver.queryDocument(uri: Uri, fields: Array<String>) =
    if (Build.VERSION.SDK_INT >= 26) query(uri, fields, Bundle.EMPTY, null)
    else query(uri, fields, null, null, null)

internal fun ContentResolver.selectBackupFolder(uri: Uri): String {
    require(uri.scheme == ContentResolver.SCHEME_CONTENT)
    val directory = DocumentsContract.buildDocumentUriUsingTree(uri, DocumentsContract.getTreeDocumentId(uri))
    val fields = arrayOf(Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE, Document.COLUMN_FLAGS)
    val label = checkNotNull(queryDocument(directory, fields)).use { row ->
        check(row.moveToFirst() && row.getString(1) == Document.MIME_TYPE_DIR)
        check(row.getInt(2) and Document.FLAG_DIR_SUPPORTS_CREATE != 0)
        row.getString(0)?.takeIf { it.isNotBlank() } ?: DocumentsContract.getTreeDocumentId(uri)
    }
    takePersistableUriPermission(uri, GRANT)
    return label
}

private fun ByteArray.digestText() = joinToString("") { "%02x".format(Locale.ROOT, it) }

internal fun InputStream.matchesBackup(file: BackupFile): Boolean {
    val hash = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
    var remaining = file.size
    while (remaining > 0) {
        val count = read(buffer, 0, minOf(remaining, buffer.size))
        if (count <= 0) return false
        hash.update(buffer, 0, count)
        remaining -= count
    }
    return read() == -1 && hash.digest().digestText() == file.digest
}

internal fun backupRecord(id: String, name: String, bytes: ByteArray, time: Long) =
    BackupFile(id, name, bytes.size, MessageDigest.getInstance("SHA-256").digest(bytes).digestText(), time)

internal class DocumentBackupFolder(
    private val resolver: ContentResolver,
    folder: String,
) : BackupFolder {
    private val tree = folder.toUri()
    private fun document(id: String) = DocumentsContract.buildDocumentUriUsingTree(tree, id)

    private fun details(uri: Uri): Pair<String, Int>? {
        val fields = arrayOf(Document.COLUMN_DISPLAY_NAME, Document.COLUMN_FLAGS)
        return checkNotNull(resolver.queryDocument(uri, fields)).use { row ->
            if (row.moveToFirst()) row.getString(0) to row.getInt(1) else null
        }
    }

    override fun save(bytes: ByteArray): BackupFile {
        val now = System.currentTimeMillis()
        val date = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(Date(now))
        val stem = PREFIX + date + "-" + UUID.randomUUID().toString().take(12)
        val parent = document(DocumentsContract.getTreeDocumentId(tree))
        fun create(name: String) = checkNotNull(
            DocumentsContract.createDocument(resolver, parent, "application/json", name),
        )
        // A provider that supports rename only exposes the finished name after
        // verification. Other providers get a new file, never an existing target.
        var target = create("$stem.partial.json")
        var complete = false
        try {
            val rename = checkNotNull(details(target)).second and Document.FLAG_SUPPORTS_RENAME != 0
            if (!rename) {
                check(DocumentsContract.deleteDocument(resolver, target))
                target = create("$stem.json")
            }
            checkNotNull(resolver.openOutputStream(target, "wt")).use { it.write(bytes) }
            val record = backupRecord(DocumentsContract.getDocumentId(target), "$stem.json", bytes, now)
            check(checkNotNull(resolver.openInputStream(target)).use { it.matchesBackup(record) })
            if (rename) {
                target = checkNotNull(DocumentsContract.renameDocument(resolver, target, record.name))
            }
            val saved = record.copy(
                id = DocumentsContract.getDocumentId(target),
                name = checkNotNull(details(target)).first,
            )
            check(saved.name.startsWith(PREFIX))
            if (rename) check(unchanged(saved))
            complete = true
            return saved
        } finally {
            if (!complete) runCatching { DocumentsContract.deleteDocument(resolver, target) }
        }
    }

    override fun unchanged(file: BackupFile): Boolean {
        if (!file.name.startsWith(PREFIX)) return false
        val uri = document(file.id)
        return try {
            if (details(uri)?.first != file.name) return false
            checkNotNull(resolver.openInputStream(uri)).use { it.matchesBackup(file) }
        } catch (_: FileNotFoundException) {
            false
        }
    }

    // A provider can keep a document ID valid after the user moves its file
    // into a subfolder. Never infer ownership from a matching filename alone.
    private fun directChild(file: BackupFile): Boolean {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val fields = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME)
        checkNotNull(resolver.queryDocument(children, fields)).use { rows ->
            val id = rows.getColumnIndexOrThrow(Document.COLUMN_DOCUMENT_ID)
            val name = rows.getColumnIndexOrThrow(Document.COLUMN_DISPLAY_NAME)
            while (rows.moveToNext()) {
                if (rows.getString(id) == file.id) return rows.getString(name) == file.name
            }
            if (rows.extras.getBoolean(DocumentsContract.EXTRA_LOADING) ||
                rows.extras.containsKey(DocumentsContract.EXTRA_ERROR)) throw IOException("Incomplete folder listing")
            return false
        }
    }

    override fun remove(file: BackupFile): Boolean {
        if (!directChild(file) || !unchanged(file)) return true
        return DocumentsContract.deleteDocument(resolver, document(file.id))
    }
}
