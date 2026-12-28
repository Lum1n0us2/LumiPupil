package xyz.quaver.pupil.ui.compose.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.selection.triStateToggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TriStateCheckbox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import xyz.quaver.pupil.R
import xyz.quaver.pupil.util.BackupCount
import xyz.quaver.pupil.util.BackupPart
import xyz.quaver.pupil.util.BackupPick
import xyz.quaver.pupil.util.BackupReview
import xyz.quaver.pupil.util.BackupSelection
import xyz.quaver.pupil.util.ReadingPosition
import xyz.quaver.pupil.util.ReadingPreview
import xyz.quaver.pupil.util.downloader.cachedTitle

private val BackupPart.label get() = when (this) {
    BackupPart.FAVORITES -> R.string.main_drawer_favorite
    BackupPart.TAGS -> R.string.preview_tags
    BackupPart.FOLDERS -> R.string.preview_folders
    BackupPart.LATER -> R.string.gallery_read_later
    BackupPart.HISTORY -> R.string.main_drawer_history
    BackupPart.PROGRESS -> R.string.preview_progress
    BackupPart.READERS -> R.string.preview_readers
    BackupPart.SETTINGS -> R.string.preview_settings
}

@Composable
internal fun BackupReviewDialog(
    review: BackupReview,
    selected: BackupSelection,
    change: (BackupSelection) -> Unit,
    restore: () -> Unit,
    cancel: () -> Unit,
) {
    var section by rememberSaveable { mutableStateOf<BackupPart?>(null) }
    val history = selected[BackupPart.HISTORY]
    val progress = selected[BackupPart.PROGRESS]
    val reading = key(review, history, progress, selected.keepHistoryOrder) {
        if (review.reading == null || history == BackupPick() && progress == BackupPick() && !selected.keepHistoryOrder) {
            review.reading
        } else {
            produceState<ReadingPreview?>(null) {
                value = withContext(Dispatchers.Default) { review.previewReading(selected) }
            }.value
        }
    }
    val group = review.groups.find { it.part == section }
    val count = group?.incoming ?: review.groups.sumOf { it.incoming }
    val checked = if (group == null) review.groups.sumOf { selected[it.part].count(it.incoming) }
        else selected[group.part].count(count)
    fun back() {
        if (group == null) cancel() else section = null
    }
    Dialog(onDismissRequest = ::back, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            Modifier.padding(horizontal = 12.dp).widthIn(max = 520.dp).fillMaxWidth().fillMaxHeight(0.92f),
            shape = MaterialTheme.shapes.extraLarge,
        ) {
            Column {
                Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (group != null) IconButton(onClick = ::back) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.settings_back))
                    } else Spacer(Modifier.width(8.dp))
                    Text(
                        stringResource(group?.part?.label ?: R.string.preview_title),
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.titleLarge,
                    )
                    TextButton(
                        enabled = count > 0,
                        onClick = {
                            val enable = checked != count
                            change(if (group == null) BackupSelection(enable, keepHistoryOrder = selected.keepHistoryOrder)
                                else selected.choose(group.part, BackupPick(enable)))
                        },
                    ) {
                        Text(stringResource(if (checked == count) R.string.preview_clear else R.string.preview_all))
                    }
                }
                HorizontalDivider()
                key(group?.part) {
                    LazyColumn(Modifier.weight(1f)) {
                        if (group == null) {
                            item {
                                Text(
                                    stringResource(if (review.source.full != null) R.string.preview_summary
                                        else R.string.preview_legacy),
                                    Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                            }
                            if (reading != null && reading.before != reading.after) item {
                                ResumeChange(reading)
                            }
                            items(review.groups.size) { index ->
                                val original = review.groups[index]
                                val row = when (original.part) {
                                    BackupPart.HISTORY -> reading?.history
                                    BackupPart.PROGRESS -> reading?.progress
                                    else -> original
                                }
                                SectionRow(row ?: original, selected[original.part], row != null, {
                                    change(selected.choose(original.part, it))
                                }) { section = original.part }
                                if (original.part == BackupPart.HISTORY && original.current > 0 && original.incoming > 0) {
                                    KeepHistoryOrder(selected, change)
                                }
                            }
                        } else {
                            val pick = selected[group.part]
                            if (group.part == BackupPart.HISTORY && group.current > 0) item {
                                KeepHistoryOrder(selected, change)
                            }
                            if (reading != null && reading.before != reading.after &&
                                (group.part == BackupPart.HISTORY || group.part == BackupPart.PROGRESS)) item {
                                ResumeChange(reading)
                            }
                            if (group.part == BackupPart.FOLDERS || group.part == BackupPart.PROGRESS) item {
                                Text(
                                    stringResource(if (group.part == BackupPart.FOLDERS) R.string.preview_folder_hint
                                        else R.string.preview_progress_hint),
                                    Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                            }
                            items(group.incoming) { position ->
                                // Show the newest works first, without changing the order of the import.
                                val index = when (group.part) {
                                    BackupPart.HISTORY, BackupPart.LATER, BackupPart.FAVORITES -> group.incoming - 1 - position
                                    BackupPart.SETTINGS -> review.optionOrder[position]
                                    else -> position
                                }
                                val active = index in pick
                                Row(
                                    Modifier.fillMaxWidth().heightIn(min = 56.dp)
                                        .toggleable(active, role = Role.Checkbox) {
                                            change(selected.choose(group.part, pick.toggle(index)))
                                        }.padding(start = 20.dp, end = 16.dp, top = 10.dp, bottom = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Checkbox(checked = active, onCheckedChange = null)
                                    Spacer(Modifier.width(12.dp))
                                    Column(Modifier.weight(1f)) { Detail(review, group.part, index, reading) }
                                }
                            }
                        }
                    }
                }
                HorizontalDivider()
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(stringResource(R.string.preview_count, checked, count),
                        Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
                    if (group == null) TextButton(onClick = cancel) { Text(stringResource(android.R.string.cancel)) }
                    Button(
                        onClick = if (group == null) restore else ::back,
                        enabled = group != null || checked > 0 && (review.reading == null || reading != null),
                    ) {
                        Text(stringResource(if (group == null) R.string.backup_restore_action else android.R.string.ok))
                    }
                }
            }
        }
    }
}

@Composable
private fun ResumeChange(reading: ReadingPreview) {
    fun position(item: ReadingPosition?) = item?.let { "#${it.galleryID} (${it.page}/${it.pageCount})" } ?: "—"
    Text(
        stringResource(R.string.preview_resume_change, position(reading.before), position(reading.after)),
        modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 12.dp),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.primary,
    )
}

@Composable
private fun KeepHistoryOrder(selected: BackupSelection, change: (BackupSelection) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .toggleable(selected.keepHistoryOrder, role = Role.Checkbox) {
                change(selected.copy(keepHistoryOrder = it))
            }.padding(start = 20.dp, end = 16.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = selected.keepHistoryOrder, onCheckedChange = null)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.preview_keep_order), style = MaterialTheme.typography.titleSmall)
            Note(stringResource(R.string.preview_keep_order_hint))
        }
    }
}

@Composable
private fun SectionRow(
    group: BackupCount,
    pick: BackupPick,
    ready: Boolean,
    choose: (BackupPick) -> Unit,
    open: () -> Unit,
) {
    val selected = pick.count(group.incoming)
    val state = when (selected) {
        0 -> ToggleableState.Off
        group.incoming -> ToggleableState.On
        else -> ToggleableState.Indeterminate
    }
    val label = stringResource(group.part.label)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier.weight(1f).triStateToggleable(state, enabled = group.incoming > 0, role = Role.Checkbox) {
                choose(BackupPick(state != ToggleableState.On))
            }.padding(start = 20.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TriStateCheckbox(state, onClick = null, enabled = group.incoming > 0)
            Spacer(Modifier.width(12.dp))
            Column {
                Text(label, style = MaterialTheme.typography.titleSmall)
                Note(stringResource(R.string.preview_compare, group.current, group.incoming))
                if (ready) Note(stringResource(R.string.preview_delta, group.added, group.changed))
                if (state == ToggleableState.Indeterminate) Note(stringResource(R.string.preview_count, selected, group.incoming))
            }
        }
        IconButton(onClick = open, enabled = group.incoming > 0) {
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, stringResource(R.string.preview_choose, label))
        }
    }
}

@Composable
private fun Note(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun Work(id: Int) {
    val context = LocalContext.current.applicationContext
    val title by produceState<String?>(null, id) {
        value = withContext(Dispatchers.IO) { cachedTitle(context, id) }
    }
    Text(title?.let { "$it · #$id" } ?: "#$id", style = MaterialTheme.typography.titleSmall)
}

@Composable
private fun Detail(review: BackupReview, part: BackupPart, index: Int, reading: ReadingPreview?) {
    val entries = review.source.entries
    val full = review.source.full
    fun status(existing: Boolean) = if (existing) R.string.preview_existing else R.string.preview_new
    when (part) {
        BackupPart.TAGS -> {
            val tag = entries.tags[index]
            Text(tag.toString(), style = MaterialTheme.typography.titleSmall)
            Note(stringResource(status(tag in review.tags)))
        }
        BackupPart.FAVORITES, BackupPart.HISTORY, BackupPart.LATER -> {
            val (id, local) = when (part) {
                BackupPart.FAVORITES -> entries.galleries[index] to review.favorites
                BackupPart.HISTORY -> requireNotNull(full).history[index] to review.history
                else -> requireNotNull(full).readLater[index] to review.later
            }
            Work(id)
            val moved = part == BackupPart.HISTORY && reading?.moved?.contains(id) == true
            Note(stringResource(if (moved) R.string.preview_order_changed else status(id in local)))
        }
        BackupPart.FOLDERS -> {
            val folder = requireNotNull(full).favoriteFolders[index]
            val old = review.localFolder(folder)
            Text(folder.name, style = MaterialTheme.typography.titleSmall)
            Note(stringResource(R.string.preview_compare, old?.galleries.orEmpty().size, folder.galleries.size))
            Note(stringResource(status(old != null)))
        }
        BackupPart.PROGRESS -> {
            val id = review.progressIDs[index]
            val before = review.current.progress[id]
            val saved = requireNotNull(full).progress.getValue(id)
            Work(id)
            Note(stringResource(R.string.preview_values, progressText(before), progressText(saved)))
        }
        BackupPart.READERS -> {
            val id = review.readerIDs[index]
            Work(id)
            Note(stringResource(R.string.preview_values, readerText(review.current.readerOverrides[id]),
                readerText(requireNotNull(full).readerOverrides.getValue(id))))
        }
        BackupPart.SETTINGS -> {
            val option = review.options[index]
            Text(stringResource(optionLabel(option)), style = MaterialTheme.typography.titleSmall)
            Note(stringResource(R.string.preview_values, optionText(review.current, option),
                optionText(requireNotNull(full), option)))
        }
    }
}
