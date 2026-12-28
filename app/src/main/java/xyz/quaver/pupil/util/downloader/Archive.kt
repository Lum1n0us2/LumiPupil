/*
 *     Pupil, Hitomi.la viewer for Android
 *     Copyright (C) 2020  tom5079
 *
 *     This program is free software: you can redistribute it and/or modify
 *     it under the terms of the GNU General Public License as published by
 *     the Free Software Foundation, either version 3 of the License, or
 *     (at your option) any later version.
 *
 *     This program is distributed in the hope that it will be useful,
 *     but WITHOUT ANY WARRANTY; without even the implied warranty of
 *     MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *     GNU General Public License for more details.
 *
 *     You should have received a copy of the GNU General Public License
 *     along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */

package xyz.quaver.pupil.util.downloader

import android.os.ParcelFileDescriptor
import java.io.ByteArrayOutputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import xyz.quaver.io.FileX
import xyz.quaver.io.RawFileX
import xyz.quaver.io.util.inputStream
import xyz.quaver.io.util.outputStream

const val ARCHIVE_EXTENSION = ".zip"

fun isArchiveName(name: String) = name.endsWith(ARCHIVE_EXTENSION, ignoreCase = true)

/**
 * Writes [files] into [target] as a zip, under the names they already have, so
 * that anything that opens comic archives opens a saved gallery.
 *
 * Whatever [target] held is replaced. Images are stored rather than deflated:
 * they are compressed already, and a gallery is large enough that the pass would
 * cost seconds for a percent.
 */
fun packArchive(
    target: FileX, files: List<FileX>, onWritten: (Long) -> Unit = {}, checkActive: () -> Unit = {},
) {
    if (!target.exists()) target.createNewFile()

    val stream = target.outputStream() ?: throw IOException("Could not write ${target.name}")

    val counted = ArchiveOutput(stream, onWritten)
    ZipOutputStream(counted.buffered()).use { zip ->
        zip.setLevel(Deflater.NO_COMPRESSION)

        files.forEach { file ->
            checkActive()
            zip.putNextEntry(ZipEntry(file.name))

            val copied = file.inputStream()?.use { it.copyTo(zip) }
                ?: throw IOException("Could not read ${file.name}")

            if (copied == 0L || copied != file.length()) throw IOException("Incomplete entry ${file.name}")
            zip.closeEntry()
        }
    }
    target.invalidate()
    if (target.length() != counted.size) throw IOException("Incomplete ZIP")
}

internal class ArchiveOutput(stream: OutputStream, private val onWritten: (Long) -> Unit) :
    FilterOutputStream(stream) {
    var size = 0L
        private set

    override fun write(b: Int) {
        out.write(b)
        size++
        onWritten(1)
    }

    override fun write(b: ByteArray, off: Int, len: Int) {
        out.write(b, off, len)
        size += len
        onWritten(len.toLong())
    }
}

// ZipInputStream alone accepts a ZIP cut short before its central directory.
// SAF providers may expose a seekable file descriptor or only a pipe.
internal inline fun <T> FileX.withZip(checkActive: () -> Unit, block: (ZipFile) -> T): T {
    checkActive()
    if (this is RawFileX) return ZipFile(this).use(block)
    val stream = inputStream() ?: throw IOException("Unreadable ZIP")
    stream.use { input ->
        val descriptor = runCatching {
            if (input.channel.size() > 0) ParcelFileDescriptor.dup(input.fd) else null
        }.getOrNull()
        descriptor?.use { fd ->
            val zip = runCatching { ZipFile("/proc/self/fd/${fd.fd}") }.getOrNull()
            if (zip != null) return zip.use(block)
        }
        return input.withTemporaryZip(checkActive, block)
    }
}

/** Fast checks inspect the directory and metadata. Freeing a source copy requires every CRC. */
internal fun FileX.isSavedArchive(
    galleryID: Int? = null,
    expected: Metadata? = null,
    verifyContents: Boolean = false,
    checkActive: () -> Unit = {},
): Boolean = archiveCheck {
    isFile && withZip(checkActive) { it.verifyGallery(galleryID, expected, verifyContents, checkActive = checkActive) }
}

internal fun FileX.restoreArchive(
    into: FileX,
    galleryID: Int,
    expected: Metadata?,
    canIsolate: () -> Boolean = { false },
    checkActive: () -> Unit = {},
): Boolean = archiveCheck {
    isFile && into is RawFileX && withZip(checkActive) {
        it.verifyGallery(galleryID, expected, verifyContents = true, into = into,
            checkActive = checkActive, canIsolate = canIsolate)
    }
}

fun unpackArchive(source: FileX, into: FileX, checkActive: () -> Unit = {}): Set<String> {
    require(into is RawFileX)
    return source.withZip(checkActive) { it.unpackFlatFiles(into, checkActive) }
}

/** Reads one entry out of [source], or null when it holds no entry by that name. */
fun readArchiveEntry(source: FileX, name: String): ByteArray? {
    val stream = source.inputStream() ?: return null

    return ZipInputStream(stream.buffered()).use { zip ->
        var entry = zip.nextEntry

        while (entry != null) {
            if (entry.name == name) {
                if (name != ".metadata") return@use zip.readBytes()
                val out = ByteArrayOutputStream()
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                while (true) {
                    val count = zip.read(buffer)
                    if (count < 0) break
                    if (out.size() + count > MAX_METADATA_BYTES) return@use null
                    out.write(buffer, 0, count)
                }
                return@use out.toByteArray()
            }

            entry = zip.nextEntry
        }

        null
    }
}
