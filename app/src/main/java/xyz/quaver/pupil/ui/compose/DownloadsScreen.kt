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
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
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
import xyz.quaver.pupil.ui.viewmodel.DownloadsViewModel
import xyz.quaver.pupil.util.downloader.Cache
import xyz.quaver.pupil.util.downloader.DownloadManager
import xyz.quaver.pupil.util.downloader.DownloadState
import xyz.quaver.pupil.util.downloader.Downloads
import xyz.quaver.pupil.util.downloader.PendingDownload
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
    if (tasks.isEmpty()) return
    LaunchedEffect(queue) { DownloadService.recoverCompletedArchives(context.applicationContext) }

    var expanded by rememberSaveable { mutableStateOf(false) }
    val failed = queue.ids(TransferStatus.FAILED).size
    FlowRow(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        TextButton(onClick = { expanded = true }) {
            Icon(Icons.Default.Download, contentDescription = null)
            Spacer(Modifier.width(6.dp))
            Text(stringResource(R.string.download_manage) + " (" + tasks.size + ")")
        }
        if (failed > 0) {
            TextButton(onClick = { DownloadService.retryFailed(context) }) {
                Icon(Icons.Default.Refresh, contentDescription = null)
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.download_retry_failed) + " (" + failed + ")")
            }
        }
    }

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
            LazyColumn {
                items(tasks.keys.toList(), key = { it }) { id ->
                    val item = tasks.getValue(id)
                    val metadata = Cache.instances[id]?.metadata
                    val title = metadata?.galleryInfo?.displayTitle ?: metadata?.galleryBlock?.displayTitle
                        ?: manager.downloadFolderMap[id] ?: "#$id"
                    DownloadRow(id, title, item)
                    HorizontalDivider(Modifier.padding(horizontal = 20.dp))
                }
            }
        }
    }
}

@Composable
private fun DownloadRow(id: Int, title: String, item: PendingDownload) {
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
        TransferStatus.ACTIVE -> stringResource(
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
