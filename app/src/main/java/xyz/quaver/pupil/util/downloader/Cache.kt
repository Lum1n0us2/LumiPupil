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

import android.content.Context
import android.content.ContextWrapper
import io.ktor.http.HttpStatusCode
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.*
import kotlinx.serialization.Serializable
import xyz.quaver.io.FileX
import xyz.quaver.io.util.*
import xyz.quaver.pupil.hitomi.*
import xyz.quaver.pupil.util.Crashlytics

private val GALLERY_BLOCK_LIFETIME = 3.days
private val STALE_GALLERY_BLOCK_REFRESH_TIMEOUT = 5.seconds

internal class GalleryLookupFailure(cause: Exception) : IOException("Cannot load gallery details", cause) {
    val reason = if ((cause as? HitomiResponseException)?.statusCode == HttpStatusCode.NotFound.value)
        DownloadFailure.SOURCE_MISSING else DownloadFailure.NETWORK
}

@Serializable
data class OldReader(
    val code: String,
    val galleryInfo: OldGalleryInfo
)

@Serializable
data class OldGalleryInfo(
    val language_localname: String? = null,
    val language: String? = null,
    val date: String? = null,
    val files: List<OldGalleryFiles>,
    val id: Int? = null,
    val type: String? = null,
    val title: String? = null
)

@Serializable
data class OldGalleryFiles(
    val width: Int,
    val hash: String,
    val haswebp: Int = 0,
    val name: String,
    val height: Int,
    val hasavif: Int = 0,
    val hasavifsmalltn: Int? = 0
)

@Serializable
data class OldMetadata(
    var galleryBlock: GalleryBlock? = null,
    var reader: OldReader? = null,
    var imageList: MutableList<String?>? = null
) {
    fun copy(): OldMetadata = OldMetadata(galleryBlock, reader, imageList?.let { MutableList(it.size) { i -> it[i] } })
}

@Serializable
data class Metadata(
    var galleryBlock: GalleryBlock? = null,
    var galleryInfo: GalleryInfo? = null,
    var imageList: MutableList<String?>? = null,
    var galleryBlockFetchedAt: Long? = null,
    val pageChecksums: MutableMap<Int, Long> = mutableMapOf(),
) {
    constructor(old: OldMetadata) : this(
        old.galleryBlock,
        old.reader?.galleryInfo?.let { oldGalleryInfo ->
            GalleryInfo(
                oldGalleryInfo.id.toString(),
                oldGalleryInfo.title ?: "",
                null,
                oldGalleryInfo.language,
                oldGalleryInfo.type ?: "",
                oldGalleryInfo.date ?: "",
                files = oldGalleryInfo.files.map {
                    GalleryFiles(
                        it.width,
                        it.hash,
                        it.haswebp,
                        it.name,
                        it.height,
                        it.hasavif,
                        it.hasavifsmalltn
                    )
                }
            )
        },
        old.imageList
    )

    fun copy(): Metadata = Metadata(
        galleryBlock,
        galleryInfo,
        imageList?.let { MutableList(it.size) { i -> it[i] } },
        galleryBlockFetchedAt,
        pageChecksums.toMutableMap(),
    )
}

// A list refresh while a gallery is in the trash can leave only a title or
// a lookup timestamp in the cache. It has no pages to resume or protect.
private fun Metadata.listingOnly(id: Int): Boolean =
    galleryInfo == null && imageList == null && pageChecksums.isEmpty() &&
        (galleryBlock == null || galleryBlock?.id == id)

internal fun Metadata?.withSavedPages(id: Int, saved: () -> Metadata?): Metadata? {
    if (this != null && !listingOnly(id)) return this
    val record = saved()?.takeIf { it.belongsTo(id) } ?: return this
    val card = this?.galleryBlock ?: return record
    val fetched = galleryBlockFetchedAt
    if (record.galleryBlock == null || (fetched != null && fetched > (record.galleryBlockFetchedAt ?: 0))) {
        record.galleryBlock = card
        record.galleryBlockFetchedAt = fetched
    }
    return record
}

class Cache private constructor(context: Context, val galleryID: Int) : ContextWrapper(context) {
    companion object {
        val instances = ConcurrentHashMap<Int, Cache>()

        fun getInstance(context: Context, galleryID: Int) =
            instances[galleryID] ?: synchronized(this) {
                instances[galleryID] ?: Cache(context, galleryID).also { instances.put(galleryID, it) }
            }

        /** Automatic eviction must not discard the only copy of an unfinished save. */
        internal fun hasPendingSave(context: Context, galleryID: Int, verifyContents: Boolean = true): Boolean {
            val manager = DownloadManager.getInstance(context)
            if (!manager.isSaved(galleryID)) return false
            val staged = File(context.cacheDir, "imageCache/$galleryID/.metadata")
            val archive = manager.getDownloadArchive(galleryID)
            if (archive == null) {
                if (!staged.isFile) return false
                if (staged.parentFile?.list()?.any { it != staged.name } != false) return true
                return decodeMetadata(staged.readText())?.listingOnly(galleryID) != true
            }
            val expected = if (staged.isFile) decodeMetadata(staged.readText()) ?: return true
                else instances[galleryID]?.metadata
            return !archive.isSavedArchive(galleryID, expected, verifyContents)
        }

        @Synchronized
        fun delete(context: Context, galleryID: Int): Boolean {
            val removed = deleteCachedFiles(context.cacheDir, galleryID)
            instances.remove(galleryID)
            return removed
        }
    }

    init {
        cacheFolder.mkdirs()
    }

    private fun readMetadata(): Metadata = runCatching {
        cacheFolder.getChild(".metadata").readGalleryMetadata().withSavedPages(galleryID) {
            downloadFolder?.let { folder ->
                folder.getChild(".metadata").readGalleryMetadata()
                    ?: folder.getChild(METADATA_BACKUP).readGalleryMetadata()
            }
        }
    }.onFailure { Crashlytics.recordException(it) }.getOrNull() ?: Metadata()

    private fun checkDestination() {
        if (DownloadManager.getInstance(this).hasPendingSaveElsewhere(galleryID))
            throw IOException("This gallery is pending at another destination")
    }

    var metadata = readMetadata()

    val downloadFolder: FileX?
        get() = DownloadManager.getInstance(this).getDownloadFolder(galleryID)

    val downloadArchive: FileX?
        get() = DownloadManager.getInstance(this).getDownloadArchive(galleryID)

    val cacheFolder: FileX
        get() = FileX(this, cacheDir, "imageCache/$galleryID").also {
            if (!it.exists())
                it.mkdirs()
        }

    /**
     * Where this gallery's files are written: its download folder once it is a
     * download, the cache otherwise.
     *
     * A running job cannot see this change under it, since both saving and
     * unsaving a gallery go through [DownloadService], which stops the job first.
     *
     * The folder is created if it is not there: a download folder deleted from a
     * file manager leaves the gallery registered as a download, and every write
     * into a folder that no longer exists fails.
     */
    val folder: FileX
        get() = downloadFolder?.also { if (!it.exists()) it.mkdirs() } ?: cacheFolder

    // After an interrupted transfer either copy can be the only good one.
    // Most reads have just one file. Only resolve conflicts by reading both.
    private fun findFile(index: Int, fileName: String): FileX? {
        val local = cacheFolder.getChild(fileName).takeIf { it.isFile && it.length() > 0L }
        val saved = downloadFolder?.getChild(fileName)?.takeIf { it.isFile && it.length() > 0L }
        if (local == null || saved == null) return saved ?: local
        val sum = metadata.pageChecksums[index]
        return when {
            saved.readable(sum) -> saved
            local.readable(sum) -> local
            else -> null
        }
    }

    @Synchronized
    fun setMetadata(change: (Metadata) -> Unit) {
        change(metadata)
        val manager = DownloadManager.getInstance(this)
        if (manager.hasPendingSaveElsewhere(galleryID)) return
        runCatching {
            // Refreshing a title must not claim a damaged or unrelated folder.
            val name = manager.downloadFolderMap[galleryID]
            if (name != null && !isArchiveName(name) && !manager.ownsReservation(galleryID, name)) return
            val destination = folder
            // A lookup started in the trash can finish after the restore
            // has retired this cache instance. Never write its stale record.
            if (instances[galleryID] !== this) return
            writeMetadata(destination)
        }.onFailure { Crashlytics.recordException(it) }
    }

    @Synchronized
    private fun writeMetadata(destination: FileX) {
        checkDestination()
        destination.writeGalleryMetadata(metadata, savedFolder = destination.uri != cacheFolder.uri)
    }

    suspend fun getGalleryBlock(forDownload: Boolean = false): GalleryBlock? {
        val cached = metadata.galleryBlock?.takeIf { it.id == galleryID }
        if (cached == null) {
            // After clearing the cache, a saved ZIP still belongs in the offline list.
            val archived = withContext(Dispatchers.IO) { downloadArchive?.archivedMetadata()?.galleryBlock }
            if (archived?.id == galleryID) return archived
        }

        val retryMissing = cached == null && (forDownload || currentCoroutineContext()[Revalidate.Key] != null)
        val galleryBlock =
            if (retryMissing || isGalleryBlockExpired()) {
                fetchGalleryBlock(
                    if (cached == null) Duration.INFINITE else STALE_GALLERY_BLOCK_REFRESH_TIMEOUT,
                    required = forDownload && cached == null,
                ) ?: cached
            } else {
                cached
            } ?: return null

        val cover =
            if (DownloadManager.getInstance(this).isSaved(galleryID)) getImage(0)?.uri?.toString()
            else null

        return galleryBlock.copy(thumbnails = listOfNotNull(cover ?: thumbnailUrl()))
    }

    private fun isGalleryBlockExpired(): Boolean {
        if (metadata.galleryBlock.let { it != null && it.id != galleryID }) return true

        val fetchedAt = metadata.galleryBlockFetchedAt ?: return true

        return (System.currentTimeMillis() - fetchedAt).milliseconds !in Duration.ZERO..GALLERY_BLOCK_LIFETIME
    }

    private suspend fun fetchGalleryBlock(timeout: Duration, required: Boolean): GalleryBlock? = withContext(Dispatchers.IO) {
        withTimeoutOrNull(timeout) {
            try {
                hitomiClient.getGalleryBlock(galleryID).also {
                    setMetadata { metadata ->
                        metadata.galleryBlock = it
                        metadata.galleryBlockFetchedAt = System.currentTimeMillis()
                    }
                }
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                val failure = GalleryLookupFailure(e)
                if (failure.reason == DownloadFailure.SOURCE_MISSING)
                    setMetadata { metadata -> metadata.galleryBlockFetchedAt = System.currentTimeMillis() }
                // Lists can omit an unavailable card. A new save needs the card to name
                // its folder, so the queue must know why the lookup failed.
                if (required) throw failure
                null
            }
        }
    }

    /**
     * Hitomi serves a thumbnail from a host and path it derives from the gallery's
     * file hash, so the URL stored beside a block outlives the host it names: one
     * written before the images left hitomi.la points at a host that no longer
     * resolves. The hash doesn't change, so the URL is built again rather than
     * read back.
     */
    private suspend fun thumbnailUrl(): String? =
        metadata.galleryInfo?.files?.firstOrNull()?.let { file ->
            kotlin.runCatching {
                hitomiClient.urlFromUrlFromHash(galleryID, file, "webpbigtn", "webp", "tn")
            }.getOrNull()
        } ?: metadata.galleryBlock?.thumbnails?.firstOrNull()

    /**
     * Throws rather than answering null for a fetch that failed: hitomi saying it
     * has no such gallery and hitomi not answering at all are the same absence here
     * but not to the reader, which would otherwise tell someone with no signal that
     * their gallery is gone.
     */
    suspend fun getGalleryInfo(): GalleryInfo =
        metadata.galleryInfo
            ?: withContext(Dispatchers.IO) {
                hitomiClient.getGalleryInfo(galleryID).also {
                    setMetadata { metadata ->
                        metadata.galleryInfo = it

                        if (metadata.imageList == null)
                            metadata.imageList = MutableList(it.files.size) { null }
                    }
                }
            }

    fun getImage(index: Int): FileX? =
        metadata.imageList?.getOrNull(index)?.let { findFile(index, it) }

    @Suppress("BlockingMethodInNonBlockingContext")
    /**
     * The image is written before the metadata that names it, so a write cut short
     * leaves a file nothing points at rather than a name pointing at half a file.
     */
    suspend fun putImage(index: Int, fileName: String, data: ByteArray) = coroutineScope {
        checkDestination()
        require(imageName.matches(fileName))
        val destination = folder
        if (data.isEmpty()) throw IOException("Empty image")
        val checksum = data.pageChecksum()
        val pages = metadata.imageList ?: throw InvalidDownload()
        val name = if (pages[index] == null && destination.getChild(fileName).exists())
            destination.unoccupiedPageName(fileName, pages) else fileName
        destination.getChild(name).writeRecord(data)
        synchronized(this@Cache) {
            metadata.pageChecksums[index] = checksum
            pages[index] = name
            writeMetadata(folder)
        }
    }

    /** Whether every image the metadata names is in [cacheFolder]. */
    private fun cached(): Boolean {
        val imageList = metadata.imageList ?: return false

        return imageList.isNotEmpty() && imageList.all { fileName ->
            fileName != null && imageName.matches(fileName) &&
                cacheFolder.getChild(fileName).let { it.isFile && it.length() > 0L }
        }
    }

    /**
     * Unpacks the gallery's archive into the cache, which is where a gallery saved
     * as one is read from: nothing downstream of here can open an image that is an
     * entry of a zip rather than a file of its own.
     *
     * @return whether the cache now holds the whole gallery.
     */
    suspend fun restoreFromArchive(): Boolean = withContext(Dispatchers.IO) {
        checkDestination()
        val archive = downloadArchive ?: return@withContext false
        val manager = DownloadManager.getInstance(this@Cache)
        val local = cacheFolder
        // Legacy extraction can leave a non-empty but truncated last page.
        // Validate the local pages even if every name is already present.
        val restored = archive.restoreArchive(local, galleryID, metadata, canIsolate = {
            checkDestination()
            val pending = manager.queue.items[galleryID]
            if (downloadArchive?.uri != archive.uri || local.getChild(".zip-repair").exists() ||
                (pending != null && !(pending.verifying && pending.status == TransferStatus.ACTIVE))) {
                false
            } else {
                invalidateSpreads()
                true
            }
        }) { ensureActive() }
        if (!restored) return@withContext false
        metadata = readMetadata()
        cached()
    }

    /**
     * Packs the gallery into its archive and drops the loose images, which is what
     * saving as an archive is for.
     *
     * The cover is kept: it is what the downloads list draws, and re-reading it
     * from the archive would mean unpacking the gallery to scroll past it.
     * [keepImages] keeps the rest as well, for a gallery the reader has open and
     * is drawing them from.
     *
     * @return whether the archive now holds the gallery.
     */
    suspend fun saveToArchive(keepImages: Boolean): Boolean =
        SpaceReservation().use { saveToArchive(keepImages, it) }

    internal suspend fun saveToArchive(keepImages: Boolean, space: SpaceReservation): Boolean = withContext(Dispatchers.IO) {
        checkDestination()
        val archive = downloadArchive ?: return@withContext false

        if (archive.exists()) throw IOException("ZIP destination already exists")
        if (!cached()) return@withContext false

        val names = metadata.imageList.orEmpty().filterNotNull()
        val source = cacheFolder
        writeMetadata(source)
        val files = listOf(source.getChild(".metadata")) + names.map { source.getChild(it) }
        val manager = DownloadManager.getInstance(this@Cache)
        val destination = manager.downloadFolder
        space.reserve(longArrayOf(), zipSpace(files.sumOf { it.length() }, files.size)) {
            null to spaceAt(destination)
        }
        val part = manager.downloadFolderChild("LumiPupil-${UUID.randomUUID()}.part")

        // A full disk can fail even on close, while writing the ZIP directory.
        // Never expose such a file under the name used to reopen the gallery.
        if (!part.createNewFile()) throw IOException("Cannot create temporary ZIP")
        var published = false
        try {
            packArchive(part, files, onWritten = space::packed) { ensureActive() }
            val size = part.length()
            ensureActive()
            if (downloadArchive?.uri != archive.uri || archive.exists() || !part.renameTo(archive))
                throw IOException("Cannot publish ZIP")
            published = true
            archive.invalidate()
            if (archive.length() != size || !archive.isSavedArchive(galleryID, metadata, verifyContents = true) { ensureActive() })
                throw IOException("Incomplete saved ZIP")
        } finally {
            if (!published) runCatching { part.delete() }
        }

        ensureActive()
        checkDestination()
        if (!keepImages && Downloads.reading != galleryID)
            names.drop(1).forEach { source.getChild(it).delete() }

        true
    }

    /** Returns the indices already available in the destination. */
    suspend fun reconcile(verifyExisting: Boolean = false): Set<Int> = withContext(Dispatchers.IO) {
        checkDestination()
        // An explicit retry can follow a failed check of a truncated page list.
        // Keep known positions and give missing pages a slot for putImage().
        val count = metadata.galleryInfo?.files?.size
        val known = metadata.imageList
        if (verifyExisting && count != null && known?.size != count) {
            if (known != null && known.size > count) throw InvalidDownload()
            metadata.imageList = MutableList(count) { known?.getOrNull(it) }
        }
        val imageList = metadata.imageList ?: return@withContext emptySet()
        val saved = downloadFolder
        val source = cacheFolder
        val destination = saved ?: source
        if (!destination.exists() && !destination.mkdirs()) throw IOException("Cannot create download folder")
        val present = mutableSetOf<Int>()
        val transferred = mutableListOf<FileX>()
        val stagedRecord = if (saved != null) source.getChild(".metadata").readGalleryMetadata() else null
        val stored = saved?.let {
            it.getChild(".metadata").readGalleryMetadata() ?: it.getChild(METADATA_BACKUP).readGalleryMetadata()
        }
        if (stored != null && !stored.belongsTo(galleryID)) throw InvalidDownload()
        if (stagedRecord != null && !stagedRecord.listingOnly(galleryID) && !stagedRecord.belongsTo(galleryID))
            throw InvalidDownload()
        val original = stored?.galleryInfo?.files
        val cached = stagedRecord?.galleryInfo?.files
        if (original != null && cached != null &&
            original.map { it.hash } != cached.map { it.hash }) throw InvalidDownload()
        val check = { ensureActive() }
        // A retry needs to identify the destination even if the first copy fails.
        if (saved != null && !saved.getChild(".metadata").exists()) writeMetadata(saved)
        // An unfinished ZIP also stages pages loose, alongside its private metadata.
        if (stored != null || (saved == null && downloadArchive?.exists() != true))
            metadata.recoverInterruptedPages(destination, galleryID, check)

        imageList.forEachIndexed { index, fileName ->
            if (fileName == null) return@forEachIndexed
            if (!imageName.matches(fileName)) {
                imageList[index] = null
                return@forEachIndexed
            }
            ensureActive()
            val target = destination.getChild(fileName)
            val staged = if (saved != null) source.getChild(fileName) else null
            val expected = stored?.takeIf { it.imageList?.getOrNull(index) == fileName }
                ?.pageChecksums?.get(index) ?: metadata.pageChecksums[index]
            if (staged != null && staged.isFile) {
                // Never infer equality from length. A valid destination wins even
                // when Android has evicted the loose copy's metadata.
                val existing = target.inspect(expected, check)
                val tracked = stagedRecord?.imageList?.getOrNull(index) == fileName
                val candidate = if (tracked || expected != null) staged.inspect(expected, check) else null
                if (existing != null) {
                    metadata.pageChecksums[index] = existing.crc
                    if (candidate == existing) transferred.add(staged)
                    present.add(index)
                } else if (candidate != null) {
                    checkDestination()
                    if (downloadFolder?.uri != destination.uri) throw IOException("Download folder changed")
                    val root = DownloadManager.getInstance(this@Cache).downloadFolder
                    SpaceReservation().use { copy ->
                        copy.reserve(longArrayOf(candidate.bytes)) { null to spaceAt(root) }
                        target.copyPageFrom(staged, candidate, check)
                    }
                    metadata.pageChecksums[index] = candidate.crc
                    transferred.add(staged)
                    present.add(index)
                } else {
                    imageList[index] = null
                }
            } else if (target.isFile && target.length() > 0L &&
                (!verifyExisting || target.inspect(expected, check) != null)) {
                present.add(index)
            } else {
                imageList[index] = null
            }
        }

        ensureActive()
        writeMetadata(destination)
        if (saved != null && saved.uri != source.uri) {
            ensureActive()
            checkDestination()
            if (downloadFolder?.uri != saved.uri) throw IOException("Download folder changed")
            transferred.forEach { it.delete() }
            source.getChild(".metadata").delete()
        }
        present
    }
}
