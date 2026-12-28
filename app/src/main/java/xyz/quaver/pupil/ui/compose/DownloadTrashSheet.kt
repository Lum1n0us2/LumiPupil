package xyz.quaver.pupil.ui.compose

import android.text.format.DateFormat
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
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.util.Date
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import xyz.quaver.pupil.R
import xyz.quaver.pupil.services.TrashCleanupWorker
import xyz.quaver.pupil.settings
import xyz.quaver.pupil.util.downloader.DownloadManager
import xyz.quaver.pupil.util.downloader.TrashedDownload

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DownloadLibraryTools() {
    val context = LocalContext.current.applicationContext
    val manager = DownloadManager.getInstance(context)
    val folder = settings.value.downloadFolder
    var open by rememberSaveable(folder) { mutableStateOf(false) }
    LaunchedEffect(folder) {
        withContext(Dispatchers.IO) {
            runCatching { TrashCleanupWorker.clean(manager) }
        }
    }
    FlowRow(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        DownloadAuditButton()
        DownloadFailureHistoryButton(manager.queue)
        TextButton(onClick = { open = true }) {
            Icon(Icons.Default.DeleteOutline, null)
            Spacer(Modifier.width(6.dp))
            Text(stringResource(R.string.trash_title))
        }
    }
    if (open) TrashSheet(manager) { open = false }
}

private data class TrashContents(
    val entries: List<TrashedDownload>,
    val missing: Set<TrashedDownload>,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TrashSheet(manager: DownloadManager, close: () -> Unit) {
    val scope = rememberCoroutineScope()
    var contents by remember { mutableStateOf<TrashContents?>(null) }
    var forget by remember { mutableStateOf<TrashedDownload?>(null) }
    var retry by remember { mutableIntStateOf(0) }
    var readFailed by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf<List<TrashedDownload>?>(null) }
    LaunchedEffect(manager.trashRevision, retry, busy) {
        if (busy) return@LaunchedEffect
        readFailed = false
        contents = withContext(Dispatchers.IO) {
            runCatching {
                val records = manager.trashEntries().asReversed()
                TrashContents(records, manager.missingTrashEntries(records))
            }.getOrNull()
        }
        readFailed = contents == null
    }

    fun applyTo(items: List<TrashedDownload>, action: (TrashedDownload) -> Boolean) {
        if (busy) return
        busy = true
        failed = false
        scope.launch {
            try {
                failed = withContext(Dispatchers.IO) {
                    items.count { ensureActive(); action(it) } != items.size
                }
            } finally {
                busy = false
            }
        }
    }

    // Pass a consistent snapshot to the sheet, including when loading
    // finishes before the dialog's first composition.
    val snapshot = contents
    val list = snapshot?.entries.orEmpty()
    val missing = snapshot?.missing.orEmpty()
    val files = remember(snapshot) { list.filterNot(missing::contains) }
    ModalBottomSheet(
        onDismissRequest = { if (!busy) close() },
        sheetState = rememberModalBottomSheetState(
            skipPartiallyExpanded = true,
            confirmValueChange = { !busy },
        ),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(stringResource(R.string.trash_title), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            IconButton(onClick = close, enabled = !busy) {
                Icon(Icons.Default.Close, stringResource(R.string.close))
            }
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        val inset = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)
        if (failed || readFailed) {
            Text(
                stringResource(if (readFailed) R.string.trash_read_failed else R.string.trash_failed),
                inset, color = MaterialTheme.colorScheme.error,
            )
        }
        when {
            readFailed -> TextButton(onClick = { retry++ }, Modifier.padding(horizontal = 12.dp)) {
                Text(stringResource(R.string.reader_fab_retry))
            }
            snapshot == null -> Text(stringResource(R.string.trash_loading), inset)
            list.isEmpty() -> Text(stringResource(R.string.trash_empty), inset)
            else -> {
                val active = manager.downloadFolderMap
                val taken = remember(active) { active.values.toHashSet() }
                LazyColumn(Modifier.fillMaxWidth()) {
                    item {
                        Text(stringResource(R.string.trash_info), inset, style = MaterialTheme.typography.bodyMedium)
                        if (files.isNotEmpty()) TextButton(
                            onClick = { confirm = files },
                            modifier = Modifier.padding(horizontal = 12.dp),
                            enabled = !busy,
                        ) {
                            Text(stringResource(R.string.trash_clear), color = MaterialTheme.colorScheme.error)
                        }
                    }
                    items(list, key = { it.name }) { entry ->
                        HorizontalDivider(Modifier.padding(horizontal = 20.dp))
                        TrashRow(
                            entry, busy, entry.id in active || entry.name in taken,
                            onRestore = { applyTo(listOf(entry), manager::restoreTrashed) },
                            onPurge = { confirm = listOf(entry) },
                            onForget = if (entry in missing) ({ forget = entry }) else null,
                        )
                    }
                }
            }
        }
    }

    forget?.let { entry ->
        AlertDialog(
            onDismissRequest = { forget = null },
            title = { Text(stringResource(R.string.trash_forget)) },
            text = { Text(stringResource(R.string.trash_forget_confirm, entry.title)) },
            confirmButton = {
                TextButton(onClick = {
                    forget = null
                    applyTo(listOf(entry), manager::forgetMissingTrash)
                }) { Text(stringResource(R.string.trash_forget)) }
            },
            dismissButton = {
                TextButton(onClick = { forget = null }) { Text(stringResource(android.R.string.cancel)) }
            },
        )
    }

    confirm?.let { selection ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text(stringResource(R.string.trash_erase)) },
            text = {
                Text(if (selection.size == 1) stringResource(R.string.trash_confirm_one, selection.single().title)
                    else pluralStringResource(R.plurals.trash_confirm_all, selection.size, selection.size))
            },
            confirmButton = {
                TextButton(onClick = {
                    confirm = null
                    applyTo(selection, manager::purgeTrashed)
                }) {
                    Text(stringResource(R.string.trash_erase), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirm = null }) { Text(stringResource(android.R.string.cancel)) }
            },
        )
    }
}

@Composable
private fun TrashRow(
    entry: TrashedDownload,
    busy: Boolean,
    conflict: Boolean,
    onRestore: () -> Unit,
    onPurge: () -> Unit,
    onForget: (() -> Unit)?,
) {
    val context = LocalContext.current
    val expiry = DateFormat.getDateFormat(context).format(Date(entry.expiresAt))
    Row(
        Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(entry.title, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
            Text(
                if (onForget != null) stringResource(R.string.trash_missing)
                else stringResource(R.string.trash_expiry, expiry),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (onForget != null) {
                TextButton(onClick = onForget, enabled = !busy) { Text(stringResource(R.string.trash_forget)) }
            } else if (conflict) Text(stringResource(R.string.trash_conflict), style = MaterialTheme.typography.bodySmall)
        }
        if (onForget == null) {
            TextButton(onClick = onRestore, enabled = !busy && !conflict) { Text(stringResource(R.string.trash_restore)) }
            IconButton(onClick = onPurge, enabled = !busy) {
                Icon(Icons.Default.DeleteForever, stringResource(R.string.trash_erase))
            }
        }
    }
}
