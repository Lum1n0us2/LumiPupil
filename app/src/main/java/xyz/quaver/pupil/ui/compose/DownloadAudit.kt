package xyz.quaver.pupil.ui.compose

import android.widget.Toast
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.FactCheck
import androidx.compose.material.icons.filled.Close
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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import xyz.quaver.pupil.R
import xyz.quaver.pupil.ui.viewmodel.AuditSession
import xyz.quaver.pupil.ui.viewmodel.DownloadAuditViewModel
import xyz.quaver.pupil.util.downloader.AuditFinding
import xyz.quaver.pupil.util.downloader.AuditIssue
import xyz.quaver.pupil.util.downloader.AuditReport
import xyz.quaver.pupil.util.downloader.DownloadManager

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DownloadAuditButton(model: DownloadAuditViewModel = viewModel()) {
    val queue = DownloadManager.getInstance(LocalContext.current.applicationContext).queue
    val scan = model.session?.takeIf { it.destination === queue }
    var expanded by rememberSaveable(queue) { mutableStateOf(false) }
    LaunchedEffect(queue) {
        if (model.session?.destination?.let { it !== queue } == true) model.reset()
    }

    TextButton(onClick = {
        if (scan == null) model.start()
        expanded = true
    }) {
        Icon(Icons.AutoMirrored.Filled.FactCheck, contentDescription = null)
        Spacer(Modifier.width(6.dp))
        Text(stringResource(when {
            scan == null -> R.string.audit_all
            scan.result == null -> R.string.audit_running
            else -> R.string.audit_results
        }))
    }
    if (!expanded || scan == null) return
    val result = scan.result
    fun dismiss() {
        expanded = false
        if (scan.result != null) model.reset()
    }

    ModalBottomSheet(
        onDismissRequest = ::dismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                stringResource(if (result == null) R.string.audit_all else R.string.audit_results),
                Modifier.weight(1f),
                style = MaterialTheme.typography.titleLarge,
            )
            IconButton(onClick = ::dismiss) {
                Icon(Icons.Default.Close, stringResource(R.string.close))
            }
        }
        if (result == null) {
            AuditProgressContent(scan) {
                expanded = false
                model.reset()
            }
        } else {
            AuditResults(model, scan, result.getOrNull())
        }
    }
}

@Composable
private fun AuditProgressContent(scan: AuditSession, onCancel: () -> Unit) {
    val progress by scan.progress.collectAsState()
    val current = progress
    LazyColumn(contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp)) {
        item {
            if (current == null) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
            } else {
                LinearProgressIndicator(progress = { current.fraction }, modifier = Modifier.fillMaxWidth())
                Text(
                    stringResource(R.string.audit_progress, current.completed + 1, current.total),
                    Modifier.padding(top = 12.dp),
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    current.current,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (current.pageCount > 0) Text(
                    stringResource(R.string.audit_pages, current.pages, current.pageCount),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            TextButton(onClick = onCancel) { Text(stringResource(R.string.download_cancel_verify)) }
        }
    }
}

@Composable
private fun AuditResults(model: DownloadAuditViewModel, scan: AuditSession, report: AuditReport?) {
    val context = LocalContext.current
    var requested by rememberSaveable(scan) { mutableIntStateOf(0) }
    val repair = rememberDownloadPermission {
        val item = report?.problems?.find { it.id == requested }
        requested = 0
        if (item == null || !model.repair(scan, item)) {
            Toast.makeText(context, R.string.download_verify_busy, Toast.LENGTH_SHORT).show()
        }
    }
    LazyColumn(contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp)) {
        item {
            when {
                report == null -> Text(stringResource(R.string.storage_scan_failed))
                report.total == 0 -> Text(stringResource(R.string.downloads_empty))
                else -> {
                    Text(
                        stringResource(R.string.audit_summary, report.total, report.healthy, report.unchecked),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    if (report.damagedWorks > 0) {
                        Text(
                            stringResource(R.string.audit_damage, report.damagedWorks, report.damagedPages),
                            Modifier.padding(vertical = 6.dp),
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(
                            stringResource(R.string.audit_repair_hint),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            TextButton(onClick = model::start) { Text(stringResource(R.string.audit_again)) }
        }
        items(report?.problems.orEmpty(), key = { it.id }) { item ->
            HorizontalDivider()
            AuditRow(item, item.id in scan.requested) {
                requested = item.id
                repair()
            }
        }
    }
}

@Composable
private fun AuditRow(item: AuditFinding, requested: Boolean, onRepair: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(item.title, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
            val detail = when (item.issue) {
                AuditIssue.DAMAGED -> stringResource(R.string.audit_bad_pages, item.damaged, item.pageCount)
                AuditIssue.UNREADABLE -> stringResource(R.string.audit_unreadable)
                AuditIssue.BUSY -> stringResource(R.string.audit_busy)
            }
            Text(
                "#${item.id} · $detail",
                style = MaterialTheme.typography.bodyMedium,
                color = if (item.issue == AuditIssue.DAMAGED) MaterialTheme.colorScheme.error
                    else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (item.issue == AuditIssue.DAMAGED) {
            TextButton(onClick = onRepair, enabled = !requested) {
                Text(stringResource(if (requested) R.string.audit_requested else R.string.audit_repair))
            }
        }
    }
}
