package xyz.quaver.pupil.ui.compose

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.automirrored.filled.FactCheck
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Deselect
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.LocalDensity
import xyz.quaver.pupil.readProgress
import xyz.quaver.pupil.R
import xyz.quaver.pupil.favorites
import xyz.quaver.pupil.hitomi.GalleryBlock
import xyz.quaver.pupil.hitomi.displayTitle
import xyz.quaver.pupil.services.DownloadService
import xyz.quaver.pupil.settings
import xyz.quaver.pupil.util.downloader.DownloadManager
import xyz.quaver.pupil.util.downloader.PendingDownload
import xyz.quaver.pupil.util.downloader.TransferStatus
import xyz.quaver.pupil.util.downloader.canStartVerification

internal val SelectionBarHeight: Dp
    @Composable get() = 60.dp + with(LocalDensity.current) { 40.sp.toDp() }

internal fun Set<Int>.toggleItem(id: Int): Set<Int> = if (id in this) this - id else this + id

private fun PendingDownload?.canStartDownload(saved: Boolean) =
    if (this == null) !saved else status == TransferStatus.FAILED

internal fun DownloadManager.canVerify(id: Int) = queue.items[id].canStartVerification(isSaved(id))

/** A mixed selection can contain unfinished saves, existing downloads and new works. */
internal class SelectionTargets(
    selected: Set<Int>,
    saved: Set<Int>,
    queue: Map<Int, PendingDownload>,
    starred: Set<Int>,
) {
    val download = selected.filter { queue[it].canStartDownload(it in saved) }
    val verify = selected.filter { queue[it].canStartVerification(it in saved) }
    val delete = selected.filter { it in saved || it in queue }
    val addFavorites = selected.filterNot(starred::contains)
    val removeFavorites = selected.filter(starred::contains)
}

@Composable
internal fun GallerySelectionBar(
    page: Set<Int>,
    selected: Set<Int>,
    loading: Boolean,
    onChange: (Set<Int>?) -> Unit,
) {
    val context = LocalContext.current
    val manager = DownloadManager.getInstance(context.applicationContext)
    val starred = remember(favorites.items) { favorites.items.toHashSet() }
    val targets = SelectionTargets(selected, manager.downloadFolderMap.keys, manager.queue.items, starred)
    val mark = selected.filter { readProgress[it]?.finished != true }
    val undo = selected.filter { readProgress[it]?.manuallyFinished == true }
    val folder = settings.value.downloadFolder
    var assigningFolder by rememberSaveable { mutableStateOf(false) }
    if (assigningFolder) FavoriteFolderDialog(
        targets.removeFavorites.toSet(),
        onDismiss = { assigningFolder = false },
        onDone = {
            assigningFolder = false
            onChange(null)
        },
    )
    var expanded by remember { mutableStateOf(false) }
    var deleting by rememberSaveable(folder) { mutableStateOf<IntArray?>(null) }
    var requested by rememberSaveable(folder) { mutableStateOf<IntArray?>(null) }
    var checking by rememberSaveable { mutableStateOf(false) }

    // Retain the original request across permission dialogs. An item that
    // became eligible while the dialog was open must not be added to it.
    val requestPermission = rememberDownloadPermission {
        val ids = requested ?: return@rememberDownloadPermission
        requested = null
        for (id in ids) {
            if (id !in selected) continue
            if (checking) {
                if (manager.canVerify(id)) DownloadService.verify(context, id)
            } else if (manager.queue.items[id].canStartDownload(manager.isSaved(id))) {
                DownloadService.download(context, id, save = true)
            }
        }
        onChange(null)
    }

    Column(Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = { onChange(null) }) {
                Icon(Icons.Default.Close, stringResource(R.string.close))
            }
            Text(
                stringResource(R.string.selection_count, selected.size),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val all = page.isNotEmpty() && selected == page
            IconButton(
                enabled = !loading && page.isNotEmpty(),
                onClick = { onChange(if (all) emptySet() else page) },
            ) {
                Icon(
                    if (all) Icons.Default.Deselect else Icons.Default.SelectAll,
                    stringResource(if (all) R.string.selection_clear else R.string.selection_page),
                )
            }
            Box {
                FilledTonalButton(
                    enabled = selected.isNotEmpty() && !loading,
                    onClick = { expanded = true },
                    shape = MaterialTheme.shapes.small,
                ) {
                    Text(stringResource(R.string.selection_actions), maxLines = 1)
                    Icon(Icons.Default.ExpandMore, null)
                }
                DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                    SelectionAction(R.string.gallery_download, Icons.Default.Download, targets.download.size) {
                        expanded = false
                        checking = false
                        requested = targets.download.toIntArray()
                        requestPermission()
                    }
                    SelectionAction(R.string.download_verify, Icons.AutoMirrored.Filled.FactCheck, targets.verify.size) {
                        expanded = false
                        checking = true
                        requested = targets.verify.toIntArray()
                        requestPermission()
                    }
                    HorizontalDivider()
                    SelectionAction(R.string.selection_add_favorites, Icons.Default.Star, targets.addFavorites.size) {
                        favorites.addAll(targets.addFavorites)
                        onChange(null)
                    }
                    SelectionAction(R.string.selection_remove_favorites, Icons.Default.StarOutline, targets.removeFavorites.size) {
                        favorites.removeAll(targets.removeFavorites)
                        onChange(null)
                    }
                    SelectionAction(R.string.folder_assign, Icons.Default.Folder, targets.removeFavorites.size) {
                        expanded = false
                        assigningFolder = true
                    }
                    HorizontalDivider()
                    if (mark.isNotEmpty()) SelectionAction(R.string.read_mark_finished, Icons.Default.DoneAll, mark.size) {
                        readProgress.markFinished(mark, true)
                        onChange(null)
                    }
                    if (undo.isNotEmpty()) SelectionAction(R.string.read_undo_finished, Icons.AutoMirrored.Filled.Undo, undo.size) {
                        readProgress.markFinished(undo, false)
                        onChange(null)
                    }
                    HorizontalDivider()
                    SelectionAction(R.string.gallery_remove_download, Icons.Default.DeleteOutline, targets.delete.size) {
                        expanded = false
                        deleting = targets.delete.toIntArray()
                    }
                }
            }
        }
        SelectionSpaceSummary(targets.download, manager)
    }

    deleting?.let { ids ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text(stringResource(R.string.selection_delete_title, ids.size)) },
            text = { Text(stringResource(R.string.selection_delete_message)) },
            dismissButton = {
                TextButton(onClick = { deleting = null }) { Text(stringResource(android.R.string.cancel)) }
            },
            confirmButton = {
                TextButton(onClick = {
                    deleting = null
                    for (id in ids) {
                        if (id in selected && (manager.isSaved(id) || manager.isPending(id)))
                            DownloadService.unsave(context, id)
                    }
                    onChange(null)
                }) {
                    Text(stringResource(R.string.main_delete), color = MaterialTheme.colorScheme.error)
                }
            },
        )
    }
}

@Composable
private fun SelectionAction(label: Int, image: ImageVector, count: Int, onClick: () -> Unit) {
    DropdownMenuItem(
        text = { Text(stringResource(label)) },
        leadingIcon = { Icon(image, null) },
        trailingIcon = { Text(count.toString()) },
        enabled = count > 0,
        onClick = onClick,
    )
}

/** The whole card toggles one work. There are no nested links or swipe actions in selection mode. */
@Composable
internal fun GalleryChoice(block: GalleryBlock, grid: Boolean, checked: Boolean, onToggle: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val image = block.thumbnails.firstOrNull()
    Surface(
        modifier = Modifier.fillMaxWidth().toggleable(checked, role = Role.Checkbox) { onToggle() },
        color = if (checked) colors.primaryContainer else colors.surface,
        border = if (checked) BorderStroke(2.dp, colors.primary) else BorderStroke(1.dp, colors.outlineVariant),
    ) {
        if (grid) {
            Column {
                Box {
                    RemoteImage(image, Modifier.fillMaxWidth().aspectRatio(3f / 4f))
                    Box(
                        Modifier.align(Alignment.TopEnd).padding(6.dp)
                            .background(colors.surface, MaterialTheme.shapes.small).padding(6.dp),
                    ) {
                        Checkbox(checked = checked, onCheckedChange = null)
                    }
                }
                Text(
                    block.displayTitle,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 2,
                    minLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(12.dp),
                )
            }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                RemoteImage(image, Modifier.width(78.dp).aspectRatio(3f / 4f), contentScale = ContentScale.Fit)
                Column(Modifier.weight(1f).padding(12.dp)) {
                    Text(
                        block.displayTitle,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text("#${block.id}", style = MaterialTheme.typography.bodySmall)
                }
                Checkbox(checked = checked, onCheckedChange = null, modifier = Modifier.padding(12.dp))
            }
        }
    }
}
