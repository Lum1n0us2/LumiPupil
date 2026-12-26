package xyz.quaver.pupil.ui.compose.settings

import android.widget.Toast
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import xyz.quaver.pupil.R
import xyz.quaver.pupil.util.byteToString
import xyz.quaver.pupil.util.downloader.CacheUsage
import xyz.quaver.pupil.util.downloader.cacheInUse
import xyz.quaver.pupil.util.downloader.cachedTitle
import xyz.quaver.pupil.util.downloader.clearIdleCache

private data class CacheSelection(val entries: List<CacheUsage>, val title: String)

@Composable
internal fun ImageCacheScreen(
    scan: Result<List<CacheUsage>>?,
    revision: Int,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val entries = scan?.getOrNull().orEmpty()
    var deleting by remember { mutableStateOf(false) }
    var selection by remember { mutableStateOf<CacheSelection?>(null) }
    val clearAll = stringResource(R.string.settings_clear_cache)

    SettingsFrame(stringResource(R.string.cache_management), onBack) { padding ->
        LazyColumn(contentPadding = padding) {
            item {
                Row(
                    Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        when {
                            scan == null -> stringResource(R.string.reader_loading)
                            scan.isFailure -> stringResource(R.string.cache_read_failed)
                            entries.isEmpty() -> stringResource(R.string.cache_empty)
                            else -> stringResource(R.string.settings_storage_usage, byteToString(entries.sumOf(CacheUsage::bytes)))
                        },
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = onRefresh, enabled = scan != null && !deleting) {
                        Icon(Icons.Default.Refresh, stringResource(R.string.cache_refresh))
                    }
                }
                if (entries.isNotEmpty()) {
                    Text(
                        stringResource(R.string.cache_protection),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(horizontal = 16.dp),
                    )
                    TextButton(
                        onClick = { selection = CacheSelection(entries, clearAll) },
                        enabled = !deleting,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    ) { Text(clearAll) }
                    HorizontalDivider()
                }
                if (deleting || scan == null) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            items(entries, key = { it.galleryID }) { entry ->
                CacheRow(entry, revision, !deleting) { title -> selection = CacheSelection(listOf(entry), title) }
            }
        }
    }

    selection?.let { target ->
        AlertDialog(
            onDismissRequest = { selection = null },
            title = { Text(target.title, maxLines = 3, overflow = TextOverflow.Ellipsis) },
            text = { Text(stringResource(R.string.cache_confirm, byteToString(target.entries.sumOf(CacheUsage::bytes)))) },
            dismissButton = {
                TextButton(onClick = { selection = null }) { Text(stringResource(android.R.string.cancel)) }
            },
            confirmButton = {
                TextButton(onClick = {
                    selection = null
                    deleting = true
                    scope.launch {
                        val kept = withContext(Dispatchers.IO) {
                            target.entries.count {
                                ensureActive()
                                !clearIdleCache(context, it.galleryID)
                            }
                        }
                        withContext(Dispatchers.Main.immediate) {
                            deleting = false
                            onRefresh()
                            if (kept > 0) Toast.makeText(
                                context, context.getString(R.string.cache_kept, kept), Toast.LENGTH_LONG
                            ).show()
                        }
                    }
                }) { Text(stringResource(R.string.main_delete), color = MaterialTheme.colorScheme.error) }
            },
        )
    }
}

@Composable
private fun CacheRow(entry: CacheUsage, revision: Int, enabled: Boolean, onDelete: (String) -> Unit) {
    val context = LocalContext.current
    val id = entry.galleryID
    val detail by produceState<Pair<String?, Boolean>?>(null, id, revision) {
        value = withContext(Dispatchers.IO) {
            cachedTitle(context, id) to runCatching { cacheInUse(context, id) }.getOrDefault(true)
        }
    }
    val title = detail?.first ?: "#$id"
    Row(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
            val info = listOfNotNull(
                if (detail?.first != null) "#$id" else null,
                byteToString(entry.bytes),
                if (detail?.second == true) stringResource(R.string.cache_protected) else null,
            )
            Text(
                info.joinToString(" · "),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        IconButton(enabled = enabled && detail?.second == false, onClick = { onDelete(title) }) {
            Icon(Icons.Default.DeleteOutline, stringResource(R.string.cache_delete_title, title))
        }
    }
}
