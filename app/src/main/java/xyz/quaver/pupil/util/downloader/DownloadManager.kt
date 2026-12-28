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
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.snapshots.Snapshot
import androidx.core.content.edit
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import xyz.quaver.io.FileX
import xyz.quaver.io.RawFileX
import xyz.quaver.io.util.getChild
import xyz.quaver.io.util.readText
import xyz.quaver.pupil.hitomi.displayTitle
import xyz.quaver.pupil.services.DownloadService
import xyz.quaver.pupil.settings
import xyz.quaver.pupil.util.downloadNameKey
import xyz.quaver.pupil.util.formatDownloadFolder
import xyz.quaver.pupil.util.isSafeDownloadName

// Old indexes can point at the download root or assign the same folder to two
// galleries. Neither entry can safely authorize a write or a deletion.
internal fun Map<Int, String>.safeDownloadEntries(): Map<Int, String> {
    val counts = values.groupingBy { it.downloadNameKey() }.eachCount()
    return filterValues { isSafeDownloadName(it) && counts[it.downloadNameKey()] == 1 }
}

// Scanning cannot rediscover a reserved ZIP until its final rename.
internal fun mergeRecoveredFolders(
    original: Map<Int, String>,
    recovered: Map<Int, String>,
    pending: Set<Int>,
): Map<Int, String> {
    val reserved = original.filterKeys { it in pending }
    val used = reserved.values.mapTo(hashSetOf()) { it.downloadNameKey() }
    val found = recovered.safeDownloadEntries().filter { (id, name) ->
        id !in reserved && name.downloadNameKey() !in used
    }
    return found + reserved
}

// A private queue record can restore a missing reservation, never claim a file
// already on disk. Tasks without a known destination stay in the queue alone.
internal fun Map<Int, String>.withUnpublishedArchives(
    pending: Map<Int, PendingDownload>,
    namesOnDisk: Set<String>,
): Map<Int, String> {
    val candidates = pending.mapNotNull { (id, task) ->
        val name = task.reservedArchive ?: return@mapNotNull null
        if (id in this || task.verifying || !isArchiveName(name)) null else id to name
    }.toMap().safeDownloadEntries()
    if (candidates.isEmpty()) return this
    val occupied = namesOnDisk.mapTo(hashSetOf()) { it.downloadNameKey() }
    values.mapTo(occupied) { it.downloadNameKey() }
    return this + candidates.filterValues { it.downloadNameKey() !in occupied }
}

// Two identical provider queries can both omit an existing document.
// An index rebuild may add works or rediscover a moved one, but never unregister one.
internal fun requireRecoveredTitles(original: Map<Int, String>, merged: Map<Int, String>) {
    if (!merged.keys.containsAll(original.keys)) throw IOException("Incomplete scan of download folder")
}

internal val imageName = Regex("""[0-9]+\.[a-zA-Z0-9]+""")

class DownloadManager private constructor(context: Context) : ContextWrapper(context) {

    companion object {
        @Volatile private var instance: DownloadManager? = null

        fun getInstance(context: Context) =
            instance ?: synchronized(this) {
                instance ?: DownloadManager(context).also { instance = it }
            }
    }

    val defaultDownloadFolder: FileX by lazy {
        FileX(this, getExternalFilesDir(null) ?: throw IOException("Default storage unavailable"))
    }

    // Only an explicit default selection may resolve to the app's own directory.
    // Opening a tree can fail temporarily, even for an existing persisted grant.
    private fun selectedFolder(): FileX? = runCatching {
        val selected = settings.value.downloadFolder
        if (selected.isEmpty()) defaultDownloadFolder else FileX(this, selected)
    }.getOrNull()

    val downloadFolder: FileX
        get() = selectedFolder() ?: throw IOException("Download folder unavailable")

    // documentfilex appends a child to a file URI as if it were already encoded, so
    // a gallery title with a `%` in it decodes into a different path, or into one
    // with a NUL in it that no file can be created at.
    private fun FileX.directChild(name: String): FileX? = kotlin.runCatching {
        if (this is RawFileX) {
            val child = File(this, name)
            if (child.canonicalFile != File(canonicalFile, name)) return@runCatching null
            FileX(this@DownloadManager, child)
        } else {
            getChild(name).takeIf { it.uri != uri }
        }
    }.getOrNull()

    fun downloadFolderChild(name: String): FileX {
        require(isSafeDownloadName(name))
        return requireNotNull(downloadFolder.directChild(name))
    }

    private val queuePrefs by lazy { getSharedPreferences("download_queue", Context.MODE_PRIVATE) }
    private val failurePrefs by lazy { getSharedPreferences("download_failures", Context.MODE_PRIVATE) }
    private val queues = mutableMapOf<String, DownloadQueue>()

    private fun queueFor(folder: String) = queues.getOrPut(folder) {
        val history = DownloadFailureHistory(
            load = { failurePrefs.getString(folder, null) },
            titleOf = { id ->
                val metadata = Cache.instances[id]?.metadata
                metadata?.galleryInfo?.takeIf { it.id.toIntOrNull() == id }?.displayTitle
                    ?: metadata?.galleryBlock?.takeIf { it.id == id }?.displayTitle
            },
            persist = { data -> failurePrefs.edit { putString(folder, data) } },
            // The KTX editor discards the commit result needed by the confirmation dialog.
            erase = { failurePrefs.edit().remove(folder).commit() },
        )
        DownloadQueue(queuePrefs.getString(folder, null) ?: "{}", history) { data ->
            queuePrefs.edit { putString(folder, data) }
        }
    }

    // A paused item must never silently resume into a different destination.
    internal val queue: DownloadQueue
        @Synchronized get() = queueFor(settings.value.downloadFolder.ifEmpty {
            // The queue is private. Its key is still needed when the primary
            // volume is detached, but that does not authorize writing to it.
            selectedFolder()?.uri?.toString() ?: Uri.fromFile(
                File(Environment.getExternalStorageDirectory(), "Android/data/$packageName/files")
            ).toString()
        })

    fun isPending(galleryID: Int): Boolean = galleryID in queue.items

    @Synchronized
    fun hasPendingSaveElsewhere(galleryID: Int): Boolean {
        val selected = queue
        return queuePrefs.all.keys.any { key ->
            val other = queueFor(key)
            other !== selected && galleryID in other.items
        }
    }

    @Synchronized
    fun ownsReservation(galleryID: Int, folder: String): Boolean {
        val root = selectedFolder() ?: return false
        if (downloadFolderMapState(root).value[galleryID] != folder || loadedRoot != root.uri) return false
        val target = root.directChild(folder) ?: return false
        return if (isArchiveName(folder)) !target.exists() || target.isFile
            else target.isDirectory && (target.list()?.isEmpty() == true || target.ownedMetadata(galleryID, false) != null)
    }

    // Cache paths are shared by all download locations, including locations
    // other than the one currently selected in Settings.
    @Synchronized
    fun hasPendingSaveAnywhere(galleryID: Int): Boolean =
        isPending(galleryID) || hasPendingSaveElsewhere(galleryID)

    private var loadedRoot: Uri? = null
    private var visibleFolder: String? = null

    // An ordered map in snapshot state, rather than a SnapshotStateMap: a screen
    // listing the downloads has to follow them being added and removed from the
    // reader and the settings screen, and has to list them in the order they
    // were downloaded, which a hash map does not keep.
    //
    // Built with the manager rather than on first read: a read-only snapshot --
    // what snapshotFlow reads the map in -- cannot see a state object that came
    // into existence after it was taken.
    private val downloadFolderMapInstance =
        mutableStateOf(emptyMap<Int, String>(), referentialEqualityPolicy())

    val downloadFolderMap: Map<Int, String>
        get() = downloadFolderMapState().value

    // FileX.list() can turn a failed provider query into an empty list. An
    // unconfirmed lookup must not allow a new empty index to replace an old one.
    internal fun FileX.confirmedNames(): Set<String> {
        if (this is RawFileX) return list()?.toSet() ?: throw IOException("Unreadable folder")
        val parent = if (DocumentsContract.isDocumentUri(this@DownloadManager, uri))
            DocumentsContract.getDocumentId(uri) else DocumentsContract.getTreeDocumentId(uri)
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(uri, parent)
        val fields = arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
        val names = mutableSetOf<String>()
        contentResolver.query(children, fields, null, null, null)?.use { rows ->
            while (rows.moveToNext()) names += rows.getString(0) ?: throw IOException("Missing name")
            if (rows.extras.getBoolean(DocumentsContract.EXTRA_LOADING) ||
                rows.extras.containsKey(DocumentsContract.EXTRA_ERROR)) throw IOException("Incomplete folder")
        } ?: throw IOException("Unreadable folder")
        return names
    }

    private fun FileX.readIndex(): Map<Int, String>? = runCatching {
        if (!isDirectory || !canRead()) return null
        val index = directChild(".download")
        if (index == null || !index.exists()) return if (".download" !in confirmedNames()) emptyMap() else null
        if (!index.isFile) return null
        Json.decodeFromString<Map<Int, String>>(index.readText() ?: return null).safeDownloadEntries()
    }.getOrNull()

    @Synchronized
    private fun downloadFolderMapState(root: FileX? = selectedFolder()): MutableState<Map<Int, String>> {
        val folder = settings.value.downloadFolder
        if (root != null && loadedRoot == root.uri && visibleFolder == folder) return downloadFolderMapInstance

        val data = root?.readIndex()
        loadedRoot = if (data != null) root.uri else null
        // Preserve the last good view of this folder during an outage. Never
        // publish another location's entries or memoize a failed lookup.
        if (data != null || visibleFolder != folder) {
            visibleFolder = folder
            Snapshot.global {
                val next = data.orEmpty()
                if (downloadFolderMapInstance.value.entries.toList() != next.entries.toList())
                    downloadFolderMapInstance.value = next
            }
        }
        return downloadFolderMapInstance
    }

    @Synchronized
    internal fun refreshDownloadFolder(): Boolean {
        loadedRoot = null
        downloadFolderMapState()
        return loadedRoot != null
    }

    private fun writable(root: FileX): Boolean = runCatching {
        root.isDirectory && root.canRead() && root.canWrite()
    }.getOrDefault(false)

    /** Rewrites `.download`, whose key order is the order things were downloaded. */
    @Synchronized
    private fun update(root: FileX = downloadFolder, transform: (Map<Int, String>) -> Map<Int, String>) {
        val state = downloadFolderMapState(root)
        if (loadedRoot != root.uri) throw IOException("Download index unavailable")
        writeIndex(root, transform(state.value))
    }

    private fun writeIndex(root: FileX, folders: Map<Int, String>) {
        if (!writable(root)) throw IOException("Download folder unavailable")
        val index = root.directChild(".download") ?: throw IOException("Invalid download index")
        index.writeRecord(Json.encodeToString(folders).encodeToByteArray())
        loadedRoot = root.uri
        downloadFolderMapInstance.value = folders
    }

    /** Replaces every entry, for the settings screen rebuilding them from the folders. */
    fun replaceDownloadFolders(folders: Map<Int, String>) = update { folders.safeDownloadEntries() }

    @Synchronized
    internal fun replaceRecoveredFolders(
        root: FileX, original: Map<Int, String>, recovered: Map<Int, String>,
        scannedNames: Set<String>? = null,
    ): Boolean {
        if (DownloadService.hasJobs() || root.uri != downloadFolder.uri ||
            original !== downloadFolderMapState(root).value) return false

        val pending = queue.items
        if (pending.values.any { it.status == TransferStatus.ACTIVE }) return false
        val names = root.confirmedNames()
        if (scannedNames != null && names != scannedNames) throw IOException("Download folder changed during recovery")
        val merged = mergeRecoveredFolders(original, recovered, pending.keys).withUnpublishedArchives(pending, names)
        requireRecoveredTitles(original, merged)
        if (loadedRoot == root.uri && root.readIndex() != original)
            throw IOException("Download index changed during recovery")
        if (merged.isEmpty() && loadedRoot != root.uri) throw IOException("No recoverable downloads")
        if (loadedRoot != root.uri) {
            // Manual recovery can replace malformed JSON after a successful
            // scan, but a read failure alone never authorizes replacement.
            val text = root.directChild(".download")?.takeIf { it.isFile }?.readText()
                ?: throw IOException("Cannot read download index")
            if (runCatching { Json.decodeFromString<Map<Int, String>>(text) }.isSuccess) return false
        }
        writeIndex(root, merged)
        return true
    }

    /**
     * Reorders the downloads by when each folder was last modified, oldest first.
     * Queries every folder, so keep it off the main thread.
     */
    fun restoreDownloadOrder() = update { folders ->
        folders.entries
            .map { it to (downloadFolder.directChild(it.value)?.lastModified() ?: 0L) }
            .sortedBy { (_, lastModified) -> lastModified }
            .associate { (entry, _) -> entry.key to entry.value }
    }

    /** A gallery being saved, as opposed to one merely being cached for the reader. */
    @Synchronized
    fun isDownloading(galleryID: Int): Boolean =
        downloadFolderMap.containsKey(galleryID) && DownloadService.isDownloading(galleryID)

    fun isSaved(galleryID: Int): Boolean = downloadFolderMap.containsKey(galleryID)

    @Synchronized
    fun getDownloadFolder(galleryID: Int): FileX? = selectedFolder()?.let { root ->
        downloadFolderMapState(root).value[galleryID]
            ?.takeUnless { isArchiveName(it) }
            ?.let { if (loadedRoot == root.uri) root.directChild(it) else null }
    }

    /**
     * The zip [galleryID] is saved into, for a download saved as an archive. It
     * only exists once the gallery is complete and has been packed into it.
     */
    @Synchronized
    fun getDownloadArchive(galleryID: Int): FileX? = selectedFolder()?.let { root ->
        downloadFolderMapState(root).value[galleryID]
            ?.takeIf { isArchiveName(it) }
            ?.let { if (loadedRoot == root.uri) root.directChild(it) else null }
    }

    /**
     * Registers [galleryID] as a download and creates the folder it is saved to.
     *
     * Suspends rather than launching: a download that starts before its folder is
     * registered writes to the cache and never moves, since the move is skipped for
     * a gallery [getDownloadFolder] doesn't answer for.
     *
     * A gallery that is already a download keeps the name it was saved under, so
     * that saving it again -- from the reader, say -- never leaves the files it
     * already has behind under a name nothing points at.
     */
    suspend fun addDownloadFolder(galleryID: Int): Boolean = withContext(Dispatchers.IO) {
        val root = selectedFolder() ?: return@withContext false
        if (!writable(root) || hasPendingSaveElsewhere(galleryID)) return@withContext false
        val formatted = if (isSaved(galleryID)) null else
            Cache.getInstance(this@DownloadManager, galleryID).getGalleryBlock(forDownload = true)?.formatDownloadFolder()

        register(galleryID, formatted)
    }

    @Synchronized
    private fun register(galleryID: Int, formatted: String?): Boolean {
        val root = downloadFolder
        val folders = downloadFolderMapState(root).value
        if (loadedRoot != root.uri || !writable(root) || hasPendingSaveElsewhere(galleryID)) return false
        var base = formatted
        var archive = settings.value.downloadArchive
        folders[galleryID]?.let { name ->
            val target = root.directChild(name) ?: return false
            archive = isArchiveName(name)
            if (!target.exists()) {
                if (archive) queue.rememberArchive(galleryID, name)
                return archive || target.mkdir()
            }
            if (!archive && target.isDirectory && target.list()?.isEmpty() == true) return true
            if (target.ownedMetadata(galleryID, archive) != null) return true

            // Pre-1.1.5 folders have no mirror. Retry a damaged record in a
            // new folder, leaving every file in the unverified folder alone.
            if (archive) {
                if (!target.isFile || target.archivedMetadata() != null) return false
                return registerNew(root, galleryID, name.dropLast(ARCHIVE_EXTENSION.length), archive = true)
            }
            if (!target.isDirectory) return false
            val primary = target.directChild(".metadata") ?: return false
            if (primary.readGalleryMetadata() != null) return false
            val fallback = target.directChild(METADATA_BACKUP) ?: return false
            if (fallback.readGalleryMetadata() != null) return false
            base = name
        }

        val stem = base?.takeIf(::isSafeDownloadName) ?: return false
        return registerNew(root, galleryID, stem, archive)
    }

    // Never overwrite an existing archive that could not be verified.
    @Synchronized
    fun reserveReplacementArchive(galleryID: Int, expectedName: String): String {
        val root = downloadFolder
        if (!isArchiveName(expectedName) || !ownsReservation(galleryID, expectedName) ||
            hasPendingSaveElsewhere(galleryID) ||
            !registerNew(root, galleryID, expectedName.dropLast(ARCHIVE_EXTENSION.length), archive = true)
        ) throw IOException("Cannot reserve replacement ZIP")
        return downloadFolderMapState(root).value.getValue(galleryID)
    }

    // Document providers do not guarantee an atomic replacement. Switch the
    // index only after the new file was verified, retaining the original ZIP.
    @Synchronized
    internal fun useRepairedArchive(id: Int, original: FileX, replacement: FileX) {
        val root = downloadFolder
        val name = replacement.name
        if (!isSafeDownloadName(name) || !isArchiveName(name) ||
            root.directChild(name)?.uri != replacement.uri || getDownloadArchive(id)?.uri != original.uri ||
            hasPendingSaveElsewhere(id)) throw InvalidDownload()
        update(root) { existing ->
            if (existing.values.any { it.downloadNameKey() == name.downloadNameKey() }) throw InvalidDownload()
            existing + (id to name)
        }
    }

    private fun registerNew(root: FileX, galleryID: Int, stem: String, archive: Boolean): Boolean {
        val reservations = if (archive) queue else null
        val folders = downloadFolderMapState(root).value
        val extension = if (archive) ARCHIVE_EXTENSION else ""
        val taken = folders.values.mapTo(hashSetOf()) { it.downloadNameKey() }
        var attempt = 0
        while (true) {
            val suffix = when (attempt) {
                0 -> ""
                1 -> " ($galleryID)"
                else -> " ($galleryID-$attempt)"
            }
            attempt++
            val name = stem + suffix + extension
            if (isArchiveName(name) != archive || name.downloadNameKey() in taken) continue
            val target = root.directChild(name) ?: return false
            if (target.exists()) continue
            // An archive is created only after all its pages are cached.
            if (!archive && !target.mkdir()) return false
            update(root) { it + (galleryID to name) }
            reservations?.rememberArchive(galleryID, name)
            return true
        }
    }

    private fun FileX.ownedMetadata(galleryID: Int, archive: Boolean): Metadata? {
        val metadata = when {
            archive && isFile -> archivedMetadata()
            !archive && isDirectory -> directChild(".metadata")?.readGalleryMetadata()
                ?: directChild(METADATA_BACKUP)?.readGalleryMetadata()
            else -> null
        }
        return metadata?.takeIf { it.belongsTo(galleryID) }
    }

    private fun FileX.deleteAndCheck(): Boolean {
        if (!delete()) return false
        invalidate()
        return !exists()
    }

    /** Only a matching record authorizes deleting files, never the index alone. */
    private fun FileX.removeOwnedFiles(galleryID: Int, archive: Boolean): Boolean {
        if (archive) return ownedMetadata(galleryID, true) != null && deleteAndCheck()
        if (!isDirectory) return false
        val names = confirmedNames()
        // Cancellation or a previous failed directory removal may leave an
        // empty reservation. Never recursively remove an unrecognized folder.
        if (names.isEmpty()) return deleteAndCheck()
        val metadata = ownedMetadata(galleryID, false) ?: return false
        val primary = directChild(".metadata") ?: return false
        val mirror = directChild(METADATA_BACKUP) ?: return false
        if (".metadata" in names && !primary.isFile) return false
        val pageNames = metadata.imageList.orEmpty().filterNotNull()
            .filterTo(hashSetOf()) { imageName.matches(it) && it in names }
        val pages = pageNames.map { name ->
            directChild(name)?.takeIf { it.isFile } ?: return false
        }

        // Keep the record until every page is gone so a partial failure is retryable.
        for (page in pages) if (!page.deleteAndCheck()) return false
        if (mirror.readGalleryMetadata()?.belongsTo(galleryID) == true && !mirror.deleteAndCheck()) return false
        if (".metadata" in names && !primary.deleteAndCheck()) return false
        invalidate()
        val remaining = confirmedNames()
        if (remaining.any { it in pageNames || it == ".metadata" }) return false
        // Files the user added to the folder stay in place.
        return remaining.isNotEmpty() || deleteAndCheck()
    }

    internal var trashRevision by mutableIntStateOf(0)
        private set

    private fun FileX.ledger() = TrashLedger(noBackupFilesDir, uri.toString())

    // If the process stopped between writes, the current download always wins.
    // A stale receipt can never authorize removing a live entry.
    @Synchronized
    internal fun trashEntries(root: FileX = downloadFolder): List<TrashedDownload> {
        check(root.uri == downloadFolder.uri)
        val current = downloadFolderMapState(root).value
        val active = current.values.mapTo(hashSetOf()) { it.downloadNameKey() }
        return root.ledger().read().filterNot { it.name.downloadNameKey() in active }
    }

    // Require a readable index on the selected volume. An unmounted card can
    // leave an empty but enumerable directory at the same path.
    @Synchronized
    internal fun missingTrashEntries(records: List<TrashedDownload>): Set<TrashedDownload> = runCatching {
        if (records.isEmpty()) return emptySet()
        val root = downloadFolder
        val current = root.currentIndex()
        val names = root.confirmedNames()
        if (".download" !in names || current.any { (id, name) -> !isPending(id) && name !in names })
            return emptySet()
        val occupied = names.mapTo(hashSetOf()) { it.downloadNameKey() }
        records.filterTo(mutableSetOf()) { entry ->
            entry.isValidFor(root.uri.toString()) && entry.name.downloadNameKey() !in occupied &&
                root.directChild(entry.name)?.exists() == false
        }
    }.getOrDefault(emptySet())

    internal fun forgetMissingTrash(entry: TrashedDownload): Boolean = runCatching {
        DownloadService.tryWhileIdle(entry.id) {
            synchronized(this) {
                val root = downloadFolder
                if (!entry.isValidFor(root.uri.toString())) return@tryWhileIdle false
                val ledger = root.ledger()
                val records = ledger.read()
                if (entry !in records || entry !in missingTrashEntries(listOf(entry))) return@tryWhileIdle false
                ledger.save(records - entry)
                trashRevision++
                true
            }
        }
    }.getOrDefault(false)

    private fun FileX.trashStamp(metadata: Metadata): String {
        val size = if (isFile) "${length()}:${lastModified()}" else ""
        return (size + Json.encodeToString(metadata)).trashDigest()
    }

    private fun FileX.currentIndex(): Map<Int, String> {
        check(uri == downloadFolder.uri && writable(this))
        val current = downloadFolderMapState(this).value
        check(loadedRoot == uri && readIndex() == current)
        return current
    }

    // The service already holds GalleryAccess. Keep the actual pages in place,
    // including files on providers that cannot rename or copy whole directories.
    internal fun moveToTrash(id: Int): Boolean = runCatching {
        val root = downloadFolder
        val name = downloadFolderMapState(root).value[id]
        if (name == null) return isPending(id) && root.uri == downloadFolder.uri && writable(root)
        val target = root.directChild(name) ?: return false
        if (!target.exists() || (target.isDirectory && target.confirmedNames().isEmpty())) {
            // There is nothing to restore for an unpublished ZIP or an empty reservation.
            // Do not call the permanent deletion path if a file appears during cancellation.
            if (!target.exists() && name in root.confirmedNames()) return false
            synchronized(this) {
                val current = root.currentIndex()
                if (current[id] != name) return false
                if (target.exists() && (!target.isDirectory || target.confirmedNames().isNotEmpty() ||
                        !target.deleteAndCheck())) return false
                writeIndex(root, current - id)
            }
            return true
        }
        val metadata = target.ownedMetadata(id, isArchiveName(name)) ?: return false
        val title = metadata.galleryInfo?.displayTitle ?: metadata.galleryBlock?.displayTitle ?: name
        val stamp = target.trashStamp(metadata)
        synchronized(this) {
            val current = root.currentIndex()
            if (current[id] != name) return false
            val record = TrashedDownload(root.uri.toString(), id, name, title, System.currentTimeMillis(),
                stamp, queue.items[id])
            check(record.isValidFor(root.uri.toString()))
            root.ledger().save(trashEntries(root) + record)
            writeIndex(root, current - id)
            if (Downloads.reading != id) Cache.instances.remove(id)
            trashRevision++
        }
        true
    }.getOrDefault(false)

    internal fun restoreTrashed(entry: TrashedDownload): Boolean = runCatching {
        DownloadService.tryWhileIdle(entry.id) {
            val root = downloadFolder
            if (!entry.isValidFor(root.uri.toString()) || Downloads.reading == entry.id) return@tryWhileIdle false
            val target = root.directChild(entry.name) ?: return@tryWhileIdle false
            val metadata = target.ownedMetadata(entry.id, isArchiveName(entry.name)) ?: return@tryWhileIdle false
            if (target.trashStamp(metadata) != entry.stamp) return@tryWhileIdle false
            synchronized(this) {
                val current = root.currentIndex()
                val records = trashEntries(root)
                if (entry !in records || entry.conflictsWith(current) || hasPendingSaveAnywhere(entry.id) ||
                    DownloadService.isDownloading(entry.id)) return@tryWhileIdle false
                writeIndex(root, current + (entry.id to entry.name))
                Cache.instances.remove(entry.id)
                Downloads.forget(entry.id)
                entry.pending?.let { queue.restorePaused(entry.id, it) }
                // The live index protects this file even if receipt cleanup has to wait.
                runCatching { root.ledger().save(records - entry) }
                trashRevision++
                true
            }
        }
    }.getOrDefault(false)

    internal fun purgeTrashed(entry: TrashedDownload): Boolean = runCatching {
        DownloadService.tryWhileIdle(entry.id) {
            val root = downloadFolder
            if (!entry.isValidFor(root.uri.toString())) return@tryWhileIdle false
            val target = root.directChild(entry.name) ?: return@tryWhileIdle false
            val archive = isArchiveName(entry.name)
            val metadata = target.ownedMetadata(entry.id, archive) ?: return@tryWhileIdle false
            if (target.trashStamp(metadata) != entry.stamp) return@tryWhileIdle false
            synchronized(this) {
                root.currentIndex()
                if (entry !in trashEntries(root)) return@tryWhileIdle false
            }
            // Delete only the registered pages of this exact copy. A new download
            // with the same gallery ID can still have its own files and cache.
            if (!target.removeOwnedFiles(entry.id, archive)) return@tryWhileIdle false
            synchronized(this) {
                val ledger = root.ledger()
                ledger.save(ledger.read() - entry)
                trashRevision++
            }
            true
        }
    }.getOrDefault(false)


    // GalleryAccess serializes per-work I/O. Only the final index change needs
    // the manager lock, so an unrelated cache lookup can proceed during deletion.
    fun deleteDownloadFolder(galleryID: Int, deleteCache: Boolean = false): Boolean {
        return try {
            val root = selectedFolder() ?: return false
            if (!writable(root)) return false
            val name = downloadFolderMapState(root).value[galleryID]
            if (loadedRoot != root.uri) return false
            if (name != null) {
                val target = root.directChild(name) ?: return false
                if (target.exists()) {
                    if (!target.removeOwnedFiles(galleryID, isArchiveName(name))) return false
                } else {
                    // A paused ZIP might not yet exist. A failed lookup alone is
                    // insufficient evidence when access to the folder was lost.
                    if (root.list()?.contains(name) != false) return false
                }
            } else if (!isPending(galleryID) && !deleteCache) {
                return false
            }
            // Another destination's unfinished ZIP may depend on these pages.
            if (deleteCache && !hasPendingSaveElsewhere(galleryID) && !Cache.delete(this, galleryID))
                return false
            if (name != null) update(root) {
                if (it[galleryID] != name) throw IOException("Download destination changed")
                it - galleryID
            }
            true
        } catch (_: Exception) {
            false
        }
    }
}
