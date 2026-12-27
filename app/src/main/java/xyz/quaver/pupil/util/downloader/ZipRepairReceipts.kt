package xyz.quaver.pupil.util.downloader

import java.io.File
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import xyz.quaver.io.FileX
import xyz.quaver.io.RawFileX
import xyz.quaver.io.util.getChild
import xyz.quaver.pupil.hitomi.GalleryFiles

// A partial repair must not replace the reader's .metadata. The ordered
// hashes identify the edition and the original source at each page index.
@Serializable
private data class ZipRepairLog(
    val galleryID: Int,
    val hashes: List<String>,
    val pages: MutableMap<Int, Replacement> = mutableMapOf(),
)

@Serializable
private data class Replacement(val name: String, val bytes: Long, val crc: Long)

internal class ZipRepairReceipts(private val local: FileX, galleryID: Int, files: List<GalleryFiles>) {
    private val file = local.getChild(".zip-repair") as? RawFileX ?: throw InvalidDownload()
    private val log: ZipRepairLog

    init {
        if (file.canonicalFile != File(file.parentFile!!.canonicalFile, file.name)) throw InvalidDownload()
        val hashes = files.map { it.hash }
        val previous = if (file.isFile && file.length() in 1L..MAX_METADATA_BYTES.toLong()) {
            runCatching { Json.decodeFromString<ZipRepairLog>(file.readText()) }.getOrNull()
        } else null
        log = previous?.takeIf { it.galleryID == galleryID && it.hashes == hashes }
            ?: ZipRepairLog(galleryID, hashes)
    }

    fun find(index: Int, name: String, originalCrc: Long?, check: () -> Unit): PageDigest? {
        val receipt = log.pages[index]
        if (receipt == null && originalCrc == null) return null
        val page = local.getChild(name)
        if (receipt != null && receipt.name == name && receipt.bytes == page.length()) {
            page.inspect(receipt.crc, check)?.let { return it }
        }
        return originalCrc?.let { page.inspect(it, check) }
    }

    fun remember(index: Int, name: String, digest: PageDigest) {
        log.pages[index] = Replacement(name, digest.bytes, digest.crc)
        file.writeRecord(Json.encodeToString(log).encodeToByteArray())
    }

    fun clear() {
        if (file.isFile) file.delete()
    }
}
