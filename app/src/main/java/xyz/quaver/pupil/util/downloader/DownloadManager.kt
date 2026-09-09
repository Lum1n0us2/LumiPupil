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
import android.util.Log
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.snapshots.SnapshotStateMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import xyz.quaver.io.FileX
import xyz.quaver.io.util.deleteRecursively
import xyz.quaver.io.util.getChild
import xyz.quaver.io.util.readText
import xyz.quaver.io.util.writeText
import xyz.quaver.pupil.services.DownloadService
import xyz.quaver.pupil.util.Preferences
import xyz.quaver.pupil.util.formatDownloadFolder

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
        get() = kotlin.runCatching {
            FileX(this, Preferences.get<String>("download_folder"))
        }.getOrElse {
            Preferences["download_folder"] = defaultDownloadFolder.uri.toString()
            defaultDownloadFolder
        }

    private var prevDownloadFolder: FileX? = null
    private var downloadFolderMapInstance: SnapshotStateMap<Int, String>? = null

    // Snapshot state, so a screen listing the downloads follows them being
    // added and removed from the reader and the settings screen.
    val downloadFolderMap: MutableMap<Int, String>
        @Synchronized
        get() {
            if (prevDownloadFolder != downloadFolder) {
                prevDownloadFolder = downloadFolder
                downloadFolderMapInstance = run {
                    val file = downloadFolder.getChild(".download")
                    val data = if (file.exists())
                        kotlin.runCatching {
                            file.readText()?.let{ Json.decodeFromString<Map<Int, String>>(it) }
                        }.onFailure { file.delete() }.getOrNull()
                    else
                        null
                    if (data == null) file.createNewFile()

                    mutableStateMapOf<Int, String>().apply { data?.let { putAll(it) } }
                }
            }

            return downloadFolderMapInstance ?: mutableStateMapOf()
        }


    /** A gallery being saved, as opposed to one merely being cached for the reader. */
    @Synchronized
    fun isDownloading(galleryID: Int): Boolean =
        downloadFolderMap.containsKey(galleryID) && DownloadService.isDownloading(galleryID)

    @Synchronized
    fun getDownloadFolder(galleryID: Int): FileX? =
        downloadFolderMap[galleryID]?.let { downloadFolder.getChild(it) }

    /**
     * Registers [galleryID] as a download and creates the folder it is saved to.
     *
     * Suspends rather than launching: a download that starts before its folder is
     * registered writes to the cache and never moves, since the move is skipped for
     * a gallery [getDownloadFolder] doesn't answer for.
     */
    suspend fun addDownloadFolder(galleryID: Int) = withContext(Dispatchers.IO) {
        val name = Cache.getInstance(this@DownloadManager, galleryID).getGalleryBlock()
            ?.formatDownloadFolder() ?: return@withContext

        val folder = downloadFolder.getChild(name)

        downloadFolderMap[galleryID] = name

        downloadFolder.getChild(".download").let { if (!it.exists()) it.createNewFile() }
        downloadFolder.getChild(".download").writeText(Json.encodeToString(downloadFolderMap))

        if (folder.exists()) return@withContext
        folder.mkdir()
    }

    @Synchronized
    fun deleteDownloadFolder(galleryID: Int) {
        downloadFolderMap[galleryID]?.let {
            kotlin.runCatching {
                downloadFolder.getChild(it).deleteRecursively()
                downloadFolderMap.remove(galleryID)

                downloadFolder.getChild(".download").let { if (!it.exists()) it.createNewFile() }
                downloadFolder.getChild(".download").writeText(Json.encodeToString(downloadFolderMap))
            }
        }
    }
}