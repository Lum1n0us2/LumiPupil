package xyz.quaver.pupil.ui.compose

import android.text.format.DateFormat
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material3.AlertDialog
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.os.ConfigurationCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import xyz.quaver.pupil.R
import xyz.quaver.pupil.services.DownloadService
import xyz.quaver.pupil.util.downloader.DownloadFailureRecord
import xyz.quaver.pupil.util.downloader.DownloadQueue
import xyz.quaver.pupil.util.downloader.FAILURE_HISTORY_LIMIT
import xyz.quaver.pupil.util.downloader.message

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DownloadFailureSheet(queue: DownloadQueue, dismiss: () -> Unit) {
    val context = LocalContext.current
    var requestedId by rememberSaveable(queue) { mutableIntStateOf(0) }
    var requestedKey by rememberSaveable(queue) { mutableStateOf<String?>(null) }
    val retry = rememberDownloadPermission {
        requestedKey?.let { DownloadService.retryAttempt(context, queue, requestedId, it) }
        requestedKey = null
    }
    val history = queue.failureHistory
    val entries = history.entries
    var confirmClear by rememberSaveable(queue) { mutableStateOf(false) }
    ModalBottomSheet(
        onDismissRequest = dismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                stringResource(R.string.failure_history_title),
                Modifier.weight(1f),
                style = MaterialTheme.typography.titleLarge,
            )
            if (entries.isNotEmpty()) IconButton(onClick = { confirmClear = true }) {
                Icon(Icons.Default.DeleteSweep, stringResource(R.string.failure_history_clear))
            }
            IconButton(onClick = dismiss) {
                Icon(Icons.Default.Close, stringResource(R.string.close))
            }
        }
        val locale = ConfigurationCompat.getLocales(LocalConfiguration.current)[0] ?: Locale.getDefault()
        val use24Hour = DateFormat.is24HourFormat(LocalContext.current)
        val dateTime = remember(locale, use24Hour) {
            val pattern = DateFormat.getBestDateTimePattern(locale, if (use24Hour) "yMdHms" else "yMdhms")
            SimpleDateFormat(pattern, locale)
        }
        LazyColumn(
            Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 20.dp),
        ) {
            item {
                Text(
                    if (entries.isEmpty()) stringResource(R.string.failure_history_empty)
                    else stringResource(R.string.failure_history_limit, FAILURE_HISTORY_LIMIT),
                    modifier = Modifier.padding(bottom = 12.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            items(entries) { record ->
                HorizontalDivider()
                val canRetry = queue.retryableFailure(record.galleryId) === record
                FailureHistoryRow(record, dateTime.format(Date(record.attemptedAt)), canRetry) {
                    requestedId = record.galleryId
                    requestedKey = record.retryKey
                    retry()
                }
            }
        }
    }
    if (confirmClear) ConfirmClearHistory(queue) { confirmClear = false }
}

@Composable
private fun ConfirmClearHistory(queue: DownloadQueue, dismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = { if (!busy) dismiss() },
        text = {
            Text(stringResource(if (failed) R.string.failure_history_clear_failed else R.string.failure_history_confirm))
        },
        confirmButton = {
            TextButton(enabled = !busy, onClick = {
                busy = true
                scope.launch {
                    failed = !withContext(Dispatchers.IO) { queue.failureHistory.clear() }
                    busy = false
                    if (!failed) dismiss()
                }
            }) {
                Text(stringResource(R.string.failure_history_clear), color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = {
            TextButton(enabled = !busy, onClick = dismiss) { Text(stringResource(android.R.string.cancel)) }
        },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FailureHistoryRow(
    record: DownloadFailureRecord,
    timestamp: String,
    canRetry: Boolean,
    retry: () -> Unit,
) {
    val operation = stringResource(if (record.verifying) R.string.download_verify else R.string.gallery_download)
    val title = record.title?.takeIf { it.isNotBlank() }
    val id = "#${record.galleryId}"
    Column(Modifier.fillMaxWidth().padding(vertical = 12.dp)) {
        val detail = MaterialTheme.typography.bodySmall
        val muted = MaterialTheme.colorScheme.onSurfaceVariant
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                title ?: id,
                modifier = Modifier.weight(1f),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.titleSmall,
            )
            if (record.total > 0) Text(
                stringResource(R.string.gallery_download_progress, record.completed, record.total),
                style = detail,
                color = muted,
            )
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(if (title == null) operation else "$id · $operation", style = detail, color = muted)
            Text(timestamp, style = detail, color = muted)
        }
        val groups = remember(record) { record.pagesByReason() }
        for ((reason, pages) in groups) {
            val message = stringResource(reason.message())
            Text(
                if (record.otherPageReasons == null && pages.isNotEmpty())
                    stringResource(R.string.failure_history_summary_reason, message)
                else message,
                modifier = Modifier.padding(top = 6.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = if (canRetry) MaterialTheme.colorScheme.error else muted,
            )
            val ranges = remember(pages) { failedPageRanges(pages) }
            var expanded by rememberSaveable(record.galleryId, record.attemptedAt, reason) { mutableStateOf(false) }
            val truncated = ranges.size > PREVIEW_RANGES && !expanded
            Text(
                if (ranges.isEmpty()) stringResource(R.string.failure_history_no_pages)
                else stringResource(
                    R.string.failure_history_pages,
                    if (truncated) ranges.take(PREVIEW_RANGES).joinToString() + "…" else ranges.joinToString(),
                ),
                style = MaterialTheme.typography.bodyMedium,
            )
            if (ranges.size > PREVIEW_RANGES) TextButton(onClick = { expanded = !expanded }) {
                Text(stringResource(if (expanded) R.string.failure_history_collapse else R.string.failure_history_expand))
            }
        }
        if (canRetry) {
            TextButton(onClick = retry) { Text(stringResource(R.string.reader_fab_retry)) }
        } else {
            Text(
                stringResource(if (record.resolved) R.string.failure_resolved else R.string.failure_previous),
                modifier = Modifier.padding(top = 6.dp),
                style = MaterialTheme.typography.labelMedium,
                color = if (record.resolved) MaterialTheme.colorScheme.primary else muted,
            )
        }
    }
}

private const val PREVIEW_RANGES = 8

/** The history supplies ascending page numbers, already numbered from one. */
internal fun failedPageRanges(pages: List<Int>): List<String> = buildList {
    var index = 0
    while (index < pages.size) {
        val first = pages[index++]
        while (index < pages.size && pages[index] == pages[index - 1] + 1) index++
        val last = pages[index - 1]
        add(if (first == last) first.toString() else "$first–$last")
    }
}
