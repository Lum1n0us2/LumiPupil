package xyz.quaver.pupil.util.downloader

import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import xyz.quaver.io.FileX
import xyz.quaver.io.util.getChild
import xyz.quaver.pupil.hitomi.getGalleryInfo
import xyz.quaver.pupil.hitomi.hitomiClient

internal data class DownloadFootprint(val transfer: Long, val saved: Long, val temporary: Long = 0)

internal enum class StorageVerdict { FITS, SHORT, UNKNOWN, UNAVAILABLE }

internal data class SelectionEstimate(
    val bytes: Long,
    val required: Long,
    val available: Long?,
    val temporary: Long,
    val cacheFree: Long?,
    val unknownWorks: Int,
    val verdict: StorageVerdict,
)

// ZIP pages initially live in cache. The final archive and those pages
// coexist while packing, even when both folders share the same volume.
internal fun selectionEstimate(
    works: List<DownloadFootprint?>,
    cache: DiskSpace?,
    destination: DiskSpace?,
    writable: Boolean,
): SelectionEstimate {
    val transfer = works.sumOf { it?.transfer ?: 0L }
    val saved = works.sumOf { it?.saved ?: 0L }
    val temp = works.sumOf { it?.temporary ?: 0L }
    val unknown = works.count { it == null }
    val shared = cache?.volume != null && cache.volume == destination?.volume
    val total = saved + if (shared) temp else 0L
    val verdict = when {
        !writable -> StorageVerdict.UNAVAILABLE
        destination != null && total > destination.available -> StorageVerdict.SHORT
        temp > 0 && cache != null && temp > cache.available -> StorageVerdict.SHORT
        unknown > 0 || destination == null || temp > 0 && cache == null -> StorageVerdict.UNKNOWN
        else -> StorageVerdict.FITS
    }
    return SelectionEstimate(transfer, total, destination?.available, if (shared) 0 else temp,
        cache?.available, unknown, verdict)
}

// A cached page saves network traffic but may still have to be copied into
// the destination. Only a page already in the final folder saves both.
internal fun downloadFootprint(
    bytes: Long,
    pages: Int,
    archive: Boolean,
    cached: Long = 0,
    saved: Long = 0,
): DownloadFootprint {
    val missing = (bytes - cached - saved).coerceAtLeast(0L)
    return if (archive) DownloadFootprint(missing, zipSpace(bytes, pages + 1), missing)
        else DownloadFootprint(missing, missing + cached)
}

private suspend fun Cache.estimateWork(archive: Boolean): DownloadFootprint? {
    val info = metadata.galleryInfo?.takeIf { it.id.toIntOrNull() == galleryID }
    val block = metadata.galleryBlock?.takeIf { it.id == galleryID }
    if (info == null && block != null && block.imageCount in 1..1_000_000 &&
        block.estimatedBytes in 1..block.imageCount * 32L * 1024 * 1024)
        return downloadFootprint(block.estimatedBytes, block.imageCount, archive)

    // Cards cached before 1.4 have no size hint. Read only the manifest, never
    // image data, and avoid mutating stored metadata during selection.
    val files = (info ?: withTimeoutOrNull(5000) {
        delay(200)
        hitomiClient.getGalleryInfo(galleryID)
    })
        ?.takeIf { it.id.toIntOrNull() == galleryID }?.files?.takeIf { it.isNotEmpty() } ?: return null
    val names = metadata.imageList?.toList().orEmpty()
    val target = if (archive) null else downloadFolder
    val local = cacheFolder
    fun FileX.pageSize(name: String) = getChild(name).takeIf { it.isFile }?.length()?.takeIf { it > 0 }
    var saved = 0L
    var cached = 0L
    var knownPixels = 0L
    val missing = BooleanArray(files.size)
    for (i in files.indices) {
        currentCoroutineContext().ensureActive()
        val name = names.getOrNull(i)?.takeIf(imageName::matches)
        val inFolder = name?.let { target?.pageSize(it) }
        val inCache = if (inFolder == null) name?.let { local.pageSize(it) } else null
        if (inFolder == null && inCache == null) {
            missing[i] = true
        } else {
            saved += inFolder ?: 0L
            cached += inCache ?: 0L
            knownPixels += files[i].width.toLong() * files[i].height
        }
    }
    val ratio = if (knownPixels > 0) (saved + cached).toDouble() / knownPixels else 0.32
    val remaining = files.indices.sumOf { if (missing[it]) estimatedPageBytes(files[it], ratio) else 0L }
    return downloadFootprint(saved + cached + remaining, files.size, archive, cached, saved)
}

internal class SelectionEstimator {
    // Lives only while the selection bar is on screen. Repeated taps must not
    // fetch the same legacy manifest once for every other selected work.
    private val estimates = ConcurrentHashMap<Int, DownloadFootprint>()

    suspend fun measure(manager: DownloadManager, ids: List<Int>, archive: Boolean): SelectionEstimate =
        withContext(Dispatchers.IO) {
            val root = runCatching { manager.downloadFolder }.getOrNull()
            val index = manager.downloadFolderMap
            val writable = runCatching { root != null && root.isDirectory && root.canRead() && root.canWrite() }
                .getOrDefault(false)
            val permits = Semaphore(3)
            val ready = ConcurrentHashMap<Int, DownloadFootprint>()
            // Bound the whole selection as well as each lookup. A page of
            // legacy cards must not spend minutes waiting for a slow host.
            withTimeoutOrNull(8000) {
                ids.map { id ->
                    async {
                        permits.withPermit {
                            if (manager.hasPendingSaveElsewhere(id)) return@withPermit
                            val estimate = estimates[id] ?: try {
                                val zip = index[id]?.let(::isArchiveName) ?: archive
                                Cache.getInstance(manager.applicationContext, id).estimateWork(zip)
                                    ?.also { estimates[id] = it }
                            } catch (error: CancellationException) {
                                throw error
                            } catch (_: Exception) {
                                null
                            }
                            if (estimate != null) ready[id] = estimate
                        }
                    }
                }.awaitAll()
            }
            val works = ids.map(ready::get)
            val staging = if (works.any { (it?.temporary ?: 0) > 0 })
                manager.spaceAt(FileX(manager, manager.cacheDir)) else null
            val (cache, destination) = SpaceReservation().remaining(staging, root?.let { manager.spaceAt(it) })
            selectionEstimate(works, cache, destination, writable)
        }
}
