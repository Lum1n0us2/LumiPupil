package xyz.quaver.pupil.util.downloader

import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.security.MessageDigest
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import xyz.quaver.pupil.util.downloadNameKey
import xyz.quaver.pupil.util.isSafeDownloadName

internal const val TRASH_DAYS = 30
internal const val TRASH_RETENTION_MS = TRASH_DAYS * 24L * 60 * 60 * 1000

@Serializable
internal data class TrashedDownload(
    val root: String,
    val id: Int,
    val name: String,
    val title: String,
    val removedAt: Long,
    val stamp: String,
    val pending: PendingDownload? = null,
) {
    val expiresAt get() = removedAt + TRASH_RETENTION_MS

    fun isValidFor(folder: String) = root == folder && id > 0 && isSafeDownloadName(name) &&
        removedAt in 1..Long.MAX_VALUE - TRASH_RETENTION_MS && stamp.isNotEmpty()

    fun conflictsWith(active: Map<Int, String>) =
        id in active || active.values.any { it.downloadNameKey() == name.downloadNameKey() }
}

internal fun String.trashDigest(): String =
    MessageDigest.getInstance("SHA-256").digest(encodeToByteArray()).joinToString("") { "%02x".format(it) }

// Keep the receipts in private storage. A file on a removable drive must never
// be able to authorize deleting another file. All access is under the manager lock.
internal class TrashLedger(directory: File, private val root: String) {
    private val file = File(directory, "trash/${root.trashDigest()}.json")

    fun read(): List<TrashedDownload> {
        val bytes = try {
            file.readBytes()
        } catch (missing: FileNotFoundException) {
            if (file.exists()) throw missing
            return emptyList()
        }
        val entries = Json.decodeFromString<List<TrashedDownload>>(bytes.decodeToString())
        if (entries.any { !it.isValidFor(root) } ||
            entries.distinctBy { it.name.downloadNameKey() }.size != entries.size)
            throw IOException("Invalid trash records")
        return entries
    }

    fun save(entries: List<TrashedDownload>) {
        val bytes = Json.encodeToString(entries).encodeToByteArray()
        val parent = checkNotNull(file.parentFile)
        if (!parent.isDirectory && !parent.mkdirs() && !parent.isDirectory) throw IOException("Cannot create trash ledger")
        val temp = File.createTempFile("receipt-", ".tmp", parent)
        try {
            temp.outputStream().use { stream ->
                stream.write(bytes)
                stream.fd.sync()
            }
            temp.publishTo(file)
        } finally {
            temp.delete()
        }
        if (!file.readBytes().contentEquals(bytes)) throw IOException("Failed to save trash records")
    }
}
