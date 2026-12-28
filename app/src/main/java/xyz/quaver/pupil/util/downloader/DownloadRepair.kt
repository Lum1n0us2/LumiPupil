package xyz.quaver.pupil.util.downloader

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import xyz.quaver.io.FileX
import xyz.quaver.io.RawFileX
import xyz.quaver.io.util.getChild
import xyz.quaver.io.util.inputStream
import xyz.quaver.io.util.outputStream
import xyz.quaver.pupil.hitomi.GalleryFiles
import xyz.quaver.pupil.hitomi.getGalleryInfo
import xyz.quaver.pupil.hitomi.hitomiClient

private fun ZipFile.record(check: () -> Unit): Metadata {
    val entry = getEntry(".metadata") ?: throw InvalidDownload()
    if (entry.size !in 1L..MAX_METADATA_BYTES.toLong()) throw InvalidDownload()
    val output = ByteArrayOutputStream()
    getInputStream(entry).use { it.copyChecked(entry, output, ByteArray(8192), check) }
    return decodeMetadata(output.toByteArray().decodeToString()) ?: throw InvalidDownload()
}

internal fun ZipFile.inspect(name: String, sum: Long?, check: () -> Unit): PageDigest? {
    val entry = getEntry(name) ?: return null
    if (entry.size <= 0L || entry.crc < 0) return null
    return try {
        inspectPage(entry.size, sum, check) { getInputStream(entry) }?.takeIf { it.crc == entry.crc }
    } catch (_: IOException) {
        // A damaged compressed entry must not discard readable neighbors.
        null
    }
}

internal fun Metadata.validatePages(id: Int): MutableList<String?> {
    val pages = imageList ?: throw InvalidDownload()
    if (!belongsTo(id) || pages.isEmpty() || (galleryInfo != null && galleryInfo?.files?.size != pages.size))
        throw InvalidDownload()
    val seen = hashSetOf<String>()
    for (name in pages.filterNotNull()) {
        if (!imageName.matches(name) || !seen.add(name)) throw InvalidDownload()
    }
    return pages
}

internal fun ZipFile.checkedRecord(id: Int, check: () -> Unit): Metadata {
    val record = record(check)
    val names = record.validatePages(id).filterNotNull().toSet()
    val seen = hashSetOf<String>()
    for (entry in entries()) {
        check()
        if ((entry.name != ".metadata" && entry.name !in names) || !seen.add(entry.name))
            throw InvalidDownload()
    }
    return record
}

// A stopped check must not trigger another download or publish a partial ZIP.
// Only make individual, validated pages visible to the reader.
internal suspend fun Cache.readablePages(onStart: (Int) -> Unit, onPage: (Int) -> Unit) {
    val context = currentCoroutineContext()
    val check = { context.ensureActive() }
    val manager = DownloadManager.getInstance(this)
    if (manager.hasPendingSaveElsewhere(galleryID)) throw InvalidDownload()
    val archive = downloadArchive
    if (archive == null) {
        val folder = downloadFolder ?: throw InvalidDownload()
        val record = folder.getChild(".metadata").readGalleryMetadata()
            ?: folder.getChild(METADATA_BACKUP).readGalleryMetadata() ?: metadata
        val pages = record.validatePages(galleryID)
        record.recoverInterruptedPages(folder, galleryID, check)
        metadata = record
        onStart(pages.size)
        for ((i, name) in pages.withIndex()) {
            check()
            if (name == null) continue
            val sum = record.pageChecksums[i]
            if (folder.getChild(name).readable(sum, check) ||
                (sum != null && cacheFolder.getChild(name).readable(sum, check))) onPage(i)
        }
        return
    }

    archive.withZip(check) { zip ->
        val record = zip.checkedRecord(galleryID, check)
        val local = cacheFolder as? RawFileX ?: throw InvalidDownload()
        val pages = record.imageList ?: throw InvalidDownload()
        val receipts = record.galleryInfo?.let { info ->
            runCatching { ZipRepairReceipts(local, galleryID, info.files) }.getOrNull()
        }
        metadata = record
        onStart(pages.size)
        val buffer = ByteArray(64 * 1024)
        for ((i, storedName) in pages.withIndex()) {
            check()
            val name = storedName ?: defaultPageName(i, pages.size)
            // A stopped repair may have a verified replacement that has not
            // reached the ZIP yet. Only update the reader's in-memory record.
            val staged = try {
                receipts?.find(i, name, null, check)
            } catch (_: IOException) {
                null
            }
            if (staged != null && (storedName != null || name !in pages)) {
                pages[i] = name
                record.pageChecksums[i] = staged.crc
                onPage(i)
                continue
            }
            if (storedName == null) continue
            val file = local.getChild(name) as? RawFileX ?: continue
            val sum = record.pageChecksums[i]
            val entry = zip.getEntry(name)
            if (sum != null && file.readable(sum, check)) {
                onPage(i)
                continue
            }
            if (entry == null || entry.size <= 0 || (sum != null && entry.crc != sum)) continue
            if (file.canonicalFile != File(local.canonicalFile, name) || file.exists() && !file.isFile) continue
            try {
                // Leave a different local copy untouched. A damaged or missing
                // neighbor must never stop the remaining entries from opening.
                if (file.exists()) {
                    if (file.inspect(null, check)?.crc == entry.crc) onPage(i)
                    continue
                }
                val part = File.createTempFile(".restore-", ".part", local)
                try {
                    part.outputStream().use { out ->
                        zip.getInputStream(entry).use { it.copyChecked(entry, out, buffer, check) }
                    }
                    val digest = inspectPage(part.length(), sum, check) { part.inputStream() }
                    if (digest?.crc != entry.crc || digest.bytes != entry.size) continue
                    check()
                    if (file.exists() || manager.hasPendingSaveElsewhere(galleryID)) continue
                    part.publishTo(file)
                    onPage(i)
                } finally {
                    part.delete()
                }
            } catch (_: IOException) {
                check()
            }
        }
    }
}

/**
 * Run under GalleryAccess. A healthy ZIP is checked in place. When it needs
 * repair only the replacements need staging, even for a very large book.
 * [onRepairPage] tracks the index being replaced. Clear it after each page
 * so a subsequent failure to publish the archive has no page number.
 */
internal suspend fun Cache.verifyDownload(
    onStart: (Int) -> Unit,
    onPage: (Int) -> Unit,
    onPacking: () -> Unit,
    onRepairPage: (Int?) -> Unit = {},
    fetch: suspend (Int, GalleryFiles) -> ByteArray,
): Int {
    val context = currentCoroutineContext()
    val check = { context.ensureActive() }
    val manager = DownloadManager.getInstance(this)
    if (manager.hasPendingSaveElsewhere(galleryID)) throw InvalidDownload()
    val archive = downloadArchive
    if (archive != null) {
        return archive.withZip(check) { zip ->
            val record = zip.checkedRecord(galleryID, check)
            verifyPages(manager, archive, record, zip, check, onStart, onPage, onPacking, onRepairPage, fetch)
        }
    }
    val folder = downloadFolder ?: throw InvalidDownload()
    val record = folder.getChild(".metadata").readGalleryMetadata()
        ?: folder.getChild(METADATA_BACKUP).readGalleryMetadata() ?: throw InvalidDownload()
    return verifyPages(manager, folder, record, null, check, onStart, onPage, onPacking, onRepairPage, fetch)
}

private suspend fun Cache.verifyPages(
    manager: DownloadManager,
    target: FileX,
    record: Metadata,
    zip: ZipFile?,
    check: () -> Unit,
    onStart: (Int) -> Unit,
    onPage: (Int) -> Unit,
    onPacking: () -> Unit,
    onRepairPage: (Int?) -> Unit,
    fetch: suspend (Int, GalleryFiles) -> ByteArray,
): Int = SpaceReservation().use { space ->
    val pages = record.validatePages(galleryID)
    val local = cacheFolder
    val info = record.galleryInfo
    val staged = local.getChild(".metadata").readGalleryMetadata()
    if (staged?.galleryBlock?.id?.let { it != galleryID } == true ||
        staged?.galleryInfo?.id?.toIntOrNull()?.let { it != galleryID } == true) throw InvalidDownload()
    if (staged?.galleryInfo != null && info != null &&
        staged.galleryInfo!!.files.map { it.hash } != info.files.map { it.hash }) throw InvalidDownload()
    fun requireCurrent() {
        check()
        if (manager.hasPendingSaveElsewhere(galleryID) ||
            (if (zip == null) downloadFolder else downloadArchive)?.uri != target.uri)
            throw InvalidDownload()
    }
    requireCurrent()
    onStart(pages.size)
    val broken = mutableListOf<Int>()
    var bytes = 0L
    // Publish recovered names before an unrelated missing page can fail offline.
    if (zip == null && record.recoverInterruptedPages(target, galleryID, check)) {
        requireCurrent()
        target.writeGalleryMetadata(record, savedFolder = true)
        metadata = record
    }
    var updated = false
    for ((i, name) in pages.withIndex()) {
        check()
        val sum = record.pageChecksums[i]
        val digest = when {
            name == null -> null
            zip != null -> zip.inspect(name, sum, check)
            else -> target.getChild(name).inspect(sum, check)
        }
        if (digest == null) {
            broken.add(i)
        } else {
            bytes += digest.bytes
            if (sum == null) {
                updated = true
                record.pageChecksums[i] = digest.crc
            }
            onPage(i)
        }
    }
    requireCurrent()
    if (broken.isNotEmpty()) {
        val gallery = info ?: try {
            hitomiClient.getGalleryInfo(galleryID)
        } catch (e: Exception) {
            check()
            throw GalleryLookupFailure(e)
        }
        if (gallery.files.size != pages.size || gallery.id.toIntOrNull() != galleryID) throw InvalidDownload()
        if (zip != null && info == null && staged?.galleryInfo != null &&
            staged.galleryInfo!!.files.map { it.hash } != gallery.files.map { it.hash }) throw InvalidDownload()
        record.galleryInfo = gallery
        val destination = manager.downloadFolder
        val receipts = if (zip != null) ZipRepairReceipts(local, galleryID, gallery.files) else null
        val replacements = mutableMapOf<Int, PageDigest>()
        if (receipts != null) for (i in broken) {
            check()
            val name = pages[i] ?: defaultPageName(i, pages.size)
            receipts.find(i, name, record.pageChecksums[i], check)?.let { replacements[i] = it }
        }
        // Already staged pages take space in the new ZIP, but need no more cache space.
        val estimates = LongArray(pages.size)
        for (i in broken) if (i !in replacements) estimates[i] = estimatedPageBytes(gallery.files[i])
        val packedBytes = bytes + estimates.sum() + replacements.values.sumOf { it.bytes }
        space.reserve(estimates, if (zip != null) zipSpace(packedBytes, pages.size + 1) else 0L) {
            (if (zip != null) spaceAt(local) else null) to spaceAt(destination)
        }
        val names = pages.filterNotNull().toMutableSet()
        for (i in broken) {
            requireCurrent()
            onRepairPage(i)
            val name = pages[i] ?: run {
                val preferred = defaultPageName(i, pages.size)
                val vacant = if (zip == null) target.unoccupiedPageName(preferred, names) else preferred
                if (!names.add(vacant)) throw InvalidDownload()
                vacant
            }
            val file = (if (zip == null) target else local).getChild(name)
            // A retry can reuse a page already staged for this ZIP. A healthy
            // loose copy also avoids a network request after a broken save.
            val sum = record.pageChecksums[i]
            val cached = local.getChild(name)
            val reusable = if (zip != null) replacements[i] else sum?.let { cached.inspect(it, check) }
            val digest = if (reusable != null && zip != null) reusable else {
                val body = if (reusable != null) {
                    cached.inputStream()?.use { it.readBytes() } ?: throw InvalidDownload()
                } else try {
                    fetch(i, gallery.files[i]).also { if (!it.isReadablePage(check)) throw IOException("Invalid image") }
                } catch (failure: Exception) {
                    check()
                    throw RepairNetworkFailure(failure)
                }
                requireCurrent()
                if (file is RawFileX && file.canonicalFile != File(file.parentFile!!.canonicalFile, file.name))
                    throw InvalidDownload()
                file.writeRecord(body)
                file.inspect(body.pageChecksum(), check) ?: throw InvalidDownload()
            }
            space.pageSaved(i, digest.bytes)
            if (receipts != null && reusable == null && sum != digest.crc)
                receipts.remember(i, name, digest)
            pages[i] = name
            record.pageChecksums[i] = digest.crc
            bytes += digest.bytes
            if (zip == null) target.writeGalleryMetadata(record, savedFolder = true)
            onRepairPage(null)
            onPage(i)
        }
        requireCurrent()
        if (zip != null) {
            onPacking()
            writeRepairedZip(manager, target, zip, record, broken.toSet(), bytes, space, ::requireCurrent)
            local.writeGalleryMetadata(record, savedFolder = false)
            receipts?.clear()
        }
    } else if (updated && zip == null) {
        target.writeGalleryMetadata(record, savedFolder = true)
    }

    // A bad loose page can mask its verified saved copy and prevent ZIP extraction.
    // Only discard a matching cache entry when we know the saved copy is intact.
    var invalidated = false
    if (staged != null && staged.belongsTo(galleryID) && local.uri != target.uri) {
        for ((i, name) in pages.withIndex()) {
            if (name == null || staged.imageList?.getOrNull(i) != name) continue
            val file = local.getChild(name)
            if (!file.isFile) continue
            val expected = record.pageChecksums[i] ?: continue
            if (file.inspect(expected, check) != null) continue
            val previous = staged.pageChecksums[i]
            if (previous != expected && file.inspect(previous, check) != null) throw InvalidDownload()
            check()
            if (manager.hasPendingSaveElsewhere(galleryID) || !file.delete()) throw InvalidDownload()
            invalidated = true
        }
    }
    if (broken.isNotEmpty() || invalidated) invalidateSpreads()
    metadata = record
    broken.size
}

// Avoid reusing a previously merged spread after one side changed.
internal fun Cache.invalidateSpreads() {
    File(cacheDir, "imageCache/$galleryID").listFiles()?.filter {
        it.name.startsWith("spread-") && it.name.endsWith(".webp") && it.isFile
    }?.forEach { it.delete() }
}

private fun Cache.writeRepairedZip(
    manager: DownloadManager,
    target: FileX,
    original: ZipFile,
    record: Metadata,
    replacements: Set<Int>,
    bytes: Long,
    space: SpaceReservation,
    check: () -> Unit,
) {
    val pages = record.imageList!!.map { it ?: throw InvalidDownload() }
    val manifest = Json.encodeToString(record).encodeToByteArray()
    val destination = manager.downloadFolder
    space.reserve(longArrayOf(), zipSpace(bytes + manifest.size, pages.size + 1)) {
        null to spaceAt(destination)
    }
    val token = UUID.randomUUID()
    val part = manager.downloadFolderChild("LumiPupil-$token.part")
    if (!part.createNewFile()) throw IOException("Cannot create repaired archive")
    try {
        val stream = part.outputStream() ?: throw IOException("Cannot write repaired archive")
        ZipOutputStream(ArchiveOutput(stream, space::packed).buffered()).use { output ->
            output.setLevel(Deflater.NO_COMPRESSION)
            output.putNextEntry(ZipEntry(".metadata"))
            output.write(manifest)
            output.closeEntry()
            val buffer = ByteArray(64 * 1024)
            for ((index, name) in pages.withIndex()) {
                check()
                output.putNextEntry(ZipEntry(name))
                if (index in replacements) {
                    val file = cacheFolder.getChild(name)
                    file.inputStream()?.use { it.copyTo(output) } ?: throw IOException("Cannot read replacement")
                } else {
                    val entry = original.getEntry(name) ?: throw InvalidDownload()
                    original.getInputStream(entry).use { it.copyChecked(entry, output, buffer, check) }
                }
                output.closeEntry()
            }
        }
        part.invalidate()
        if (!part.isSavedArchive(galleryID, record, verifyContents = true, checkActive = check))
            throw InvalidDownload()
        check()
        if (part is RawFileX && target is RawFileX) {
            original.close()
            part.publishTo(target)
            target.invalidate()
        } else {
            val replacement = manager.downloadFolderChild("LumiPupil-$galleryID-$token.zip")
            if (replacement.exists() || !part.renameTo(replacement)) throw IOException("Cannot publish repaired ZIP")
            replacement.invalidate()
            if (!replacement.isSavedArchive(galleryID, record, verifyContents = true, checkActive = check))
                throw InvalidDownload()
            manager.useRepairedArchive(galleryID, target, replacement)
        }
    } finally {
        runCatching { if (part.exists()) part.delete() }
    }
}
