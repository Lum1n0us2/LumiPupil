package xyz.quaver.pupil.util.downloader

import android.content.Context
import android.os.Build
import androidx.annotation.ChecksSdkIntAtLeast
import java.io.File
import java.io.IOException
import java.nio.file.Files
import xyz.quaver.io.FileX
import xyz.quaver.io.util.getChild
import xyz.quaver.io.util.readText
import xyz.quaver.pupil.hitomi.displayTitle
import xyz.quaver.pupil.hitomi.json
import xyz.quaver.pupil.services.DownloadService

internal data class CacheUsage(val galleryID: Int, val bytes: Long)

// Android before Oreo lacks NIO. Desktop JVMs have NIO and report SDK 0 in tests.
@ChecksSdkIntAtLeast(api = 26)
internal fun supportsNio() = Build.VERSION.SDK_INT >= 26 || Build.VERSION.SDK_INT == 0

private fun File.isLocalDirectory(): Boolean {
    if (!isDirectory) return false
    return if (supportsNio()) !Files.isSymbolicLink(toPath())
    else canonicalFile == File(parentFile!!.canonicalFile, name)
}

// The reader stores images, spreads and metadata as direct children. The download
// directory is separate, even for a gallery unpacked into the cache from a ZIP.
internal fun imageCacheUsage(cacheDir: File): List<CacheUsage> {
    val root = File(cacheDir, "imageCache")
    if (!root.exists()) return emptyList()
    if (!root.isLocalDirectory()) throw IOException("Invalid image cache")
    val folders = root.listFiles() ?: throw IOException("Unreadable image cache")
    return folders.mapNotNull { folder ->
        val id = folder.name.toIntOrNull() ?: return@mapNotNull null
        if (id <= 0 || id.toString() != folder.name || !folder.isLocalDirectory()) return@mapNotNull null
        val files = folder.listFiles() ?: return@mapNotNull null
        val bytes = files.sumOf { if (it.isFile) it.length() else 0L }
        if (bytes > 0) CacheUsage(id, bytes) else null
    }.sortedByDescending { it.bytes }
}

internal fun deleteCachedFiles(cacheDir: File, galleryID: Int): Boolean {
    if (galleryID <= 0) return false
    val root = File(cacheDir, "imageCache")
    val folder = File(root, galleryID.toString())
    if (!folder.exists()) return true
    if (!root.isLocalDirectory() || !folder.isLocalDirectory()) return false
    val files = folder.listFiles() ?: return false
    if (files.any { !it.isFile }) return false
    for (file in files) if (!file.delete() && file.exists()) return false
    return folder.delete() || !folder.exists()
}

private fun Metadata.titleFor(id: Int) =
    galleryInfo?.takeIf { it.id.toIntOrNull() == id }?.displayTitle?.takeIf { it.isNotBlank() }
        ?: galleryBlock?.takeIf { it.id == id }?.displayTitle?.takeIf { it.isNotBlank() }

internal fun FileX.archivedMetadata(): Metadata? = runCatching {
    readArchiveEntry(this, ".metadata")?.let { decodeMetadata(it.decodeToString()) }
}.getOrNull()

// Reading a title must neither fetch the work nor create a new cache directory.
internal fun cachedTitle(context: Context, galleryID: Int): String? = runCatching {
    Cache.instances[galleryID]?.metadata?.titleFor(galleryID)?.let { return it }
    val local = File(context.cacheDir, "imageCache/$galleryID/.metadata")
    val serialized = if (local.isFile) local.readText() else {
        val manager = DownloadManager.getInstance(context.applicationContext)
        manager.getDownloadFolder(galleryID)?.getChild(".metadata")?.takeIf { it.isFile }?.readText()
            ?: return manager.getDownloadArchive(galleryID)?.archivedMetadata()?.titleFor(galleryID)
    }
    json.decodeFromString<Metadata>(serialized).titleFor(galleryID)
}.getOrNull()

internal fun cacheInUse(context: Context, galleryID: Int, verifyContents: Boolean = false): Boolean =
    Downloads.reading == galleryID || DownloadService.isDownloading(galleryID) ||
        DownloadManager.getInstance(context.applicationContext).hasPendingSaveAnywhere(galleryID) ||
        Cache.hasPendingSave(context, galleryID, verifyContents)

// A save can start after the confirmation dialog opens. Check again under the
// same lock the service uses to start work for this gallery.
internal fun clearIdleCache(context: Context, galleryID: Int): Boolean = runCatching {
    DownloadService.tryWhileIdle(galleryID) {
        if (cacheInUse(context, galleryID, verifyContents = true) || Downloads.reading == galleryID) return@tryWhileIdle false
        if (!Cache.delete(context, galleryID)) return@tryWhileIdle false
        if (!DownloadManager.getInstance(context).isSaved(galleryID)) Downloads.forget(galleryID)
        true
    }
}.getOrDefault(false)
