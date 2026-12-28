package xyz.quaver.pupil.util.downloader

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import kotlinx.coroutines.CancellationException

internal const val MAX_METADATA_BYTES = 16 * 1024 * 1024
private const val MANIFEST = ".metadata"

internal inline fun <T> InputStream.withTemporaryZip(checkActive: () -> Unit, block: (ZipFile) -> T): T {
    val copy = File.createTempFile("LumiPupil-", ".zip")
    try {
        copy.outputStream().use { out ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                checkActive()
                val count = read(buffer)
                if (count < 0) break
                out.write(buffer, 0, count)
            }
        }
        return ZipFile(copy).use(block)
    } finally {
        copy.delete()
    }
}

internal inline fun archiveCheck(block: () -> Boolean): Boolean = try {
    block()
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (_: Exception) {
    false
}

private fun ZipFile.flatEntries(): Map<String, ZipEntry> {
    val files = mutableMapOf<String, ZipEntry>()
    for (entry in entries()) {
        val name = entry.name
        require(name == MANIFEST || imageName.matches(name))
        require(!entry.isDirectory && entry.size > 0 && entry.compressedSize > 0 && entry.crc >= 0)
        require(files.put(name, entry) == null)
    }
    return files
}

private fun Metadata.matches(id: Int, pages: List<String>): Boolean {
    if (galleryBlock?.let { it.id != id } == true) return false
    galleryInfo?.let {
        if (it.files.size != pages.size) return false
        // OldMetadata encoded an absent reader id as the literal "null".
        if (it.id.toIntOrNull() != id && !(it.id == "null" && galleryBlock?.id == id)) return false
    }
    val local = imageList ?: return true
    return local.size == pages.size && local.indices.all { local[it] == null || local[it] == pages[it] }
}

private fun manifestMatches(
    bytes: ByteArray,
    files: Map<String, ZipEntry>,
    galleryID: Int?,
    expected: Metadata?,
): Boolean {
    val text = bytes.decodeToString(throwOnInvalidSequence = true)
    val stored = decodeMetadata(text) ?: return false
    val id = stored.galleryBlock?.id ?: stored.galleryInfo?.id?.toIntOrNull() ?: return false
    if (id <= 0 || (galleryID != null && id != galleryID)) return false
    val pages = stored.imageList?.map { it ?: return false } ?: return false
    val names = files.keys
    if (pages.isEmpty() || pages.size + 1 != names.size || pages.toSet().size != pages.size) return false
    if (pages.any { it == MANIFEST || it !in names }) return false
    if (pages.indices.any { i ->
            val checksum = stored.pageChecksums[i] ?: expected?.pageChecksums?.get(i)
            checksum != null && checksum != files[pages[i]]?.crc
        }) return false
    if (!stored.matches(id, pages) || expected?.matches(id, pages) == false) return false
    val cached = expected?.galleryInfo?.files
    val archived = stored.galleryInfo?.files
    return cached == null || archived == null || cached.indices.all { cached[it].hash == archived[it].hash }
}

internal fun InputStream.copyChecked(
    entry: ZipEntry,
    output: OutputStream?,
    buffer: ByteArray,
    checkActive: () -> Unit,
) {
    val crc = CRC32()
    var length = 0L
    while (true) {
        checkActive()
        val count = read(buffer)
        if (count < 0) break
        length += count
        if (length > entry.size) throw IOException("Oversized ZIP entry")
        crc.update(buffer, 0, count)
        output?.write(buffer, 0, count)
    }
    if (length != entry.size || crc.value != entry.crc) throw IOException("Mismatched ZIP entry")
}

internal fun ZipFile.verifyGallery(
    galleryID: Int?,
    expected: Metadata?,
    verifyContents: Boolean,
    into: File? = null,
    checkActive: () -> Unit = {},
    canIsolate: () -> Boolean = { false },
): Boolean {
    val files = flatEntries()
    val manifest = files[MANIFEST] ?: return false
    if (manifest.size > MAX_METADATA_BYTES) return false
    val buffer = ByteArray(64 * 1024)
    val bytes = ByteArrayOutputStream()
    getInputStream(manifest).use { it.copyChecked(manifest, bytes, buffer, checkActive) }
    val metadata = bytes.toByteArray()
    if (!manifestMatches(metadata, files, galleryID, expected)) return false
    if (into != null) {
        extractChecked(into, files, buffer, checkActive, metadata, canIsolate)
    } else if (verifyContents) {
        for ((name, entry) in files) {
            if (name != MANIFEST) getInputStream(entry).use { it.copyChecked(entry, null, buffer, checkActive) }
        }
    }
    return true
}

internal fun ZipFile.unpackFlatFiles(into: File, checkActive: () -> Unit): Set<String> {
    val files = flatEntries()
    extractChecked(into, files, ByteArray(64 * 1024), checkActive)
    return files.keys
}

// Before 1.1.5 a killed unzip could leave the first bytes of a page at its
// final path. Only replace it when every surviving byte matches the verified file.
private fun File.isPrefixOf(complete: File, checkActive: () -> Unit): Boolean {
    if (length() == 0L) return true
    if (length() >= complete.length()) return false
    val a = ByteArray(32 * 1024)
    val b = ByteArray(a.size)
    inputStream().use { partial ->
        DataInputStream(complete.inputStream()).use { full ->
            while (true) {
                checkActive()
                val n = partial.read(a)
                if (n < 0) return true
                full.readFully(b, 0, n)
                for (i in 0 until n) if (a[i] != b[i]) return false
            }
        }
    }
}

private fun ZipFile.extractChecked(
    into: File,
    files: Map<String, ZipEntry>,
    buffer: ByteArray,
    checkActive: () -> Unit,
    verifiedMetadata: ByteArray? = null,
    canIsolate: () -> Boolean = { false },
) {
    val root = into.canonicalFile
    require(root.isDirectory)
    val staged = mutableMapOf<File, File>()
    try {
        for ((name, entry) in files) {
            checkActive()
            val target = File(root, name)
            require(target.canonicalFile == target && (!target.exists() || target.isFile))
            if (name == MANIFEST && verifiedMetadata != null) {
                if (target.length() == entry.size && target.readBytes().contentEquals(verifiedMetadata)) continue
            } else if (target.length() == entry.size &&
                inspectPage(entry.size, entry.crc, checkActive) { target.inputStream() } != null) {
                getInputStream(entry).use { it.copyChecked(entry, null, buffer, checkActive) }
                continue
            }
            val part = File.createTempFile(".restore-", ".part", root)
            staged[target] = part
            part.outputStream().use { out ->
                if (name == MANIFEST && verifiedMetadata != null) out.write(verifiedMetadata)
                else getInputStream(entry).use { it.copyChecked(entry, out, buffer, checkActive) }
            }
            if (part.length() != entry.size) throw IOException("Short cache write")
        }
        checkActive()
        // Only publish the metadata after all pages have passed validation and landed.
        val metadata = File(root, MANIFEST)
        val last = staged[metadata]
        val conflicts = staged.filter { (target, part) ->
            (target != metadata || verifiedMetadata == null) && !target.isPrefixOf(part, checkActive)
        }
        // Only the reader of a verified, saved ZIP can isolate conflicting
        // loose pages. Keep their bytes and restore their names on failure.
        val preserved = mutableMapOf<File, File>()
        try {
            checkActive()
            if (conflicts.isNotEmpty() && !canIsolate()) throw IOException("Different local page")
            for (target in conflicts.keys) {
                val copy = File.createTempFile(".conflict-", "-${target.name}", root)
                try {
                    target.publishTo(copy)
                } catch (failure: IOException) {
                    copy.delete()
                    throw failure
                }
                preserved[target] = copy
            }
            for ((target, part) in staged) {
                if (target != metadata) part.publishTo(target)
            }
            last?.publishTo(metadata)
        } catch (failure: Exception) {
            for ((target, copy) in preserved) {
                runCatching { copy.publishTo(target) }.onFailure { failure.addSuppressed(it) }
            }
            throw failure
        }
    } finally {
        staged.values.forEach { it.delete() }
    }
}
