package xyz.quaver.pupil.util.downloader

import android.graphics.BitmapFactory
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.CRC32
import xyz.quaver.io.FileX
import xyz.quaver.io.RawFileX
import xyz.quaver.io.util.inputStream
import xyz.quaver.io.util.outputStream

internal fun ByteArray.pageChecksum(): Long = CRC32().also { it.update(this) }.value

internal data class PageDigest(val bytes: Long, val crc: Long)

/** Check the container as well as the decoder, which may accept truncated input. */
internal fun completeContainer(header: ByteArray, trailer: ByteArray, length: Long): Boolean {
    if (length < 12 || header.size < 12 || trailer.size < 8) return false
    fun ByteArray.text(start: Int, size: Int) = String(this, start, size, Charsets.ISO_8859_1)
    val end = trailer.size
    return when {
        header.text(0, 4) == "RIFF" && header.text(8, 4) == "WEBP" -> {
            var size = 0L
            for (i in 7 downTo 4) size = size * 256 + (header[i].toInt() and 255)
            length == size + 8
        }
        header.text(1, 3) == "PNG" -> trailer.text(end - 8, 4) == "IEND"
        header.text(0, 3) == "GIF" -> trailer.last() == 0x3b.toByte()
        header[0] == (-1).toByte() && header[1] == 0xd8.toByte() ->
            trailer[end - 2] == (-1).toByte() && trailer.last() == 0xd9.toByte()
        else -> true // Other platform formats are checked by the decoder below.
    }
}

// The source hash identifies the original image. The server can return a
// transcoded WebP, so only a checksum of the actual download is comparable.
internal fun inspectPage(
    length: Long,
    expected: Long?,
    checkActive: () -> Unit,
    open: () -> InputStream?,
): PageDigest? {
    if (length <= 0L) return null
    val sum = CRC32()
    val buffer = ByteArray(32 * 1024)
    val header = ByteArray(12)
    val tail = ByteArray(8)
    var count = 0L
    val input = open() ?: throw IOException("Cannot open page")
    input.use {
        while (true) {
            checkActive()
            val n = it.read(buffer)
            if (n < 0) break
            if (expected == null) {
                if (count < header.size) buffer.copyInto(header, count.toInt(), 0, minOf(n, header.size - count.toInt()))
                if (n < tail.size) tail.copyInto(tail, 0, n)
                buffer.copyInto(tail, maxOf(0, tail.size - n), maxOf(0, n - tail.size), n)
            }
            sum.update(buffer, 0, n)
            count += n
            if (count > length) return null
        }
    }
    if (count != length) return null
    if (expected != null) {
        if (sum.value != expected) return null
    } else {
        if (!completeContainer(header, tail, count)) return null
        checkActive()
        val options = BitmapFactory.Options().apply { inSampleSize = 16 }
        val sample = open()?.use { BitmapFactory.decodeStream(it, null, options) } ?: return null
        sample.recycle()
    }
    return PageDigest(count, sum.value)
}

internal fun FileX.inspect(sum: Long?, check: () -> Unit): PageDigest? {
    if (!exists()) return null
    if (!isFile) throw InvalidDownload()
    if (this is RawFileX && canonicalFile != File(parentFile!!.canonicalFile, name)) throw InvalidDownload()
    return inspectPage(length(), sum, check) { inputStream() }
}

internal fun FileX.readable(sum: Long?, check: () -> Unit = {}): Boolean = try {
    inspect(sum, check) != null
} catch (_: IOException) {
    false
}

// Stream large pages without buffering an entire image. The source is never
// retired until the destination and its metadata have both been committed.
internal fun FileX.copyPageFrom(source: FileX, expected: PageDigest, check: () -> Unit) {
    fun copy(output: OutputStream) {
        output.use { out ->
            val input = source.inputStream() ?: throw IOException("Unreadable source")
            input.use {
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    check()
                    val n = it.read(buffer)
                    if (n < 0) break
                    out.write(buffer, 0, n)
                }
            }
        }
    }
    if (this is RawFileX) {
        val parent = parentFile ?: throw InvalidDownload()
        if (canonicalFile != File(parent.canonicalFile, name)) throw InvalidDownload()
        val part = File.createTempFile(".lumi-", ".part", parent)
        try {
            copy(part.outputStream())
            if (inspectPage(part.length(), expected.crc, check) { part.inputStream() } != expected)
                throw IOException("Incomplete temporary page")
            check()
            part.publishTo(this)
        } finally {
            part.delete()
        }
    } else {
        if (!exists() && !createNewFile()) throw IOException("Cannot create image")
        copy(outputStream() ?: throw IOException("Cannot write image"))
    }
    invalidate()
    if (inspect(expected.crc, check) != expected) throw IOException("Incomplete image transfer")
}

internal fun ByteArray.isReadablePage(checkActive: () -> Unit) =
    inspectPage(size.toLong(), null, checkActive) { inputStream() } != null

internal class InvalidDownload : IOException("Cannot verify download")
internal class RepairNetworkFailure(cause: Exception) : IOException("Page download failed", cause)
