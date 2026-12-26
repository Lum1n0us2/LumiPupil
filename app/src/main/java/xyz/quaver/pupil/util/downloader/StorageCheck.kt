package xyz.quaver.pupil.util.downloader

import android.content.Context
import android.os.Environment
import android.provider.DocumentsContract
import android.system.Os
import java.io.File
import java.io.IOException
import xyz.quaver.io.FileX
import xyz.quaver.io.RawFileX
import xyz.quaver.pupil.hitomi.GalleryFiles

internal data class DiskSpace(val available: Long, val device: Long? = null)
internal class SpaceShortage(val required: Long, val available: Long, val packing: Boolean) :
    IOException("Insufficient storage ($available of $required bytes)")

// Reclaimable cache can contain the very pages being saved. Count only space available now.
@android.annotation.SuppressLint("UsableSpace")
private fun Context.diskSpace(directory: File): DiskSpace? {
    if (!directory.isDirectory) return null
    val device = runCatching {
        // Emulated primary storage and internal cache share capacity despite distinct FUSE device IDs.
        val backing = if (Environment.isExternalStorageEmulated() &&
            directory.canonicalFile.startsWith(Environment.getExternalStorageDirectory().canonicalFile))
            cacheDir else directory
        Os.stat(backing.absolutePath).st_dev
    }.getOrNull()
    return DiskSpace(directory.usableSpace, device)
}

// A cloud document provider need not report a quota. Never use the phone's
// free space as the free space of a different provider.
internal fun Context.spaceAt(directory: FileX): DiskSpace? = runCatching {
    if (directory is RawFileX) return@runCatching diskSpace(directory)
    val uri = directory.uri
    val tree = DocumentsContract.getTreeDocumentId(uri)
    if (uri.authority == "com.android.externalstorage.documents") {
        val volume = tree.substringBefore(':')
        val dir = if (volume.equals("primary", true)) getExternalFilesDir(null)
            else getExternalFilesDirs(null).filterNotNull().firstOrNull { file ->
                file.absolutePath.split('/').any { it.equals(volume, true) }
            }
        dir?.let { diskSpace(it) }?.let { return@runCatching it }
    }
    val roots = DocumentsContract.buildRootsUri(uri.authority ?: return@runCatching null)
    val projection = arrayOf(DocumentsContract.Root.COLUMN_DOCUMENT_ID, DocumentsContract.Root.COLUMN_AVAILABLE_BYTES)
    contentResolver.query(roots, projection, null, null, null)?.use { cursor ->
        while (cursor.moveToNext()) {
            val root = cursor.getString(0) ?: continue
            if (cursor.isNull(1) || root.isEmpty()) continue
            if (root == tree || tree.startsWith("$root/") || (root.endsWith(":") && tree.startsWith(root))) {
                val bytes = cursor.getLong(1)
                if (bytes >= 0L) return@runCatching DiskSpace(bytes)
            }
        }
    }
    null
}.getOrNull()

// The gallery lists dimensions, not encoded lengths. Reuse measured bytes per
// pixel where possible. Before packing we replace the estimate with actual sizes.
internal fun estimatedPageBytes(file: GalleryFiles, ratio: Double = 0.32): Long {
    val pixels = file.width.toLong().coerceAtLeast(1) * file.height.coerceAtLeast(1)
    return (pixels * ratio.coerceIn(0.03, 2.0)).toLong().coerceIn(96L * 1024, 32L * 1024 * 1024)
}

internal fun zipSpace(bytes: Long, files: Int): Long =
    bytes + (bytes / 1000) + files * 256L + 65536L

internal fun checkSpace(space: DiskSpace?, bytes: Long, packing: Boolean = false) {
    if (space != null && bytes > 0 && bytes > space.available)
        throw SpaceShortage(bytes, space.available, packing)
}

internal fun checkDownloadSpace(
    staging: DiskSpace?, destination: DiskSpace?, missing: Long, zip: Long = 0,
) {
    if (zip <= 0) {
        checkSpace(destination, missing)
        return
    }
    checkSpace(staging, missing)
    val shared = staging?.device != null && staging.device == destination?.device
    checkSpace(destination, if (shared) missing + zip else zip, packing = true)
}

internal fun Cache.checkBeforeDownload(files: List<GalleryFiles>, present: Set<Int>, archive: Boolean) {
    val missing = files.indices.filterNot { it in present }
    if (missing.isEmpty()) return
    val manager = DownloadManager.getInstance(this)
    val destination = spaceAt(manager.downloadFolder)
    val known = present.filter { it in files.indices }
    val bytes = known.sumOf { getImage(it)?.length() ?: 0L }
    val pixels = known.sumOf { files[it].width.toLong() * files[it].height }
    val ratio = if (pixels > 0 && bytes > 0) bytes.toDouble() / pixels else 0.32
    val estimate = missing.sumOf { estimatedPageBytes(files[it], ratio) }
    val zip = if (archive) zipSpace(bytes + estimate, files.size + 1) else 0L
    checkDownloadSpace(if (archive) spaceAt(cacheFolder) else null, destination, estimate, zip)
}
