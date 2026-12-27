package xyz.quaver.pupil.util.downloader

import java.util.zip.ZipFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import xyz.quaver.io.FileX
import xyz.quaver.io.util.getChild
import xyz.quaver.pupil.hitomi.displayTitle

internal data class AuditProgress(
    val completed: Int,
    val total: Int,
    val current: String,
    val pages: Int = 0,
    val pageCount: Int = 0,
) {
    val fraction: Float get() {
        val part = if (pageCount > 0) pages.toFloat() / pageCount else 0f
        return (completed + part) / total.coerceAtLeast(1)
    }
}

internal enum class AuditIssue { DAMAGED, UNREADABLE, BUSY }

internal data class AuditFinding(
    val id: Int,
    val destination: String,
    val issue: AuditIssue,
    val title: String = destination,
    val damaged: Int = 0,
    val pageCount: Int = 0,
)

internal class AuditReport(val total: Int, findings: List<AuditFinding>) {
    val problems = findings.sortedBy { it.issue.ordinal }
    val healthy = total - problems.size
    val damagedWorks = problems.count { it.issue == AuditIssue.DAMAGED }
    val damagedPages = problems.sumOf { it.damaged.toLong() }
    val unchecked = problems.size - damagedWorks
}

internal data class AuditedPages(val metadata: Metadata, val count: Int, val damaged: Int)

// Inspect only the saved copy. Following a cache hit here could hide a missing
// file. Do not run verifyDownload, which can repair pages and update metadata.
private inline fun Metadata.auditPages(
    id: Int,
    check: () -> Unit,
    progress: (Int, Int) -> Unit,
    inspect: (String, Long?) -> PageDigest?,
): AuditedPages {
    val names = validatePages(id)
    var damaged = 0
    for ((i, name) in names.withIndex()) {
        check()
        if (name == null || inspect(name, pageChecksums[i]) == null) damaged++
        progress(i + 1, names.size)
    }
    return AuditedPages(this, names.size, damaged)
}

internal fun ZipFile.auditArchive(
    id: Int,
    check: () -> Unit,
    progress: (Int, Int) -> Unit,
): AuditedPages = checkedRecord(id, check).auditPages(id, check, progress) { name, sum ->
    inspect(name, sum, check)
}

private fun FileX.auditFolder(
    manager: DownloadManager,
    id: Int,
    check: () -> Unit,
    progress: (Int, Int) -> Unit,
): AuditedPages {
    if (!isDirectory || !canRead()) throw InvalidDownload()
    fun metadata(name: String) = getChild(name)
        .takeIf { it.isFile && it.length() in 1L..MAX_METADATA_BYTES.toLong() }
        ?.readGalleryMetadata()
    val record = metadata(".metadata") ?: metadata(METADATA_BACKUP) ?: throw InvalidDownload()
    // Recovery here only fills names in our private, freshly decoded record.
    record.recoverInterruptedPages(this, id, check)
    // Providers may return false from exists() when a child query failed.
    // Only enumerate the folder if a lookup suggests a missing page.
    val contents by lazy(LazyThreadSafetyMode.NONE) {
        with(manager) { this@auditFolder.confirmedNames() }
    }
    val result = record.auditPages(id, check, progress) { name, sum ->
        val page = getChild(name)
        val digest = page.inspect(sum, check)
        if (digest == null && !page.exists() && name in contents) throw InvalidDownload()
        digest
    }
    invalidate()
    if (!isDirectory || !canRead()) throw InvalidDownload()
    return result
}

private fun DownloadManager.auditOne(
    id: Int,
    name: String,
    check: () -> Unit,
    progress: (Int, Int) -> Unit,
): AuditFinding? {
    val busy = AuditFinding(id, name, AuditIssue.BUSY)
    var finding: AuditFinding? = null
    val acquired = GalleryAccess.tryRun(id) {
        if (downloadFolderMap[id] != name || !queue.items[id].canStartVerification(true))
            return@tryRun false
        val pages = if (isArchiveName(name)) {
            val file = getDownloadArchive(id) ?: throw InvalidDownload()
            file.withZip(check) { it.auditArchive(id, check, progress) }
        } else {
            val folder = getDownloadFolder(id) ?: throw InvalidDownload()
            folder.auditFolder(this, id, check, progress)
        }
        if (downloadFolderMap[id] != name) return@tryRun false
        if (pages.damaged > 0) {
            val title = pages.metadata.galleryInfo?.displayTitle ?: pages.metadata.galleryBlock?.displayTitle
            finding = AuditFinding(id, name, AuditIssue.DAMAGED, title?.ifBlank { name } ?: name,
                pages.damaged, pages.count)
        }
        true
    }
    return if (acquired) finding else busy
}

// Capture the entire index once. A folder switch invalidates this report,
// while a single unreadable work must not prevent inspection of its neighbors.
internal suspend fun DownloadManager.auditDownloads(
    destination: DownloadQueue,
    progress: (AuditProgress) -> Unit,
): AuditReport {
    val context = currentCoroutineContext()
    val check = { context.ensureActive() }
    fun requireCurrent() {
        check()
        if (queue !== destination) throw InvalidDownload()
    }
    requireCurrent()
    if (!refreshDownloadFolder()) throw InvalidDownload()
    val index = downloadFolderMap
    val findings = mutableListOf<AuditFinding>()
    for ((completed, entry) in index.entries.withIndex()) {
        requireCurrent()
        val (id, name) = entry
        val current = AuditProgress(completed, index.size, name)
        progress(current)
        val issue = try {
            auditOne(id, name, check) { pages, count ->
                progress(current.copy(pages = pages, pageCount = count))
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            AuditFinding(id, name, AuditIssue.UNREADABLE)
        }
        if (issue != null) findings.add(issue)
    }
    requireCurrent()
    return AuditReport(index.size, findings)
}
