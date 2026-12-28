package xyz.quaver.pupil.util.downloader

import java.io.File
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import xyz.quaver.pupil.hitomi.GalleryBlock
import xyz.quaver.pupil.hitomi.GalleryFiles
import xyz.quaver.pupil.hitomi.GalleryInfo

class ArchiveValidationTest {
    @get:Rule val temp = TemporaryFolder()
    private val pages = mapOf("00.webp" to "page-zero".toByteArray(), "01.avif" to "page-one".toByteArray())
    private val metadata = Metadata(
        galleryBlock = GalleryBlock(51, "", emptyList(), "Test", emptyList(), emptyList(), "", "", emptyList()),
        galleryInfo = GalleryInfo(
            id = "51", title = "Test", type = "", date = "",
            files = pages.keys.map { GalleryFiles(8, "hash-$it", name = it, height = 10) },
        ),
        imageList = pages.keys.toMutableList(),
    )

    private fun zip(info: Metadata? = metadata, images: Map<String, ByteArray> = pages): File {
        val file = temp.newFile()
        ZipOutputStream(file.outputStream()).use { zip ->
            fun entry(name: String, bytes: ByteArray) {
                zip.putNextEntry(ZipEntry(name).apply {
                    method = ZipEntry.STORED
                    size = bytes.size.toLong()
                    crc = CRC32().apply { update(bytes) }.value
                })
                zip.write(bytes)
                zip.closeEntry()
            }
            if (info != null) entry(".metadata", Json.encodeToString(info).toByteArray())
            images.forEach { (name, bytes) -> entry(name, bytes) }
        }
        return file
    }

    private fun File.verify(
        expected: Metadata? = null,
        full: Boolean = true,
        into: File? = null,
        canIsolate: () -> Boolean = { false },
        checkActive: () -> Unit = {},
    ) = archiveCheck {
        ZipFile(this).use { it.verifyGallery(51, expected, full, into, checkActive, canIsolate) }
    }

    private fun File.damage(text: String) {
        val bytes = readBytes()
        val index = String(bytes, Charsets.ISO_8859_1).indexOf(text)
        check(index >= 0)
        bytes[index] = (bytes[index] + 1).toByte()
        writeBytes(bytes)
    }

    @Test fun acceptsBothKindsOfOwnershipAndAnIncompleteLocalList() {
        assertTrue(zip(metadata.copy(galleryInfo = null)).verify())
        assertTrue(zip(metadata.copy(galleryBlock = null)).verify(full = false))
        assertTrue(zip().verify(metadata.copy(imageList = mutableListOf("00.webp", null))))
        assertTrue(zip().verify(Metadata()))
    }

    @Test fun rejectsMissingConflictingAndForeignOwnerIds() {
        assertFalse(zip(metadata.copy(galleryBlock = null, galleryInfo = null)).verify())
        assertFalse(zip(metadata.copy(galleryInfo = metadata.galleryInfo!!.copy(id = "52"))).verify())
        assertFalse(zip(metadata.copy(galleryInfo = null, galleryBlock = metadata.galleryBlock!!.copy(id = 52))).verify())
        assertFalse(zip().verify(metadata.copy(galleryBlock = metadata.galleryBlock!!.copy(id = 52))))
    }

    @Test fun localManifestMustDescribeTheSamePagesInTheSameOrder() {
        val file = zip()
        assertFalse(file.verify(metadata.copy(imageList = mutableListOf("01.avif", "00.webp"))))
        assertFalse(file.verify(metadata.copy(imageList = mutableListOf("00.webp"))))
        val info = metadata.galleryInfo!!
        assertFalse(file.verify(metadata.copy(galleryInfo = info.copy(files = info.files.reversed()))))
        assertFalse(zip(metadata.copy(galleryInfo = info.copy(files = info.files.take(1)))).verify())
    }

    @Test fun directoryCheckRejectsMissingEmptyOrUnexpectedEntriesAndInvalidMetadata() {
        assertFalse(zip(null).verify(full = false))
        assertFalse(zip(images = pages - "01.avif").verify(full = false))
        assertFalse(zip(images = pages + ("01.avif" to byteArrayOf())).verify(full = false))
        assertFalse(zip(images = pages + ("02.jpg" to byteArrayOf(1))).verify(full = false))
        assertFalse(zip(metadata.copy(imageList = mutableListOf("00.webp", null))).verify(full = false))
        assertFalse(zip(metadata.copy(imageList = mutableListOf("00.webp", "00.webp"))).verify(full = false))
        assertFalse(zip(metadata.copy(galleryInfo = null, imageList = mutableListOf()), emptyMap()).verify())
        assertFalse(zip().apply { damage("Test") }.verify(full = false))
    }

    @Test fun nonSeekableProviderStillRequiresACentralDirectoryAndValidContents() {
        fun checkStream(bytes: ByteArray) = archiveCheck {
            bytes.inputStream().withTemporaryZip({}) { it.verifyGallery(51, metadata, true) }
        }
        val file = zip()
        val bytes = file.readBytes()
        assertTrue(checkStream(bytes))
        assertFalse(checkStream(bytes.copyOf(bytes.size - 22)))
        file.damage("page-one")
        assertFalse(checkStream(file.readBytes()))
    }

    @Test fun damagedLastPageNeverPublishesEarlierPagesOrReplacesTheOldMetadata() {
        val file = zip()
        file.damage("page-one")
        assertFalse(file.verify())
        val folder = temp.newFolder()
        val marker = File(folder, ".metadata").apply { writeText("original") }
        assertFalse(file.verify(into = folder))
        assertEquals("original", marker.readText())
        assertEquals(listOf(".metadata"), folder.list()!!.toList())
    }

    @Test fun existingCachePageIsNeverOverwrittenWithDifferentData() {
        val folder = temp.newFolder()
        val existing = File(folder, "01.avif").apply { writeText("important") }
        assertFalse(zip().verify(into = folder))
        assertEquals("important", existing.readText())
        assertEquals(listOf("01.avif"), folder.list()!!.toList())
    }

    @Test fun savedZipCanIsolateUntrackedPagesAfterValidatingEveryEntry() {
        val folder = temp.newFolder()
        val original = File(folder, "00.webp").apply { writeText("page-fake") }
        val short = File(folder, "01.avif").apply { writeText("zzz") }
        val archive = zip()
        assertTrue(archive.verify(into = folder, canIsolate = { true }))
        assertArrayEquals(pages.getValue(original.name), original.readBytes())
        assertArrayEquals(pages.getValue(short.name), short.readBytes())
        val kept = folder.listFiles()!!.filter { it.name.startsWith(".conflict-") }
        assertEquals(setOf("page-fake", "zzz"), kept.map { it.readText() }.toSet())
        assertTrue(archive.verify(into = folder, canIsolate = { error("no new conflicts") }))
        assertFalse(folder.list()!!.any { it.endsWith(".part") })
    }

    @Test fun corruptedArchiveCannotDisplaceLooseFilesEvenWhenIsolationIsAllowed() {
        val folder = temp.newFolder()
        val original = File(folder, "00.webp").apply { writeText("page-fake") }
        val archive = zip().apply { damage("page-one") }
        var authorized = false
        assertFalse(archive.verify(into = folder, canIsolate = { authorized = true; true }))
        assertFalse(authorized)
        assertEquals(listOf(original.name), folder.list()!!.toList())
        assertEquals("page-fake", original.readText())
    }

    @Test fun genericUnpackCannotReplaceAnUnrelatedManifest() {
        val folder = temp.newFolder()
        val marker = File(folder, ".metadata").apply { writeText("important") }
        assertTrue(runCatching { ZipFile(zip()).use { it.unpackFlatFiles(folder) {} } }.isFailure)
        assertEquals("important", marker.readText())
        assertEquals(listOf(marker.name), folder.list()!!.toList())
    }

    @Test fun failedManifestPublicationPutsConflictsBackUnderTheirOriginalNames() {
        val folder = temp.newFolder()
        val original = File(folder, "00.webp").apply { writeText("page-fake") }
        assertFalse(zip().verify(into = folder, canIsolate = {
            // The destination became unavailable after the ZIP passed validation.
            File(folder, ".metadata").mkdir()
        }))
        assertEquals("page-fake", original.readText())
        assertFalse(folder.list()!!.any { it.endsWith(".part") || it.startsWith(".conflict-") })
    }

    @Test fun completesAPageTruncatedByOlderVersionsOnlyWhenThePrefixMatches() {
        val folder = temp.newFolder()
        val partial = File(folder, "01.avif")
        partial.writeText("old")
        val archive = zip()
        assertFalse(archive.verify(into = folder))
        assertEquals("old", partial.readText())
        partial.writeText("page-")
        File(folder, ".metadata").writeText("{")
        assertTrue(archive.verify(into = folder))
        assertArrayEquals(pages.getValue("01.avif"), partial.readBytes())
        assertEquals(metadata, decodeMetadata(File(folder, ".metadata").readText()))
    }

    @Test fun restoresMissingPagesAlongsideAnExistingCover() {
        val folder = temp.newFolder()
        File(folder, ".metadata").writeText(Json.encodeToString(metadata))
        File(folder, "00.webp").writeBytes(pages.getValue("00.webp"))
        assertTrue(zip().verify(into = folder))
        assertEquals(pages.keys + ".metadata", folder.list()!!.toSet())
        pages.forEach { (name, bytes) -> assertArrayEquals(bytes, File(folder, name).readBytes()) }
    }

    @Test fun partialRestoreIsCleanedAndCancellationPropagates() {
        val folder = temp.newFolder()
        val result = runCatching {
            zip().verify(into = folder) {
                if (folder.list()!!.isNotEmpty()) throw CancellationException("paused")
            }
        }
        assertTrue(result.exceptionOrNull() is CancellationException)
        assertTrue(folder.list()!!.isEmpty())
    }
}
