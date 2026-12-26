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
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.snapshots.Snapshot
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

internal val imageName = Regex("""[0-9]+\.[a-zA-Z0-9]+""")

class DownloadManager private constructor(context: Context) : ContextWrapper(context) {

    companion object {
        @Volatile private var instance: DownloadManager? = null

        fun getInstance(context: Context) =
            instance ?: synchronized(this) {
                instance ?: DownloadManager(context).also { instance = it }
            }
    }

    val defaultDownloadFolder = FileX(this, getExternalFilesDir(null)!!)

    val downloadFolder: FileX
        get() = settings.value.downloadFolder
            .takeIf { it.isNotEmpty() }
            ?.let { runCatching { FileX(this, it) }.getOrNull() }
            ?: defaultDownloadFolder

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
    private val queues = mutableMapOf<String, DownloadQueue>()

    private fun queueFor(folder: String) = queues.getOrPut(folder) {
        DownloadQueue(queuePrefs.getString(folder, null) ?: "{}") {
            queuePrefs.edit().putString(folder, it).apply()
        }
    }

    // A paused item must never silently resume into a different destination.
    internal val queue: DownloadQueue
        @Synchronized get() = queueFor(settings.value.downloadFolder.ifEmpty { defaultDownloadFolder.uri.toString() })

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
        val root = downloadFolder
        if (downloadFolderMapState(root).value[galleryID] != folder) return false
        val target = root.directChild(folder) ?: return false
        return if (isArchiveName(folder)) !target.exists() || target.isFile
            else target.isDirectory && (target.list()?.isEmpty() == true || target.ownedMetadata(galleryID, false) != null)
    }

    // Cache paths are shared by all download locations, including locations
    // other than the one currently selected in Settings.
    @Synchronized
    fun hasPendingSaveAnywhere(galleryID: Int): Boolean =
        isPending(galleryID) || hasPendingSaveElsewhere(galleryID)

    private var prevDownloadFolder: FileX? = null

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

    @Synchronized
    private fun downloadFolderMapState(root: FileX = downloadFolder): MutableState<Map<Int, String>> {
        if (prevDownloadFolder != root) {
            prevDownloadFolder = root

            val data = runCatching {
                root.directChild(".download")?.takeIf { it.isFile }?.readText()?.let {
                    Json.decodeFromString<Map<Int, String>>(it).safeDownloadEntries()
                }
            }.getOrNull()

            // A reader can be inside a read-only snapshot, which refuses writes.
            // The value it goes on to see is the one its snapshot was taken with;
            // the write lands globally and wakes the observers.
            Snapshot.global { downloadFolderMapInstance.value = data.orEmpty() }
        }

        return downloadFolderMapInstance
    }

    /** Rewrites `.download`, whose key order is the order things were downloaded. */
    @Synchronized
    private fun update(root: FileX = downloadFolder, transform: (Map<Int, String>) -> Map<Int, String>) {
        val state = downloadFolderMapState(root)
        val folders = transform(state.value)
        val index = root.directChild(".download") ?: throw IOException("Invalid download index")
        index.writeRecord(Json.encodeToString(folders).encodeToByteArray())
        state.value = folders
    }

    /** Replaces every entry, for the settings screen rebuilding them from the folders. */
    fun replaceDownloadFolders(folders: Map<Int, String>) = update { folders.safeDownloadEntries() }

    @Synchronized
    internal fun replaceRecoveredFolders(root: FileX, original: Map<Int, String>, recovered: Map<Int, String>): Boolean {
        if (DownloadService.hasJobs() || root.uri != downloadFolder.uri ||
            original !== downloadFolderMapState(root).value) return false

        val pending = queue.items
        if (pending.values.any { it.status == TransferStatus.ACTIVE }) return false
        val merged = mergeRecoveredFolders(original, recovered, pending.keys)
        if (merged.isEmpty() && original.isNotEmpty()) return false
        update(root) { merged }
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
    fun getDownloadFolder(galleryID: Int): FileX? = downloadFolder.let { root ->
        downloadFolderMapState(root).value[galleryID]
            ?.takeUnless { isArchiveName(it) }
            ?.let { root.directChild(it) }
    }

    /**
     * The zip [galleryID] is saved into, for a download saved as an archive. It
     * only exists once the gallery is complete and has been packed into it.
     */
    @Synchronized
    fun getDownloadArchive(galleryID: Int): FileX? = downloadFolder.let { root ->
        downloadFolderMapState(root).value[galleryID]
            ?.takeIf { isArchiveName(it) }
            ?.let { root.directChild(it) }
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
        if (hasPendingSaveElsewhere(galleryID)) return@withContext false
        val formatted = if (isSaved(galleryID)) null else
            Cache.getInstance(this@DownloadManager, galleryID).getGalleryBlock()?.formatDownloadFolder()

        register(galleryID, formatted)
    }

    @Synchronized
    private fun register(galleryID: Int, formatted: String?): Boolean {
        val root = downloadFolder
        val folders = downloadFolderMapState(root).value
        if (hasPendingSaveElsewhere(galleryID)) return false
        var base = formatted
        var archive = settings.value.downloadArchive
        folders[galleryID]?.let { name ->
            val target = root.directChild(name) ?: return false
            archive = isArchiveName(name)
            if (!target.exists()) return archive || target.mkdir()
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
        val names = list()?.toSet() ?: return false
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
        val remaining = list() ?: return false
        if (remaining.any { it in pageNames || it == ".metadata" }) return false
        // Files the user added to the folder stay in place.
        return remaining.isNotEmpty() || deleteAndCheck()
    }

    // GalleryAccess serializes per-work I/O. Only the final index change needs
    // the manager lock, so an unrelated cache lookup can proceed during deletion.
    fun deleteDownloadFolder(galleryID: Int, deleteCache: Boolean = false): Boolean {
        return try {
            val root = settings.value.downloadFolder.takeIf { it.isNotEmpty() }
                ?.let { FileX(this, it) } ?: defaultDownloadFolder
            val name = downloadFolderMapState(root).value[galleryID]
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
