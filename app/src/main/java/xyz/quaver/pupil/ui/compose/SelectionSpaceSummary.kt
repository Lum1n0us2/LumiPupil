package xyz.quaver.pupil.ui.compose

import android.text.format.Formatter
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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
import kotlinx.coroutines.CancellationException
import xyz.quaver.pupil.R
import xyz.quaver.pupil.settings
import xyz.quaver.pupil.util.downloader.DownloadManager
import xyz.quaver.pupil.util.downloader.SelectionEstimate
import xyz.quaver.pupil.util.downloader.SelectionEstimator
import xyz.quaver.pupil.util.downloader.StorageVerdict

@Composable
internal fun SelectionSpaceSummary(ids: List<Int>, manager: DownloadManager) {
    val context = LocalContext.current
    val folder = settings.value.downloadFolder
    val archive = settings.value.downloadArchive
    val estimator = remember(folder, archive, manager.downloadFolderMap) { SelectionEstimator() }
    var expanded by rememberSaveable(ids, folder, archive) { mutableStateOf(false) }
    var result by remember(ids, estimator) { mutableStateOf<SelectionEstimate?>(null) }
    var failed by remember(ids, estimator) { mutableStateOf(false) }
    val inset = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp)
    if (ids.isEmpty()) {
        Text(stringResource(R.string.estimate_empty), inset, style = MaterialTheme.typography.bodySmall)
        return
    }

    LaunchedEffect(ids, estimator, expanded) {
        try {
            result = estimator.measure(manager, ids, archive)
            failed = false
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            failed = true
        }
    }
    val estimate = result
    if (estimate == null || failed) {
        Text(
            stringResource(if (failed) R.string.estimate_unknown else R.string.estimate_loading),
            inset, style = MaterialTheme.typography.bodySmall,
        )
        return
    }
    fun size(bytes: Long?): String = bytes?.let { Formatter.formatShortFileSize(context, it) } ?: "—"
    val status = stringResource(when (estimate.verdict) {
        StorageVerdict.FITS -> R.string.estimate_ok
        StorageVerdict.SHORT -> R.string.estimate_short
        StorageVerdict.UNKNOWN -> R.string.estimate_unknown
        StorageVerdict.UNAVAILABLE -> R.string.estimate_unavailable
    })
    val warning = estimate.verdict == StorageVerdict.SHORT || estimate.verdict == StorageVerdict.UNAVAILABLE
    val summary = when (estimate.unknownWorks) {
        ids.size -> stringResource(R.string.estimate_no_data)
        0 -> stringResource(R.string.estimate_total, size(estimate.bytes))
        else -> stringResource(R.string.estimate_partial, size(estimate.bytes), estimate.unknownWorks)
    }
    Row(
        Modifier.fillMaxWidth().clickable { expanded = true }.padding(horizontal = 20.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(summary, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelLarge)
            Text(status, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall,
                color = if (warning) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Icon(Icons.Default.Info, stringResource(R.string.estimate_details), tint = MaterialTheme.colorScheme.primary)
    }
    if (expanded) AlertDialog(
        onDismissRequest = { expanded = false },
        title = { Text(stringResource(R.string.estimate_details)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(summary)
                Text(status, color = if (warning) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
                if (estimate.unknownWorks < ids.size) {
                    Text(stringResource(R.string.estimate_space, size(estimate.required), size(estimate.available)),
                        Modifier.padding(top = 12.dp))
                    if (estimate.temporary > 0) {
                        Text(stringResource(R.string.estimate_stage, size(estimate.temporary), size(estimate.cacheFree)))
                    }
                }
                Text(stringResource(R.string.estimate_help), Modifier.padding(top = 12.dp),
                    style = MaterialTheme.typography.bodyMedium)
            }
        },
        confirmButton = {
            TextButton(onClick = { expanded = false }) { Text(stringResource(android.R.string.ok)) }
        },
    )
}
