package xyz.quaver.pupil.ui.compose

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import xyz.quaver.pupil.R
import xyz.quaver.pupil.util.ReadingFilter

@Composable
internal fun ReadingFilterMenu(filter: ReadingFilter, open: () -> Unit) {
    DropdownMenuItem(
        text = { Text(stringResource(R.string.read_filter)) },
        leadingIcon = { Icon(Icons.Default.FilterList, null) },
        trailingIcon = { Text(stringResource(filter.label)) },
        onClick = open,
    )
}

@Composable
internal fun ReadingFilterDialog(current: ReadingFilter, dismiss: () -> Unit, select: (ReadingFilter) -> Unit) {
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(stringResource(R.string.read_filter)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()).selectableGroup()) {
                for (option in ReadingFilter.entries) {
                    Row(
                        Modifier.fillMaxWidth().selectable(
                            selected = current == option, role = Role.RadioButton, onClick = { select(option) },
                        ).padding(vertical = 14.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = current == option, onClick = null)
                        Text(stringResource(option.label), style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = dismiss) { Text(stringResource(android.R.string.cancel)) } },
    )
}

@Composable
internal fun ActiveReadingFilter(filter: ReadingFilter, count: Int, open: () -> Unit, clear: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        TextButton(onClick = open) {
            Icon(Icons.Default.FilterList, null)
            Text(stringResource(filter.label) + " ($count)", Modifier.padding(start = 8.dp))
        }
        IconButton(onClick = clear) {
            Icon(Icons.Default.Close, stringResource(R.string.read_clear_filter))
        }
    }
}
