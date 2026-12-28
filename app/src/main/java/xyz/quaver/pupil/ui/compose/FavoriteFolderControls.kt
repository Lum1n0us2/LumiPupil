package xyz.quaver.pupil.ui.compose

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.triStateToggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TriStateCheckbox
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import xyz.quaver.pupil.R
import xyz.quaver.pupil.favorites
import xyz.quaver.pupil.ui.viewmodel.FavoritesViewModel
import xyz.quaver.pupil.util.FavoriteFolders
import xyz.quaver.pupil.util.canNameFolder
import xyz.quaver.pupil.util.inFavoriteFolder
import xyz.quaver.pupil.util.onlyFavorites

@Composable
private fun folderLabel(name: String?): String = when (name) {
    null -> stringResource(R.string.folder_all)
    "" -> stringResource(R.string.folder_unfiled)
    else -> name
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FavoriteFolderBar(model: FavoritesViewModel) {
    val selected = model.folder
    var expanded by rememberSaveable { mutableStateOf(false) }
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    var deleting by rememberSaveable { mutableStateOf<String?>(null) }

    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = { expanded = true }, modifier = Modifier.weight(1f)) {
            Icon(Icons.Default.FolderOpen, null)
            Spacer(Modifier.width(8.dp))
            Text(folderLabel(selected), Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Icon(Icons.Default.ExpandMore, null)
        }
        TextButton(onClick = { editing = "" }) {
            Icon(Icons.Default.CreateNewFolder, null)
            Spacer(Modifier.width(6.dp))
            Text(stringResource(R.string.folder_create))
        }
    }

    if (expanded) {
        val folders = remember(FavoriteFolders.items, favorites.items) {
            FavoriteFolders.items.onlyFavorites(favorites.items)
        }
        val unfiled = remember(folders, favorites.items) { favorites.items.inFavoriteFolder("", folders).size }
        fun select(name: String?) {
            expanded = false
            model.showFolder(name)
        }
        ModalBottomSheet(
            onDismissRequest = { expanded = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        ) {
            Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.folder_assign), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                IconButton(onClick = { expanded = false }) { Icon(Icons.Default.Close, stringResource(R.string.close)) }
            }
            LazyColumn(Modifier.fillMaxWidth()) {
                item { FolderChoice(null, favorites.size, selected == null, { select(null) }) }
                item { FolderChoice("", unfiled, selected == "", { select("") }) }
                item { HorizontalDivider(Modifier.padding(horizontal = 16.dp)) }
                items(folders, key = { it.name }) { folder ->
                    val name = folder.name
                    FolderChoice(name, folder.galleries.size, selected == name, { select(name) }) {
                        IconButton(onClick = { editing = name }) {
                            Icon(Icons.Default.Edit, stringResource(R.string.folder_edit_item, name))
                        }
                        IconButton(onClick = { deleting = name }) {
                            Icon(Icons.Default.DeleteOutline, stringResource(R.string.folder_delete_item, name))
                        }
                    }
                }
            }
        }
    }

    editing?.let { previous ->
        FolderNameDialog(previous.ifEmpty { null }, onDismiss = { editing = null }) { name ->
            editing = null
            if (previous.isNotEmpty() && selected == previous) model.showFolder(name)
        }
    }
    deleting?.let { name ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text(stringResource(R.string.folder_delete)) },
            text = { Text(stringResource(R.string.folder_confirm, name)) },
            confirmButton = {
                TextButton(onClick = {
                    deleting = null
                    FavoriteFolders.delete(name)
                    if (selected == name) model.showFolder(null)
                }) { Text(stringResource(R.string.main_delete), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { deleting = null }) { Text(stringResource(android.R.string.cancel)) }
            },
        )
    }
}

@Composable
private fun FolderChoice(
    name: String?,
    count: Int,
    selected: Boolean,
    onSelect: () -> Unit,
    actions: @Composable () -> Unit = {},
) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier.weight(1f).heightIn(min = 48.dp).selectable(selected, role = Role.RadioButton, onClick = onSelect)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RadioButton(selected = selected, onClick = null)
            Spacer(Modifier.width(12.dp))
            Text(folderLabel(name), Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.width(8.dp))
            Text(count.toString(), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        actions()
    }
}

@Composable
private fun FolderNameDialog(previous: String?, onDismiss: () -> Unit, onSaved: (String) -> Unit) {
    var name by rememberSaveable(previous) { mutableStateOf(previous.orEmpty()) }
    val clean = name.trim()
    val valid = FavoriteFolders.items.canNameFolder(clean, previous)
    val error = name.isNotEmpty() && !valid
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(if (previous == null) R.string.folder_create else R.string.folder_rename)) },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                singleLine = true,
                isError = error,
                label = { Text(stringResource(R.string.folder_name)) },
                supportingText = if (error) ({ Text(stringResource(R.string.folder_invalid)) }) else null,
            )
        },
        confirmButton = {
            TextButton(enabled = valid && clean != previous, onClick = {
                FavoriteFolders.saveName(clean, previous)
                onSaved(clean)
            }) { Text(stringResource(android.R.string.ok)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) }
        },
    )
}

// A third tap restores the original mixed membership without undoing edits to other folders.
internal fun ToggleableState.nextFolderState(original: ToggleableState): ToggleableState = when (this) {
    ToggleableState.Indeterminate -> ToggleableState.On
    ToggleableState.On -> ToggleableState.Off
    ToggleableState.Off -> if (original == ToggleableState.Indeterminate) original else ToggleableState.On
}

/** Leave partially selected folders alone until the user changes that specific row. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FavoriteFolderDialog(ids: Set<Int>, onDismiss: () -> Unit, onDone: () -> Unit = {}) {
    var changes by rememberSaveable(ids) { mutableStateOf(emptyMap<String, Boolean>()) }
    var creating by rememberSaveable { mutableStateOf(false) }
    val folders = FavoriteFolders.items
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.folder_assign), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, stringResource(R.string.close)) }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { creating = true }) {
                Icon(Icons.Default.CreateNewFolder, null)
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.folder_create))
            }
            Spacer(Modifier.weight(1f))
            TextButton(enabled = changes.isNotEmpty() && ids.isNotEmpty(), onClick = {
                FavoriteFolders.assign(ids.intersect(favorites.items.toHashSet()), changes)
                onDismiss()
                onDone()
            }) { Text(stringResource(R.string.folder_apply)) }
        }
        LazyColumn(Modifier.fillMaxWidth()) {
            if (folders.isEmpty()) item {
                Text(stringResource(R.string.folder_first), Modifier.padding(horizontal = 20.dp, vertical = 12.dp))
            }
            items(folders, key = { it.name }) { folder ->
                val name = folder.name
                val original = remember(ids, folder.galleries) {
                    when (ids.count(folder.galleries::contains)) {
                        0 -> ToggleableState.Off
                        ids.size -> ToggleableState.On
                        else -> ToggleableState.Indeterminate
                    }
                }
                val current = changes[name]?.let { ToggleableState(it) } ?: original
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp).triStateToggleable(current, role = Role.Checkbox) {
                        val next = current.nextFolderState(original)
                        changes = if (next == original) changes - name
                            else changes + (name to (next == ToggleableState.On))
                    }.padding(horizontal = 20.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TriStateCheckbox(current, onClick = null)
                    Spacer(Modifier.width(12.dp))
                    Text(name)
                }
            }
        }
    }
    if (creating) FolderNameDialog(null, onDismiss = { creating = false }) { name ->
        creating = false
        changes = changes + (name to true)
    }
}
