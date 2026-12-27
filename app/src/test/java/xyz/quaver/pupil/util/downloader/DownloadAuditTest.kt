package xyz.quaver.pupil.util.downloader

import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import xyz.quaver.pupil.hitomi.GalleryBlock

class DownloadAuditTest {
    @get:Rule val files = TemporaryFolder()

    private val pages = listOf("0.webp", "1.webp", "2.webp")
    private val saved = pages.associateWith { "contents-$it".toByteArray() }
    private val record = Metadata(
        galleryBlock = GalleryBlock(702, "", emptyList(), "Title", emptyList(), emptyList(), "", "", emptyList()),
        imageList = pages.toMutableList(),
        pageChecksums = pages.indices.associateWith { saved.getValue(pages[it]).pageChecksum() }.toMutableMap(),
    )

    private fun archive(entries: Map<String, ByteArray>): File = files.newFile().apply {
        ZipOutputStream(outputStream()).use { zip ->
            fun add(name: String, bytes: ByteArray) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
            add(".metadata", Json.encodeToString(record).encodeToByteArray())
            entries.forEach(::add)
        }
    }

    @Test fun countsMissingAndCorruptPagesWithoutModifyingTheArchive() {
        val changed = saved.getValue("0.webp").clone().apply { this[0] = 0 }
        val file = archive(saved - "1.webp" + ("0.webp" to changed))
        val original = file.readBytes()
        val progress = mutableListOf<Int>()
        val result = ZipFile(file).use { zip ->
            zip.auditArchive(702, {}) { done, total ->
                assertEquals(3, total)
                progress.add(done)
            }
        }
        assertEquals(listOf(1, 2, 3), progress)
        assertEquals(3, result.count)
        assertEquals(2, result.damaged)
        assertArrayEquals(original, file.readBytes())
    }

    @Test fun checksIdentityAndReportsAnUnreadableManifestSeparately() {
        val file = archive(saved)
        ZipFile(file).use { zip ->
            assertEquals(0, zip.auditArchive(702, {}) { _, _ -> }.damaged)
            val wrongOwner = runCatching { zip.auditArchive(703, {}) { _, _ -> } }
            assertTrue(wrongOwner.exceptionOrNull() is InvalidDownload)
        }
        val extra = archive(saved + ("extra.webp" to byteArrayOf(1)))
        ZipFile(extra).use { zip ->
            val unexpected = runCatching { zip.auditArchive(702, {}) { _, _ -> } }
            assertTrue(unexpected.exceptionOrNull() is InvalidDownload)
        }
    }

    @Test fun cancellationStopsBeforeTheNextPage() {
        val file = archive(saved)
        var processed = 0
        val result = runCatching {
            ZipFile(file).use { zip ->
                zip.auditArchive(702, { if (processed > 0) throw CancellationException() }) { _, _ -> processed++ }
            }
        }
        assertTrue(result.exceptionOrNull() is CancellationException)
        assertEquals(1, processed)
    }

    @Test fun skippedOrUnreadableWorksAreNeverCountedAsHealthy() {
        val report = AuditReport(6, listOf(
            AuditFinding(1, "a", AuditIssue.BUSY),
            AuditFinding(2, "b", AuditIssue.UNREADABLE),
            AuditFinding(3, "c", AuditIssue.DAMAGED, damaged = 3, pageCount = 4),
            AuditFinding(4, "d", AuditIssue.DAMAGED, damaged = 1, pageCount = 8),
        ))
        assertEquals(2, report.healthy)
        assertEquals(2, report.unchecked)
        assertEquals(2, report.damagedWorks)
        assertEquals(4L, report.damagedPages)
        assertEquals(listOf(3, 4, 2, 1), report.problems.map { it.id })
        assertEquals(0.375f, AuditProgress(1, 4, "work", 3, 6).fraction, 0.0001f)
    }
}
