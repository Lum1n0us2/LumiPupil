/*
 *     Pupil, Hitomi.la viewer for Android
 *     Copyright (C) 2026  tom5079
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

package xyz.quaver.pupil.ui.compose.settings

import android.content.Context
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.size
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import xyz.quaver.io.FileX
import xyz.quaver.pupil.R
import xyz.quaver.pupil.histories
import xyz.quaver.pupil.readProgress
import xyz.quaver.pupil.services.DownloadService
import xyz.quaver.pupil.util.byteToString
import xyz.quaver.pupil.util.downloader.CacheUsage
import xyz.quaver.pupil.util.downloader.DownloadManager
import xyz.quaver.pupil.util.downloader.METADATA_BACKUP
import xyz.quaver.pupil.util.downloader.TransferStatus
import xyz.quaver.pupil.util.downloader.archivedMetadata
import xyz.quaver.pupil.util.downloader.belongsTo
import xyz.quaver.pupil.util.downloader.imageCacheUsage
import xyz.quaver.pupil.util.downloader.isArchiveName
import xyz.quaver.pupil.util.downloader.readGalleryMetadata

private enum class ClearTarget { HISTORY, PROGRESS }

private enum class StorageTask { RECOVER_DOWNLOADS, RESTORE_DOWNLOAD_ORDER }

@Composable
fun ManageStorageScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var showCache by rememberSaveable { mutableStateOf(false) }
    var revision by remember { mutableIntStateOf(0) }
    val scan by produceState<Result<List<CacheUsage>>?>(null, revision) {
        value = null
        value = withContext(Dispatchers.IO) {
            runCatching { imageCacheUsage(context.cacheDir) }
        }
    }
    if (showCache) {
        val close = {
            revision++
            showCache = false
        }
        BackHandler(onBack = close)
        ImageCacheScreen(scan, revision, onBack = close, onRefresh = { revision++ })
        return
    }

    var running by remember { mutableStateOf<StorageTask?>(null) }
    var clearTarget by rememberSaveable { mutableStateOf<ClearTarget?>(null) }
    val progressCount = readProgress.progress.size

    val run = { task: StorageTask, work: suspend () -> Unit ->
        running = task
        scope.launch {
            val message = try {
                work()
                android.R.string.ok
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: RecoveryBusy) {
                R.string.recovery_wait
            } catch (_: Exception) {
                R.string.storage_scan_failed
            } finally {
                running = null
            }
            Toast.makeText(context, message, Toast.LENGTH_LONG).show()
        }
    }

    SettingsScaffold(title = stringResource(R.string.settings_manage_storage), onBack = onBack) {
        Preference(
            title = stringResource(R.string.cache_management),
            summary = scan?.getOrNull()?.let { stringResource(R.string.settings_storage_usage, byteToString(it.sumOf(CacheUsage::bytes))) },
            onClick = {
                revision++
                showCache = true
            },
            enabled = running == null,
        )
        Preference(
            title = stringResource(R.string.settings_recover_downloads),
            onClick = if (running == null) {
                { run(StorageTask.RECOVER_DOWNLOADS) { recoverDownloads(context) } }
            } else null,
            leading = progressWhile(running == StorageTask.RECOVER_DOWNLOADS),
        )
        Preference(
            title = stringResource(R.string.settings_restore_download_order),
            summary = stringResource(R.string.settings_restore_download_order_summary),
            onClick = if (running == null) {
                {
                    run(StorageTask.RESTORE_DOWNLOAD_ORDER) {
                        withContext(Dispatchers.IO) { DownloadManager.getInstance(context).restoreDownloadOrder() }
                    }
                }
            } else null,
            leading = progressWhile(running == StorageTask.RESTORE_DOWNLOAD_ORDER),
        )
        Preference(
            title = stringResource(R.string.settings_clear_history),
            summary = stringResource(R.string.settings_clear_history_summary, histories.size),
            enabled = histories.size > 0,
            onClick = { clearTarget = ClearTarget.HISTORY },
        )
        Preference(
            title = stringResource(R.string.settings_clear_progress),
            summary = stringResource(R.string.settings_clear_progress_summary, progressCount),
            enabled = progressCount > 0,
            onClick = { clearTarget = ClearTarget.PROGRESS },
        )
    }

    when (clearTarget) {
        ClearTarget.HISTORY -> ConfirmDialog(
            message = stringResource(R.string.settings_clear_history_alert_message, histories.size),
            onConfirm = { histories.clear() },
            onDismiss = { clearTarget = null },
        )
        ClearTarget.PROGRESS -> ConfirmDialog(
            message = stringResource(R.string.settings_clear_progress_confirm, progressCount),
            onConfirm = { readProgress.clear() },
            onDismiss = { clearTarget = null },
        )
        null -> Unit
    }
}

private fun progressWhile(running: Boolean): (@Composable () -> Unit)? =
    if (running) {
        { LinearProgressIndicator(modifier = Modifier.size(48.dp, 4.dp)) }
    } else null

private class RecoveryBusy : IOException()

internal suspend fun recoverDownloads(context: Context): Unit = withContext(Dispatchers.IO) {
    val manager = DownloadManager.getInstance(context.applicationContext)
    if (DownloadService.hasJobs() || manager.queue.items.values.any { it.status == TransferStatus.ACTIVE })
        throw RecoveryBusy()

    val root = manager.downloadFolder
    val original = manager.downloadFolderMap
    val trashed = manager.trashEntries(root).mapTo(hashSetOf()) { it.name }
    val entries = root.listFiles() ?: throw IOException("Cannot list download folder")
    val recovered = mutableMapOf<Int, String>()
    for (entry in entries) {
        if (entry.name in trashed) continue
        val metadata = when {
            entry.isDirectory -> FileX(context, entry, ".metadata").readGalleryMetadata()
                ?: FileX(context, entry, METADATA_BACKUP).readGalleryMetadata()
            isArchiveName(entry.name) -> FileX(context, entry).archivedMetadata()
            else -> continue
        } ?: continue
        val id = metadata.galleryBlock?.id ?: metadata.galleryInfo?.id?.toIntOrNull() ?: continue
        if (id <= 0 || !metadata.belongsTo(id)) continue
        if (id !in recovered || original[id] == entry.name) recovered[id] = entry.name
    }

    // A failed or incomplete scan must not erase registered downloads. Missing
    // files are normal for paused ZIPs, which are published only after packing.
    val names = entries.mapTo(hashSetOf()) { it.name }
    if (original.any { (id, name) ->
            id !in recovered && !manager.isPending(id) && (name in names || recovered.isEmpty())
        })
        throw IOException("Incomplete scan of download folder")

    if (!manager.replaceRecoveredFolders(root, original, recovered, names)) throw RecoveryBusy()
}
