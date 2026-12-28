/*
 *     Pupil, Hitomi.la viewer for Android
 *     Copyright (C) 2019  tom5079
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

package xyz.quaver.pupil.ui.compose

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.FactCheck
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import xyz.quaver.pupil.R
import xyz.quaver.pupil.hitomi.displayTitle
import xyz.quaver.pupil.services.DownloadService
import xyz.quaver.pupil.services.TrashCleanupWorker
import xyz.quaver.pupil.ui.viewmodel.DownloadAuditViewModel
import xyz.quaver.pupil.ui.viewmodel.DownloadsViewModel
import xyz.quaver.pupil.util.downloader.Cache
import xyz.quaver.pupil.util.downloader.DownloadManager
import xyz.quaver.pupil.util.downloader.DownloadQueue
import xyz.quaver.pupil.util.downloader.DownloadState
import xyz.quaver.pupil.util.downloader.Downloads
import xyz.quaver.pupil.util.downloader.PendingDownload
import xyz.quaver.pupil.util.downloader.QueueMove
import xyz.quaver.pupil.util.downloader.TransferStatus
import xyz.quaver.pupil.util.downloader.message

/** Galleries with a download folder, most recently downloaded first. */
@Composable
fun DownloadsScreen(
    onBrowse: () -> Unit,
    modifier: Modifier = Modifier,
    onGalleryClick: (Int) -> Unit = {},
    onShowDetail: (Int) -> Unit = {},
    viewModel: DownloadsViewModel = viewModel(),
) {
    GalleryList(
        title = stringResource(R.string.main_drawer_downloads),
        viewModel = viewModel,
        modifier = modifier,
        onGalleryClick = onGalleryClick,
        onShowDetail = onShowDetail,
        onBrowse = onBrowse,
        emptyMessage = stringResource(R.string.downloads_empty),
        noMatchMessage = stringResource(R.string.downloads_no_match),
        leadingContent = {
            Column {
                DownloadFolderWarning()
                DownloadControls()
            }
        },
    )
}

/** A card can be reinserted or its tree permission restored while the app is open. */
@Composable
private fun DownloadFolderWarning() {
    val manager = DownloadManager.getInstance(LocalContext.current.applicationContext)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val queue = manager.queue
    var available by remember(queue) { mutableStateOf(true) }
    var retry by remember { mutableIntStateOf(0) }
    LaunchedEffect(queue, lifecycle, retry) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            available = withContext(Dispatchers.IO) { manager.refreshDownloadFolder() }
        }
    }
    if (!available) {
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                stringResource(R.string.storage_scan_failed),
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodyMedium,
            )
            TextButton(onClick = { retry++ }) { Text(stringResource(R.string.reader_fab_retry)) }
        }
    }
}

private enum class LibrarySheet { AUDIT, HISTORY, TRASH }

@Composable
internal fun DownloadLibraryTools(compact: Boolean = false, model: DownloadAuditViewModel = viewModel()) {
    val manager = DownloadManager.getInstance(LocalContext.current.applicationContext)
    val queue = manager.queue
    val scan = model.session?.takeIf { it.destination === queue }
    var menu by remember(queue) { mutableStateOf(false) }
    var sheet by rememberSaveable(queue) { mutableStateOf<LibrarySheet?>(null) }
    LaunchedEffect(queue) {
        if (model.session?.destination?.let { it !== queue } == true) model.reset()
        withContext(Dispatchers.IO) { runCatching { TrashCleanupWorker.clean(manager) } }
    }

    val auditTitle = stringResource(when {
        scan == null -> R.string.audit_all
        scan.result == null -> R.string.audit_running
        else -> R.string.audit_results
    })
    Box {
        TextButton(
            onClick = { menu = true }, modifier = Modifier.heightIn(min = 48.dp),
            contentPadding = PaddingValues(horizontal = 6.dp),
        ) {
            Text(stringResource(if (compact) R.string.download_tools else R.string.download_manage))
            Icon(Icons.Default.ExpandMore, null)
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(
                text = { Text(auditTitle) },
                leadingIcon = { Icon(Icons.AutoMirrored.Filled.FactCheck, null) },
                onClick = {
                    menu = false
                    if (scan == null) model.start()
                    sheet = LibrarySheet.AUDIT
                },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.failure_history)) },
                leadingIcon = { Icon(Icons.Default.History, null) },
                onClick = { menu = false; sheet = LibrarySheet.HISTORY },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.trash_title)) },
                leadingIcon = { Icon(Icons.Default.DeleteOutline, null) },
                onClick = { menu = false; sheet = LibrarySheet.TRASH },
            )
        }
    }

    // A menu closes before the selected sheet does. Keep the sheet outside its composition.
    when (sheet) {
        LibrarySheet.AUDIT -> if (scan != null) DownloadAuditSheet(model, scan) { sheet = null }
        LibrarySheet.HISTORY -> DownloadFailureSheet(queue) { sheet = null }
        LibrarySheet.TRASH -> TrashSheet(manager) { sheet = null }
        null -> Unit
    }
}

/** Independent of the search, current page and even whether a folder could be created. */
@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
internal fun DownloadControls() {
    val context = LocalContext.current
    val manager = DownloadManager.getInstance(context.applicationContext)
    val queue = manager.queue
    val tasks = queue.items
    val results = queue.lastChecks
    if (results.isNotEmpty()) {
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                stringResource(R.string.download_verified, results.size, results.values.sum()),
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodyMedium,
            )
            IconButton(onClick = queue::dismissChecks) {
                Icon(Icons.Default.Close, stringResource(R.string.close))
            }
        }
    }
    var expanded by rememberSaveable(queue) { mutableStateOf(false) }
    val failed = tasks.values.count { it.status == TransferStatus.FAILED }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.End,
    ) {
        if (tasks.isNotEmpty()) {
            val pad = PaddingValues(horizontal = 4.dp, vertical = 8.dp)
            TextButton(
                onClick = { expanded = true }, modifier = Modifier.weight(1f).heightIn(min = 48.dp), contentPadding = pad,
            ) {
                Text(stringResource(R.string.queue_count, tasks.size))
            }
            if (failed > 0) {
                TextButton(
                    onClick = rememberDownloadPermission {
                        if (manager.queue === queue) DownloadService.retryFailed(context)
                    },
                    modifier = Modifier.weight(1.4f).heightIn(min = 48.dp),
                    contentPadding = pad,
                ) {
                    Text(stringResource(R.string.queue_retry_count, failed), color = MaterialTheme.colorScheme.error)
                }
            }
        }
        DownloadLibraryTools(compact = tasks.isNotEmpty())
    }
    if (tasks.isEmpty()) return
    LaunchedEffect(queue) { DownloadService.recoverCompletedArchives(context.applicationContext) }

    if (expanded) {
        ModalBottomSheet(
            onDismissRequest = { expanded = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    stringResource(R.string.download_manage),
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleLarge,
                )
                IconButton(onClick = { expanded = false }) {
                    Icon(Icons.Default.Close, stringResource(R.string.close))
                }
            }
            val waiting = tasks.filterValues { it.waiting }.keys.toList()
            val paused = queue.ids(TransferStatus.PAUSED).toList()
            FlowRow(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                if (tasks.values.any { it.status == TransferStatus.ACTIVE }) {
                    TextButton(onClick = { DownloadService.pauseAll(context) }) {
                        Icon(Icons.Default.Pause, null)
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.queue_pause_all))
                    }
                }
                if (paused.isNotEmpty()) {
                    TextButton(onClick = rememberDownloadPermission { DownloadService.resumeAll(context) }) {
                        Icon(Icons.Default.PlayArrow, null)
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.queue_resume_all))
                    }
                }
            }
            LazyColumn {
                items(tasks.keys.toList(), key = { it }) { id ->
                    val item = tasks.getValue(id)
                    val metadata = Cache.instances[id]?.metadata
                    val title = metadata?.galleryInfo?.displayTitle ?: metadata?.galleryBlock?.displayTitle
                        ?: manager.downloadFolderMap[id] ?: "#$id"
                    val group = if (item.waiting) waiting else paused
                    val position = group.indexOf(id)
                    DownloadRow(id, title, item, position + 1)
                    if (position >= 0 && (group.size > 1 || (!item.waiting && waiting.isNotEmpty())))
                        QueueActions(queue, id, item, position, group.lastIndex)
                    HorizontalDivider(Modifier.padding(horizontal = 20.dp))
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun QueueActions(queue: DownloadQueue, id: Int, task: PendingDownload, position: Int, last: Int) {
    val context = LocalContext.current
    FlowRow(
        modifier = Modifier.fillMaxWidth().padding(start = 12.dp, end = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        val prioritize: () -> Unit = if (task.waiting) {
            { queue.move(id, task, QueueMove.FIRST) }
        } else rememberDownloadPermission { DownloadService.resumeFirst(context, id) }
        TextButton(onClick = prioritize, enabled = !task.waiting || position > 0) {
            Text(stringResource(if (task.verifying) R.string.queue_verify_first else R.string.queue_first))
        }
        if (last > 0) {
            Row {
                IconButton(onClick = { queue.move(id, task, QueueMove.UP) }, enabled = position > 0) {
                    Icon(Icons.Default.ArrowUpward, stringResource(R.string.queue_up))
                }
                IconButton(onClick = { queue.move(id, task, QueueMove.DOWN) }, enabled = position < last) {
                    Icon(Icons.Default.ArrowDownward, stringResource(R.string.queue_down))
                }
            }
        }
    }
}

@Composable
private fun DownloadRow(id: Int, title: String, item: PendingDownload, position: Int) {
    val context = LocalContext.current
    val state = Downloads.state(id)
    val status = item.status
    val pages = state as? DownloadState.Downloading
    val total = pages?.total ?: item.total
    val completed = pages?.completed ?: item.completed
    val progress = if (total > 0) stringResource(R.string.gallery_download_progress, completed, total) else ""
    val label = when (status) {
        TransferStatus.PAUSED -> stringResource(R.string.download_paused)
        TransferStatus.FAILED -> stringResource(item.reason?.message() ?: R.string.download_save_failed)
        TransferStatus.ACTIVE -> if (item.waiting) stringResource(
            if (item.verifying) R.string.queue_verify_waiting else R.string.queue_waiting, position
        ) else stringResource(
            when {
                state is DownloadState.Packing -> R.string.download_packing
                item.verifying -> R.string.download_verifying
                else -> R.string.reader_notification_text
            }
        )
    }
    var confirmRemove by rememberSaveable(id) { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
            Text(
                if (progress.isBlank()) label else "$label  $progress",
                style = MaterialTheme.typography.bodySmall,
                color = if (status == TransferStatus.FAILED) MaterialTheme.colorScheme.error
                    else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        when (status) {
            TransferStatus.ACTIVE -> IconButton(onClick = { DownloadService.pause(context, id) }) {
                Icon(Icons.Default.Pause, stringResource(R.string.download_pause))
            }
            TransferStatus.PAUSED -> IconButton(onClick = { DownloadService.resume(context, id) }) {
                Icon(Icons.Default.PlayArrow, stringResource(R.string.download_resume))
            }
            TransferStatus.FAILED -> IconButton(onClick = { DownloadService.resume(context, id) }) {
                Icon(Icons.Default.Refresh, stringResource(R.string.reader_fab_retry))
            }
        }
        IconButton(onClick = {
            if (item.verifying) DownloadService.cancelVerification(context, id) else confirmRemove = true
        }) {
            Icon(Icons.Default.Close, stringResource(
                if (item.verifying) R.string.download_cancel_verify else R.string.gallery_cancel_download
            ))
        }
    }

    if (confirmRemove && !item.verifying) RemoveDownloadDialog(id, title, onDismiss = { confirmRemove = false })
}
