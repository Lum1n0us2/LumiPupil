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
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.flow.drop
import xyz.quaver.pupil.R
import xyz.quaver.pupil.hitomi.SortMode
import xyz.quaver.pupil.ui.viewmodel.SearchViewModel
import xyz.quaver.pupil.util.DefaultQuery

private val sortModeLabels = listOf(
    SortMode.DATE_ADDED to R.string.main_menu_sort_date_added,
    SortMode.DATE_PUBLISHED to R.string.main_menu_sort_date_published,
    SortMode.POPULAR_TODAY to R.string.main_menu_sort_popular_today,
    SortMode.POPULAR_WEEK to R.string.main_menu_sort_popular_week,
    SortMode.POPULAR_MONTH to R.string.main_menu_sort_popular_month,
    SortMode.POPULAR_YEAR to R.string.main_menu_sort_popular_year,
    SortMode.RANDOM to R.string.main_menu_sort_random,
)

@Composable
fun SearchScreen(
    modifier: Modifier = Modifier,
    onGalleryClick: (Int) -> Unit = {},
    onShowDetail: (Int) -> Unit = {},
    viewModel: SearchViewModel = viewModel(),
) {
    // Kick off the first page once, rather than on every recomposition.
    LaunchedEffect(Unit) {
        if (viewModel.galleries.isEmpty() && viewModel.exception == null) viewModel.load()
    }

    LaunchedEffect(Unit) {
        snapshotFlow { DefaultQuery.signature }
            .drop(1)
            .collect { viewModel.onDefaultQueryChange() }
    }

    GalleryList(
        viewModel = viewModel,
        modifier = modifier,
        onGalleryClick = onGalleryClick,
        onShowDetail = onShowDetail,
    ) {
        SortModeMenu(
            sortMode = viewModel.sortMode,
            onSortModeChange = viewModel::onSortModeChange,
        )

        JumpToPageMenu(
            currentPage = viewModel.currentPage,
            maxPage = viewModel.maxPage,
            onPageChange = viewModel::goToPage,
        )
    }
}

@Composable
fun JumpToPageMenu(currentPage: Int, maxPage: Int, onPageChange: (Int) -> Unit) {
    var showDialog by remember { mutableStateOf(false) }

    IconButton(onClick = { showDialog = true }, enabled = maxPage > 1) {
        Icon(
            painterResource(R.drawable.ic_jump),
            contentDescription = stringResource(R.string.main_jump_title),
        )
    }

    if (showDialog)
        JumpToPageDialog(
            currentPage = currentPage,
            maxPage = maxPage,
            onDismiss = { showDialog = false },
            onConfirm = {
                showDialog = false
                onPageChange(it)
            },
        )
}

@Composable
private fun JumpToPageDialog(
    currentPage: Int,
    maxPage: Int,
    onDismiss: () -> Unit,
    onConfirm: (Int) -> Unit,
) {
    var input by remember { mutableStateOf("") }
    val page = input.toIntOrNull()?.takeIf { it in 1..maxPage }

    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) { focusRequester.requestFocus() }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.main_jump_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text(stringResource(R.string.main_jump_message, currentPage, maxPage))

                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it.filter(Char::isDigit) },
                    singleLine = true,
                    isError = input.isNotEmpty() && page == null,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Number,
                        imeAction = ImeAction.Go,
                    ),
                    keyboardActions = KeyboardActions(onGo = { page?.let(onConfirm) }),
                    modifier = Modifier.focusRequester(focusRequester),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { page?.let(onConfirm) }, enabled = page != null) {
                Text(stringResource(android.R.string.ok))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(android.R.string.cancel))
            }
        },
    )
}

@Composable
fun SortModeMenu(sortMode: SortMode, onSortModeChange: (SortMode) -> Unit) {
    var expanded by remember { mutableStateOf(false) }

    Box {
        IconButton(onClick = { expanded = true }) {
            Icon(
                painterResource(R.drawable.sort_variant),
                contentDescription = stringResource(R.string.main_menu_sort),
            )
        }

        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            sortModeLabels.forEachIndexed { index, (mode, labelRes) ->
                DropdownMenuItem(
                    text = { Text(stringResource(labelRes)) },
                    trailingIcon = {
                        RadioButton(
                            selected = sortMode == mode,
                            onClick = {
                                expanded = false
                                onSortModeChange(mode)
                            },
                        )
                    },
                    onClick = {
                        expanded = false
                        onSortModeChange(mode)
                    },
                )
                if (index != sortModeLabels.lastIndex) HorizontalDivider()
            }
        }
    }
}
