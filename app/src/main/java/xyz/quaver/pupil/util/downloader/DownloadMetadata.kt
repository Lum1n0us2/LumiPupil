package xyz.quaver.pupil.util.downloader

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import xyz.quaver.io.FileX
import xyz.quaver.io.RawFileX
import xyz.quaver.io.util.getChild
import xyz.quaver.io.util.outputStream
import xyz.quaver.io.util.readText
import xyz.quaver.pupil.hitomi.json

internal const val METADATA_BACKUP = ".lumipupil-metadata"

internal fun File.publishTo(destination: File) {
    if (supportsNio()) {
        Files.move(toPath(), destination.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    } else if (!renameTo(destination)) {
        throw IOException("Could not replace file")
    }
}

// Never truncate a working local index or metadata file before its replacement is complete.
internal fun FileX.writeRecord(bytes: ByteArray) {
    if (this is RawFileX) {
        val temporary = File.createTempFile(".lumi-", ".part", parentFile ?: throw IOException("No parent"))
        try {
            temporary.outputStream().use { it.write(bytes) }
            if (temporary.length() != bytes.size.toLong()) throw IOException("Incomplete record")
            temporary.publishTo(this)
        } finally {
            if (temporary.exists()) temporary.delete()
        }
    } else {
        if (!exists() && !createNewFile()) throw IOException("Cannot create record")
        outputStream()?.use { it.write(bytes) } ?: throw IOException("Cannot write record")
    }
    invalidate()
    if (length() != bytes.size.toLong()) throw IOException("Incomplete record")
}

internal fun decodeMetadata(text: String): Metadata? = runCatching {
    Json.decodeFromString<Metadata>(text)
}.recoverCatching {
    if ("\"reader\"" in text) Metadata(json.decodeFromString<OldMetadata>(text))
    else json.decodeFromString<Metadata>(text)
}.getOrNull()

internal fun Metadata.belongsTo(id: Int): Boolean {
    val owners = listOfNotNull(galleryBlock?.id, galleryInfo?.id?.toIntOrNull())
    return owners.isNotEmpty() && owners.all { it == id }
}

internal fun FileX.readGalleryMetadata(): Metadata? =
    if (isFile && length() > 0) decodeMetadata(readText() ?: throw IOException("Unreadable metadata")) else null

// A document provider may not support replacing a file by rename. Write a second
// copy before opening the primary file so even an interrupted write is recoverable.
internal fun FileX.writeGalleryMetadata(metadata: Metadata, savedFolder: Boolean) {
    val bytes = Json.encodeToString(metadata).encodeToByteArray()
    if (savedFolder) getChild(METADATA_BACKUP).writeRecord(bytes)
    getChild(".metadata").writeRecord(bytes)
}
