package xyz.quaver.pupil.util.downloader

import android.graphics.BitmapFactory
import java.io.IOException
import xyz.quaver.io.FileX
import xyz.quaver.io.util.getChild
import xyz.quaver.io.util.inputStream

internal fun defaultPageName(index: Int, count: Int, extension: String = "webp"): String =
    index.toString().padStart((count - 1).toString().length, '0') + "." + extension

// A page can land before either metadata copy has its name. Only consider
// the app's numbered output in this work, never an arbitrary neighboring file.
internal fun Metadata.recoverInterruptedPages(
    folder: FileX,
    id: Int,
    check: () -> Unit,
): Boolean {
    val pages = imageList ?: return false
    val info = galleryInfo ?: return false
    if (!belongsTo(id) || info.files.size != pages.size || null !in pages) return false
    val available = folder.list()?.toMutableSet() ?: return false
    available.removeAll(pages.filterNotNull().toSet())
    if (available.isEmpty()) return false
    var changed = false
    for ((index, name) in pages.withIndex()) {
        if (name != null) continue
        check()
        val page = info.files[index]
        val expected = pageChecksums[index]
        val candidates = mutableSetOf(defaultPageName(index, pages.size))
        // Older downloads may have used the original image's extension.
        val ext = page.name.substringAfterLast('.', "").lowercase()
        if (ext in originalImageExtensions) candidates.add(defaultPageName(index, pages.size, ext))
        val candidate = candidates.singleOrNull { it in available } ?: continue
        val file = folder.getChild(candidate)
        if (!file.isFile) continue
        val digest = try {
            val verified = file.inspect(expected, check) ?: continue
            // Without a previously committed checksum, require a decodable
            // image of the expected dimensions, not just the expected name.
            if (expected == null) {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                file.inputStream()?.use { BitmapFactory.decodeStream(it, null, bounds) }
                if (bounds.outWidth != page.width || bounds.outHeight != page.height) continue
            }
            verified
        } catch (_: IOException) {
            continue
        }
        pages[index] = candidate
        pageChecksums[index] = digest.crc
        changed = true
    }
    return changed
}

private val originalImageExtensions = setOf("jpg", "jpeg", "png", "gif", "avif")

// A truncated, unrelated or ambiguous file must not block a new download.
// Extra leading zeros keep the name numeric for legacy readers and ZIPs.
internal fun FileX.unoccupiedPageName(preferred: String, claimed: Collection<String?>): String {
    var name = preferred
    repeat(32) {
        if (name !in claimed && !getChild(name).exists()) return name
        name = "0$name"
    }
    throw InvalidDownload()
}
